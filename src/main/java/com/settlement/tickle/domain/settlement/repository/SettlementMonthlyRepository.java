package com.settlement.tickle.domain.settlement.repository;

import com.settlement.tickle.domain.settlement.entity.SettlementEntryType;
import com.settlement.tickle.domain.settlement.entity.SettlementMonthly;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

// SettlementDailyRepository와 같은 역할 분담: 집계는 MyBatis, 여기는 조회/검증용.
public interface SettlementMonthlyRepository extends JpaRepository<SettlementMonthly, Long> {

    List<SettlementMonthly> findBySettlementYearAndSettlementMonthOrderByIdAsc(Integer settlementYear,
                                                                               Integer settlementMonth);

    List<SettlementMonthly> findBySettlementYearAndSettlementMonthAndEntryTypeOrderByIdAsc(Integer settlementYear,
                                                                                            Integer settlementMonth,
                                                                                            SettlementEntryType entryType);
}
