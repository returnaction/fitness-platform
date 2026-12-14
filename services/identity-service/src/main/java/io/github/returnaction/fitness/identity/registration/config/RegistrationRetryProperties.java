package io.github.returnaction.fitness.identity.registration.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Настройки задержки повторной попытки создания профиля или кошелька. */
@ConfigurationProperties("identity.registration.worker")
public record RegistrationRetryProperties(double retryInitialSeconds,
                                          double retryMaxSeconds,
                                          double jitterFraction) {

    /** Отклоняет неверные интервалы и долю случайной задержки при запуске сервиса. */
    public RegistrationRetryProperties {
        if (retryInitialSeconds <= 0 || retryMaxSeconds < retryInitialSeconds
                || jitterFraction < 0 || jitterFraction > 1) {
            throw new IllegalArgumentException("Invalid retry configuration");
        }
    }
}
