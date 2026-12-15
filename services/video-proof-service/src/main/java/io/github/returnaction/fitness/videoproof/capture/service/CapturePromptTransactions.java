package io.github.returnaction.fitness.videoproof.capture.service;

import io.github.returnaction.fitness.videoproof.capture.dto.CapturePromptResponse;
import io.github.returnaction.fitness.videoproof.capture.dto.CaptureSettings;
import io.github.returnaction.fitness.videoproof.capture.dto.CompletePromptResponse;
import io.github.returnaction.fitness.videoproof.capture.dto.FinalPromptResponse;
import io.github.returnaction.fitness.videoproof.capture.entity.CaptureAction;
import io.github.returnaction.fitness.videoproof.capture.entity.CaptureAttemptState;
import io.github.returnaction.fitness.videoproof.capture.entity.CapturePromptPhase;
import io.github.returnaction.fitness.videoproof.capture.exception.CaptureException;
import io.github.returnaction.fitness.videoproof.capture.repository.CaptureCommitmentRepository;
import io.github.returnaction.fitness.videoproof.capture.repository.CapturePromptRepository;
import io.github.returnaction.fitness.videoproof.capture.repository.projection.AttemptRow;
import io.github.returnaction.fitness.videoproof.capture.repository.projection.PromptRow;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Сериализует подтверждение INITIAL и выдачу FINAL без изменения времени активности. */
@Service
@RequiredArgsConstructor
public class CapturePromptTransactions {
    private final CaptureAccess access;
    private final CapturePromptRepository prompts;
    private final CaptureCommitmentRepository captureCommitmentRepo;
    private final CaptureActionProvider captureActionProvider;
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
            CaptureAttemptTransactions.requireState(row.getState(), CaptureAttemptState.CAPTURING);
            checkDeadline(row, json.readValue(row.getSettings(), CaptureSettings.class), now);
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

    /** Повтор читает сохранённый FINAL даже после закрытия, не продлевая его срок и не меняя состояние. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FinalPromptResponse issueFinal(UUID userId, AttemptRow verified) {
        AttemptRow row = access.lockVerified(userId, verified);
        UUID attemptId = row.getAttemptId();
        List<PromptRow> phases = prompts.findPhases(attemptId);
        for (PromptRow phase : phases) {
            if (phase.getPhase() == CapturePromptPhase.FINAL) {
                CapturePromptResponse prompt = new CapturePromptResponse(
                    phase.getPromptId(), phase.getPhase(), phase.getAction(), phase.getIssuedAt());
                return new FinalPromptResponse(attemptId, row.getState(), clock.instant(), prompt);
            }
        }

        if (row.getState() != CaptureAttemptState.CAPTURING) {
            throw new CaptureException("invalid_capture_state");
        }
        PromptRow initial = phases.stream()
            .filter(phase -> phase.getPhase() == CapturePromptPhase.INITIAL && phase.getCompletedAt() != null)
            .findFirst().orElseThrow(() -> new CaptureException("initial_prompt_not_completed"));
        CaptureSettings settings = json.readValue(row.getSettings(), CaptureSettings.class);
        Optional<Instant> receivedAt = captureCommitmentRepo.lastMediaReceivedAt(attemptId);
        Instant now = clock.instant();
        checkDeadline(row, settings, now);
        if (receivedAt.isEmpty() || now.isAfter(receivedAt.get().plusSeconds(settings.maxCommitmentAgeSeconds()))) {
            throw new CaptureException("fresh_commitment_required");
        }

        CaptureAction action = captureActionProvider.finalAction(initial.getAction());
        UUID promptId = UUID.randomUUID();
        Instant issuedAt = now.truncatedTo(ChronoUnit.MICROS);
        prompts.issue(attemptId, promptId, CapturePromptPhase.FINAL.name(), action.name(), issuedAt);
        CapturePromptResponse prompt = new CapturePromptResponse(promptId, CapturePromptPhase.FINAL, action, issuedAt);
        return new FinalPromptResponse(attemptId, row.getState(), now, prompt);
    }

    /** До выдачи FINAL нет технического запаса на завершение. */
    private void checkDeadline(AttemptRow row, CaptureSettings snapshot, Instant now) {
        if (!now.isBefore(row.getTaskDeadlineAt())) {
            throw new CaptureException("task_deadline_passed");
        }
        if (!now.isBefore(row.getStartedAt().plusSeconds(snapshot.maxDurationSeconds()))
            || !now.isBefore(row.getLastActivityAt().plusSeconds(snapshot.networkTimeoutSeconds()))) {
            throw new CaptureException("capture_timeout");
        }
    }
}
