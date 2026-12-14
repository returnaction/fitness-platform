package io.github.returnaction.fitness.videoproof.capture.service;

import io.github.returnaction.fitness.videoproof.capture.dto.CaptureCommitmentRequest;
import io.github.returnaction.fitness.videoproof.capture.dto.CaptureCommitmentResponse;
import io.github.returnaction.fitness.videoproof.capture.repository.projection.AttemptRow;
import java.util.Base64;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** Проверяет подпись до блокировки попытки и передаёт на запись проверенные байты. */
@Service
@RequiredArgsConstructor
public class CaptureCommitmentService {
    private static final Base64.Decoder BASE64_URL = Base64.getUrlDecoder();
    private final CaptureAccess access;
    private final CaptureCommitmentTransactions transactions;

    /** Идентификатор устройства берётся из попытки владельца, а не из запроса. */
    public CaptureCommitmentResponse accept(UUID userId, UUID attemptId, CaptureCommitmentRequest request) {
        AttemptRow owner = access.owned(userId, attemptId);
        byte[] fileHash = BASE64_URL.decode(request.sha256());
        byte[] previousHash = request.previousCommitmentHash() == null
            ? null : BASE64_URL.decode(request.previousCommitmentHash());
        byte[] bytes = CommitmentHashCalculator.signingBytes(attemptId, owner.getDeviceId(), request.partNumber(),
            request.sizeBytes(), request.durationMs(), fileHash, previousHash);
        byte[] signature = access.verify(owner, bytes, request.signature());
        VerifiedPart part = new VerifiedPart(request.partNumber(), request.sizeBytes(), request.durationMs(),
            fileHash, previousHash, CommitmentHashCalculator.hash(bytes), signature);
        return transactions.accept(userId, owner, part);
    }

    record VerifiedPart(int number, long sizeBytes, int durationMs, byte[] fileHash, byte[] previousHash,
                        byte[] commitmentHash, byte[] signature) {
    }
}
