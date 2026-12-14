package io.github.returnaction.fitness.videoproof.device.configuration;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.Assert;

/** Параметры выдачи и хранения одноразовых значений для регистрации устройства. */
@ConfigurationProperties("video-proof.device-registration")
public record DeviceRegistrationProperties(Duration challengeTtl,
                                           int maxRequestsPerHour,
                                           Duration retention,
                                           Duration cleanupInterval,
                                           int cleanupBatchSize) {

    /** Отклоняет при запуске значения, нарушающие точность выдачи, лимит или расписание. */
    public DeviceRegistrationProperties {
        Assert.isTrue(challengeTtl != null && challengeTtl.isPositive() && challengeTtl.getNano() % 1_000 == 0,
            "challenge-ttl должен быть положительным и кратным микросекунде PostgreSQL");
        Assert.isTrue(maxRequestsPerHour > 0, "max-requests-per-hour должен быть положительным");
        Assert.isTrue(retention != null && retention.compareTo(Duration.ofHours(1)) >= 0,
            "retention должен покрывать часовое окно выдачи");
        Assert.isTrue(cleanupInterval != null && cleanupInterval.isPositive(),
            "cleanup-interval должен быть положительным");
        Assert.isTrue(cleanupBatchSize > 0, "cleanup-batch-size должен быть положительным");
    }
}
