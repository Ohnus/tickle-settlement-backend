package com.settlement.tickle.domain.settlement.batch.config;

import com.settlement.tickle.domain.settlement.batch.mapper.SettlementBatchMapper;
import com.settlement.tickle.domain.settlement.batch.tasklet.DailyAdjustmentDetectionTasklet;
import com.settlement.tickle.domain.settlement.batch.tasklet.DailySettlementAggregationTasklet;
import com.settlement.tickle.domain.settlement.repository.BatchMetadataRepository;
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

// 일간 정산 배치 (운영 스케줄: 매일 00:05)
//
// ### Step 구성 — 순서가 설계의 핵심이다
// 1) adjustmentDetectionStep : 지난 실행 이후 CANCELED로 바뀐 건 중 이미 마감된 날짜 분량을
//                              일간 ADJUSTMENT로 기록하고, 마감된 달이면 월간 ADJUSTMENT까지 전파.
// 2) aggregationStep         : 타겟 날짜(어제)의 WAITING 건을 합산해 일간 NORMAL 생성.
//
// 1 -> 2 순서를 지켜야 하는 이유: 2가 먼저 돌면 "어제" 날짜에 NORMAL이 생겨버리고, 그러면 1의
// "이미 마감된 날짜인가(EXISTS)" 판정이 어제까지 포함하게 된다. 그 결과 "어제 팔리고 오늘 배치 전에
// 취소되어 애초에 WAITING으로 집계된 적도 없는 건"까지 ADJUSTMENT로 잡혀 이중 차감이 발생한다.
// 1이 먼저 돌면 어제 날짜에는 아직 NORMAL이 없으므로 EXISTS가 자연스럽게 걸러준다.
//
// ### 동작 흐름
// - Job 실행 전 JobRepository가 Job 이름 + JobParameters 조합이 이미 성공했는지 확인.
// - 있으면 예외로 거부, 없으면 BATCH_JOB_INSTANCE/BATCH_JOB_EXECUTION에 실행 기록을 STARTING으로 남김.
// - Step 시작 전 BATCH_STEP_EXECUTION에 기록하고, 이 시점에 @StepScope 빈이 생성되면서
//   jobParameters['targetDate']가 late-binding으로 채워짐.
// - StepBuilder.tasklet(..)이 execute() 호출 전에 transactionManager로 트랜잭션을 열고,
//   RepeatStatus.FINISHED 리턴 후 커밋한다. Step마다 독립 트랜잭션이다.
// - ( Tasklet 내부 반복이 필요하면 RepeatStatus.CONTINUABLE을 리턴해 execute()를 다시 호출. )
@Configuration
@RequiredArgsConstructor
public class DailySettlementBatchConfig {

    public static final String JOB_NAME = "dailySettlementAggregationJob";
    private static final String ADJUSTMENT_STEP_NAME = "dailySettlementAdjustmentDetectionStep";
    private static final String AGGREGATION_STEP_NAME = "dailySettlementAggregationStep";

    private final JobRepository jobRepository;
    private final PlatformTransactionManager transactionManager;
    private final SettlementBatchMapper settlementBatchMapper;
    private final BatchMetadataRepository batchMetadataRepository;

    @Bean
    public Job dailySettlementAggregationJob(Step dailySettlementAdjustmentDetectionStep,
                                             Step dailySettlementAggregationStep) {
        return new JobBuilder(JOB_NAME, jobRepository)
                .start(dailySettlementAdjustmentDetectionStep)   // 1) 조정 감지가 반드시 먼저
                .next(dailySettlementAggregationStep)            // 2) 그 다음 신규 집계
                .build();
    }

    @Bean
    public Step dailySettlementAdjustmentDetectionStep(Tasklet dailyAdjustmentDetectionTasklet) {
        return new StepBuilder(ADJUSTMENT_STEP_NAME, jobRepository)
                .tasklet(dailyAdjustmentDetectionTasklet, transactionManager)
                .build();
    }

    @Bean
    public Step dailySettlementAggregationStep(Tasklet dailySettlementAggregationTasklet) {
        return new StepBuilder(AGGREGATION_STEP_NAME, jobRepository)
                .tasklet(dailySettlementAggregationTasklet, transactionManager)
                .build();
    }

    // 조정 감지는 targetDate를 쓰지 않는다 — 기준이 "날짜"가 아니라 batch_metadata에 저장된
    // "마지막 처리 시각"이기 때문이다. 그래서 @StepScope가 필요 없다.
    @Bean
    public Tasklet dailyAdjustmentDetectionTasklet() {
        return new DailyAdjustmentDetectionTasklet(settlementBatchMapper, batchMetadataRepository);
    }

    @Bean
    @StepScope
    public Tasklet dailySettlementAggregationTasklet(
            @Value("#{jobParameters['targetDate']}") String targetDateParam) {
        return new DailySettlementAggregationTasklet(settlementBatchMapper, LocalDate.parse(targetDateParam));
    }
}
