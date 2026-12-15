package io.github.returnaction.fitness.videoproof.capture.service;

import io.github.returnaction.fitness.videoproof.capture.dto.CaptureManifest;
import io.github.returnaction.fitness.videoproof.capture.dto.FinishCaptureRequest;
import io.github.returnaction.fitness.videoproof.capture.dto.FinishCaptureResponse;
import io.github.returnaction.fitness.videoproof.capture.entity.CaptureAttemptState;
import io.github.returnaction.fitness.videoproof.capture.exception.CaptureException;
import io.github.returnaction.fitness.videoproof.capture.repository.VideoCaptureAttemptRepository;
import io.github.returnaction.fitness.videoproof.capture.repository.projection.AttemptRow;
import io.github.returnaction.fitness.videoproof.capture.repository.projection.FinishReplayRow;
import io.github.returnaction.fitness.videoproof.submission.service.AuthorizationResult;
import io.github.returnaction.fitness.videoproof.submission.service.ProofUploadAuthorizationService;
import io.github.returnaction.fitness.videoproof.submission.service.SealedAttempt;
import io.github.returnaction.fitness.videoproof.upload.configuration.UploadProperties;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/** Запрашивает разрешение только после первого успешного commit SEALED. */
@Service
@RequiredArgsConstructor
public class CaptureFinishService {
    private final CaptureAccess access;
    private final CaptureFinishTransactions captureFinishTransactions;
    private final VideoCaptureAttemptRepository videoCaptureAttemptRepo;
    private final ProofUploadAuthorizationService proofUploadAuthorizationService;
    private final UploadProperties uploadProperties;
    private final ObjectMapper json;
    private final Clock clock;

    /** Проверяет подпись и при повторе. Для уже сохранённого манифеста сроки съёмки не применяются. */
    public FinishCaptureResponse finish(UUID userId, UUID attemptId, UUID key, FinishCaptureRequest request,
                                        Long deadlineMillis) {
        AttemptRow verified = access.verifyFinish(userId, attemptId, request);
        AuthorizationResult result = resolve(userId, verified, key, request, deadlineMillis);
        if (result.state() == CaptureAttemptState.SEALED) {
            return new FinishCaptureResponse.Pending(attemptId, result.state(), clock.instant());
        }
        if (result.state() == CaptureAttemptState.FAILED && result.submissionId() == null) {
            throw new CaptureException("proof_upload_denied");
        }
        CaptureManifest manifest = request.manifest();
        return new FinishCaptureResponse.Submission(attemptId, result.state(), result.submissionId(),
            result.submissionStatus(), result.uploadStartedAt(), result.uploadDeadlineAt(),
            uploadProperties.maxPartsPerRequest(), manifest.parts().size(), manifest.totalBytes(), clock.instant());
    }

    /** После отката из-за UNIQUE отдельно ищет результат по ключу этого игрока. */
    private AuthorizationResult resolve(UUID userId, AttemptRow verified, UUID key, FinishCaptureRequest request,
                                        Long deadlineMillis) {
        if (verified.getSealedAt() == null) {
            Optional<SealedAttempt> created;
            try {
                created = captureFinishTransactions.seal(userId, verified, key, request);
            } catch (DataIntegrityViolationException conflict) {
                FinishReplayRow row = videoCaptureAttemptRepo.findFinish(userId, key).orElseThrow(() -> conflict);
                return replay(userId, request.manifest(), row);
            }
            if (created.isPresent()) {
                return proofUploadAuthorizationService.authorize(created.get(), deadlineMillis);
            }
        }
        FinishReplayRow row = videoCaptureAttemptRepo.findFinish(userId, key)
            .orElseThrow(() -> new CaptureException("idempotency_conflict"));
        return replay(userId, request.manifest(), row);
    }

    /** Сравнивает состав, поскольку повторная подпись ECDSA тех же данных может отличаться. */
    private AuthorizationResult replay(UUID userId, CaptureManifest manifest, FinishReplayRow row) {
        if (!row.getAttemptId().equals(manifest.attemptId())
            || !json.readValue(row.getSignedManifest(), FinishCaptureRequest.class).manifest().equals(manifest)) {
            throw new CaptureException("idempotency_conflict");
        }
        SealedAttempt attempt = new SealedAttempt(row.getAttemptId(), userId, row.getChallengeId(), row.getTaskId(),
            row.getTaskDeadlineAt(), row.getPendingSubmissionId(), row.getBeginOperationId(), row.getVersion());
        return proofUploadAuthorizationService.current(attempt);
    }
}
