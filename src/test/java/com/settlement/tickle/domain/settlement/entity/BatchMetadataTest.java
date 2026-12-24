package com.settlement.tickle.domain.settlement.entity;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class BatchMetadataTest {

    @Nested
    @DisplayName("생성자는")
    class ConstructorTest {

        @Test
        @DisplayName("updatedAt이 없으면 lastProcessedAt으로 채운다.")
        void fallsBackToLastProcessedAt_whenUpdatedAtIsNull() {

            // given
            LocalDateTime lastProcessedAt = LocalDateTime.of(2030, 1, 1, 0, 5);

            // when
            BatchMetadata metadata = BatchMetadata.builder()
                    .jobName("someJob").lastProcessedAt(lastProcessedAt).build();

            // then: updated_at이 NOT NULL이라 비워두면 저장 자체가 실패한다.
            assertThat(metadata.getUpdatedAt()).isEqualTo(lastProcessedAt);
        }
    }

    @Nested
    @DisplayName("updateLastProcessedAt()은")
    class UpdateLastProcessedAtTest {

        @Test
        @DisplayName("기준점을 전달받은 시각으로 전진시키고 updatedAt을 갱신한다.")
        void advancesCheckpoint_andRefreshesUpdatedAt() {

            // given: updatedAt이 LocalDateTime.now()로 갱신되는지 보려면 기준값이 과거여야 한다
            // (다른 테스트처럼 미래 날짜를 쓰면 now가 그보다 앞서서 비교가 뒤집힌다).
            LocalDateTime before = LocalDateTime.of(2020, 1, 1, 0, 5);
            BatchMetadata metadata = BatchMetadata.builder()
                    .jobName("dailySettlementAdjustmentDetection")
                    .lastProcessedAt(before).updatedAt(before)
                    .build();
            LocalDateTime batchStartedAt = LocalDateTime.of(2020, 1, 2, 0, 5);

            // when
            metadata.updateLastProcessedAt(batchStartedAt);

            // then
            assertThat(metadata.getLastProcessedAt()).isEqualTo(batchStartedAt);
            assertThat(metadata.getUpdatedAt()).isAfter(before);
        }
    }
}
