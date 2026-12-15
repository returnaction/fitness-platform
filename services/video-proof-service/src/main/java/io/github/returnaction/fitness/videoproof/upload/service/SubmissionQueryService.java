package io.github.returnaction.fitness.videoproof.upload.service;

import io.github.returnaction.fitness.videoproof.capture.exception.CaptureException;
import io.github.returnaction.fitness.videoproof.capture.service.CaptureAccess;
import io.github.returnaction.fitness.videoproof.upload.configuration.UploadProperties;
import io.github.returnaction.fitness.videoproof.upload.dto.SubmissionResponse;
import io.github.returnaction.fitness.videoproof.upload.repository.ConfirmationRepository;
import io.github.returnaction.fitness.videoproof.upload.repository.projection.SubmissionPartRow;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Восстанавливает прогресс владельца из PostgreSQL без обращения в хранилище. */
@Service
@RequiredArgsConstructor
public class SubmissionQueryService {
    private final ConfirmationRepository confirmationRepo;
    private final CaptureAccess captureAccess;
    private final UploadProperties uploadProperties;
    private final Clock clock;

    /** Подпись чтения проверяется по исходному ключу даже после отзыва регистрации. */
    @Transactional(readOnly = true)
    public SubmissionResponse read(UUID userId, UUID submissionId, UUID deviceId, String signature) {
        List<SubmissionPartRow> rows = confirmationRepo.readProgress(userId, submissionId);
        if (rows.isEmpty()) {
            throw new CaptureException("submission_not_found");
        }
        SubmissionPartRow submission = rows.getFirst();
        captureAccess.verifyRequest(submission, deviceId, signature, 14, submissionId, new byte[0]);
        List<Integer> confirmed = new ArrayList<>();
        List<Integer> pending = new ArrayList<>();
        long totalBytes = 0;
        long confirmedBytes = 0;
        for (SubmissionPartRow part : rows) {
            totalBytes += part.getSizeBytes();
            if (part.isConfirmed()) {
                confirmed.add(part.getPartNumber());
                confirmedBytes += part.getSizeBytes();
            } else {
                pending.add(part.getPartNumber());
            }
        }
        return new SubmissionResponse(
            submissionId,
            submission.getSubmissionState(),
            clock.instant(),
            submission.getUploadDeadlineAt(),
            uploadProperties.maxPartsPerRequest(),
            rows.size(),
            confirmed.size(),
            confirmed,
            pending,
            totalBytes,
            confirmedBytes,
            submission.getFailureCode()
        );
    }
}
