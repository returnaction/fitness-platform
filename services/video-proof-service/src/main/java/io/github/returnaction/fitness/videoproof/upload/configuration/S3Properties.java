package io.github.returnaction.fitness.videoproof.upload.configuration;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Адрес для телефона и пути к файлам отдельной учётной записи с правом PutObject. */
@ConfigurationProperties("video-proof.s3")
@Validated
public record S3Properties(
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
        return presignEndpoint != null && presignEndpoint.getHost() != null
            && ("https".equals(presignEndpoint.getScheme()) || "http".equals(presignEndpoint.getScheme()))
            && presignEndpoint.getUserInfo() == null && presignEndpoint.getQuery() == null
            && presignEndpoint.getFragment() == null && presignEndpoint.getPath().isEmpty();
    }
}
