package com.settlement.tickle.domain.settlement.batch.config;

import com.settlement.tickle.domain.settlement.batch.mapper.SettlementBatchMapper;
import com.settlement.tickle.domain.settlement.batch.tasklet.SettlementCompletionTasklet;
import com.settlement.tickle.domain.status.repository.StatusRepository;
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

import java.time.LocalDate;

// 정산 완료 전환 배치 (운영 스케줄: 매일 00:20)
//
// 일간 집계 Job의 Step으로 넣지 않고 별도 Job으로 분리한 이유:
// - 일간 신규 집계보다 반드시 나중에 실행되어야 하는데(WAITING 필터 때문), 같은 Job에 넣으면
//   Step 순서 하나로 그 제약이 암묵적으로 묶여 실수하기 쉽다.
// - 집계와 상태 전환은 성격이 다른 작업이라, 한쪽이 실패했을 때 다른 쪽만 따로 재실행할 수 있어야 한다.
@Configuration
@RequiredArgsConstructor
public class SettlementCompletionBatchConfig {

    public static final String JOB_NAME = "settlementCompletionJob";
    private static final String STEP_NAME = "settlementCompletionStep";

    private final JobRepository jobRepository;
    private final PlatformTransactionManager transactionManager;
    private final SettlementBatchMapper settlementBatchMapper;
    private final StatusRepository statusRepository;

    @Bean
    public Job settlementCompletionJob(Step settlementCompletionStep) {
        return new JobBuilder(JOB_NAME, jobRepository)
                .start(settlementCompletionStep)
                .build();
    }

    @Bean
    public Step settlementCompletionStep(Tasklet settlementCompletionTasklet) {
        return new StepBuilder(STEP_NAME, jobRepository)
                .tasklet(settlementCompletionTasklet, transactionManager)
                .build();
    }

    @Bean
    @StepScope
    public Tasklet settlementCompletionTasklet(
            @Value("#{jobParameters['targetDate']}") String targetDateParam) {
        return new SettlementCompletionTasklet(
                settlementBatchMapper, statusRepository, LocalDate.parse(targetDateParam));
    }
}
