package com.settlement.tickle.domain.settlement.batch.tasklet;

import com.settlement.tickle.domain.settlement.batch.mapper.SettlementBatchMapper;
import com.settlement.tickle.domain.status.entity.Status;
import com.settlement.tickle.domain.status.entity.StatusType;
import com.settlement.tickle.domain.status.repository.StatusRepository;
import com.settlement.tickle.global.exception.BusinessException;
import com.settlement.tickle.global.exception.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.batch.core.StepContribution;
import org.springframework.batch.core.StepExecution;
import org.springframework.batch.core.scope.context.ChunkContext;
import org.springframework.batch.core.scope.context.StepContext;
import org.springframework.batch.repeat.RepeatStatus;
import org.springframework.batch.test.MetaDataInstanceFactory;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class SettlementCompletionTaskletTest {

    private static final int WAITING_STATUS_ID = 11;
    private static final int COMPLETED_STATUS_ID = 13;

    @Mock
    private SettlementBatchMapper settlementBatchMapper;

    @Mock
    private StatusRepository statusRepository;

    private StepContribution stepContribution() {
        return MetaDataInstanceFactory.createStepExecution().createStepContribution();
    }

    private ChunkContext chunkContext() {
        StepExecution stepExecution = MetaDataInstanceFactory.createStepExecution();
        return new ChunkContext(new StepContext(stepExecution));
    }

    // Status의 id는 builder로 못 채우는 필드라 ReflectionTestUtils로 직접 넣는다.
    private Status settlementStatus(int id, String description) {
        Status status = Status.builder().code(id).description(description).type(StatusType.SETTLEMENT).build();
        ReflectionTestUtils.setField(status, "id", id);
        return status;
    }

    private void givenStatusesSeeded() {
        given(statusRepository.findByTypeAndDescription(StatusType.SETTLEMENT, "WAITING"))
                .willReturn(Optional.of(settlementStatus(WAITING_STATUS_ID, "WAITING")));
        given(statusRepository.findByTypeAndDescription(StatusType.SETTLEMENT, "COMPLETED"))
                .willReturn(Optional.of(settlementStatus(COMPLETED_STATUS_ID, "COMPLETED")));
    }

    private SettlementCompletionTasklet tasklet(LocalDate targetDate) {
        return new SettlementCompletionTasklet(settlementBatchMapper, statusRepository, targetDate);
    }

    @Nested
    @DisplayName("execute()는")
    class ExecuteTest {

        @Test
        @DisplayName("공연 종료 컷오프를 targetDate 자정에서 3일 뺀 시점으로 계산한다.")
        void computesCutoffAsThreeDaysBeforeTargetDateMidnight() {

            // given
            givenStatusesSeeded();
            LocalDate targetDate = LocalDate.of(2030, 1, 5);
            LocalDateTime expectedCutoff = LocalDateTime.of(2030, 1, 2, 0, 0);
            given(settlementBatchMapper.insertCompletionHistories(
                    eq(WAITING_STATUS_ID), eq(COMPLETED_STATUS_ID), eq(expectedCutoff), any(LocalDateTime.class)))
                    .willReturn(5);
            given(settlementBatchMapper.updateEntriesToCompleted(
                    eq(WAITING_STATUS_ID), eq(COMPLETED_STATUS_ID), eq(expectedCutoff), any(LocalDateTime.class)))
                    .willReturn(5);

            // when
            RepeatStatus result = tasklet(targetDate).execute(stepContribution(), chunkContext());

            // then: 배치는 00:20에 돌므로 targetDate 자정이 곧 실행 시각이고, 따라서 이 컷오프는
            // "공연 종료 후 만 3일(72시간) 경과"와 같은 의미가 된다.
            assertThat(result).isEqualTo(RepeatStatus.FINISHED);
            verify(settlementBatchMapper).updateEntriesToCompleted(
                    eq(WAITING_STATUS_ID), eq(COMPLETED_STATUS_ID), eq(expectedCutoff), any(LocalDateTime.class));
        }

        @Test
        @DisplayName("이력 INSERT를 상태 UPDATE보다 먼저 실행한다.")
        void insertsHistoryBeforeUpdatingStatus() {

            // given
            givenStatusesSeeded();
            given(settlementBatchMapper.insertCompletionHistories(anyInt(), anyInt(), any(), any())).willReturn(2);
            given(settlementBatchMapper.updateEntriesToCompleted(anyInt(), anyInt(), any(), any())).willReturn(2);

            // when
            tasklet(LocalDate.of(2030, 1, 6)).execute(stepContribution(), chunkContext());

            // then: 순서가 뒤바뀌면 previous_status_id에 전이 이전 값(WAITING)이 아니라 변경 후 값이 들어간다.
            InOrder inOrder = inOrder(settlementBatchMapper);
            inOrder.verify(settlementBatchMapper).insertCompletionHistories(anyInt(), anyInt(), any(), any());
            inOrder.verify(settlementBatchMapper).updateEntriesToCompleted(anyInt(), anyInt(), any(), any());
        }

        @Test
        @DisplayName("이력과 상태 변경에 같은 changedAt 시각을 쓴다.")
        void usesSameTimestampForHistoryAndUpdate() {

            // given
            givenStatusesSeeded();
            given(settlementBatchMapper.insertCompletionHistories(anyInt(), anyInt(), any(), any())).willReturn(1);
            given(settlementBatchMapper.updateEntriesToCompleted(anyInt(), anyInt(), any(), any())).willReturn(1);

            // when
            tasklet(LocalDate.of(2030, 1, 7)).execute(stepContribution(), chunkContext());

            // then
            ArgumentCaptor<LocalDateTime> historyAt = ArgumentCaptor.forClass(LocalDateTime.class);
            verify(settlementBatchMapper).insertCompletionHistories(anyInt(), anyInt(), any(), historyAt.capture());
            ArgumentCaptor<LocalDateTime> updatedAt = ArgumentCaptor.forClass(LocalDateTime.class);
            verify(settlementBatchMapper).updateEntriesToCompleted(anyInt(), anyInt(), any(), updatedAt.capture());

            assertThat(updatedAt.getValue()).isEqualTo(historyAt.getValue());
        }

        @Test
        @DisplayName("이력 건수와 상태 변경 건수가 다르면 예외를 던진다.")
        void throws_whenHistoryCountAndUpdateCountDiffer() {

            // given: 같은 조건으로 돌았는데 건수가 어긋났다면 조건이 달라졌거나 동시 변경이 일어난 것이다.
            givenStatusesSeeded();
            given(settlementBatchMapper.insertCompletionHistories(anyInt(), anyInt(), any(), any())).willReturn(3);
            given(settlementBatchMapper.updateEntriesToCompleted(anyInt(), anyInt(), any(), any())).willReturn(2);

            SettlementCompletionTasklet tasklet = tasklet(LocalDate.of(2030, 1, 8));

            // when & then
            assertThatThrownBy(() -> tasklet.execute(stepContribution(), chunkContext()))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("불일치");
        }

        @Test
        @DisplayName("필요한 상태값이 시드되어 있지 않으면 BusinessException을 던진다.")
        void throwsBusinessException_whenStatusNotSeeded() {

            // given
            given(statusRepository.findByTypeAndDescription(StatusType.SETTLEMENT, "WAITING"))
                    .willReturn(Optional.empty());

            SettlementCompletionTasklet tasklet = tasklet(LocalDate.of(2030, 1, 9));

            // when
            BusinessException exception = catchThrowableOfType(
                    BusinessException.class,
                    () -> tasklet.execute(stepContribution(), chunkContext())
            );

            // then
            assertThat(exception.getErrorcode()).isEqualTo(ErrorCode.STATUS_NOT_FOUND);
        }
    }
}
