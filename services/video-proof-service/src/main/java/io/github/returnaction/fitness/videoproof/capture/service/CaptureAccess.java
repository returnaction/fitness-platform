package io.github.returnaction.fitness.videoproof.capture.service;

import static io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException.Reason.INVALID_DEVICE_SIGNATURE;
import static io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException.Reason.INVALID_REQUEST;
import static io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException.Reason.SERVICE_UNAVAILABLE;

import io.github.returnaction.fitness.videoproof.capture.dto.CaptureManifest;
import io.github.returnaction.fitness.videoproof.capture.dto.FinishCaptureRequest;
import io.github.returnaction.fitness.videoproof.capture.exception.CaptureException;
import io.github.returnaction.fitness.videoproof.capture.repository.VideoCaptureAttemptRepository;
import io.github.returnaction.fitness.videoproof.capture.repository.projection.AttemptRow;
import io.github.returnaction.fitness.videoproof.device.entity.CaptureDeviceStatus;
import io.github.returnaction.fitness.videoproof.device.security.AttestationMode;
import io.github.returnaction.fitness.videoproof.device.security.AttestationTrust;
import io.github.returnaction.fitness.videoproof.device.security.DeviceSignatureVerifier;
import io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Проверяет регистрацию и подписи исходного устройства съёмки. */
@Component
@RequiredArgsConstructor
public class CaptureAccess {
    private final VideoCaptureAttemptRepository attempts;
    private final AttestationTrust trust;
    private final DeviceSignatureVerifier verifier;

    /** Для команд требуется действующая регистрация с подходящим режимом проверки. */
    public void requireActive(CaptureDeviceStatus status, AttestationMode mode) {
        if (status != CaptureDeviceStatus.ACTIVE) {
            throw new CaptureException("device_revoked");
        }
        if (trust.mode() == AttestationMode.STRICT && mode != AttestationMode.STRICT) {
            throw new CaptureException("device_registration_required");
        }
    }

    AttemptRow verifyStart(UUID userId, UUID id, String signature) {
        AttemptRow row = owned(userId, id);
        verify(row, message("VIDEO_PROOF_CAPTURE_START_V1", id, row.getDeviceId()), signature);
        return row;
    }

    AttemptRow verifyComplete(UUID userId, UUID id, UUID promptId, String signature) {
        AttemptRow row = owned(userId, id);
        verify(row, message("VIDEO_PROOF_PROMPT_COMPLETE_V1", id, promptId, row.getDeviceId()), signature);
        return row;
    }

    /** Проверяет запрос FINAL по исходной регистрации владельца попытки. */
    AttemptRow verifyFinalPrompt(UUID userId, UUID id, String signature) {
        AttemptRow row = owned(userId, id);
        verify(row, message("VIDEO_PROOF_FINAL_PROMPT_V1", id, row.getDeviceId()), signature);
        return row;
    }

    /** Проверяет привязку и подпись манифеста владельца до блокировки попытки. */
    AttemptRow verifyFinish(UUID userId, UUID id, FinishCaptureRequest request) {
        AttemptRow row = owned(userId, id);
        CaptureManifest manifest = request.manifest();
        if (!id.equals(manifest.attemptId()) || !row.getDeviceId().equals(manifest.deviceId())) {
            throw new CaptureException("invalid_manifest");
        }
        verify(row, CaptureManifestValidator.signingBytes(manifest), request.signature());
        return row;
    }

    AttemptRow verifyAbort(UUID userId, UUID id, String reason, String signature) {
        AttemptRow row = owned(userId, id);
        byte[] prefix = message("VIDEO_PROOF_ABORT_V1", id, row.getDeviceId());
        byte[] suffix = reason.getBytes(StandardCharsets.US_ASCII);
        verify(row, ByteBuffer.allocate(prefix.length + suffix.length).put(prefix).put(suffix).array(), signature);
        return row;
    }

    /** Операция 11 остаётся доступной владельцу с исходным ключом после отзыва регистрации. */
    void verifyRead(AttemptRow row, UUID deviceId, String signature) {
        verifyRequest(row, deviceId, signature, 11, row.getAttemptId(), new byte[0]);
    }

    /** Проверяет номер операции, адресата и хеш полученных байтов без повторной сериализации JSON. */
    public void verifyRequest(AttemptRow row, UUID deviceId, String signature, int operation, UUID resourceId,
                              byte[] body) {
        if (!row.getDeviceId().equals(deviceId)) {
            throw new CaptureException("device_mismatch");
        }
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(body);
            byte[] prefix = message("VIDEO_PROOF_REQUEST_V1" + (char) operation, deviceId, resourceId);
            verify(row, ByteBuffer.allocate(prefix.length + hash.length).put(prefix).put(hash).array(), signature);
        } catch (GeneralSecurityException failure) {
            throw new DeviceVerificationException(SERVICE_UNAVAILABLE);
        }
    }

    AttemptRow lockVerified(UUID userId, AttemptRow verified) {
        AttemptRow row = attempts.lockOwned(userId, verified.getAttemptId())
            .orElseThrow(() -> new CaptureException("capture_attempt_not_found"));
        requireSameDevice(row, verified);
        return row;
    }

    void requireSameDevice(AttemptRow row, AttemptRow verified) {
        requireActive(row.getDeviceStatus(), row.getAttestationMode());
        if (!row.getDeviceId().equals(verified.getDeviceId())
            || !Arrays.equals(row.getPublicKey(), verified.getPublicKey())) {
            throw new DeviceVerificationException(INVALID_DEVICE_SIGNATURE);
        }
    }

    AttemptRow owned(UUID userId, UUID id) {
        AttemptRow row = attempts.findOwned(userId, id)
            .orElseThrow(() -> new CaptureException("capture_attempt_not_found"));
        requireActive(row.getDeviceStatus(), row.getAttestationMode());
        return row;
    }

    static byte[] message(String operation, UUID... ids) {
        byte[] prefix = operation.getBytes(StandardCharsets.US_ASCII);
        ByteBuffer bytes = ByteBuffer.allocate(prefix.length + 2 * Long.BYTES * ids.length);
        bytes.put(prefix);
        for (UUID id : ids) {
            bytes.putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits());
        }
        return bytes.array();
    }

    /** Возвращает именно те байты DER, которые прошли проверку и могут храниться с описанием. */
    byte[] verify(AttemptRow row, byte[] bytes, String signature) {
        byte[] der;
        try {
            der = Base64.getUrlDecoder().decode(signature);
        } catch (IllegalArgumentException failure) {
            throw new DeviceVerificationException(INVALID_REQUEST);
        }
        if (der.length == 0 || !Base64.getUrlEncoder().withoutPadding().encodeToString(der).equals(signature)) {
            throw new DeviceVerificationException(INVALID_REQUEST);
        }
        try {
            PublicKey key = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(row.getPublicKey()));
            verifier.verify(key, bytes, der);
            return der;
        } catch (GeneralSecurityException failure) {
            throw new DeviceVerificationException(SERVICE_UNAVAILABLE);
        }
    }
}
