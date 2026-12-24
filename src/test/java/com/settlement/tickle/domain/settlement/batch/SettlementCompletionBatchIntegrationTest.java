package com.settlement.tickle.domain.settlement.batch;

import com.settlement.tickle.domain.member.entity.Member;
import com.settlement.tickle.domain.member.entity.MemberRoleType;
import com.settlement.tickle.domain.member.repository.MemberRepository;
import com.settlement.tickle.domain.performance.entity.Performance;
import com.settlement.tickle.domain.performance.repository.PerformanceRepository;
import com.settlement.tickle.domain.reservation.entity.Reservation;
import com.settlement.tickle.domain.reservation.repository.ReservationRepository;
import com.settlement.tickle.domain.settlement.entity.SettlementEntry;
import com.settlement.tickle.domain.settlement.repository.SettlementEntryRepository;
import com.settlement.tickle.domain.status.entity.Status;
import com.settlement.tickle.domain.status.entity.StatusType;
import com.settlement.tickle.domain.status.repository.StatusRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.JobParameters;
import org.springframework.batch.core.JobParametersBuilder;
import org.springframework.batch.test.JobLauncherTestUtils;
import org.springframework.batch.test.context.SpringBatchTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

// WAITING -> COMPLETED 전환 배치 통합 테스트.
//
// 공연 종료일(performance_end_date)이 컷오프 기준이라, 공연마다 종료일을 다르게 만들어
// "3일이 지난 건"과 "아직 안 지난 건"을 같이 세워두고 선별 여부를 본다.
@SpringBootTest
@SpringBatchTest
@ActiveProfiles("test")
@Testcontainers
class SettlementCompletionBatchIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17.6");

    @Autowired
    private JobLauncherTestUtils jobLauncherTestUtils;

    @Autowired
    @Qualifier("settlementCompletionJob")
    private Job settlementCompletionJob;

    @Autowired
    private MemberRepository memberRepository;

    @Autowired
    private PerformanceRepository performanceRepository;

    @Autowired
    private ReservationRepository reservationRepository;

    @Autowired
    private SettlementEntryRepository settlementEntryRepository;

    @Autowired
    private StatusRepository statusRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    private Member host;
    private Member buyer;

    @BeforeEach
    void setUp() {
        jobLauncherTestUtils.setJob(settlementCompletionJob);

        int seq = SEQUENCE.incrementAndGet();
        host = memberRepository.save(Member.builder()
                .email("cmp-host" + seq + "@t.io").password("encoded").nickname("cmpHost").role(MemberRoleType.HOST)
                .build());
        buyer = memberRepository.save(Member.builder()
                .email("cmp-buyer" + seq + "@t.io").password("encoded").nickname("cmpBuyer").role(MemberRoleType.MEMBER)
                .build());
    }

    private Performance performanceEndingAt(LocalDateTime endDate) {
        Status performanceStatus = statusRepository.findByTypeAndDescription(StatusType.PERFORMANCE, "ON_SALE").orElseThrow();
        return performanceRepository.save(Performance.builder()
                .member(host).status(performanceStatus).title("완료 테스트 공연 " + SEQUENCE.incrementAndGet()).price(10000)
                .startDate(endDate.minusHours(2)).endDate(endDate)
                .reservationStartDate(endDate.minusDays(30)).reservationEndDate(endDate.minusDays(1))
                .build());
    }

    private Long createEntry(Performance performance, String settlementStatusDescription) {
        Status reservationStatus = statusRepository.findByTypeAndDescription(StatusType.RESERVATION, "RESERVED").orElseThrow();
        Reservation reservation = reservationRepository.save(Reservation.builder()
                .member(buyer).performance(performance).status(reservationStatus)
                .code("CMP-" + SEQUENCE.incrementAndGet()).price(10000)
                .build());

        Status settlementStatus = statusRepository.findByTypeAndDescription(StatusType.SETTLEMENT, settlementStatusDescription).orElseThrow();
        SettlementEntry entry = settlementEntryRepository.save(SettlementEntry.builder()
                .reservation(reservation).member(host).status(settlementStatus).performance(performance)
                .performanceTitle(performance.getTitle()).performanceEndDate(performance.getEndDate())
                .salesAmount(10000L).refundAmount(0L).grossAmount(10000L)
                .contractCharge(new BigDecimal("0.050")).commission(500L).netAmount(9500L)
                .build());
        return entry.getId();
    }

    // 모든 테스트가 컷오프 계산을 위해 targetDate = 오늘을 써야 해서, 그대로 두면 JobParameters가
    // 겹쳐 두 번째 테스트부터 JobInstanceAlreadyCompleteException으로 막힌다(@SpringBootTest는
    // 테스트 간 롤백이 없다). 의미 없는 run 파라미터를 더해 실행마다 고유하게 만든다.
    private JobParameters jobParameters(LocalDate targetDate) {
        return new JobParametersBuilder()
                .addString("targetDate", targetDate.toString())
                .addLong("run", (long) SEQUENCE.incrementAndGet())
                .toJobParameters();
    }

    private String statusDescriptionOf(Long entryId) {
        return jdbcTemplate.queryForObject("""
                SELECT st.status_description
                FROM settlement_entry se JOIN status st ON st.status_id = se.status_id
                WHERE se.settlement_entry_id = ?
                """, String.class, entryId);
    }

    private List<Map<String, Object>> historiesOf(Long entryId) {
        return jdbcTemplate.queryForList(
                "SELECT * FROM settlement_status_history WHERE settlement_entry_id = ? ORDER BY settlement_status_history_id",
                entryId);
    }

    @Nested
    @DisplayName("settlementCompletionJob은")
    class RunJobTest {

        @Test
        @DisplayName("공연 종료 후 3일이 지난 WAITING 건만 COMPLETED로 전환한다.")
        void completesOnlyEntriesPastCutoff() throws Exception {

            // given: 컷오프는 targetDate 자정에서 3일 전.
            LocalDate targetDate = LocalDate.now();
            LocalDateTime cutoff = targetDate.atStartOfDay().minusDays(3);

            Long past = createEntry(performanceEndingAt(cutoff.minusHours(1)), "WAITING");   // 컷오프 이전 종료 -> 전환
            Long onCutoff = createEntry(performanceEndingAt(cutoff), "WAITING");             // 경계값(<=) -> 전환
            Long future = createEntry(performanceEndingAt(cutoff.plusHours(1)), "WAITING");  // 아직 3일 안 지남 -> 유지

            // when
            JobExecution jobExecution = jobLauncherTestUtils.launchJob(jobParameters(targetDate));

            // then
            assertThat(jobExecution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
            assertThat(statusDescriptionOf(past)).isEqualTo("COMPLETED");
            assertThat(statusDescriptionOf(onCutoff)).isEqualTo("COMPLETED");
            assertThat(statusDescriptionOf(future)).isEqualTo("WAITING");
        }

        @Test
        @DisplayName("WAITING이 아닌 건은 건드리지 않는다.")
        void leavesNonWaitingEntriesUntouched() throws Exception {

            // given: 이미 취소된 건은 공연이 끝난 지 오래여도 완료로 바뀌면 안 된다.
            LocalDate targetDate = LocalDate.now();
            Performance oldPerformance = performanceEndingAt(targetDate.atStartOfDay().minusDays(30));
            Long canceled = createEntry(oldPerformance, "CANCELED");

            // when
            jobLauncherTestUtils.launchJob(jobParameters(targetDate));

            // then
            assertThat(statusDescriptionOf(canceled)).isEqualTo("CANCELED");
            assertThat(historiesOf(canceled)).isEmpty();
        }

        @Test
        @DisplayName("전환된 건마다 이전 상태가 WAITING인 상태이력을 남긴다.")
        void writesHistoryWithPreviousStatusWaiting() throws Exception {

            // given
            LocalDate targetDate = LocalDate.now();
            Long entryId = createEntry(performanceEndingAt(targetDate.atStartOfDay().minusDays(5)), "WAITING");

            // when
            jobLauncherTestUtils.launchJob(jobParameters(targetDate));

            // then: 이력 INSERT가 UPDATE보다 먼저 실행되어야 previous_status_id에 WAITING이 남는다.
            List<Map<String, Object>> histories = historiesOf(entryId);
            assertThat(histories).hasSize(1);

            Map<String, Object> history = histories.get(0);
            Integer waitingStatusId = statusRepository.findByTypeAndDescription(StatusType.SETTLEMENT, "WAITING").orElseThrow().getId();
            Integer completedStatusId = statusRepository.findByTypeAndDescription(StatusType.SETTLEMENT, "COMPLETED").orElseThrow().getId();
            assertThat(((Number) history.get("previous_status_id")).intValue()).isEqualTo(waitingStatusId);
            assertThat(((Number) history.get("changed_status_id")).intValue()).isEqualTo(completedStatusId);
            assertThat(history.get("change_reason")).isEqualTo("공연 종료 후 정산 완료");
        }

        @Test
        @DisplayName("전환 시 entry_updated_at을 직접 갱신한다.")
        void refreshesEntryUpdatedAt() throws Exception {

            // given: 이 경로는 엔티티를 거치지 않아 @LastModifiedDate가 동작하지 않는다.
            // SQL이 직접 갱신하지 않으면 '변경되었다'는 사실이 어디에도 남지 않는다.
            LocalDate targetDate = LocalDate.now();
            Long entryId = createEntry(performanceEndingAt(targetDate.atStartOfDay().minusDays(5)), "WAITING");
            jdbcTemplate.update("UPDATE settlement_entry SET entry_updated_at = ? WHERE settlement_entry_id = ?",
                    LocalDateTime.now().minusDays(10), entryId);

            // when
            jobLauncherTestUtils.launchJob(jobParameters(targetDate));

            // then
            LocalDateTime updatedAt = jdbcTemplate.queryForObject(
                    "SELECT entry_updated_at FROM settlement_entry WHERE settlement_entry_id = ?",
                    LocalDateTime.class, entryId);
            assertThat(updatedAt).isAfter(LocalDateTime.now().minusMinutes(5));
        }

        @Test
        @DisplayName("전환 대상이 없으면 아무 것도 바꾸지 않고 정상 종료한다.")
        void completesWithoutChanges_whenNothingToTransition() throws Exception {

            // given: 공연이 아직 끝나지도 않은 건만 있는 상태.
            LocalDate targetDate = LocalDate.now();
            Long entryId = createEntry(performanceEndingAt(LocalDateTime.now().plusDays(10)), "WAITING");

            // when
            JobExecution jobExecution = jobLauncherTestUtils.launchJob(jobParameters(targetDate));

            // then
            assertThat(jobExecution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
            assertThat(statusDescriptionOf(entryId)).isEqualTo("WAITING");
            assertThat(historiesOf(entryId)).isEmpty();
        }
    }
}
