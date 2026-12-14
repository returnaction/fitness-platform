package io.github.returnaction.fitness.videoproof.capture.service;

import io.github.returnaction.fitness.videoproof.capture.dto.AbortCaptureRequest;
import io.github.returnaction.fitness.videoproof.capture.dto.AbortCaptureResponse;
import io.github.returnaction.fitness.videoproof.capture.dto.CaptureAttemptStatusResponse;
import io.github.returnaction.fitness.videoproof.capture.dto.CreateCaptureAttemptRequest;
import io.github.returnaction.fitness.videoproof.capture.dto.StartCaptureResponse;
import io.github.returnaction.fitness.videoproof.capture.entity.CaptureAttemptState;
import io.github.returnaction.fitness.videoproof.capture.exception.CaptureException;
import io.github.returnaction.fitness.videoproof.capture.repository.VideoCaptureAttemptRepository;
import io.github.returnaction.fitness.videoproof.capture.repository.projection.AttemptRow;
import io.github.returnaction.fitness.videoproof.capture.repository.projection.AttemptStatusRow;
import io.github.returnaction.fitness.videoproof.device.repository.TrustedCaptureDeviceRepository;
import io.github.returnaction.fitness.videoproof.device.repository.projection.RegisteredDevice;
import io.github.returnaction.fitness.videoproof.preparation.client.ChallengeAccessClient;
import io.github.returnaction.fitness.videoproof.preparation.client.ChallengeUnavailableException;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.CheckTaskAccessResponse;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

/** Координирует допуск и подписанные команды без удержания транзакции во время gRPC и криптографии. */
@Service
@RequiredArgsConstructor
public class CaptureAttemptService {
    private final VideoCaptureAttemptRepository attempts;
    private final TrustedCaptureDeviceRepository devices;
    private final CaptureAccess access;
    private final ChallengeAccessClient challenge;
    private final CaptureAttemptTransactions transactions;
    private final Clock clock;

    /** Повтор читает сохранённые сроки и настройки, даже когда новый допуск уже невозможен. */
    public CaptureAttemptResult create(UUID userId, UUID key, CreateCaptureAttemptRequest request, Long deadlineMillis) {
        Optional<AttemptRow> replay = attempts.replay(userId, key);
        if (replay.isPresent()) {
            return transactions.replay(request, replay.get());
        }
        // После отмены на телефоне потерянный ответ можно только прочитать.
        if (Boolean.TRUE.equals(request.replayOnly())) {
            throw new CaptureException("capture_attempt_not_found");
        }
        RegisteredDevice device = devices.findByIdAndUserId(request.deviceId(), userId)
            .orElseThrow(() -> new CaptureException("device_not_found"));
        access.requireActive(device.getStatus(), device.getAttestationMode());
        CheckTaskAccessResponse decision = challenge.checkTaskAccess(userId, request.taskId(), deadlineMillis);
        switch (decision.getDecision()) {
            case UNAVAILABLE -> throw new CaptureException("task_unavailable");
            case DEADLINE_PASSED -> throw new CaptureException("task_deadline_passed");
            case ALLOWED -> { }
            default -> throw new ChallengeUnavailableException();
        }
        Instant deadline = Instant.ofEpochSecond(decision.getDeadlineAt().getSeconds(), decision.getDeadlineAt().getNanos());
        UUID challengeId = challengeId(decision.getChallengeId());
        try {
            return transactions.create(userId, key, request, challengeId, deadline);
        } catch (DataIntegrityViolationException conflict) {
            // Один ключ с разными заданиями мог пройти через разные advisory-блокировки.
            return transactions.recover(userId, key, request, conflict);
        }
    }

    private UUID challengeId(String value) {
        try {
            UUID id = UUID.fromString(value);
            if (!id.toString().equalsIgnoreCase(value)) {
                throw new ChallengeUnavailableException();
            }
            return id;
        } catch (IllegalArgumentException failure) {
            throw new ChallengeUnavailableException(failure);
        }
    }

    /** Точный срок проверяется под блокировкой независимо от фоновой очистки. */
    public StartCaptureResponse start(UUID userId, UUID attemptId, String signature) {
        AttemptRow verified = access.verifyStart(userId, attemptId, signature);
        return transactions.start(userId, verified).orElseThrow(() -> new CaptureException("capture_start_timeout"));
    }

    /** Сервер применяет первую зафиксированную причину прерывания. */
    public AbortCaptureResponse abort(UUID userId, UUID attemptId, AbortCaptureRequest request) {
        AttemptRow verified = access.verifyAbort(userId, attemptId, request.reason().name(), request.signature());
        return transactions.abort(userId, verified, request.reason());
    }

    /** Одна проекция без продления активности и вызовов зависимостей. */
    public CaptureAttemptStatusResponse status(UUID userId, UUID attemptId, UUID deviceId, String signature) {
        AttemptStatusRow row = attempts.status(userId, attemptId)
            .orElseThrow(() -> new CaptureException("capture_attempt_not_found"));
        access.verifyRead(row, deviceId, signature);
        return new CaptureAttemptStatusResponse(attemptId, row.getTaskId(), row.getState(), row.getTaskDeadlineAt(),
            clock.instant(), row.getStartedAt(), row.getSealedAt(), row.getFinishedAt(), row.getLastAcceptedPartNumber(),
            row.getFailureCode(), row.getState() == CaptureAttemptState.SEALED ? row.getAuthorizationRecoveryBlocked() : null,
            row.getSubmissionId(), row.getSubmissionStatus(), row.getUploadDeadlineAt());
    }
}
