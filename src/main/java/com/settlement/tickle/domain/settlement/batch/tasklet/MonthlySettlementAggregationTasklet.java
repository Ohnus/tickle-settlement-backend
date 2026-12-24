package com.settlement.tickle.domain.settlement.batch.tasklet;

import com.settlement.tickle.domain.settlement.batch.mapper.SettlementBatchMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.batch.core.StepContribution;
import org.springframework.batch.core.scope.context.ChunkContext;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.batch.repeat.RepeatStatus;

import java.time.LocalDate;
import java.time.YearMonth;

// 월간 정산 마감 (운영 스케줄: 매월 1일 00:10)
//
// 하는 일은 "마감" 하나뿐이다. 대상 월의 일간 NORMAL + ADJUSTMENT를 전부 합산해 월간 NORMAL을 만든다.
// 월간에 대한 조정 전파는 이 배치가 아니라 일간 배치(DailyAdjustmentDetectionTasklet)가 담당한다.
//
// 전달 월의 마지막 날(예: 7/31) 일간 NORMAL은 다음 달 1일 00:05 일간 배치가 만든다. 그래서 이 배치는
// 반드시 그 뒤(00:10)에 시작해야 하며, 일간 배치가 지연/실패하면 마지막 날치가 누락된다.
@RequiredArgsConstructor
@Slf4j
public class MonthlySettlementAggregationTasklet implements Tasklet {

    private final SettlementBatchMapper settlementBatchMapper;
    private final YearMonth targetMonth;

    @Override
    public RepeatStatus execute(StepContribution contribution, ChunkContext chunkContext) {

        // settlement_date는 DATE 컬럼이라 EXTRACT(YEAR/MONTH ...)로 묶으면 인덱스를 못 탄다.
        // 월 경계를 [monthStart, nextMonthStart) 범위 조건으로 넘겨 원본 값 비교를 유지한다.
        LocalDate monthStart = targetMonth.atDay(1);
        LocalDate nextMonthStart = targetMonth.plusMonths(1).atDay(1);

        int insertedGroupCount = settlementBatchMapper.aggregateMonthlyNormal(
                monthStart, nextMonthStart, targetMonth.getYear(), targetMonth.getMonthValue());

        log.info("월간 마감 완료(일간 NORMAL+ADJUSTMENT -> 월간 NORMAL) - targetMonth={}, 범위=[{}, {}), insertedGroupCount={}",
                targetMonth, monthStart, nextMonthStart, insertedGroupCount);

        return RepeatStatus.FINISHED;
    }
}
