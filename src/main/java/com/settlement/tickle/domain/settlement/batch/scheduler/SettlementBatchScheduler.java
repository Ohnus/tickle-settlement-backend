package com.settlement.tickle.domain.settlement.batch.scheduler;

import lombok.extern.slf4j.Slf4j;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.JobParameters;
import org.springframework.batch.core.JobParametersBuilder;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.YearMonth;

// 정산 배치 운영 스케줄러.
//
// ### 스케줄과 그 순서
// 00:05  일간 집계   : 조정 감지 -> 어제자 신규 집계
// 00:10  월간 마감   : 전달의 일간 NORMAL + ADJUSTMENT 합산 (1일에만)
// 00:20  완료 전환   : 공연 종료 + 3일 경과분을 WAITING -> COMPLETED
//
// 순서가 중요한 이유:
// - 전달 마지막 날(예: 7/31)의 일간 NORMAL은 8/1 00:05 일간 배치가 만든다. 월간 마감(00:10)이
//   그보다 먼저 돌거나 일간이 지연/실패하면 마지막 날치가 월간 집계에서 누락된다.
// - 완료 전환이 일간 집계보다 먼저 돌면, 어제자 집계에 들어가야 할 WAITING 건이 COMPLETED로
//   바뀌어 집계에서 빠진다(신규 집계는 WAITING만 합산).
// 기본 스케줄러가 단일 스레드라 앞 잡이 끝나야 다음이 시작되므로 이 순서가 구조적으로 지켜진다
// (SchedulingConfig 주석 참고).
//
// ### JobParameters를 날짜로 넘기는 이유
// Spring Batch는 (Job 이름 + JobParameters)가 이미 성공한 조합이면 재실행을 거부한다. 날짜를
// 파라미터로 넘기면 하루 한 번만 성공할 수 있어 중복 집계가 구조적으로 막힌다. 실패한 실행은
// 같은 파라미터로 재시도할 수 있다.
@Component
@Slf4j
@ConditionalOnProperty(name = "settlement.batch.scheduler.enabled", havingValue = "true", matchIfMissing = true)
public class SettlementBatchScheduler {

    private static final String ZONE = "Asia/Seoul";

    private final JobLauncher jobLauncher;
    private final Job dailySettlementAggregationJob;
    private final Job monthlySettlementAggregationJob;
    private final Job settlementCompletionJob;

    // Job 빈이 여러 개라 타입만으로는 주입되지 않는다. 빈 이름으로 명시해 받는다.
    public SettlementBatchScheduler(JobLauncher jobLauncher,
                                    @Qualifier("dailySettlementAggregationJob") Job dailySettlementAggregationJob,
                                    @Qualifier("monthlySettlementAggregationJob") Job monthlySettlementAggregationJob,
                                    @Qualifier("settlementCompletionJob") Job settlementCompletionJob) {
        this.jobLauncher = jobLauncher;
        this.dailySettlementAggregationJob = dailySettlementAggregationJob;
        this.monthlySettlementAggregationJob = monthlySettlementAggregationJob;
        this.settlementCompletionJob = settlementCompletionJob;
    }

    // 매일 00:05 — 집계 대상은 '어제'다. 오늘자는 아직 판매가 계속 들어오는 중이라 마감할 수 없다.
    @Scheduled(cron = "0 5 0 * * *", zone = ZONE)
    public void runDailySettlement() {
        LocalDate targetDate = LocalDate.now().minusDays(1);
        launch(dailySettlementAggregationJob, "일간 집계", new JobParametersBuilder()
                .addString("targetDate", targetDate.toString())
                .toJobParameters());
    }

    // 매월 1일 00:10 — 마감 대상은 '전달'이다.
    @Scheduled(cron = "0 10 0 1 * *", zone = ZONE)
    public void runMonthlySettlement() {
        YearMonth targetMonth = YearMonth.now().minusMonths(1);
        launch(monthlySettlementAggregationJob, "월간 마감", new JobParametersBuilder()
                .addString("targetMonth", targetMonth.toString())
                .toJobParameters());
    }

    // 매일 00:20 — 컷오프는 targetDate 기준으로 계산되므로 '오늘'을 넘긴다
    // (SettlementCompletionTasklet이 targetDate 자정에서 3일을 뺀 시점을 컷오프로 삼는다).
    @Scheduled(cron = "0 20 0 * * *", zone = ZONE)
    public void runSettlementCompletion() {
        LocalDate targetDate = LocalDate.now();
        launch(settlementCompletionJob, "완료 전환", new JobParametersBuilder()
                .addString("targetDate", targetDate.toString())
                .toJobParameters());
    }

    // 예외를 여기서 삼키는 이유: @Scheduled 메서드에서 예외가 올라가면 그 스케줄은 조용히 멈춘 것처럼
    // 보이고 다음 잡까지 영향을 받는다. 실패는 로그로 남기고 나머지 스케줄은 계속 돌게 한다.
    // 실패 자체는 BATCH_JOB_EXECUTION에 FAILED로 기록되므로 추적은 거기서 가능하다.
    private void launch(Job job, String label, JobParameters jobParameters) {
        try {
            JobExecution execution = jobLauncher.run(job, jobParameters);
            log.info("{} 배치 완료 - job={}, params={}, status={}, exitStatus={}",
                    label, job.getName(), jobParameters, execution.getStatus(), execution.getExitStatus());
        } catch (Exception e) {
            log.error("{} 배치 실패 - job={}, params={}", label, job.getName(), jobParameters, e);
        }
    }
}
