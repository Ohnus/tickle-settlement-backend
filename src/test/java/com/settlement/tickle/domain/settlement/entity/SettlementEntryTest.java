package com.settlement.tickle.domain.settlement.entity;

import com.settlement.tickle.domain.member.entity.Member;
import com.settlement.tickle.domain.member.entity.MemberRoleType;
import com.settlement.tickle.domain.performance.entity.Performance;
import com.settlement.tickle.domain.reservation.entity.Reservation;
import com.settlement.tickle.domain.status.entity.Status;
import com.settlement.tickle.domain.status.entity.StatusType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class SettlementEntryTest {

    private static Status settlementStatus(int code, String description) {
        return Status.builder().code(code).description(description).type(StatusType.SETTLEMENT).build();
    }

    private static SettlementEntry entryWith(Status status) {
        Member host = Member.builder()
                .email("host@example.com").password("encoded").nickname("host").role(MemberRoleType.HOST)
                .build();
        Performance performance = Performance.builder()
                .member(host).status(status).title("콘서트").price(50000)
                .startDate(LocalDateTime.now().plusDays(10)).endDate(LocalDateTime.now().plusDays(10).plusHours(2))
                .reservationStartDate(LocalDateTime.now()).reservationEndDate(LocalDateTime.now().plusDays(9))
                .build();
        Reservation reservation = Reservation.builder()
                .member(host).performance(performance).status(status).code("RES-TEST0001").price(50000)
                .build();
        return SettlementEntry.builder()
                .reservation(reservation).member(host).status(status).performance(performance)
                .performanceTitle("콘서트").performanceEndDate(performance.getEndDate())
                .salesAmount(50000L).refundAmount(0L).grossAmount(50000L)
                .contractCharge(new BigDecimal("0.050")).commission(2500L).netAmount(47500L)
                .build();
    }

    @Nested
    @DisplayName("cancel()은")
    class CancelTest {

        @Test
        @DisplayName("전달받은 상태로 변경한다.")
        void changesStatus_toGivenStatus() {

            // given
            Status waitingStatus = settlementStatus(1, "WAITING");
            Status canceledStatus = settlementStatus(2, "CANCELED");
            SettlementEntry settlementEntry = entryWith(waitingStatus);

            // when
            settlementEntry.cancel(canceledStatus);

            // then
            assertThat(settlementEntry.getStatus()).isEqualTo(canceledStatus);
        }
    }

    @Nested
    @DisplayName("complete()는")
    class CompleteTest {

        @Test
        @DisplayName("전달받은 상태로 변경한다.")
        void changesStatus_toGivenStatus() {

            // given
            Status waitingStatus = settlementStatus(1, "WAITING");
            Status completedStatus = settlementStatus(3, "COMPLETED");
            SettlementEntry settlementEntry = entryWith(waitingStatus);

            // when
            settlementEntry.complete(completedStatus);

            // then
            assertThat(settlementEntry.getStatus()).isEqualTo(completedStatus);
        }

        @Test
        @DisplayName("금액은 건드리지 않는다. (조정 대상이 아님을 보장하는 근거)")
        void doesNotTouchAmounts() {

            // given
            Status waitingStatus = settlementStatus(1, "WAITING");
            SettlementEntry settlementEntry = entryWith(waitingStatus);

            // when
            settlementEntry.complete(settlementStatus(3, "COMPLETED"));

            // then: 금액이 그대로여야 일간 집계에 미치는 영향이 없고, 따라서 ADJUSTMENT도 불필요하다.
            assertThat(settlementEntry.getSalesAmount()).isEqualTo(50000L);
            assertThat(settlementEntry.getRefundAmount()).isZero();
            assertThat(settlementEntry.getGrossAmount()).isEqualTo(50000L);
            assertThat(settlementEntry.getCommission()).isEqualTo(2500L);
            assertThat(settlementEntry.getNetAmount()).isEqualTo(47500L);
        }
    }
}
