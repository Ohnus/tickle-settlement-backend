package com.settlement.tickle.domain.settlement.batch.tasklet;

import com.settlement.tickle.domain.settlement.batch.mapper.SettlementBatchMapper;
import com.settlement.tickle.domain.settlement.entity.BatchMetadata;
import com.settlement.tickle.domain.settlement.repository.BatchMetadataRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.batch.core.StepContribution;
import org.springframework.batch.core.scope.context.ChunkContext;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.batch.repeat.RepeatStatus;

import java.time.LocalDateTime;

// 일간 배치 1단계: 조정 감지 + 월간 전파.
//
// 반드시 2단계(신규 집계, DailySettlementAggregationTasklet)보다 먼저 실행되어야 한다.
// 순서가 뒤바뀌면 신규 집계가 방금 만든 "어제" 날짜의 NORMAL을 조정 감지가 "이미 마감된 날짜"로
// 오인해서, 애초에 WAITING으로 집계된 적도 없는 건까지 ADJUSTMENT로 이중 처리해버린다.
//
// 증분 처리 기준점은 batch_metadata에 저장한다. Spring Batch의 JobRepository는 "잡이 언제 돌았나"는
// 알지만 "어느 시점까지의 변경분을 반영했나"는 모르기 때문에, 도메인 쪽 기준점을 따로 들고 간다.
@RequiredArgsConstructor
@Slf4j
public class DailyAdjustmentDetectionTasklet implements Tasklet {

    // batch_metadata의 PK. 조정 감지 기준점을 이 키로 저장한다.
    public static final String METADATA_JOB_NAME = "dailySettlementAdjustmentDetection";

    private final SettlementBatchMapper settlementBatchMapper;
    private final BatchMetadataRepository batchMetadataRepository;

    @Override
    public RepeatStatus execute(StepContribution contribution, ChunkContext chunkContext) {

        // 스캔 창의 상한을 여기서 한 번 고정한다. 쿼리마다 NOW()를 쓰면 잡이 도는 동안 시각이 흘러
        // 조정 감지와 월간 전파가 서로 다른 집합을 보게 되고, 기준점 갱신과도 어긋난다.
        LocalDateTime batchStartedAt = LocalDateTime.now();

        BatchMetadata metadata = batchMetadataRepository.findById(METADATA_JOB_NAME)
                .orElseGet(() -> batchMetadataRepository.save(
                        BatchMetadata.builder()
                                .jobName(METADATA_JOB_NAME)
                                // 최초 실행이면 기준점을 지금으로 잡아 창을 비운다. 조정 대상은 "이미 마감된
                                // NORMAL을 사후에 건드린 건"인데, 과거를 거슬러 스캔해봐야 그 시점엔 마감된
                                // 집계가 없었으므로 대상이 없다. 괜히 1억 건을 훑지 않는다.
                                .lastProcessedAt(batchStartedAt)
                                .updatedAt(batchStartedAt)
                                .build()));

        LocalDateTime lastProcessedAt = metadata.getLastProcessedAt();

        int dailyAdjustmentCount = settlementBatchMapper.insertDailyAdjustments(lastProcessedAt, batchStartedAt);

        // 월간 전파는 방금 만든 일간 ADJUSTMENT에 대한 즉시 체크다. 만든 게 없으면 볼 것도 없다.
        int monthlyAdjustmentCount = 0;
        if (dailyAdjustmentCount > 0) {
            monthlyAdjustmentCount = settlementBatchMapper.propagateMonthlyAdjustments(batchStartedAt);
        }

        // 기준점은 "스캔을 끝낸 시각"이 아니라 "스캔 창의 상한"으로 전진시킨다(= batchStartedAt).
        // 종료 시각으로 밀면 잡이 도는 중에 갱신된 건이 스캔되지 않은 채 창을 지나쳐 누락된다.
        metadata.updateLastProcessedAt(batchStartedAt);

        log.info("조정 감지 완료 - window=({}, {}], 일간 ADJUSTMENT={}건, 월간 ADJUSTMENT={}건",
                lastProcessedAt, batchStartedAt, dailyAdjustmentCount, monthlyAdjustmentCount);

        return RepeatStatus.FINISHED;
    }
}
