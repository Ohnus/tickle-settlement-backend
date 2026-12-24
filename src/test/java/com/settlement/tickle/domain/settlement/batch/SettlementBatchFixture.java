package com.settlement.tickle.domain.settlement.batch;

import com.settlement.tickle.domain.member.entity.Member;
import com.settlement.tickle.domain.performance.entity.Performance;
import com.settlement.tickle.domain.settlement.batch.tasklet.DailyAdjustmentDetectionTasklet;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;

// 정산 배치 통합 테스트용 픽스처 헬퍼.
//
// 집계 테이블(settlement_daily/monthly)에는 JPA가 아니라 JdbcTemplate으로 직접 넣는다.
// @CreatedDate가 생성 시각을 강제하는데, 테스트는 "이미 과거에 마감된 집계가 있다"는 전제를
// 만들어야 하므로 그 시각까지 직접 지정해야 하기 때문이다.
final class SettlementBatchFixture {

    private SettlementBatchFixture() {
    }

    static void insertDaily(JdbcTemplate jdbcTemplate, Member host, Performance performance,
                            LocalDate settlementDate, String entryType, long salesAmount) {
        long commission = Math.round(salesAmount * 0.05);
        jdbcTemplate.update("""
                        INSERT INTO settlement_daily (
                            member_id, performance_id, performance_title, settlement_date, entry_type,
                            sales_amount, refund_amount, gross_amount, commission, net_amount,
                            settlement_daily_created_at
                        ) VALUES (?, ?, ?, ?, ?, ?, 0, ?, ?, ?, NOW())
                        """,
                host.getId(), performance.getId(), performance.getTitle(), settlementDate, entryType,
                salesAmount, salesAmount, commission, salesAmount - commission);
    }

    static void insertMonthly(JdbcTemplate jdbcTemplate, Member host, Performance performance,
                              int year, int month, String entryType, long salesAmount) {
        long commission = Math.round(salesAmount * 0.05);
        jdbcTemplate.update("""
                        INSERT INTO settlement_monthly (
                            member_id, performance_id, performance_title, settlement_year, settlement_month, entry_type,
                            sales_amount, refund_amount, gross_amount, commission, net_amount,
                            settlement_monthly_created_at
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?, NOW())
                        """,
                host.getId(), performance.getId(), performance.getTitle(), year, month, entryType,
                salesAmount, salesAmount, commission, salesAmount - commission);
    }

    // 조정 감지의 스캔 창 하한을 테스트가 직접 지정한다. 이 값을 조작하지 않으면 최초 실행 시
    // 기준점이 '지금'으로 잡혀 창이 비고, 어떤 조정도 감지되지 않는다.
    static void setAdjustmentCheckpoint(JdbcTemplate jdbcTemplate, LocalDateTime lastProcessedAt) {
        jdbcTemplate.update("""
                        INSERT INTO batch_metadata (job_name, last_processed_at, updated_at)
                        VALUES (?, ?, ?)
                        ON CONFLICT (job_name) DO UPDATE
                            SET last_processed_at = EXCLUDED.last_processed_at,
                                updated_at = EXCLUDED.updated_at
                        """,
                DailyAdjustmentDetectionTasklet.METADATA_JOB_NAME, lastProcessedAt, lastProcessedAt);
    }
}
