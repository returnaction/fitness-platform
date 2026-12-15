package io.github.returnaction.fitness.videoproof.upload.service;

import io.github.returnaction.fitness.videoproof.capture.exception.CaptureException;
import io.github.returnaction.fitness.videoproof.capture.repository.projection.AttemptRow;
import io.github.returnaction.fitness.videoproof.capture.service.CaptureAccess;
import io.github.returnaction.fitness.videoproof.upload.dto.ConfirmPartsResponse;
import io.github.returnaction.fitness.videoproof.upload.dto.ConfirmPartsResponse.Result;
import io.github.returnaction.fitness.videoproof.upload.repository.ConfirmationRepository;
import io.github.returnaction.fitness.videoproof.upload.repository.UploadUrlRepository;
import io.github.returnaction.fitness.videoproof.upload.repository.projection.LockedUploadRow;
import io.github.returnaction.fitness.videoproof.upload.repository.projection.PartProgressRow;
import io.github.returnaction.fitness.videoproof.upload.service.PartVerifier.Status;
import io.github.returnaction.fitness.videoproof.upload.service.PartVerifier.Verification;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Сериализует подтверждения после S3, сохраняя новые версии и оба конечных состояния атомарно. */
@Service
@RequiredArgsConstructor
public class PartConfirmationTransactions {
    private final ConfirmationRepository confirmationRepo;
    private final UploadUrlRepository uploadUrlRepo;
    private final CaptureAccess captureAccess;
    private final Clock clock;

    /** Как при выдаче ссылок, блокируем регистрацию раньше передачи. За время сверки ключ могли отозвать. */
    @Transactional
    public Optional<ConfirmPartsResponse> saveClient(UUID userId, UUID submissionId, UUID attemptId,
                                                      Map<Integer, Verification> checks) {
        AttemptRow device = uploadUrlRepo.lockDevice(userId, submissionId)
            .orElseThrow(() -> new CaptureException("submission_not_found"));
        captureAccess.requireActive(device.getDeviceStatus(), device.getAttestationMode());
        return save(submissionId, attemptId, checks);
    }

    /** Сверка самого сервера не требует действующего клиентского ключа. */
    @Transactional
    public void saveBackground(UUID submissionId, UUID attemptId, Map<Integer, Verification> checks) {
        save(submissionId, attemptId, checks);
    }

    /** Всегда пересчитывает прогресс по актуальной версии, даже когда конкурент принял часть во время проверки. */
    private Optional<ConfirmPartsResponse> save(UUID submissionId, UUID attemptId, Map<Integer, Verification> checks) {
        LockedUploadRow submission = confirmationRepo.lockForConfirmation(submissionId, attemptId);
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
            if (failure != null || "UPLOADED".equals(state)) {
                String attemptState = failure == null ? "COMPLETED" : "FAILED";
                requireOne(confirmationRepo.finishAttempt(attemptId, attemptState, failure, now));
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
