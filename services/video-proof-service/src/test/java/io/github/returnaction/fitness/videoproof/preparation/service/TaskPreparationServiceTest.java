package io.github.returnaction.fitness.videoproof.preparation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.returnaction.fitness.videoproof.preparation.client.ChallengeAccessClient;
import io.github.returnaction.fitness.videoproof.preparation.dto.NextAction;
import io.github.returnaction.fitness.videoproof.preparation.dto.TaskPreparationResponse;
import io.github.returnaction.fitness.videoproof.preparation.repository.TaskPreparationRepository;
import io.github.returnaction.fitness.videoproof.preparation.repository.projection.TaskPreparationRow;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Проверяет точность сравнения сроков и ограничение длительности независимо от HTTP и БД. */
class TaskPreparationServiceTest {

    private final TaskPreparationRepository taskPreparationRepo = mock(TaskPreparationRepository.class);
    private final ChallengeAccessClient challengeAccessClient = mock(ChallengeAccessClient.class);

    @ParameterizedTest
    @CsvSource({"-1,RESUME_UPLOAD", "0,VERIFYING", "1,VERIFYING"})
    void comparesFullClockPrecisionWithStoredDeadline(long nanos, NextAction expected) {
        UUID player = UUID.randomUUID();
        UUID task = UUID.randomUUID();
        Instant uploadEnd = Instant.parse("2026-12-13T17:05:00.123456Z");
        Instant now = uploadEnd.plusNanos(nanos);
        TaskPreparationRow attempt = mock(TaskPreparationRow.class);
        when(attempt.getAttemptId()).thenReturn(UUID.randomUUID());
        when(attempt.getState()).thenReturn("UPLOADING");
        when(attempt.getTaskDeadlineAt()).thenReturn(uploadEnd.minusSeconds(3600));
        when(attempt.getUploadDeadlineAt()).thenReturn(uploadEnd);
        when(taskPreparationRepo.findBlockingAttempt(player, task)).thenReturn(Optional.of(attempt));
        TaskPreparationService service = new TaskPreparationService(
            taskPreparationRepo,
            challengeAccessClient,
            Clock.fixed(now, ZoneOffset.UTC),
            600
        );

        TaskPreparationResponse response = service.getTaskPreparation(player, task, null);

        assertThat(response.nextAction()).isEqualTo(expected);
        assertThat(response.serverTime()).isEqualTo(now);
        verifyNoInteractions(challengeAccessClient);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void rejectsNonPositiveDurationBeforeServingRequests(int duration) {
        assertThatIllegalArgumentException().isThrownBy(() -> new TaskPreparationService(
            taskPreparationRepo,
            challengeAccessClient,
            Clock.systemUTC(),
            duration
        ));
    }
}
