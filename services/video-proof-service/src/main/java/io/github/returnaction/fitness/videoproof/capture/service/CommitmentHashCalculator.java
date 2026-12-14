package io.github.returnaction.fitness.videoproof.capture.service;

import static io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException.Reason.SERVICE_UNAVAILABLE;

import io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.UUID;

/** Двоичный формат операции 7 общий с Android и не зависит от порядка полей JSON. */
final class CommitmentHashCalculator {
    private CommitmentHashCalculator() {
    }

    /** После SHA-256 файла у init остаётся только байт 0, у медиа — байт 1 и хеш предшественника. */
    static byte[] signingBytes(UUID attemptId, UUID deviceId, int number, long size, int duration,
                               byte[] fileHash, byte[] previousHash) {
        byte[] prefix = CaptureAccess.message("VIDEO_PROOF_COMMITMENT_V1", attemptId, deviceId);
        int length = prefix.length + Integer.BYTES + Long.BYTES + Integer.BYTES + fileHash.length + 1;
        ByteBuffer bytes = ByteBuffer.allocate(length + (previousHash == null ? 0 : previousHash.length));
        bytes.put(prefix).putInt(number).putLong(size).putInt(duration).put(fileHash);
        if (previousHash == null) {
            bytes.put((byte) 0);
        } else {
            bytes.put((byte) 1).put(previousHash);
        }
        return bytes.array();
    }

    /** Повторное подписание того же описания не меняет хеш цепочки. */
    static byte[] hash(byte[] signingBytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(signingBytes);
        } catch (NoSuchAlgorithmException failure) {
            throw new DeviceVerificationException(SERVICE_UNAVAILABLE);
        }
    }
}
