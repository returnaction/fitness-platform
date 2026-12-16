package io.github.returnaction.fitness.moderation.review.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;
import lombok.Getter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** Привязка карточки и исходная подсказка. Переходы выполняют условные запросы репозитория. */
@Entity
@Table(name = "moderation_review_cases")
@Getter
public class ModerationReviewCaseEntity {
    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;
    @Column(name = "submission_id", nullable = false, updatable = false)
    private UUID submissionId;
    @Column(name = "task_id", nullable = false, updatable = false)
    private UUID taskId;
    @Column(name = "admission_id", nullable = false, updatable = false)
    private UUID admissionId;
    @Column(name = "admission_version", nullable = false, updatable = false)
    private long admissionVersion;
    @Column(name = "asset_id", nullable = false, updatable = false)
    private UUID assetId;
    @Column(name = "asset_generation", nullable = false, updatable = false)
    private int assetGeneration;
    @Column(name = "state", nullable = false, length = 32)
    private String state;
    @Column(name = "version", nullable = false)
    private long version;
    @Column(name = "ai_status", length = 16, updatable = false)
    private String aiStatus;
    @Column(name = "ai_count", updatable = false)
    private Integer aiCount;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "task_snapshot", nullable = false, updatable = false)
    private String taskSnapshot;
}
