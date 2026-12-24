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

// 일간 배치 1단계(조정 감지 + 월간 전파)의 통합 테스트.
//
// 2단계(신규 집계)와 섞이지 않도록 Step 단위로 실행한다 — 조정 감지의 판정 로직 자체를 보는 게
// 목적이고, Step 순서가 지켜지는지는 DailySettlementBatchIntegrationTest가 Job 단위로 확인한다.
//
// [시각 설정 주의]
// 조정 감지의 스캔 창은 (batch_metadata.last_processed_at, 잡 시작 시각]이고, 상한이 '실제 지금'이다.
// 그래서 다른 배치 테스트처럼 미래 날짜(2030년 등)를 entry_updated_at에 쓰면 상한을 넘어 걸러진다.
// entry_updated_at은 반드시 '현재 시각 근처'로 두고, 기준점을 그보다 과거로 내려서 창을 연다.
// 반면 entry_created_at(= 원래 정산 일자)은 집계 날짜 식별용일 뿐이라 미래 날짜를 써도 된다.
@SpringBootTest
@SpringBatchTest
@ActiveProfiles("test")
@Testcontainers
class SettlementAdjustmentBatchIntegrationTest {

    private static final String ADJUSTMENT_STEP = "dailySettlementAdjustmentDetectionStep";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17.6");

    @Autowired
    private JobLauncherTestUtils jobLauncherTestUtils;

    @Autowired
    @Qualifier("dailySettlementAggregationJob")
    private Job dailySettlementAggregationJob;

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
    private Performance performance;

    @BeforeEach
    void setUp() {
        jobLauncherTestUtils.setJob(dailySettlementAggregationJob);

        int seq = SEQUENCE.incrementAndGet();
        host = memberRepository.save(Member.builder()
                .email("adj-host" + seq + "@t.io").password("encoded").nickname("adjHost").role(MemberRoleType.HOST)
                .build());
        buyer = memberRepository.save(Member.builder()
                .email("adj-buyer" + seq + "@t.io").password("encoded").nickname("adjBuyer").role(MemberRoleType.MEMBER)
                .build());

        Status performanceStatus = statusRepository.findByTypeAndDescription(StatusType.PERFORMANCE, "ON_SALE").orElseThrow();
        performance = performanceRepository.save(Performance.builder()
                .member(host).status(performanceStatus).title("조정 테스트 공연 " + seq).price(10000)
                .startDate(LocalDateTime.now().plusDays(10)).endDate(LocalDateTime.now().plusDays(10).plusHours(2))
                .reservationStartDate(LocalDateTime.now()).reservationEndDate(LocalDateTime.now().plusDays(9))
                .build());
    }

    // entry_created_at(원래 정산 일자)과 entry_updated_at(변경 감지 기준)을 따로 지정해야 하므로
    // 저장 후 JdbcTemplate으로 덮어쓴다. JPA Auditing이 둘 다 저장 시각으로 강제하기 때문.
    private void createEntry(long salesAmount, String settlementStatusDescription,
                             LocalDateTime createdAt, LocalDateTime updatedAt) {
        Status reservationStatus = statusRepository.findByTypeAndDescription(StatusType.RESERVATION, "RESERVED").orElseThrow();
        Reservation reservation = reservationRepository.save(Reservation.builder()
                .member(buyer).performance(performance).status(reservationStatus)
                .code("ADJ-" + SEQUENCE.incrementAndGet()).price((int) salesAmount)
                .build());

        Status settlementStatus = statusRepository.findByTypeAndDescription(StatusType.SETTLEMENT, settlementStatusDescription).orElseThrow();
        long commission = Math.round(salesAmount * 0.05);
        SettlementEntry entry = settlementEntryRepository.save(SettlementEntry.builder()
                .reservation(reservation).member(host).status(settlementStatus).performance(performance)
                .performanceTitle(performance.getTitle()).performanceEndDate(performance.getEndDate())
                .salesAmount(salesAmount).refundAmount(0L).grossAmount(salesAmount)
                .contractCharge(new BigDecimal("0.050")).commission(commission).netAmount(salesAmount - commission)
                .build());

        jdbcTemplate.update("UPDATE settlement_entry SET entry_created_at = ?, entry_updated_at = ? WHERE settlement_entry_id = ?",
                createdAt, updatedAt, entry.getId());
    }

    private List<Map<String, Object>> dailyRows(String entryType) {
        return jdbcTemplate.queryForList(
                "SELECT * FROM settlement_daily WHERE member_id = ? AND performance_id = ? AND entry_type = ? ORDER BY settlement_daily_id",
                host.getId(), performance.getId(), entryType);
    }

    private List<Map<String, Object>> monthlyRows(String entryType) {
        return jdbcTemplate.queryForList(
                "SELECT * FROM settlement_monthly WHERE member_id = ? AND performance_id = ? AND entry_type = ? ORDER BY settlement_monthly_id",
                host.getId(), performance.getId(), entryType);
    }

    private static long longOf(Map<String, Object> row, String column) {
        return ((Number) row.get(column)).longValue();
    }

    @Nested
    @DisplayName("조정 감지 Step은")
    class AdjustmentDetectionTest {

        @Test
        @DisplayName("이미 마감된 날짜의 건이 취소되면 금액이 음수인 일간 ADJUSTMENT를 만든다.")
        void createsNegativeDailyAdjustment_whenClosedDateEntryCanceled() throws Exception {

            // given: 원래 일자가 이미 NORMAL로 마감돼 있고, 그 건이 사후에 취소된 상태.
            LocalDate originalDate = LocalDate.of(2031, 5, 10);
            SettlementBatchFixture.insertDaily(jdbcTemplate, host, performance, originalDate, "NORMAL", 10000L);
            SettlementBatchFixture.setAdjustmentCheckpoint(jdbcTemplate, LocalDateTime.now().minusHours(1));
            createEntry(10000L, "CANCELED", originalDate.atTime(10, 0), LocalDateTime.now().minusMinutes(5));

            // when
            JobExecution jobExecution = jobLauncherTestUtils.launchStep(ADJUSTMENT_STEP);

            // then
            assertThat(jobExecution.getStatus()).isEqualTo(BatchStatus.COMPLETED);

            List<Map<String, Object>> adjustments = dailyRows("ADJUSTMENT");
            assertThat(adjustments).hasSize(1);

            Map<String, Object> adjustment = adjustments.get(0);
            // settlement_date는 배치 실행일이 아니라 원래 일자를 유지해야 한다(소급 이동 없음).
            assertThat(((java.sql.Date) adjustment.get("settlement_date")).toLocalDate()).isEqualTo(originalDate);
            // 이미 NORMAL에 집계된 분량을 상쇄해야 하므로 음수로 들어간다.
            assertThat(longOf(adjustment, "sales_amount")).isEqualTo(-10000L);
            assertThat(longOf(adjustment, "gross_amount")).isEqualTo(-10000L);
            assertThat(longOf(adjustment, "commission")).isEqualTo(-500L);
            assertThat(longOf(adjustment, "net_amount")).isEqualTo(-9500L);

            // NORMAL + ADJUSTMENT를 더하면 0 — 그 판매는 결국 정산액에 기여하지 않았다는 뜻.
            assertThat(longOf(dailyRows("NORMAL").get(0), "net_amount") + longOf(adjustment, "net_amount")).isZero();
        }

        @Test
        @DisplayName("아직 마감되지 않은 날짜의 건이 취소되면 조정을 만들지 않는다.")
        void skipsAdjustment_whenOriginalDateNotClosedYet() throws Exception {

            // given: 일간 NORMAL을 만들지 않은 상태 = 아직 마감 전.
            // "어제 팔리고 오늘 배치 전에 취소된 건"이 여기에 해당한다 — 애초에 WAITING으로 집계된 적이
            // 없으므로 상쇄할 것도 없고, 곧이어 도는 신규 집계가 WAITING 필터로 알아서 제외한다.
            LocalDate originalDate = LocalDate.of(2031, 5, 11);
            SettlementBatchFixture.setAdjustmentCheckpoint(jdbcTemplate, LocalDateTime.now().minusHours(1));
            createEntry(10000L, "CANCELED", originalDate.atTime(10, 0), LocalDateTime.now().minusMinutes(5));

            // when
            jobLauncherTestUtils.launchStep(ADJUSTMENT_STEP);

            // then
            assertThat(dailyRows("ADJUSTMENT")).isEmpty();
        }

        @Test
        @DisplayName("COMPLETED로만 바뀐 건은 조정 대상이 아니다.")
        void ignoresCompletedTransition() throws Exception {

            // given: 마감된 날짜의 건이 WAITING -> COMPLETED로 전환된 상황.
            // 이 전이는 금액을 바꾸지 않으므로 조정이 불필요하다. 상태를 CANCELED로 한정하지 않고
            // entry_updated_at만 봤다면 여기서 쓸모없는 ADJUSTMENT가 만들어졌을 것이다.
            LocalDate originalDate = LocalDate.of(2031, 5, 12);
            SettlementBatchFixture.insertDaily(jdbcTemplate, host, performance, originalDate, "NORMAL", 10000L);
            SettlementBatchFixture.setAdjustmentCheckpoint(jdbcTemplate, LocalDateTime.now().minusHours(1));
            createEntry(10000L, "COMPLETED", originalDate.atTime(10, 0), LocalDateTime.now().minusMinutes(5));

            // when
            jobLauncherTestUtils.launchStep(ADJUSTMENT_STEP);

            // then
            assertThat(dailyRows("ADJUSTMENT")).isEmpty();
        }

        @Test
        @DisplayName("기준점보다 이전에 변경된 건은 다시 처리하지 않는다.")
        void skipsEntriesUpdatedBeforeCheckpoint() throws Exception {

            // given: 이미 지난 실행에서 처리된 변경(기준점보다 과거).
            LocalDate originalDate = LocalDate.of(2031, 5, 13);
            SettlementBatchFixture.insertDaily(jdbcTemplate, host, performance, originalDate, "NORMAL", 10000L);
            SettlementBatchFixture.setAdjustmentCheckpoint(jdbcTemplate, LocalDateTime.now().minusMinutes(10));
            createEntry(10000L, "CANCELED", originalDate.atTime(10, 0), LocalDateTime.now().minusHours(2));

            // when
            jobLauncherTestUtils.launchStep(ADJUSTMENT_STEP);

            // then: 창 밖이므로 중복 차감이 발생하지 않는다.
            assertThat(dailyRows("ADJUSTMENT")).isEmpty();
        }

        @Test
        @DisplayName("실행 후 기준점을 전진시켜, 같은 변경이 두 번 조정되지 않는다.")
        void advancesCheckpoint_soSameChangeIsNotAdjustedTwice() throws Exception {

            // given
            LocalDate originalDate = LocalDate.of(2031, 5, 14);
            SettlementBatchFixture.insertDaily(jdbcTemplate, host, performance, originalDate, "NORMAL", 10000L);
            SettlementBatchFixture.setAdjustmentCheckpoint(jdbcTemplate, LocalDateTime.now().minusHours(1));
            createEntry(10000L, "CANCELED", originalDate.atTime(10, 0), LocalDateTime.now().minusMinutes(5));

            // when: 같은 Step을 두 번 실행.
            jobLauncherTestUtils.launchStep(ADJUSTMENT_STEP);
            jobLauncherTestUtils.launchStep(ADJUSTMENT_STEP);

            // then: 두 번째 실행은 전진된 기준점 때문에 창이 비어 아무것도 만들지 않는다.
            assertThat(dailyRows("ADJUSTMENT")).hasSize(1);
        }
    }

    @Nested
    @DisplayName("월간 전파는")
    class MonthlyPropagationTest {

        @Test
        @DisplayName("해당 연-월이 이미 마감돼 있으면 월간 ADJUSTMENT까지 함께 만든다.")
        void propagatesToMonthly_whenMonthAlreadyClosed() throws Exception {

            // given: 일간도 월간도 이미 마감된 상태에서 사후 취소가 발생.
            LocalDate originalDate = LocalDate.of(2031, 6, 10);
            SettlementBatchFixture.insertDaily(jdbcTemplate, host, performance, originalDate, "NORMAL", 10000L);
            SettlementBatchFixture.insertMonthly(jdbcTemplate, host, performance, 2031, 6, "NORMAL", 10000L);
            SettlementBatchFixture.setAdjustmentCheckpoint(jdbcTemplate, LocalDateTime.now().minusHours(1));
            createEntry(10000L, "CANCELED", originalDate.atTime(10, 0), LocalDateTime.now().minusMinutes(5));

            // when
            jobLauncherTestUtils.launchStep(ADJUSTMENT_STEP);

            // then
            List<Map<String, Object>> monthlyAdjustments = monthlyRows("ADJUSTMENT");
            assertThat(monthlyAdjustments).hasSize(1);

            Map<String, Object> monthlyAdjustment = monthlyAdjustments.get(0);
            // 연-월은 배치 실행월이 아니라 일간 settlement_date의 연-월을 따른다.
            assertThat(((Number) monthlyAdjustment.get("settlement_year")).intValue()).isEqualTo(2031);
            assertThat(((Number) monthlyAdjustment.get("settlement_month")).intValue()).isEqualTo(6);
            assertThat(longOf(monthlyAdjustment, "net_amount")).isEqualTo(-9500L);
        }

        @Test
        @DisplayName("해당 연-월이 아직 마감 전이면 월간 조정을 만들지 않는다.")
        void skipsMonthly_whenMonthNotClosedYet() throws Exception {

            // given: 일간만 마감되고 월간 NORMAL은 아직 없는 상태.
            // 이 경우 다가올 정기 월간 배치가 일간 NORMAL + ADJUSTMENT를 함께 합산하므로 전파가 불필요하다.
            LocalDate originalDate = LocalDate.of(2031, 7, 10);
            SettlementBatchFixture.insertDaily(jdbcTemplate, host, performance, originalDate, "NORMAL", 10000L);
            SettlementBatchFixture.setAdjustmentCheckpoint(jdbcTemplate, LocalDateTime.now().minusHours(1));
            createEntry(10000L, "CANCELED", originalDate.atTime(10, 0), LocalDateTime.now().minusMinutes(5));

            // when
            jobLauncherTestUtils.launchStep(ADJUSTMENT_STEP);

            // then
            assertThat(dailyRows("ADJUSTMENT")).hasSize(1);
            assertThat(monthlyRows("ADJUSTMENT")).isEmpty();
        }
    }
}
