package io.github.returnaction.fitness.videoproof.upload.service;

import io.github.returnaction.fitness.videoproof.capture.exception.CaptureException;
import io.github.returnaction.fitness.videoproof.capture.repository.projection.AttemptRow;
import io.github.returnaction.fitness.videoproof.capture.service.CaptureAccess;
import io.github.returnaction.fitness.videoproof.upload.configuration.UploadProperties;
import io.github.returnaction.fitness.videoproof.upload.dto.UploadUrlsRequest;
import io.github.returnaction.fitness.videoproof.upload.dto.UploadUrlsResponse;
import io.github.returnaction.fitness.videoproof.upload.repository.UploadUrlRepository;
import io.github.returnaction.fitness.videoproof.upload.repository.projection.UploadPartRow;
import io.github.returnaction.fitness.videoproof.upload.repository.projection.UploadSubmissionRow;
import io.github.returnaction.fitness.videoproof.upload.storage.S3UploadSigner;
import io.github.returnaction.fitness.videoproof.upload.storage.SignedUpload;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Разрешает PUT только по проверенному разрешению Challenge и описаниям зафиксированной попытки. */
@Service
@RequiredArgsConstructor
public class UploadUrlService {
    private final UploadUrlRepository repository;
    private final CaptureAccess access;
    private final UploadProperties properties;
    private final S3UploadSigner signer;
    private final Clock clock;

    /** Удерживает регистрацию и передачу до окончания локальной подписи без сетевого вызова S3. */
    @Transactional
    public UploadUrlsResponse issue(UUID userId, UUID submissionId, UUID deviceId, String signature,
                                    byte[] body, UploadUrlsRequest request) {
        List<Integer> numbers = request.partNumbers();
        if (numbers.isEmpty() || numbers.size() > properties.maxPartsPerRequest()) {
            throw new CaptureException("invalid_request");
        }
        AttemptRow attempt = repository.lockDevice(userId, submissionId)
            .orElseThrow(() -> new CaptureException("submission_not_found"));
        access.verifyRequest(attempt, deviceId, signature, 12, submissionId, body);
        access.requireActive(attempt.getDeviceStatus(), attempt.getAttestationMode());

        UUID attemptId = attempt.getAttemptId();
        UploadSubmissionRow submission = repository.lockSubmission(submissionId, attemptId)
            .orElseThrow(() -> new CaptureException("submission_not_found"));
        if (!"UPLOADING".equals(submission.getState())) {
            throw new CaptureException("invalid_submission_state");
        }
        List<UploadPartRow> parts = repository.findParts(submissionId, attemptId, numbers);
        // По первичным ключам обеих таблиц дубли и отсутствующие номера уменьшают размер выборки.
        if (parts.size() != numbers.size()) {
            throw new CaptureException("invalid_request");
        }
        return signPending(submissionId, submission.getUploadDeadlineAt(), parts);
    }

    /** Сверяет время после ожидания блокировок и чтения полного состава партии. */
    private UploadUrlsResponse signPending(UUID submissionId, Instant deadline, List<UploadPartRow> parts) {
        Instant now = clock.instant();
        if (!now.isBefore(deadline)) {
            throw new CaptureException("upload_deadline_passed");
        }
        List<SignedUpload> uploads = new ArrayList<>();
        List<Integer> confirmed = new ArrayList<>();
        for (UploadPartRow part : parts) {
            int number = part.getPartNumber();
            if (part.isConfirmed()) {
                confirmed.add(number);
            } else {
                uploads.add(signer.sign(submissionId, number, part.getSizeBytes(), part.getSha256(), now, deadline));
            }
        }
        return new UploadUrlsResponse(submissionId, deadline, uploads, confirmed);
    }
}
