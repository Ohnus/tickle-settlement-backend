package com.settlement.tickle.domain.settlement.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Entity
@Table(name = "batch_metadata")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class BatchMetadata {

    @Id
    @Column(name = "job_name", length = 100)
    private String jobName;

    @Column(name = "last_processed_at", nullable = false)
    private LocalDateTime lastProcessedAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @Builder
    public BatchMetadata(String jobName, LocalDateTime lastProcessedAt, LocalDateTime updatedAt) {
        this.jobName = jobName;
        this.lastProcessedAt = lastProcessedAt;
        this.updatedAt = updatedAt != null ? updatedAt : lastProcessedAt;
    }

    // 증분 처리 기준점을 전진시킨다. 일간 배치의 조정 감지가 매 실행 끝에 호출해서,
    // 다음 실행이 "이번 실행 이후에 변경된 건"만 스캔하도록 한다.
    // 전달하는 값은 "실제로 스캔을 끝낸 시각"(= 잡 시작 시각)이어야 한다. 잡이 도는 중에
    // 갱신된 건까지 포함되도록 종료 시각을 넣으면, 그 건들은 스캔되지 않은 채 창을 지나쳐 누락된다.
    public void updateLastProcessedAt(LocalDateTime lastProcessedAt) {
        this.lastProcessedAt = lastProcessedAt;
        this.updatedAt = LocalDateTime.now();
    }
}