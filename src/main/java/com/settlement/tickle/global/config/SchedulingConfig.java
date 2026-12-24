package com.settlement.tickle.global.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

// @Scheduled 활성화. 정산 배치 스케줄러(SettlementBatchScheduler)와 같은 프로퍼티로 묶어둔다.
//
// 스레드 풀을 따로 잡지 않고 기본값(단일 스레드)을 쓰는 것은 의도된 선택이다.
// 일간(00:05) -> 월간(00:10) -> 완료전환(00:20)은 반드시 이 순서로 실행되어야 하는데,
// 단일 스레드면 앞 잡이 끝나야 다음 잡이 시작되므로 순서가 구조적으로 보장된다.
// 풀을 늘리면 일간 배치가 지연됐을 때 월간 마감이 먼저 끼어들어 전달 마지막 날치가 누락될 수 있다.
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "settlement.batch.scheduler.enabled", havingValue = "true", matchIfMissing = true)
public class SchedulingConfig {
}
