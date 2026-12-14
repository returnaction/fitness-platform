package io.github.returnaction.fitness.videoproof.capture.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;
import org.hibernate.annotations.Immutable;

/** Корень репозитория подсказок. Переходы выполняются явными командами SQL. */
@Entity
@Immutable
@Table(name = "capture_prompts")
public class CapturePromptEntity {
    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;
}
