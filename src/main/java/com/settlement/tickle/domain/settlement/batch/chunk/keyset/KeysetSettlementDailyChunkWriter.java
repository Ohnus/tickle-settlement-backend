package com.settlement.tickle.domain.settlement.batch.chunk.keyset;

import lombok.RequiredArgsConstructor;
import org.springframework.batch.item.Chunk;
import org.springframework.batch.item.ItemWriter;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// 청크별 집계 내역을 Map에 담고 UPSERT로 최종 집계한다.
@RequiredArgsConstructor
public class KeysetSettlementDailyChunkWriter implements ItemWriter<KeysetSettlementEntryRow> {

    private static final String UPSERT_SQL = """
            INSERT INTO settlement_daily (member_id, performance_id, performance_title, settlement_date, entry_type,
                                           sales_amount, refund_amount, gross_amount, commission, net_amount,
                                           settlement_daily_created_at)
            VALUES (?, ?, ?, ?, 'NORMAL', ?, ?, ?, ?, ?, NOW())
            ON CONFLICT (member_id, performance_id, settlement_date) WHERE entry_type = 'NORMAL'
            DO UPDATE SET
                sales_amount = settlement_daily.sales_amount + EXCLUDED.sales_amount,
                refund_amount = settlement_daily.refund_amount + EXCLUDED.refund_amount,
                gross_amount = settlement_daily.gross_amount + EXCLUDED.gross_amount,
                commission = settlement_daily.commission + EXCLUDED.commission,
                net_amount = settlement_daily.net_amount + EXCLUDED.net_amount
            """;

    private final JdbcTemplate jdbcTemplate;
    private final LocalDate targetDate;

    @Override
    public void write(Chunk<? extends KeysetSettlementEntryRow> chunk) {
        Map<GroupKey, Totals> grouped = new LinkedHashMap<>();
        for (KeysetSettlementEntryRow row : chunk) {
            grouped.computeIfAbsent(GroupKey.of(row), key -> new Totals()).add(row);
        }

        // [기존 구현 - 비교 측정 기록용으로 보존]
        // 그룹 하나당 jdbcTemplate.update()를 따로 호출했다. 서버에서의 실행 자체는 건당 0.04ms로 빨랐지만
        // "요청 전송 -> 서버 처리 -> 응답 수신"의 왕복을 그룹 수만큼 반복하는 구조라,
        // 279만 건 집계 시 UPSERT 호출이 167,577회까지 늘어났다(데이터 청크 559개 x 그룹 300개).
        // 측정 결과 UPSERT의 서버 실행시간 합계는 7.2초였는데 Step 전체는 126.6초였고,
        // DB 시간 전체(26.7초)를 빼도 99.8초(78.9%)가 DB 밖에서 소비됐다 - 그 상당 부분이 이 왕복 대기였다.
        //
        // for (Map.Entry<GroupKey, Totals> entry : grouped.entrySet()) {
        //     GroupKey key = entry.getKey();
        //     Totals totals = entry.getValue();
        //     jdbcTemplate.update(UPSERT_SQL,
        //             key.memberId(), key.performanceId(), key.performanceTitle(), targetDate,
        //             totals.sales, totals.refund, totals.gross, totals.commission, totals.net);
        // }

        // 파라미터 세트를 모아 batchUpdate로 한 번에 보낸다. 왕복이 청크당 1회로 줄어든다.
        // 다만 줄어드는 건 "자바가 응답을 기다리는 시간"뿐이고 아래는 그대로다 - 재측정 시 헷갈리지 말 것:
        // - 서버 실행 횟수는 동일하므로 pg_stat_statements의 calls는 여전히 그룹 수만큼 찍힌다.
        // - settlement_daily의 n_tup_upd / dead tuple도 줄지 않는다(같은 행을 청크마다 누적 갱신하는 건 동일).
        // 청크당 그룹 수가 300개 수준이라 한 배치가 과도하게 커지지 않으므로 따로 쪼개지 않는다.
        List<Object[]> batchArgs = new ArrayList<>(grouped.size());
        for (Map.Entry<GroupKey, Totals> entry : grouped.entrySet()) {
            GroupKey key = entry.getKey();
            Totals totals = entry.getValue();
            batchArgs.add(new Object[]{
                    key.memberId(), key.performanceId(), key.performanceTitle(), targetDate,
                    totals.sales, totals.refund, totals.gross, totals.commission, totals.net
            });
        }
        jdbcTemplate.batchUpdate(UPSERT_SQL, batchArgs);
    }

    private record GroupKey(Long memberId, Long performanceId, String performanceTitle) {
        static GroupKey of(KeysetSettlementEntryRow row) {
            return new GroupKey(row.memberId(), row.performanceId(), row.performanceTitle());
        }
    }

    private static class Totals {
        private long sales;
        private long refund;
        private long gross;
        private long commission;
        private long net;

        void add(KeysetSettlementEntryRow row) {
            sales += row.salesAmount();
            refund += row.refundAmount();
            gross += row.grossAmount();
            commission += row.commission();
            net += row.netAmount();
        }
    }
}
