package io.github.returnaction.fitness.acceptance;

import io.github.returnaction.fitness.challenge.ChallengeServiceApplication;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.InstantSource;
import java.time.ZoneOffset;
import org.springframework.boot.SpringApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** Запускает Challenge на изолированном стенде с управляемым временем. */
public class MyTasksClockApplication {

    /** Загружает штатный сервис и дополнительные тестовые часы. */
    public static void main(String[] args) {
        SpringApplication.run(new Class<?>[] {ChallengeServiceApplication.class, MyTasksClockApplication.class}, args);
    }

    /** Оба экземпляра читают один момент из атомарно заменяемого файла стенда. */
    @Bean
    @Primary
    Clock acceptanceClock() {
        Path timeFile = Path.of(System.getenv("MY_TASKS_TEST_TIME"));
        InstantSource source = () -> {
            try {
                return Instant.parse(Files.readString(timeFile).trim());
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        };
        return source.withZone(ZoneOffset.UTC);
    }
}
