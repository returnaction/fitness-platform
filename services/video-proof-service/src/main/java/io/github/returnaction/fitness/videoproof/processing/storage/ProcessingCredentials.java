package io.github.returnaction.fitness.videoproof.processing.storage;

import io.github.returnaction.fitness.videoproof.processing.configuration.ProcessingProperties;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.identity.spi.AwsCredentialsIdentity;

/** Читает только ключи сборки. После их установки очередь возобновляется без перезапуска сервиса. */
@Component
@RequiredArgsConstructor
public class ProcessingCredentials {
    private final ProcessingProperties processingProperties;

    public boolean available() {
        return load().isPresent();
    }

    Optional<AwsCredentialsIdentity> load() {
        try {
            String access = Files.readString(Path.of(processingProperties.accessKeyFile())).strip();
            String secret = Files.readString(Path.of(processingProperties.secretKeyFile())).strip();
            if (access.isEmpty() || secret.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(AwsCredentialsIdentity.create(access, secret));
        } catch (IOException | IllegalArgumentException unavailable) {
            return Optional.empty();
        }
    }
}
