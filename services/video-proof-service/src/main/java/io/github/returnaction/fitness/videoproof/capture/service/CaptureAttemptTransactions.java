package io.github.returnaction.fitness.videoproof.capture.service;

import static io.github.returnaction.fitness.videoproof.capture.entity.CaptureAttemptState.ABORTED;
import static io.github.returnaction.fitness.videoproof.capture.entity.CaptureAttemptState.AUTHORIZED;
import static io.github.returnaction.fitness.videoproof.capture.entity.CaptureAttemptState.CAPTURING;
import static io.github.returnaction.fitness.videoproof.capture.entity.CaptureAttemptState.FAILED;

import io.github.returnaction.fitness.videoproof.capture.dto.AbortCaptureRequest.Reason;
import io.github.returnaction.fitness.videoproof.capture.dto.AbortCaptureResponse;
import io.github.returnaction.fitness.videoproof.capture.dto.CapturePromptResponse;
import io.github.returnaction.fitness.videoproof.capture.dto.CaptureSettings;
import io.github.returnaction.fitness.videoproof.capture.dto.CreateCaptureAttemptRequest;
import io.github.returnaction.fitness.videoproof.capture.dto.CreateCaptureAttemptResponse;
import io.github.returnaction.fitness.videoproof.capture.dto.StartCaptureResponse;
import io.github.returnaction.fitness.videoproof.capture.entity.CaptureAction;
import io.github.returnaction.fitness.videoproof.capture.entity.CaptureAttemptState;
import io.github.returnaction.fitness.videoproof.capture.entity.CapturePromptPhase;
import io.github.returnaction.fitness.videoproof.capture.exception.CaptureException;
import io.github.returnaction.fitness.videoproof.capture.repository.CapturePromptRepository;
import io.github.returnaction.fitness.videoproof.capture.repository.VideoCaptureAttemptRepository;
import io.github.returnaction.fitness.videoproof.capture.repository.projection.AttemptRow;
import io.github.returnaction.fitness.videoproof.capture.repository.projection.PromptRow;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Сериализует создание по игроку и заданию, последующие команды по попытке и устройству. */
@Service
@RequiredArgsConstructor
public class CaptureAttemptTransactions {
    private final VideoCaptureAttemptRepository attempts;
    private final CapturePromptRepository prompts;
    private final CaptureAccess access;
    private final CaptureActionProvider actions;
    private final CaptureSettings settings;
    private final ObjectMapper json;
    private final Clock clock;

    /** После внешнего допуска проверяет состояние, которое могло измениться во время RPC. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CaptureAttemptResult create(UUID userId, UUID key, CreateCaptureAttemptRequest request,
                                       UUID challengeId, Instant deadline) {
        attempts.lockTask(userId, request.taskId());
        AttemptRow row = lockForCreation(userId, key, request);
        if (key.equals(row.getOperationId())) {
            return replay(request, row);
        }
        rejectBlocked(row);
        Instant now = clock.instant();
        if (!now.isBefore(deadline)) {
            throw new CaptureException("task_deadline_passed");
        }
        if (now.plusSeconds(60).isAfter(deadline)) {
            throw new CaptureException("insufficient_time_to_start");
        }
        Instant createdAt = now.truncatedTo(ChronoUnit.MICROS);
        UUID id = UUID.randomUUID();
        attempts.authorize(id, userId, challengeId, request.taskId(), request.deviceId(), key,
            settings.maxDurationSeconds(), settings.fragmentDurationSeconds(), json.writeValueAsString(settings),
            deadline, createdAt);
        return new CaptureAttemptResult(new CreateCaptureAttemptResponse(id, AUTHORIZED, deadline, createdAt,
            startDeadline(createdAt, deadline, settings), settings), true);
    }

    /** Новая транзакция после отката. Неизвестное нарушение целостности не маскируем под повтор. */
    @Transactional
    public CaptureAttemptResult recover(UUID userId, UUID key, CreateCaptureAttemptRequest request,
                                        DataIntegrityViolationException failure) {
        AttemptRow row = lockForCreation(userId, key, request);
        if (key.equals(row.getOperationId())) {
            return replay(request, row);
        }
        rejectBlocked(row);
        throw failure;
    }

    private AttemptRow lockForCreation(UUID userId, UUID key, CreateCaptureAttemptRequest request) {
        return attempts.lockForCreation(userId, request.taskId(), request.deviceId(), key)
            .orElseThrow(() -> new CaptureException("device_not_found"));
    }

    private void rejectBlocked(AttemptRow row) {
        access.requireActive(row.getDeviceStatus(), row.getAttestationMode());
        if (row.getSealedAt() != null) {
            throw new CaptureException("submission_already_exists");
        }
        if (row.getAttemptId() != null) {
            throw new CaptureException("capture_already_active");
        }
    }

    CaptureAttemptResult replay(CreateCaptureAttemptRequest request, AttemptRow row) {
        if (!request.taskId().equals(row.getTaskId()) || !request.deviceId().equals(row.getDeviceId())) {
            throw new CaptureException("idempotency_conflict");
        }
        access.requireActive(row.getDeviceStatus(), row.getAttestationMode());
        CaptureSettings snapshot = json.readValue(row.getSettings(), CaptureSettings.class);
        return new CaptureAttemptResult(new CreateCaptureAttemptResponse(row.getAttemptId(), row.getState(),
            row.getTaskDeadlineAt(), clock.instant(), startDeadline(row.getCreatedAt(), row.getTaskDeadlineAt(), snapshot),
            snapshot), false);
    }

    private Instant startDeadline(Instant createdAt, Instant deadline, CaptureSettings snapshot) {
        Instant launchLimit = createdAt.plusSeconds(snapshot.cameraStartTimeoutSeconds());
        return deadline.isBefore(launchLimit) ? deadline : launchLimit;
    }

    /** Пустой результат означает истечение допуска. Ответ об ошибке отдаём только после фиксации FAILED. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Optional<StartCaptureResponse> start(UUID userId, AttemptRow verified) {
        AttemptRow row = access.lockVerified(userId, verified);
        UUID id = row.getAttemptId();
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (row.getState() == CAPTURING) {
            PromptRow prompt = prompts.initial(id)
                .orElseThrow(() -> new DataRetrievalFailureException("Missing initial prompt"));
            return Optional.of(new StartCaptureResponse(id, CAPTURING, row.getStartedAt(), now,
                new CapturePromptResponse(prompt.getPromptId(), prompt.getPhase(), prompt.getAction(), prompt.getIssuedAt())));
        }
        requireState(row.getState(), AUTHORIZED);
        CaptureSettings snapshot = json.readValue(row.getSettings(), CaptureSettings.class);
        if (!now.isBefore(startDeadline(row.getCreatedAt(), row.getTaskDeadlineAt(), snapshot))) {
            interrupt(row, Reason.CAMERA_START_FAILED, now);
            return Optional.empty();
        }
        CaptureAction action = actions.initialAction();
        UUID promptId = UUID.randomUUID();
        if (attempts.start(id, now) != 1) {
            throw new CaptureException("invalid_capture_state");
        }
        prompts.issue(id, promptId, CapturePromptPhase.INITIAL.name(), action.name(), now);
        return Optional.of(new StartCaptureResponse(id, CAPTURING, now, now,
            new CapturePromptResponse(promptId, CapturePromptPhase.INITIAL, action, now)));
    }

    /** Для описаний и finish запас после выдачи FINAL не продлевает срок задания и таймаут без подтверждений. */
    static void checkCapture(AttemptRow attempt, CaptureSettings settings, boolean finalIssued, Instant now) {
        if (attempt.getState() != CAPTURING) {
            throw new CaptureException("invalid_capture_state");
        }
        if (!now.isBefore(attempt.getTaskDeadlineAt())) {
            throw new CaptureException("task_deadline_passed");
        }
        Instant deadline = attempt.getStartedAt().plusSeconds(settings.maxDurationSeconds());
        if (finalIssued) {
            deadline = deadline.plusSeconds(settings.finishGracePeriodSeconds());
        }
        if (!now.isBefore(deadline)
            || !now.isBefore(attempt.getLastActivityAt().plusSeconds(settings.networkTimeoutSeconds()))) {
            throw new CaptureException("capture_timeout");
        }
    }

    static void requireState(CaptureAttemptState state, CaptureAttemptState required) {
        if (state == ABORTED) {
            throw new CaptureException("capture_attempt_aborted");
        }
        if (state == FAILED) {
            throw new CaptureException("capture_attempt_failed");
        }
        if (state != required) {
            throw new CaptureException("invalid_capture_state");
        }
    }

    /**
     * Повторно проверяет сроки новым SQL под блокировкой. Выдача FINAL могла зафиксироваться
     * после начала отбора и до захвата строки попытки, не изменяя саму строку.
     * Возвращает число действительно закрытых попыток в партии.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public int expireBatch(Instant cutoff, int batchSize) {
        List<UUID> ids = attempts.lockExpired(cutoff, batchSize);
        return ids.isEmpty() ? 0 : attempts.expireLocked(clock.instant().truncatedTo(ChronoUnit.MICROS), ids);
    }

    /** Повтор не меняет исходное время или причину, даже если с тех пор истёк срок задания. */
    @Transactional
    public AbortCaptureResponse abort(UUID userId, AttemptRow verified, Reason reason) {
        AttemptRow row = access.lockVerified(userId, verified);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        return switch (row.getState()) {
            case FAILED -> new AbortCaptureResponse.Failed(row.getAttemptId(), FAILED, row.getFinishedAt(),
                now, row.getFailureCode(), row.getSealedAt());
            case ABORTED -> new AbortCaptureResponse.Aborted(row.getAttemptId(), ABORTED, row.getFinishedAt(), now);
            case AUTHORIZED, CAPTURING -> interrupt(row, reason, now);
            default -> throw new CaptureException("invalid_capture_state");
        };
    }

    private AbortCaptureResponse interrupt(AttemptRow row, Reason reason, Instant now) {
        if (!now.isBefore(row.getTaskDeadlineAt())) {
            reason = Reason.TASK_DEADLINE_PASSED;
        } else if (reason == Reason.TASK_DEADLINE_PASSED) {
            throw new CaptureException("invalid_capture_state");
        }
        UUID id = row.getAttemptId();
        boolean cancelled = reason == Reason.USER_CANCELLED;
        CaptureAttemptState state = cancelled ? ABORTED : FAILED;
        if (attempts.finishInterrupted(id, state.name(), cancelled ? null : reason.name(), now) != 1) {
            throw new CaptureException("invalid_capture_state");
        }
        return cancelled
            ? new AbortCaptureResponse.Aborted(id, ABORTED, now, now)
            : new AbortCaptureResponse.Failed(id, FAILED, now, now, reason.name(), null);
    }
}
