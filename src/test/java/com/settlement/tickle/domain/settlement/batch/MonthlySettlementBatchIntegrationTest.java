package com.settlement.tickle.domain.settlement.batch;

import com.settlement.tickle.domain.member.entity.Member;
import com.settlement.tickle.domain.member.entity.MemberRoleType;
import com.settlement.tickle.domain.member.repository.MemberRepository;
import com.settlement.tickle.domain.performance.entity.Performance;
import com.settlement.tickle.domain.performance.repository.PerformanceRepository;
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
import org.springframework.batch.core.repository.JobInstanceAlreadyCompleteException;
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

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// 월간 마감(일간 -> 월간) 배치 통합 테스트.
// 입력이 settlement_daily라서 건별 정산/예매를 만들 필요가 없다 — 일간 행만 직접 넣으면 된다.
@SpringBootTest
@SpringBatchTest
@ActiveProfiles("test")
@Testcontainers
class MonthlySettlementBatchIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17.6");

    @Autowired
    private JobLauncherTestUtils jobLauncherTestUtils;

    @Autowired
    @Qualifier("monthlySettlementAggregationJob")
    private Job monthlySettlementAggregationJob;

    @Autowired
    private MemberRepository memberRepository;

    @Autowired
    private PerformanceRepository performanceRepository;

    @Autowired
    private StatusRepository statusRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    private Member host;
    private Performance performance;

    @BeforeEach
    void setUp() {
        jobLauncherTestUtils.setJob(monthlySettlementAggregationJob);

        int seq = SEQUENCE.incrementAndGet();
        host = memberRepository.save(Member.builder()
                .email("mon-host" + seq + "@t.io").password("encoded").nickname("monHost").role(MemberRoleType.HOST)
                .build());

        Status performanceStatus = statusRepository.findByTypeAndDescription(StatusType.PERFORMANCE, "ON_SALE").orElseThrow();
        performance = performanceRepository.save(Performance.builder()
                .member(host).status(performanceStatus).title("월간 테스트 공연 " + seq).price(10000)
                .startDate(LocalDateTime.now().plusDays(10)).endDate(LocalDateTime.now().plusDays(10).plusHours(2))
                .reservationStartDate(LocalDateTime.now()).reservationEndDate(LocalDateTime.now().plusDays(9))
                .build());
    }

    private JobParameters jobParameters(YearMonth targetMonth) {
        return new JobParametersBuilder()
                .addString("targetMonth", targetMonth.toString())
                .toJobParameters();
    }

    private List<Map<String, Object>> monthlyRows(int year, int month) {
        return jdbcTemplate.queryForList(
                "SELECT * FROM settlement_monthly WHERE member_id = ? AND performance_id = ? AND settlement_year = ? AND settlement_month = ? ORDER BY settlement_monthly_id",
                host.getId(), performance.getId(), year, month);
    }

    private static long longOf(Map<String, Object> row, String column) {
        return ((Number) row.get(column)).longValue();
    }

    @Nested
    @DisplayName("monthlySettlementAggregationJob은")
    class RunJobTest {

        @Test
        @DisplayName("대상 월의 일간 NORMAL과 ADJUSTMENT를 함께 합산해 월간 NORMAL을 만든다.")
        void sumsNormalAndAdjustment_intoMonthlyNormal() throws Exception {

            // given: 10,000 + 20,000 판매 후 10,000 취소가 조정으로 기록된 달.
            YearMonth targetMonth = YearMonth.of(2032, 3);
            SettlementBatchFixture.insertDaily(jdbcTemplate, host, performance, LocalDate.of(2032, 3, 5), "NORMAL", 10000L);
            SettlementBatchFixture.insertDaily(jdbcTemplate, host, performance, LocalDate.of(2032, 3, 6), "NORMAL", 20000L);
            jdbcTemplate.update("""
                            INSERT INTO settlement_daily (
                                member_id, performance_id, performance_title, settlement_date, entry_type,
                                sales_amount, refund_amount, gross_amount, commission, net_amount, settlement_daily_created_at
                            ) VALUES (?, ?, ?, ?, 'ADJUSTMENT', -10000, 0, -10000, -500, -9500, NOW())
                            """,
                    host.getId(), performance.getId(), performance.getTitle(), LocalDate.of(2032, 3, 5));

            // when
            JobExecution jobExecution = jobLauncherTestUtils.launchJob(jobParameters(targetMonth));

            // then
            assertThat(jobExecution.getStatus()).isEqualTo(BatchStatus.COMPLETED);

            List<Map<String, Object>> rows = monthlyRows(2032, 3);
            assertThat(rows).hasSize(1);

            Map<String, Object> monthly = rows.get(0);
            assertThat(monthly.get("entry_type")).isEqualTo("NORMAL");
            // 30,000 - 10,000 = 20,000. ADJUSTMENT가 음수라 단순 SUM으로 상쇄된다.
            assertThat(longOf(monthly, "sales_amount")).isEqualTo(20000L);
            assertThat(longOf(monthly, "net_amount")).isEqualTo(19000L);
        }

        @Test
        @DisplayName("대상 월 밖의 일간 행은 합산하지 않는다.")
        void excludesDaysOutsideTargetMonth() throws Exception {

            // given: 경계 바로 앞뒤 날짜를 함께 넣어 [1일, 다음달 1일) 범위가 맞는지 본다.
            YearMonth targetMonth = YearMonth.of(2032, 4);
            SettlementBatchFixture.insertDaily(jdbcTemplate, host, performance, LocalDate.of(2032, 3, 31), "NORMAL", 70000L);
            SettlementBatchFixture.insertDaily(jdbcTemplate, host, performance, LocalDate.of(2032, 4, 1), "NORMAL", 10000L);
            SettlementBatchFixture.insertDaily(jdbcTemplate, host, performance, LocalDate.of(2032, 4, 30), "NORMAL", 20000L);
            SettlementBatchFixture.insertDaily(jdbcTemplate, host, performance, LocalDate.of(2032, 5, 1), "NORMAL", 80000L);

            // when
            jobLauncherTestUtils.launchJob(jobParameters(targetMonth));

            // then: 4/1과 4/30만 포함 = 30,000.
            assertThat(longOf(monthlyRows(2032, 4).get(0), "sales_amount")).isEqualTo(30000L);
        }

        @Test
        @DisplayName("합산 대상이 없으면 월간 행을 만들지 않고 정상 종료한다.")
        void completesWithoutRows_whenNothingToAggregate() throws Exception {

            // given: 해당 월에 일간 행이 전혀 없는 상태.
            YearMonth targetMonth = YearMonth.of(2032, 11);

            // when
            JobExecution jobExecution = jobLauncherTestUtils.launchJob(jobParameters(targetMonth));

            // then
            assertThat(jobExecution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
            assertThat(monthlyRows(2032, 11)).isEmpty();
        }

        @Test
        @DisplayName("같은 targetMonth로 두 번 실행하면 두 번째는 거부된다.")
        void rejectsSecondRun_withSameTargetMonth() throws Exception {

            // given
            YearMonth targetMonth = YearMonth.of(2032, 12);
            SettlementBatchFixture.insertDaily(jdbcTemplate, host, performance, LocalDate.of(2032, 12, 5), "NORMAL", 10000L);
            jobLauncherTestUtils.launchJob(jobParameters(targetMonth));

            // when & then: 월간 NORMAL은 달마다 하나뿐이어야 하므로 중복 마감이 막혀야 한다.
            assertThatThrownBy(() -> jobLauncherTestUtils.launchJob(jobParameters(targetMonth)))
                    .isInstanceOf(JobInstanceAlreadyCompleteException.class);
        }
    }
}
