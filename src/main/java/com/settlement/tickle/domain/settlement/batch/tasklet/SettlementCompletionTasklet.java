package com.settlement.tickle.domain.settlement.batch.tasklet;

import com.settlement.tickle.domain.settlement.batch.mapper.SettlementBatchMapper;
import com.settlement.tickle.domain.status.entity.Status;
import com.settlement.tickle.domain.status.entity.StatusType;
import com.settlement.tickle.domain.status.repository.StatusRepository;
import com.settlement.tickle.global.exception.BusinessException;
import com.settlement.tickle.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.batch.core.StepContribution;
import org.springframework.batch.core.scope.context.ChunkContext;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.batch.repeat.RepeatStatus;

import java.time.LocalDate;
import java.time.LocalDateTime;

// 건별 정산 상태 전환: WAITING -> COMPLETED (공연 종료 + 3일 경과)
//
// ### 실행 순서 제약
// 반드시 그날의 일간 신규 집계(dailySettlementAggregationJob)보다 "나중에" 실행되어야 한다.
// 신규 집계는 WAITING인 건만 합산하므로, 이 전환이 먼저 돌면 어제자 집계에 들어가야 할 건이
// COMPLETED로 바뀌어 누락된다. 그래서 일간(00:05)/월간(00:10) 뒤인 00:20에 배치한다.
//
// ### 조정 감지와의 관계
// 이 전환은 entry_updated_at을 갱신하지만 금액은 바꾸지 않는다. 조정 감지가 CANCELED인 건만
// 스캔하도록 되어 있어서, 이 갱신으로 불필요한 ADJUSTMENT가 생기지 않는다.
@RequiredArgsConstructor
@Slf4j
public class SettlementCompletionTasklet implements Tasklet {

    private static final String WAITING = "WAITING";
    private static final String COMPLETED = "COMPLETED";

    // 공연 종료 후 이 일수가 지나야 정산 완료로 전환한다.
    private static final int COMPLETION_DELAY_DAYS = 3;

    private final SettlementBatchMapper settlementBatchMapper;
    private final StatusRepository statusRepository;
    private final LocalDate targetDate;

    @Override
    public RepeatStatus execute(StepContribution contribution, ChunkContext chunkContext) {

        // status_id는 하드코딩하지 않고 (type, description)으로 조회한다 — 시드 순서가 바뀌면 id가 달라진다.
        // 조회한 id를 쿼리에 파라미터로 넘기는 이유는 짝이 되는 UPDATE문이 JOIN을 쓰기 어렵고,
        // 이력 INSERT와 UPDATE가 '완전히 동일한 조건'이어야 둘이 어긋나지 않기 때문이다.
        int waitingStatusId = findStatusId(WAITING);
        int completedStatusId = findStatusId(COMPLETED);

        // 배치는 매일 00:05~00:20 사이에 도므로 targetDate의 자정이 곧 실행 시각에 해당한다.
        // 따라서 이 컷오프는 "공연 종료 후 만 3일(72시간)이 지났는가"와 같은 의미가 된다.
        // 실행 시각(now)이 아니라 잡 파라미터에서 계산해, 같은 파라미터로 재실행하면 같은 집합이 나오게 한다.
        LocalDateTime endDateCutoff = targetDate.atStartOfDay().minusDays(COMPLETION_DELAY_DAYS);
        LocalDateTime changedAt = LocalDateTime.now();

        // 이력을 먼저 남긴다. UPDATE가 먼저 돌면 previous_status_id에 전이 이전 값(WAITING)이 아니라
        // 변경 후 값(COMPLETED)이 들어가 이력이 망가진다.
        int historyCount = settlementBatchMapper.insertCompletionHistories(
                waitingStatusId, completedStatusId, endDateCutoff, changedAt);

        int updatedCount = settlementBatchMapper.updateEntriesToCompleted(
                waitingStatusId, completedStatusId, endDateCutoff, changedAt);

        // 같은 트랜잭션 안에서 같은 조건으로 돌았으므로 두 건수는 일치해야 한다. 어긋났다면
        // 조건이 서로 달라졌거나 외부에서 동시 변경이 일어난 것이라 그냥 넘기면 안 된다.
        if (historyCount != updatedCount) {
            throw new IllegalStateException(
                    "정산 완료 전환의 이력 건수와 상태 변경 건수가 불일치 - historyCount=%d, updatedCount=%d"
                            .formatted(historyCount, updatedCount));
        }

        log.info("정산 완료 전환(WAITING -> COMPLETED) - targetDate={}, 공연종료 컷오프={}, 전환={}건",
                targetDate, endDateCutoff, updatedCount);

        return RepeatStatus.FINISHED;
    }

    private int findStatusId(String description) {
        return statusRepository.findByTypeAndDescription(StatusType.SETTLEMENT, description)
                .map(Status::getId)
                .orElseThrow(() -> new BusinessException(ErrorCode.STATUS_NOT_FOUND));
    }
}
