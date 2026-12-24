package com.settlement.tickle.domain.settlement.repository;

import com.settlement.tickle.domain.settlement.entity.BatchMetadata;
import org.springframework.data.jpa.repository.JpaRepository;

// PK가 job_name(String)이라 findById(jobName)으로 바로 조회된다 — 커스텀 메서드가 필요 없다.
public interface BatchMetadataRepository extends JpaRepository<BatchMetadata, String> {
}
