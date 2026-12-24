package com.settlement.tickle.domain.settlement.repository;

import com.settlement.tickle.domain.settlement.entity.SettlementDaily;
import com.settlement.tickle.domain.settlement.entity.SettlementEntryType;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.List;

// 집계 자체(INSERT ... SELECT ... GROUP BY)는 MyBatis가 전담하고, 이 리포지토리는 조회/검증용이다.
// 배치가 만든 결과를 읽어야 하는 쪽(테스트, 추후 대시보드 조회)에서 사용한다.
public interface SettlementDailyRepository extends JpaRepository<SettlementDaily, Long> {

    List<SettlementDaily> findBySettlementDateOrderByIdAsc(LocalDate settlementDate);

    List<SettlementDaily> findBySettlementDateAndEntryTypeOrderByIdAsc(LocalDate settlementDate,
                                                                       SettlementEntryType entryType);

    // 조정 감지가 "원래 일자에 이미 마감된 NORMAL이 있는가"를 판단하는 것과 같은 조건.
    // 배치 본체는 SQL의 EXISTS로 처리하므로, 이 메서드는 테스트에서 전제 조건을 확인할 때 쓴다.
    boolean existsByMember_IdAndPerformance_IdAndSettlementDateAndEntryType(Long memberId, Long performanceId,
                                                                            LocalDate settlementDate,
                                                                            SettlementEntryType entryType);
}
