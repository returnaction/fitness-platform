package io.github.returnaction.fitness.videoproof.upload.service;

import io.github.returnaction.fitness.videoproof.capture.exception.CaptureException;
import io.github.returnaction.fitness.videoproof.capture.service.CaptureAccess;
import io.github.returnaction.fitness.videoproof.upload.configuration.UploadProperties;
import io.github.returnaction.fitness.videoproof.upload.dto.ConfirmPartsRequest;
import io.github.returnaction.fitness.videoproof.upload.dto.ConfirmPartsRequest.Part;
import io.github.returnaction.fitness.videoproof.upload.dto.ConfirmPartsResponse;
import io.github.returnaction.fitness.videoproof.upload.repository.ConfirmationRepository;
import io.github.returnaction.fitness.videoproof.upload.repository.UploadUrlRepository;
import io.github.returnaction.fitness.videoproof.upload.repository.projection.ConfirmationRow;
import io.github.returnaction.fitness.videoproof.upload.repository.projection.UploadPartRow;
import io.github.returnaction.fitness.videoproof.upload.service.PartVerifier.Verification;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** Проверяет всю партию до первого чтения S3 и завершает сетевую работу до транзакции записи. */
@Service
@RequiredArgsConstructor
public class PartConfirmationService {
    private final ConfirmationRepository confirmationRepo;
    private final UploadUrlRepository uploadUrlRepo;
    private final CaptureAccess captureAccess;
    private final UploadProperties uploadProperties;
    private final PartVerifier partVerifier;
    private final PartConfirmationTransactions transactions;

    /** Отказ по сроку или целостности возвращаем только после фиксации FAILED. */
    public ConfirmPartsResponse confirm(UUID userId, UUID submissionId, UUID deviceId, String signature,
                                        byte[] body, ConfirmPartsRequest request) {
        List<Part> parts = request.parts();
        if (parts.isEmpty() || parts.size() > uploadProperties.maxPartsPerRequest()
                || parts.stream().anyMatch(part -> !part.valid())) {
            throw new CaptureException("invalid_request");
        }
        ConfirmationRow row = submission(userId, submissionId);
        captureAccess.verifyRequest(row, deviceId, signature, 13, submissionId, body);
        captureAccess.requireActive(row.getDeviceStatus(), row.getAttestationMode());
        if ("FAILED".equals(row.getSubmissionState())) {
            throw new CaptureException("invalid_submission_state");
        }
        Map<Integer, String> hints = new HashMap<>();
        for (Part part : parts) {
            hints.put(part.partNumber(), part.hint());
        }
        List<Integer> numbers = parts.stream().map(Part::partNumber).toList();
        Map<Integer, Verification> checks = verify(submissionId, row, numbers, hints);
        return transactions.saveClient(userId, submissionId, row.getAttemptId(), checks)
            .orElseThrow(() -> new CaptureException("invalid_submission_state"));
    }

    /** Сервер сверяет назначенные номера по истории хранилища независимо от отзыва устройства. */
    public void reconcile(UUID userId, UUID submissionId, List<Integer> numbers) {
        ConfirmationRow row = submission(userId, submissionId);
        if ("UPLOADED".equals(row.getSubmissionState()) || "FAILED".equals(row.getSubmissionState())) {
            return;
        }
        Map<Integer, Verification> checks = verify(submissionId, row, numbers, Map.of());
        transactions.saveBackground(submissionId, row.getAttemptId(), checks);
    }

    private ConfirmationRow submission(UUID userId, UUID submissionId) {
        return confirmationRepo.findSubmission(userId, submissionId)
            .orElseThrow(() -> new CaptureException("submission_not_found"));
    }

    /** Первичные ключи гарантируют, что дубликат или чужой номер уменьшит размер выборки. */
    private Map<Integer, Verification> verify(UUID submissionId, ConfirmationRow row, List<Integer> numbers,
                                               Map<Integer, String> hints) {
        List<UploadPartRow> parts = uploadUrlRepo.findParts(submissionId, row.getAttemptId(), numbers);
        if (parts.size() != numbers.size()) {
            throw new CaptureException("invalid_request");
        }
        Map<Integer, Verification> checks = new LinkedHashMap<>();
        for (UploadPartRow part : parts) {
            int number = part.getPartNumber();
            Verification check = part.isConfirmed() ? new Verification(PartVerifier.Status.CONFIRMED)
                : partVerifier.verify(submissionId, number, hints.get(number), part.getSizeBytes(),
                    part.getSha256(), row.getUploadStartedAt(), row.getUploadDeadlineAt());
            checks.put(number, check);
        }
        return checks;
    }
}
