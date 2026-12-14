package io.github.returnaction.fitness.videoproof.capture.service;

import io.github.returnaction.fitness.videoproof.capture.dto.CaptureSettings;
import io.github.returnaction.fitness.videoproof.capture.dto.CompletePromptResponse;
import io.github.returnaction.fitness.videoproof.capture.entity.CaptureAttemptState;
import io.github.returnaction.fitness.videoproof.capture.entity.CapturePromptPhase;
import io.github.returnaction.fitness.videoproof.capture.exception.CaptureException;
import io.github.returnaction.fitness.videoproof.capture.repository.CapturePromptRepository;
import io.github.returnaction.fitness.videoproof.capture.repository.projection.AttemptRow;
import io.github.returnaction.fitness.videoproof.capture.repository.projection.PromptRow;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Фиксирует только нажатие игрока. Оно не подтверждает доставку частей и не продлевает запись. */
@Service
@RequiredArgsConstructor
public class CapturePromptTransactions {
    private final CaptureAccess access;
    private final CapturePromptRepository prompts;
    private final ObjectMapper json;
    private final Clock clock;

    /** Ранее принятое подтверждение доступно и после закрытия попытки. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CompletePromptResponse complete(UUID userId, AttemptRow verified, UUID promptId) {
        AttemptRow row = access.lockVerified(userId, verified);
        UUID attemptId = row.getAttemptId();
        PromptRow prompt = findInitial(attemptId, promptId);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        Instant completedAt = prompt.getCompletedAt();
        if (completedAt == null) {
            checkDeadline(row, now);
            completedAt = prompts.complete(attemptId, promptId, now) == 1
                ? now : findInitial(attemptId, promptId).getCompletedAt();
            if (completedAt == null) {
                throw new CaptureException("invalid_capture_state");
            }
        }
        return new CompletePromptResponse(attemptId, promptId, CapturePromptPhase.INITIAL, completedAt, now);
    }

    private PromptRow findInitial(UUID attemptId, UUID promptId) {
        PromptRow prompt = prompts.findPrompt(attemptId, promptId)
            .orElseThrow(() -> new CaptureException("capture_prompt_not_found"));
        if (prompt.getPhase() != CapturePromptPhase.INITIAL) {
            throw new CaptureException("invalid_prompt_phase");
        }
        return prompt;
    }

    private void checkDeadline(AttemptRow row, Instant now) {
        CaptureAttemptTransactions.requireState(row.getState(), CaptureAttemptState.CAPTURING);
        if (!now.isBefore(row.getTaskDeadlineAt())) {
            throw new CaptureException("task_deadline_passed");
        }
        CaptureSettings snapshot = json.readValue(row.getSettings(), CaptureSettings.class);
        if (!now.isBefore(row.getStartedAt().plusSeconds(snapshot.maxDurationSeconds()))
            || !now.isBefore(row.getLastActivityAt().plusSeconds(snapshot.networkTimeoutSeconds()))) {
            throw new CaptureException("capture_timeout");
        }
    }
}
