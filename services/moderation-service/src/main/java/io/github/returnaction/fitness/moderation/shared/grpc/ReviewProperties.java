package io.github.returnaction.fitness.moderation.shared.grpc;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Проверяет адреса и ограничения времени до запуска очереди. */
@ConfigurationProperties("moderation")
@Validated
public record ReviewProperties(@Valid @NotNull Server grpc,
                               @Valid @NotNull Endpoint challengeGrpc,
                               @Valid @NotNull Endpoint videoProofGrpc,
                               @Valid @NotNull Credentials client,
                               @Valid @NotNull Catalog catalog) {

    /** Входящий mTLS. */
    public record Server(@NotBlank String address, @Positive @Max(65535) int port,
                         @NotBlank String certificate, @NotBlank String privateKey, @NotBlank String trustCertificate) {
    }

    /** Клиентский сертификат Moderation. */
    public record Credentials(@NotBlank String certificate, @NotBlank String privateKey, @NotBlank String trustCertificate) {
    }

    /** Адрес сервиса и срок одного RPC. */
    public record Endpoint(@NotBlank String host, @Positive @Max(65535) int port,
                           @NotNull @DurationMin(millis = 1) Duration deadline) {
    }

    /** Каталог вариантов упражнений. */
    public record Catalog(@NotBlank String baseUrl, @NotNull @DurationMin(millis = 1) Duration timeout) {
    }
}
