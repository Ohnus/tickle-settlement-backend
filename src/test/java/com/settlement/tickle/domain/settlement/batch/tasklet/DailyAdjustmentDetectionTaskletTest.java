package com.settlement.tickle.domain.settlement.batch.tasklet;

import com.settlement.tickle.domain.settlement.batch.mapper.SettlementBatchMapper;
import com.settlement.tickle.domain.settlement.entity.BatchMetadata;
import com.settlement.tickle.domain.settlement.repository.BatchMetadataRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.batch.core.StepContribution;
import org.springframework.batch.core.StepExecution;
import org.springframework.batch.core.scope.context.ChunkContext;
import org.springframework.batch.core.scope.context.StepContext;
import org.springframework.batch.repeat.RepeatStatus;
import org.springframework.batch.test.MetaDataInstanceFactory;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class DailyAdjustmentDetectionTaskletTest {

    @Mock
    private SettlementBatchMapper settlementBatchMapper;

    @Mock
    private BatchMetadataRepository batchMetadataRepository;

    private StepContribution stepContribution() {
        return MetaDataInstanceFactory.createStepExecution().createStepContribution();
    }

    private ChunkContext chunkContext() {
        StepExecution stepExecution = MetaDataInstanceFactory.createStepExecution();
        return new ChunkContext(new StepContext(stepExecution));
    }

    private DailyAdjustmentDetectionTasklet tasklet() {
        return new DailyAdjustmentDetectionTasklet(settlementBatchMapper, batchMetadataRepository);
    }

    private BatchMetadata metadataWith(LocalDateTime lastProcessedAt) {
        return BatchMetadata.builder()
                .jobName(DailyAdjustmentDetectionTasklet.METADATA_JOB_NAME)
                .lastProcessedAt(lastProcessedAt)
                .updatedAt(lastProcessedAt)
                .build();
    }

    @Nested
    @DisplayName("execute()는")
    class ExecuteTest {

        @Test
        @DisplayName("저장된 기준점을 창의 하한으로 써서 조정 감지를 호출한다.")
        void scansWindowStartingFromStoredCheckpoint() {

            // given
            LocalDateTime lastProcessedAt = LocalDateTime.of(2030, 5, 1, 0, 5);
            given(batchMetadataRepository.findById(DailyAdjustmentDetectionTasklet.METADATA_JOB_NAME))
                    .willReturn(Optional.of(metadataWith(lastProcessedAt)));
            given(settlementBatchMapper.insertDailyAdjustments(eq(lastProcessedAt), any(LocalDateTime.class)))
                    .willReturn(0);

            // when
            RepeatStatus result = tasklet().execute(stepContribution(), chunkContext());

            // then
            assertThat(result).isEqualTo(RepeatStatus.FINISHED);
            verify(settlementBatchMapper).insertDailyAdjustments(eq(lastProcessedAt), any(LocalDateTime.class));
        }

        @Test
        @DisplayName("기준점이 없으면 메타데이터를 새로 만들고, 창이 비어 조정이 발생하지 않는다.")
        void createsMetadata_andScansEmptyWindow_onFirstRun() {

            // given: batch_metadata에 행이 없는 최초 실행 상황.
            given(batchMetadataRepository.findById(DailyAdjustmentDetectionTasklet.METADATA_JOB_NAME))
                    .willReturn(Optional.empty());
            given(batchMetadataRepository.save(any(BatchMetadata.class)))
                    .willAnswer(invocation -> invocation.getArgument(0));
            given(settlementBatchMapper.insertDailyAdjustments(any(LocalDateTime.class), any(LocalDateTime.class)))
                    .willReturn(0);

            // when
            tasklet().execute(stepContribution(), chunkContext());

            // then: 하한과 상한이 같은 시각이 되어 (lastProcessedAt, batchStartedAt] 창이 비게 된다.
            // 과거를 거슬러 스캔하지 않는 이유는, 그 시점엔 마감된 집계 자체가 없어 조정 대상이 없기 때문.
            ArgumentCaptor<LocalDateTime> from = ArgumentCaptor.forClass(LocalDateTime.class);
            ArgumentCaptor<LocalDateTime> to = ArgumentCaptor.forClass(LocalDateTime.class);
            verify(settlementBatchMapper).insertDailyAdjustments(from.capture(), to.capture());
            assertThat(from.getValue()).isEqualTo(to.getValue());

            verify(batchMetadataRepository).save(any(BatchMetadata.class));
        }

        @Test
        @DisplayName("일간 조정이 생기면 같은 기준 시각으로 월간 전파까지 호출한다.")
        void propagatesToMonthly_withSameBatchStartedAt_whenDailyAdjustmentsCreated() {

            // given
            LocalDateTime lastProcessedAt = LocalDateTime.of(2030, 5, 2, 0, 5);
            given(batchMetadataRepository.findById(DailyAdjustmentDetectionTasklet.METADATA_JOB_NAME))
                    .willReturn(Optional.of(metadataWith(lastProcessedAt)));
            given(settlementBatchMapper.insertDailyAdjustments(eq(lastProcessedAt), any(LocalDateTime.class)))
                    .willReturn(2);
            given(settlementBatchMapper.propagateMonthlyAdjustments(any(LocalDateTime.class))).willReturn(1);

            // when
            tasklet().execute(stepContribution(), chunkContext());

            // then: 월간 전파는 "방금 만든 ADJUSTMENT"를 settlement_daily_created_at = batchStartedAt으로
            // 식별하므로, 두 호출에 같은 시각이 들어가야 짝이 맞는다.
            ArgumentCaptor<LocalDateTime> insertTo = ArgumentCaptor.forClass(LocalDateTime.class);
            verify(settlementBatchMapper).insertDailyAdjustments(eq(lastProcessedAt), insertTo.capture());

            ArgumentCaptor<LocalDateTime> propagateAt = ArgumentCaptor.forClass(LocalDateTime.class);
            verify(settlementBatchMapper).propagateMonthlyAdjustments(propagateAt.capture());

            assertThat(propagateAt.getValue()).isEqualTo(insertTo.getValue());
        }

        @Test
        @DisplayName("일간 조정이 0건이면 월간 전파를 호출하지 않는다.")
        void skipsMonthlyPropagation_whenNoDailyAdjustments() {

            // given
            LocalDateTime lastProcessedAt = LocalDateTime.of(2030, 5, 3, 0, 5);
            given(batchMetadataRepository.findById(DailyAdjustmentDetectionTasklet.METADATA_JOB_NAME))
                    .willReturn(Optional.of(metadataWith(lastProcessedAt)));
            given(settlementBatchMapper.insertDailyAdjustments(eq(lastProcessedAt), any(LocalDateTime.class)))
                    .willReturn(0);

            // when
            tasklet().execute(stepContribution(), chunkContext());

            // then
            verify(settlementBatchMapper, never()).propagateMonthlyAdjustments(any(LocalDateTime.class));
        }

        @Test
        @DisplayName("기준점을 '잡 종료 시각'이 아니라 '창의 상한'으로 전진시킨다.")
        void advancesCheckpointToWindowUpperBound_notToEndTime() {

            // given
            LocalDateTime lastProcessedAt = LocalDateTime.of(2030, 5, 4, 0, 5);
            BatchMetadata metadata = metadataWith(lastProcessedAt);
            given(batchMetadataRepository.findById(DailyAdjustmentDetectionTasklet.METADATA_JOB_NAME))
                    .willReturn(Optional.of(metadata));
            given(settlementBatchMapper.insertDailyAdjustments(eq(lastProcessedAt), any(LocalDateTime.class)))
                    .willReturn(0);

            // when
            tasklet().execute(stepContribution(), chunkContext());

            // then: 상한을 넘어 전진시키면, 잡이 도는 중에 갱신된 건이 스캔되지 않은 채 창을 지나쳐 누락된다.
            ArgumentCaptor<LocalDateTime> to = ArgumentCaptor.forClass(LocalDateTime.class);
            verify(settlementBatchMapper).insertDailyAdjustments(eq(lastProcessedAt), to.capture());
            assertThat(metadata.getLastProcessedAt()).isEqualTo(to.getValue());
        }
    }
}
