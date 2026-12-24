package com.settlement.tickle.domain.settlement.batch.config;

import com.settlement.tickle.domain.settlement.batch.mapper.SettlementBatchMapper;
import com.settlement.tickle.domain.settlement.batch.tasklet.MonthlySettlementAggregationTasklet;
import lombok.RequiredArgsConstructor;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.Step;
import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.YearMonth;

// 월간 정산 마감 배치 (운영 스케줄: 매월 1일 00:10)
//
// 잡 파라미터는 targetDate가 아니라 targetMonth("YYYY-MM")를 받는다. 일자를 받아 그 달을 유추하면
// "7월 31일을 넘기면 7월인가 8월인가" 같은 모호함이 생기므로, 대상 월을 명시적으로 지정한다.
@Configuration
@RequiredArgsConstructor
public class MonthlySettlementBatchConfig {

    public static final String JOB_NAME = "monthlySettlementAggregationJob";
    private static final String STEP_NAME = "monthlySettlementAggregationStep";

    private final JobRepository jobRepository;
    private final PlatformTransactionManager transactionManager;
    private final SettlementBatchMapper settlementBatchMapper;

    @Bean
    public Job monthlySettlementAggregationJob(Step monthlySettlementAggregationStep) {
        return new JobBuilder(JOB_NAME, jobRepository)
                .start(monthlySettlementAggregationStep)
                .build();
    }

    @Bean
    public Step monthlySettlementAggregationStep(Tasklet monthlySettlementAggregationTasklet) {
        return new StepBuilder(STEP_NAME, jobRepository)
                .tasklet(monthlySettlementAggregationTasklet, transactionManager)
                .build();
    }

    @Bean
    @StepScope
    public Tasklet monthlySettlementAggregationTasklet(
            @Value("#{jobParameters['targetMonth']}") String targetMonthParam) {
        return new MonthlySettlementAggregationTasklet(settlementBatchMapper, YearMonth.parse(targetMonthParam));
    }
}
