package io.github.returnaction.fitness.videoproof.submission.service;

import static io.github.returnaction.fitness.videoproof.capture.entity.CaptureAttemptState.FAILED;
import static io.github.returnaction.fitness.videoproof.capture.entity.CaptureAttemptState.SEALED;
import static io.github.returnaction.fitness.videoproof.capture.entity.CaptureAttemptState.UPLOAD_STARTED;

import io.github.returnaction.fitness.videoproof.submission.configuration.AuthorizationRecoveryProperties;
import io.github.returnaction.fitness.videoproof.submission.repository.VideoSubmissionRepository;
import io.github.returnaction.fitness.videoproof.submission.repository.projection.AuthorizationAttemptRow;
import io.github.returnaction.fitness.videoproof.submission.repository.projection.SubmissionStatusRow;
import io.github.returnaction.fitness.videoproof.submission.service.AuthorizationDecision.Blocked;
import io.github.returnaction.fitness.videoproof.submission.service.AuthorizationDecision.Denied;
import io.github.returnaction.fitness.videoproof.submission.service.AuthorizationDecision.Granted;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Сериализует первичный результат и фоновые повторы по строке попытки. */
@Service
@RequiredArgsConstructor
@Slf4j
public class VideoSubmissionTransactions {
    private final VideoSubmissionRepository videoSubmissionRepo;
    private final AuthorizationRecoveryProperties authorizationRecoveryProperties;
    private final Clock clock;

    /** После ожидания блокировки проверяет актуальность команды, не перезаписывает принятое решение. */
    @Transactional
    public AuthorizationResult apply(SealedAttempt attempt, AuthorizationDecision decision) {
        AuthorizationAttemptRow row = videoSubmissionRepo.lockAttempt(attempt.attemptId());
        if (row.getState() != SEALED || row.getAuthorizationBlockReason() != null || !attempt.equals(row.command())) {
            UUID expectedId = decision instanceof Granted grant ? grant.authorizationId() : null;
            return readResult(attempt, expectedId);
        }
        Instant now = clock.instant();
        return switch (decision) {
            case Granted grant -> create(attempt, grant, now);
            case Denied denied -> {
                requireOne(videoSubmissionRepo.deny(attempt.attemptId(), attempt.version(), denied.failureCode(), now));
                yield new AuthorizationResult(FAILED, null, null, null, null);
            }
            case Blocked blocked -> {
                requireOne(videoSubmissionRepo.block(attempt.attemptId(), attempt.version(), blocked.reason(), now));
                log.warn("Приостановлено восстановление разрешения operation_id={} code={}",
                    attempt.beginOperationId(), blocked.reason());
                yield new AuthorizationResult(SEALED, null, null, null, null);
            }
        };
    }

    /** При восстановлении после срока сразу запрещает PUT. Обе записи откатываются вместе. */
    private AuthorizationResult create(SealedAttempt attempt, Granted grant, Instant now) {
        String status = now.isBefore(grant.deadlineAt()) ? "UPLOADING" : "VERIFYING";
        requireOne(videoSubmissionRepo.insert(
            attempt.pendingSubmissionId(),
            attempt.attemptId(),
            grant.authorizationId(),
            attempt.userId(),
            attempt.challengeId(),
            grant.participantId(),
            attempt.taskId(),
            grant.snapshot(),
            status,
            attempt.taskDeadlineAt(),
            grant.startedAt(),
            grant.deadlineAt(),
            now
        ));
        requireOne(videoSubmissionRepo.startUpload(attempt.attemptId(), attempt.version(), now));
        return new AuthorizationResult(UPLOAD_STARTED, attempt.pendingSubmissionId(), status,
            grant.startedAt(), grant.deadlineAt());
    }

    /** При нулевом UPDATE запрещает commit неполного перехода. */
    private static void requireOne(int count) {
        if (count != 1) {
            throw new DataIntegrityViolationException("Не сохранён результат разрешения передачи");
        }
    }

    /** Чтение при повторе finish или в новой транзакции после неопределённого commit. */
    @Transactional(readOnly = true)
    public AuthorizationResult current(SealedAttempt attempt, UUID expectedAuthorizationId) {
        return readResult(attempt, expectedAuthorizationId);
    }

    /** Сравнивает собственную передачу с исходной командой и полученным разрешением, если оно было. */
    private AuthorizationResult readResult(SealedAttempt attempt, UUID expectedAuthorizationId) {
        SubmissionStatusRow row = videoSubmissionRepo.current(attempt.attemptId(), attempt.userId(),
                attempt.pendingSubmissionId(), attempt.beginOperationId())
            .orElseThrow(() -> new DataRetrievalFailureException("Не найдена зафиксированная попытка"));
        if (row.getSubmissionId() != null && (!attempt.pendingSubmissionId().equals(row.getSubmissionId())
                || expectedAuthorizationId != null && !expectedAuthorizationId.equals(row.getAuthorizationId()))) {
            throw new DataIntegrityViolationException("Передача не соответствует разрешению");
        }
        return new AuthorizationResult(row.getState(), row.getSubmissionId(), row.getSubmissionStatus(),
            row.getUploadStartedAt(), row.getUploadDeadlineAt());
    }

    /** Откладывает повтор выбранных команд на время последовательной обработки партии с запасом. */
    @Transactional
    public List<SealedAttempt> claim(long rpcTimeoutSeconds) {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        int limit = authorizationRecoveryProperties.batchSize();
        Instant retryAt = now.plusSeconds(Math.multiplyExact(rpcTimeoutSeconds, limit))
            .plus(authorizationRecoveryProperties.fixedDelay());
        return videoSubmissionRepo.claim(now, retryAt, limit).stream().map(AuthorizationAttemptRow::command).toList();
    }

    /** Возобновляет повторы одной разобранной операции без изменения её ключей и срока. */
    @Transactional
    public boolean unblock(UUID attemptId, String expectedReason) {
        return videoSubmissionRepo.unblock(attemptId, expectedReason, clock.instant()) == 1;
    }
}
