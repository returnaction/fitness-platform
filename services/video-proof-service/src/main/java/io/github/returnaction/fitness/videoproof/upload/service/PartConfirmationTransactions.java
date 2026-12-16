package io.github.returnaction.fitness.videoproof.upload.service;

import io.github.returnaction.fitness.videoproof.capture.exception.CaptureException;
import io.github.returnaction.fitness.videoproof.capture.repository.projection.AttemptRow;
import io.github.returnaction.fitness.videoproof.capture.service.CaptureAccess;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingJobCreation;
import io.github.returnaction.fitness.videoproof.review.repository.ReviewOutboxRepository;
import io.github.returnaction.fitness.videoproof.upload.configuration.UploadRecoveryProperties;
import io.github.returnaction.fitness.videoproof.upload.dto.ConfirmPartsResponse;
import io.github.returnaction.fitness.videoproof.upload.dto.ConfirmPartsResponse.Result;
import io.github.returnaction.fitness.videoproof.upload.repository.ConfirmationRepository;
import io.github.returnaction.fitness.videoproof.upload.repository.UploadUrlRepository;
import io.github.returnaction.fitness.videoproof.upload.repository.projection.LockedUploadRow;
import io.github.returnaction.fitness.videoproof.upload.repository.projection.PartProgressRow;
import io.github.returnaction.fitness.videoproof.upload.repository.projection.VerificationClaim;
import io.github.returnaction.fitness.videoproof.upload.service.PartVerifier.Status;
import io.github.returnaction.fitness.videoproof.upload.service.PartVerifier.Verification;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Сериализует подтверждения после S3, сохраняя новые версии и оба конечных состояния атомарно. */
@Service
@RequiredArgsConstructor
@Slf4j
public class PartConfirmationTransactions {
    private final ConfirmationRepository confirmationRepo;
    private final UploadUrlRepository uploadUrlRepo;
    private final CaptureAccess captureAccess;
    private final ProcessingJobCreation processingJobCreation;
    private final ReviewOutboxRepository reviewOutboxRepo;
    private final UploadRecoveryProperties uploadRecoveryProperties;
    private final Clock clock;

    /** Фиксирует время подхвата на случай аварии до обращения за версиями в S3. */
    @Transactional
    public List<VerificationClaim> claim() {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        Instant retryAt = now.plus(uploadRecoveryProperties.verificationDelay());
        return confirmationRepo.claim(now, retryAt, uploadRecoveryProperties.verificationBatchSize());
    }

    /** Как при выдаче ссылок, блокируем регистрацию раньше передачи. За время сверки ключ могли отозвать. */
    @Transactional
    public Optional<ConfirmPartsResponse> saveClient(UUID userId, UUID submissionId, UUID attemptId,
                                                      Map<Integer, Verification> checks) {
        AttemptRow device = uploadUrlRepo.lockDevice(userId, submissionId)
            .orElseThrow(() -> new CaptureException("submission_not_found"));
        captureAccess.requireActive(device.getDeviceStatus(), device.getAttestationMode());
        LockedUploadRow submission = confirmationRepo.lockForConfirmation(submissionId, attemptId);
        return save(submissionId, attemptId, submission, checks);
    }

    /** Изменение только расписания другим экземпляром не отменяет доказательство доставки. */
    @Transactional
    public void saveBackground(VerificationClaim claim, Map<Integer, Verification> checks) {
        UUID submissionId = claim.getSubmissionId();
        UUID attemptId = claim.getAttemptId();
        LockedUploadRow submission = confirmationRepo.lockForConfirmation(submissionId, attemptId);
        if (!"VERIFYING".equals(submission.getState()) || submission.getVersion() != claim.getVersion()) {
            return;
        }
        Optional<ConfirmPartsResponse> result = save(submissionId, attemptId, submission, checks);
        if (result.isPresent() && "VERIFYING".equals(result.get().status())
                && checks.values().stream().noneMatch(check -> check.status() == Status.CONFIRMED)) {
            postpone(claim);
        }
    }

    /** Увеличивает паузу с длительностью ожидания с последнего прогресса без нового счётчика в БД. */
    private void postpone(VerificationClaim claim) {
        Instant now = clock.instant();
        Duration base = uploadRecoveryProperties.verificationDelay();
        Duration elapsed = Duration.between(claim.getUpdatedAt(), now);
        Duration delay = elapsed.isNegative() ? base : base.plus(elapsed);
        Duration maximum = uploadRecoveryProperties.maxRetryDelay();
        Instant retryAt = now.plus(delay.compareTo(maximum) > 0 ? maximum : delay);
        if (confirmationRepo.postpone(claim.getSubmissionId(), claim.getVersion(),
                claim.getNextVerificationAt(), retryAt) == 1) {
            log.info("Ожидается доказательство доставки submission_id={} retry_at={}", claim.getSubmissionId(), retryAt);
        }
    }

    /** Всегда пересчитывает прогресс по актуальной версии, даже когда конкурент принял часть во время проверки. */
    private Optional<ConfirmPartsResponse> save(UUID submissionId, UUID attemptId, LockedUploadRow submission,
                                                Map<Integer, Verification> checks) {
        if ("FAILED".equals(submission.getState())) {
            return Optional.empty();
        }
        List<PartProgressRow> parts = confirmationRepo.progress(submissionId, attemptId);
        Set<Integer> confirmed = new HashSet<>();
        for (PartProgressRow part : parts) {
            if (part.isConfirmed()) {
                confirmed.add(part.getPartNumber());
            }
        }
        int previousCount = confirmed.size();
        Instant now = clock.instant();
        String failure = null;
        List<Result> results = new ArrayList<>();
        for (Map.Entry<Integer, Verification> entry : checks.entrySet()) {
            int number = entry.getKey();
            Verification check = entry.getValue();
            Status status = confirmed.contains(number) ? Status.CONFIRMED : check.status();
            if (status == Status.CONFIRMED && confirmed.add(number)) {
                requireOne(confirmationRepo.insert(submissionId, attemptId, number, check.bucket(), check.objectKey(),
                    check.objectVersion(), check.completedFrom(), check.completedTo(), now));
            } else if (status == Status.LATE) {
                failure = "UPLOAD_DEADLINE_PASSED";
            } else if (status == Status.INTEGRITY_FAILURE && failure == null) {
                failure = "INTEGRITY_CHECK_FAILED";
            }
            results.add(new Result(number, status.name()));
        }
        String state = outcome(failure, confirmed.size() == parts.size(), now, submission.getUploadDeadlineAt());
        if (confirmed.size() != previousCount || !state.equals(submission.getState())) {
            requireOne(confirmationRepo.updateSubmission(submissionId, submission.getVersion(), state, failure, now));
            if (failure != null) {
                requireOne(confirmationRepo.finishAttempt(attemptId, "FAILED", failure, now));
                if ("UPLOAD_DEADLINE_PASSED".equals(failure)) {
                    requireOne(reviewOutboxRepo.insertFailure(submissionId));
                }
            } else if ("UPLOADED".equals(state)) {
                requireOne(confirmationRepo.finishAttempt(attemptId, "COMPLETED", null, now));
                processingJobCreation.create(submissionId);
            }
        }
        if (failure != null) {
            return Optional.empty();
        }
        long totalBytes = parts.stream().mapToLong(PartProgressRow::getSizeBytes).sum();
        long confirmedBytes = parts.stream().filter(part -> confirmed.contains(part.getPartNumber()))
            .mapToLong(PartProgressRow::getSizeBytes).sum();
        return Optional.of(new ConfirmPartsResponse(state, parts.size(), confirmed.size(), totalBytes, confirmedBytes, results));
    }

    /** Само истечение срока не доказывает, что хотя бы одна часть опоздала. */
    private static String outcome(String failure, boolean complete, Instant now, Instant deadline) {
        if (failure != null) {
            return "FAILED";
        }
        if (complete) {
            return "UPLOADED";
        }
        return now.isBefore(deadline) ? "UPLOADING" : "VERIFYING";
    }

    private static void requireOne(int count) {
        if (count != 1) {
            throw new DataIntegrityViolationException("Не зафиксирован результат подтверждения частей");
        }
    }
}
