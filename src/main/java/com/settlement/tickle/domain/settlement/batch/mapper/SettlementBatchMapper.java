package com.settlement.tickle.domain.settlement.batch.mapper;

import org.apache.ibatis.annotations.Param;

import java.time.LocalDate;
import java.time.LocalDateTime;

// 정산 집계 쿼리 모음. 집계는 본질적으로 GROUP BY 합산이라 row를 JVM으로 꺼내지 않고
// INSERT ... SELECT 한 번으로 끝낸다(Tasklet vs Keyset 실측 비교에서 확정된 방향).
public interface SettlementBatchMapper {

    // ── 건별 -> 일간 ────────────────────────────────────────────────────────────

    // 건별(WAITING) -> 일간(NORMAL) 신규 집계.
    // 반환값은 INSERT된 (member, performance) 그룹 수.
    int aggregateDailyNormal(@Param("targetDate") LocalDate targetDate);

    // 조정 감지: 마지막 배치 실행 이후 CANCELED로 바뀐 건 중, 원래 일자가 이미 일간 NORMAL로
    // 마감된 것만 골라 일간 ADJUSTMENT를 생성한다.
    int insertDailyAdjustments(@Param("lastProcessedAt") LocalDateTime lastProcessedAt,
                               @Param("batchStartedAt") LocalDateTime batchStartedAt);

    // ── 일간 -> 월간 ────────────────────────────────────────────────────────────

    // 월간 전파: 방금 만든 일간 ADJUSTMENT 중, 그 연-월이 이미 월간 NORMAL로 마감된 건에 대해
    // 월간 ADJUSTMENT를 함께 생성한다. batchStartedAt으로 "이번 실행이 만든 행"을 식별한다.
    int propagateMonthlyAdjustments(@Param("batchStartedAt") LocalDateTime batchStartedAt);

    // 월간 마감: 대상 월의 일간 NORMAL + ADJUSTMENT를 전부 합산해 월간 NORMAL을 만든다.
    int aggregateMonthlyNormal(@Param("monthStart") LocalDate monthStart,
                               @Param("nextMonthStart") LocalDate nextMonthStart,
                               @Param("settlementYear") int settlementYear,
                               @Param("settlementMonth") int settlementMonth);

    // ── 상태 전이 ───────────────────────────────────────────────────────────────

    // WAITING -> COMPLETED 전환 대상(공연 종료 + 3일 경과)의 상태이력을 먼저 남긴다.
    // UPDATE보다 먼저 실행해야 previous_status_id에 전이 이전 값(WAITING)이 들어간다.
    int insertCompletionHistories(@Param("waitingStatusId") int waitingStatusId,
                                  @Param("completedStatusId") int completedStatusId,
                                  @Param("endDateCutoff") LocalDateTime endDateCutoff,
                                  @Param("changedAt") LocalDateTime changedAt);

    // 위에서 이력을 남긴 것과 동일한 조건으로 상태를 전환한다.
    int updateEntriesToCompleted(@Param("waitingStatusId") int waitingStatusId,
                                 @Param("completedStatusId") int completedStatusId,
                                 @Param("endDateCutoff") LocalDateTime endDateCutoff,
                                 @Param("updatedAt") LocalDateTime updatedAt);
}
