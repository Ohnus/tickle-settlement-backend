package com.settlement.tickle.domain.settlement.batch.tasklet;

import com.settlement.tickle.domain.settlement.batch.mapper.SettlementBatchMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.batch.core.StepContribution;
import org.springframework.batch.core.StepExecution;
import org.springframework.batch.core.scope.context.ChunkContext;
import org.springframework.batch.core.scope.context.StepContext;
import org.springframework.batch.repeat.RepeatStatus;
import org.springframework.batch.test.MetaDataInstanceFactory;

import java.time.LocalDate;
import java.time.YearMonth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class MonthlySettlementAggregationTaskletTest {

    @Mock
    private SettlementBatchMapper settlementBatchMapper;

    private StepContribution stepContribution() {
        return MetaDataInstanceFactory.createStepExecution().createStepContribution();
    }

    private ChunkContext chunkContext() {
        StepExecution stepExecution = MetaDataInstanceFactory.createStepExecution();
        return new ChunkContext(new StepContext(stepExecution));
    }

    @Nested
    @DisplayName("execute()는")
    class ExecuteTest {

        @Test
        @DisplayName("대상 월을 [1일, 다음달 1일) 범위로 바꿔 매퍼를 호출한다.")
        void convertsTargetMonthToHalfOpenDateRange() {

            // given
            YearMonth targetMonth = YearMonth.of(2030, 7);
            given(settlementBatchMapper.aggregateMonthlyNormal(
                    LocalDate.of(2030, 7, 1), LocalDate.of(2030, 8, 1), 2030, 7)).willReturn(4);

            MonthlySettlementAggregationTasklet tasklet =
                    new MonthlySettlementAggregationTasklet(settlementBatchMapper, targetMonth);

            // when
            RepeatStatus result = tasklet.execute(stepContribution(), chunkContext());

            // then: EXTRACT(YEAR/MONTH ...)로 묶으면 인덱스를 못 타므로 범위 조건으로 넘겨야 한다.
            assertThat(result).isEqualTo(RepeatStatus.FINISHED);
            verify(settlementBatchMapper).aggregateMonthlyNormal(
                    LocalDate.of(2030, 7, 1), LocalDate.of(2030, 8, 1), 2030, 7);
        }

        @Test
        @DisplayName("12월이면 다음 범위 상한을 이듬해 1월 1일로 넘긴다.")
        void rollsOverToNextYear_forDecember() {

            // given
            YearMonth targetMonth = YearMonth.of(2030, 12);
            given(settlementBatchMapper.aggregateMonthlyNormal(
                    LocalDate.of(2030, 12, 1), LocalDate.of(2031, 1, 1), 2030, 12)).willReturn(1);

            MonthlySettlementAggregationTasklet tasklet =
                    new MonthlySettlementAggregationTasklet(settlementBatchMapper, targetMonth);

            // when
            tasklet.execute(stepContribution(), chunkContext());

            // then
            verify(settlementBatchMapper).aggregateMonthlyNormal(
                    LocalDate.of(2030, 12, 1), LocalDate.of(2031, 1, 1), 2030, 12);
        }

        @Test
        @DisplayName("settlement_year/month는 실행 시점이 아니라 대상 월을 그대로 넘긴다.")
        void passesTargetMonthItself_notExecutionMonth() {

            // given
            YearMonth targetMonth = YearMonth.of(2029, 2);
            given(settlementBatchMapper.aggregateMonthlyNormal(
                    LocalDate.of(2029, 2, 1), LocalDate.of(2029, 3, 1), 2029, 2)).willReturn(0);

            MonthlySettlementAggregationTasklet tasklet =
                    new MonthlySettlementAggregationTasklet(settlementBatchMapper, targetMonth);

            // when
            tasklet.execute(stepContribution(), chunkContext());

            // then: 배치는 3월 1일에 돌지만 기록되는 연-월은 2029-02여야 한다.
            verify(settlementBatchMapper).aggregateMonthlyNormal(
                    LocalDate.of(2029, 2, 1), LocalDate.of(2029, 3, 1), 2029, 2);
        }
    }
}
