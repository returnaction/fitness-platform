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
import io.github.returnaction.fitness.videoproof.upload.repository.projection.VerificationClaim;
import io.github.returnaction.fitness.videoproof.upload.service.PartVerifier.Verification;
import jakarta.annotation.PreDestroy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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

    private final ExecutorService storageChecks = Executors.newVirtualThreadPerTaskExecutor();

    @PreDestroy
    void stopChecks() {
        storageChecks.shutdownNow();
    }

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
        List<UploadPartRow> expected = uploadUrlRepo.findParts(submissionId, row.getAttemptId(), numbers);
        // По первичным ключам дубликат или чужой номер уменьшает размер выборки.
        if (expected.size() != numbers.size()) {
            throw new CaptureException("invalid_request");
        }
        Map<Integer, Verification> checks = verify(submissionId, row.getUploadStartedAt(),
            row.getUploadDeadlineAt(), expected, hints);
        return transactions.saveClient(userId, submissionId, row.getAttemptId(), checks)
            .orElseThrow(() -> new CaptureException("invalid_submission_state"));
    }

    /** Сервер сверяет только недостающие номера партиями такого же размера, как для confirm-parts. */
    public void reconcile(VerificationClaim claim) {
        UUID submissionId = claim.getSubmissionId();
        List<UploadPartRow> pending = confirmationRepo.pending(submissionId, claim.getVersion());
        if (pending.isEmpty()) {
            return;
        }
        int limit = uploadProperties.maxPartsPerRequest();
        Map<Integer, Verification> checks = new LinkedHashMap<>();
        for (int first = 0; first < pending.size(); first += limit) {
            List<UploadPartRow> batch = pending.subList(first, Math.min(first + limit, pending.size()));
            checks.putAll(verify(submissionId, claim.getUploadStartedAt(), claim.getUploadDeadlineAt(), batch, Map.of()));
        }
        transactions.saveBackground(claim, checks);
    }

    private ConfirmationRow submission(UUID userId, UUID submissionId) {
        return confirmationRepo.findSubmission(userId, submissionId)
            .orElseThrow(() -> new CaptureException("submission_not_found"));
    }

    /** Готовит сетевые проверки только для номеров без сохранённого подтверждения. */
    private Map<Integer, Verification> verify(UUID submissionId, Instant start, Instant deadline,
                                               List<UploadPartRow> parts, Map<Integer, String> hints) {
        List<Callable<Verification>> checks = new ArrayList<>();
        for (UploadPartRow part : parts) {
            if (!part.isConfirmed()) {
                int number = part.getPartNumber();
                long size = part.getSizeBytes();
                byte[] hash = part.getSha256();
                checks.add(() -> partVerifier.verify(submissionId, number, hints.get(number), size, hash, start, deadline));
            }
        }
        return verifyBatch(parts, checks);
    }

    /** Один таймаут на всю партию. invokeAll отменяет только незавершённые проверки и сохраняет порядок. */
    private Map<Integer, Verification> verifyBatch(List<UploadPartRow> parts, List<Callable<Verification>> checks) {
        try {
            List<Future<Verification>> results = storageChecks.invokeAll(checks,
                uploadProperties.verificationTimeout().toMillis(), TimeUnit.MILLISECONDS);
            Map<Integer, Verification> verified = new LinkedHashMap<>();
            int next = 0;
            for (UploadPartRow part : parts) {
                Verification result;
                if (part.isConfirmed()) {
                    result = new Verification(PartVerifier.Status.CONFIRMED);
                } else {
                    Future<Verification> check = results.get(next++);
                    result = check.isCancelled() ? new Verification(PartVerifier.Status.VERIFYING) : check.get();
                }
                verified.put(part.getPartNumber(), result);
            }
            return verified;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new CaptureException("service_unavailable");
        } catch (ExecutionException failed) {
            throw new IllegalStateException("Ошибка проверки части в хранилище", failed.getCause());
        }
    }
}
