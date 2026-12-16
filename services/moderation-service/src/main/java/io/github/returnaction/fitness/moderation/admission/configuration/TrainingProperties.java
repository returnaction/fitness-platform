package io.github.returnaction.fitness.moderation.admission.configuration;

import jakarta.validation.constraints.NotNull;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Profile;
import org.springframework.validation.annotation.Validated;

/** Разрешённые тестовые отправки одного запуска изолированного стенда. */
@Profile("local & !production & !dev")
@ConfigurationProperties("moderation.training")
@Validated
public record TrainingProperties(Set<@NotNull UUID> submissions) {

    /** Без явного списка дополнительные результаты не сохраняются. */
    public TrainingProperties {
        submissions = submissions == null ? Set.of() : Set.copyOf(submissions);
    }
}
