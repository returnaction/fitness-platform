package io.github.returnaction.fitness.videoproof.upload.configuration;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Адреса для сервиса и телефона. Без известной погрешности часов не доказываем срок. */
@ConfigurationProperties("video-proof.s3")
@Validated
public record S3Properties(
    @NotNull URI endpoint,
    @PositiveOrZero Long clockErrorMillis,
    @Positive int timeoutMillis,
    @NotNull URI presignEndpoint,
    @NotBlank String region,
    @NotNull @Pattern(regexp = "[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]") String bucket,
    @NotNull Boolean pathStyle,
    @Positive @Max(604800) int presignTtlSeconds,
    @NotNull String accessKeyFile,
    @NotNull String secretKeyFile
) {
    /** Подписываем только адрес хранилища. Путь объекта и запрос строятся сервисом. */
    @AssertTrue
    public boolean isEndpointValid() {
        return validAddress(endpoint) && validAddress(presignEndpoint);
    }

    private static boolean validAddress(URI address) {
        return address != null && address.getHost() != null
            && ("https".equals(address.getScheme()) || "http".equals(address.getScheme()))
            && address.getUserInfo() == null && address.getQuery() == null
            && address.getFragment() == null && address.getPath().isEmpty();
    }

    /** Для локального MinIO и провайдеров с адресацией по имени bucket. */
    public String bucketUrl(URI address) {
        return pathStyle ? address + "/" + bucket
            : address.getScheme() + "://" + bucket + "." + address.getAuthority();
    }
}
