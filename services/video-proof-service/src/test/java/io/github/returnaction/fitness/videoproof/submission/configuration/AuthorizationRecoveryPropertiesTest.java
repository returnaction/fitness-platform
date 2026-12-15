package io.github.returnaction.fitness.videoproof.submission.configuration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import io.github.returnaction.fitness.videoproof.submission.repository.VideoSubmissionRepository;
import io.github.returnaction.fitness.videoproof.submission.scheduler.UploadAuthorizationRecoveryJob;
import io.github.returnaction.fitness.videoproof.submission.service.ProofUploadAuthorizationService;
import io.github.returnaction.fitness.videoproof.submission.service.VideoSubmissionTransactions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;

/** Проверяет настройку реального расписания и размера одной выборки. */
class AuthorizationRecoveryPropertiesTest {
    private static final String PREFIX = "video-proof.challenge.authorization-recovery.";

    @EnableConfigurationProperties(AuthorizationRecoveryProperties.class)
    static class Settings {}

    @EnableScheduling
    @Import({VideoSubmissionTransactions.class, UploadAuthorizationRecoveryJob.class})
    static class Scheduling {}

    private final ApplicationContextRunner context = new ApplicationContextRunner()
        .withUserConfiguration(Settings.class)
        .withPropertyValues(PREFIX + "batch-size=3", PREFIX + "fixed-delay=7s");

    @ParameterizedTest
    @ValueSource(strings = {"batch-size=0", "fixed-delay=0s", "fixed-delay=-1s"})
    void rejectsNonPositiveSettings(String invalid) {
        context.withPropertyValues(PREFIX + invalid)
            .run(started -> assertThat(started.getStartupFailure()).hasRootCauseInstanceOf(BindValidationException.class));
    }

    @Test
    void appliesConfiguredDelayAndReservesEnoughTimeForAllThreeCalls() {
        Instant now = Instant.parse("2026-12-13T16:05:00Z");
        VideoSubmissionRepository videoSubmissionRepo = mock(VideoSubmissionRepository.class);
        context.withUserConfiguration(Scheduling.class)
            .withPropertyValues("video-proof.challenge-grpc.deadline-seconds=2")
            .withBean(Clock.class, () -> Clock.fixed(now, ZoneOffset.UTC))
            .withBean(TaskScheduler.class, () -> mock(TaskScheduler.class))
            .withBean(VideoSubmissionRepository.class, () -> videoSubmissionRepo)
            .withBean(ProofUploadAuthorizationService.class, () -> mock(ProofUploadAuthorizationService.class))
            .run(started -> {
                String method = UploadAuthorizationRecoveryJob.class.getName() + ".recover";
                assertThat(started.getBean(ScheduledTaskHolder.class).getScheduledTasks())
                    .filteredOn(task -> method.equals(task.toString())).singleElement().satisfies(scheduled -> {
                        FixedDelayTask task = (FixedDelayTask) scheduled.getTask();
                        assertThat(task.getIntervalDuration()).isEqualTo(Duration.ofSeconds(7));
                    });
                started.getBean(UploadAuthorizationRecoveryJob.class).recover();
                verify(videoSubmissionRepo).claim(now, now.plusSeconds(13), 3);
            });
    }
}
