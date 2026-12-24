package com.settlement.tickle.global.tool;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.JobParameters;
import org.springframework.batch.core.JobParametersBuilder;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

// 정산 배치 Job을 실제 DB에 수동으로 실행해보기 위한 트리거.
// manual.batch.trigger=true일 때만 동작한다(기본은 비활성).
//
// 잡마다 필요한 파라미터가 다르므로 target-date / target-month 중 넘긴 것만 JobParameters에 담는다.
// - targetDate  : 일간 집계, 완료 전환, 청크 비교용 Job들
// - targetMonth : 월간 마감 (YYYY-MM)
//
// 실행 예
// .\gradlew.bat bootRun --args="--manual.batch.trigger=true --manual.batch.job-name=dailySettlementAggregationJob --manual.batch.target-date=2026-08-05"
// .\gradlew.bat bootRun --args="--manual.batch.trigger=true --manual.batch.job-name=dailySettlementAggregationChunkKeysetJob --manual.batch.target-date=2026-08-05"
// .\gradlew.bat bootRun --args="--manual.batch.trigger=true --manual.batch.job-name=settlementCompletionJob --manual.batch.target-date=2026-08-05"
// .\gradlew.bat bootRun --args="--manual.batch.trigger=true --manual.batch.job-name=monthlySettlementAggregationJob --manual.batch.target-month=2026-08"

@Component
@RequiredArgsConstructor
@Slf4j
@ConditionalOnProperty(name = "manual.batch.trigger", havingValue = "true")
public class ManualBatchTriggerRunner implements CommandLineRunner {

    private final JobLauncher jobLauncher;
    private final ApplicationContext applicationContext;

    @Value("${manual.batch.job-name}")
    private String jobName;

    @Value("${manual.batch.target-date:}")
    private String targetDate;

    @Value("${manual.batch.target-month:}")
    private String targetMonth;

    @Override
    public void run(String... args) throws Exception {
        Job job = applicationContext.getBean(jobName, Job.class);

        JobParametersBuilder parametersBuilder = new JobParametersBuilder();
        if (StringUtils.hasText(targetDate)) {
            parametersBuilder.addString("targetDate", targetDate);
        }
        if (StringUtils.hasText(targetMonth)) {
            parametersBuilder.addString("targetMonth", targetMonth);
        }
        JobParameters jobParameters = parametersBuilder.toJobParameters();

        JobExecution jobExecution = jobLauncher.run(job, jobParameters);

        log.info("수동 배치 실행 완료 - job={}, params={}, status={}, exitStatus={}",
                jobName, jobParameters, jobExecution.getStatus(), jobExecution.getExitStatus());
    }
}
