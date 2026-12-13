package io.github.returnaction.fitness.videoproof.preparation.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;
import org.hibernate.annotations.Immutable;

/** Корневая сущность репозитория подготовки. Остальные поля читает только проекция. */
@Entity
@Immutable
@Table(name = "video_capture_attempts")
public class VideoCaptureAttemptEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;
}
