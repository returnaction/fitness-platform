package io.github.returnaction.fitness.videoproof.capture.service;

import io.github.returnaction.fitness.videoproof.capture.dto.CaptureManifest;
import io.github.returnaction.fitness.videoproof.capture.dto.CaptureSettings;
import io.github.returnaction.fitness.videoproof.capture.dto.FinishCaptureRequest;
import io.github.returnaction.fitness.videoproof.capture.exception.CaptureException;
import io.github.returnaction.fitness.videoproof.capture.repository.CaptureCommitmentRepository;
import io.github.returnaction.fitness.videoproof.capture.repository.CapturePromptRepository;
import io.github.returnaction.fitness.videoproof.capture.repository.VideoCaptureAttemptRepository;
import io.github.returnaction.fitness.videoproof.capture.repository.VideoCaptureAttemptRepository.FinishLock;
import io.github.returnaction.fitness.videoproof.capture.repository.projection.AttemptRow;
import io.github.returnaction.fitness.videoproof.submission.configuration.AuthorizationRecoveryProperties;
import io.github.returnaction.fitness.videoproof.submission.service.SealedAttempt;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Подтверждает FINAL и сохраняет неизменяемую команду Challenge в одной транзакции. */
@Service
@RequiredArgsConstructor
public class CaptureFinishTransactions {
    private final CaptureAccess access;
    private final VideoCaptureAttemptRepository videoCaptureAttemptRepo;
    private final CapturePromptRepository capturePromptRepo;
    private final CaptureCommitmentRepository captureCommitmentRepo;
    private final CaptureManifestValidator captureManifestValidator;
    private final AuthorizationRecoveryProperties authorizationRecoveryProperties;
    private final ObjectMapper json;
    private final Clock clock;

    /** Пустой результат означает, что во время проверки подписи другая команда уже завершила запись. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Optional<SealedAttempt> seal(UUID userId, AttemptRow verified, UUID key, FinishCaptureRequest request) {
        FinishLock row = videoCaptureAttemptRepo.lockForFinish(userId, verified.getAttemptId(), key)
            .orElseThrow(() -> new CaptureException("capture_attempt_not_found"));
        access.requireSameDevice(row, verified);
        if (row.isKeyConflict()) {
            throw new CaptureException("idempotency_conflict");
        }
        if (row.getSealedAt() != null) {
            return Optional.empty();
        }

        UUID id = row.getAttemptId();
        CaptureManifest manifest = request.manifest();
        captureManifestValidator.validatePrompts(manifest, capturePromptRepo.findPhases(id));
        CaptureSettings settings = json.readValue(row.getSettings(), CaptureSettings.class);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        CaptureAttemptTransactions.checkCapture(row, settings, true, now);
        captureManifestValidator.validateParts(manifest, captureCommitmentRepo.findParts(id), settings.maxDurationSeconds());

        UUID submissionId = UUID.randomUUID();
        UUID beginId = UUID.randomUUID();
        Instant retryAt = now.plus(authorizationRecoveryProperties.fixedDelay());
        if (capturePromptRepo.completeFinal(id, manifest.finalPromptId(), now) != 1
            || videoCaptureAttemptRepo.seal(id, key, json.writeValueAsBytes(request), submissionId, beginId,
                retryAt, now) != 1) {
            throw new DataRetrievalFailureException("Capture finish was not persisted");
        }
        return Optional.of(new SealedAttempt(id, userId, row.getChallengeId(), row.getTaskId(),
            row.getTaskDeadlineAt(), submissionId, beginId, row.getVersion() + 1));
    }
}
