package io.github.returnaction.fitness.videoproof.capture.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.returnaction.fitness.videoproof.capture.dto.FinishCaptureRequest;
import io.github.returnaction.fitness.videoproof.capture.exception.CaptureException;
import io.github.returnaction.fitness.videoproof.capture.repository.VideoCaptureAttemptRepository;
import io.github.returnaction.fitness.videoproof.capture.repository.projection.AttemptRow;
import io.github.returnaction.fitness.videoproof.device.entity.CaptureDeviceStatus;
import io.github.returnaction.fitness.videoproof.device.security.AttestationMode;
import io.github.returnaction.fitness.videoproof.device.security.AttestationTrust;
import io.github.returnaction.fitness.videoproof.device.security.DeviceSignatureVerifier;
import io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class CaptureAccessTest {
    private static final UUID ATTEMPT = UUID.fromString("4da14c91-1794-43c6-aecf-da9eecdd2c66");
    private static final UUID PROMPT = UUID.fromString("a58d180e-8e50-4a8a-846d-f12dba47bd95");
    private final UUID owner = UUID.randomUUID();
    private final AttemptRow row = mock(AttemptRow.class);
    private final VideoCaptureAttemptRepository attempts = mock(VideoCaptureAttemptRepository.class);
    private final CaptureAccess access = new CaptureAccess(attempts,
        new AttestationTrust(AttestationMode.STRICT, Set.of(), "test", Set.of(), false),
        new DeviceSignatureVerifier());
    private JsonNode vectors;
    private UUID device;

    @BeforeEach
    void loadContract() {
        Path path = Path.of("../../contracts/examples/video-proof-v1/vectors.json");
        JsonNode examples = JsonMapper.builder().build().readTree(path.toFile());
        vectors = examples.get("vectors");
        device = UUID.fromString(examples.get("deviceId").asString());
        when(row.getAttemptId()).thenReturn(ATTEMPT);
        when(row.getDeviceId()).thenReturn(device);
        when(row.getDeviceStatus()).thenReturn(CaptureDeviceStatus.ACTIVE);
        when(row.getAttestationMode()).thenReturn(AttestationMode.STRICT);
        when(row.getPublicKey()).thenReturn(Base64.getUrlDecoder().decode(examples.get("publicKeySpki").asString()));
        when(attempts.findOwned(owner, ATTEMPT)).thenReturn(Optional.of(row));
    }

    @Test
    void verifiesSharedVectorsWithoutRecreatingSignatures() {
        assertThat(access.verifyStart(owner, ATTEMPT, signature(5))).isSameAs(row);
        assertThat(access.verifyComplete(owner, ATTEMPT, PROMPT, signature(6))).isSameAs(row);
        String reason = operation(10).get("body").get("reason").asString();
        assertThat(access.verifyAbort(owner, ATTEMPT, reason, signature(10))).isSameAs(row);
        access.verifyRead(row, device, operation(11).get("headers").get("X-Device-Signature").asString());
    }

    @Test
    void verifiesFinishAgainstContractAndRejectsChangedContentOrBinding() {
        JsonMapper mapper = JsonMapper.builder().build();
        JsonNode vector = operation(9);
        String body = vector.get("body").toString();
        FinishCaptureRequest request = mapper.readValue(body, FinishCaptureRequest.class);
        assertThat(CaptureManifestValidator.signingBytes(request.manifest()))
            .isEqualTo(Base64.getUrlDecoder().decode(vector.get("signingBytes").asString()));
        assertThat(access.verifyFinish(owner, ATTEMPT, request)).isSameAs(row);
        FinishCaptureRequest modified = mapper.readValue(body.replace("18000", "18001"), FinishCaptureRequest.class);
        assertThatThrownBy(() -> access.verifyFinish(owner, ATTEMPT, modified))
            .isInstanceOf(DeviceVerificationException.class).hasMessage("INVALID_DEVICE_SIGNATURE");
        assertThatThrownBy(() -> access.verifyFinish(UUID.randomUUID(), ATTEMPT, request))
            .isInstanceOf(CaptureException.class).hasMessage("capture_attempt_not_found");
        UUID other = UUID.randomUUID();
        when(attempts.findOwned(owner, other)).thenReturn(Optional.of(row));
        assertThatThrownBy(() -> access.verifyFinish(owner, other, request))
            .isInstanceOf(CaptureException.class).hasMessage("invalid_manifest");
        when(row.getDeviceId()).thenReturn(other);
        assertThatThrownBy(() -> access.verifyFinish(owner, ATTEMPT, request))
            .isInstanceOf(CaptureException.class).hasMessage("invalid_manifest");
    }

    @Test
    void rejectsSubstitutionOfCommandPromptReasonOrDevice() {
        assertThatThrownBy(() -> access.verifyStart(owner, ATTEMPT, signature(6)))
            .isInstanceOf(DeviceVerificationException.class).hasMessage("INVALID_DEVICE_SIGNATURE");
        assertThatThrownBy(() -> access.verifyComplete(owner, ATTEMPT, UUID.randomUUID(), signature(6)))
            .isInstanceOf(DeviceVerificationException.class).hasMessage("INVALID_DEVICE_SIGNATURE");
        assertThatThrownBy(() -> access.verifyAbort(owner, ATTEMPT, "INITIAL_PROMPT_TIMEOUT", signature(10)))
            .isInstanceOf(DeviceVerificationException.class).hasMessage("INVALID_DEVICE_SIGNATURE");
        assertThatThrownBy(() -> access.verifyRead(row, device, signature(5)))
            .isInstanceOf(DeviceVerificationException.class).hasMessage("INVALID_DEVICE_SIGNATURE");
        assertThatThrownBy(() -> access.verifyRead(row, UUID.randomUUID(), signature(5)))
            .isInstanceOf(CaptureException.class).hasMessage("device_mismatch");
    }

    @Test
    void rejectsWrongOwnerAndNonCanonicalBase64() {
        assertThatThrownBy(() -> access.verifyStart(UUID.randomUUID(), ATTEMPT, signature(5)))
            .isInstanceOf(CaptureException.class).hasMessage("capture_attempt_not_found");
        assertThatThrownBy(() -> access.verifyStart(owner, ATTEMPT, signature(5) + "="))
            .isInstanceOf(DeviceVerificationException.class).hasMessage("INVALID_REQUEST");
    }

    @Test
    void rechecksDeviceUnderLockAfterVerification() {
        AttemptRow verified = access.verifyStart(owner, ATTEMPT, signature(5));
        AttemptRow locked = mock(AttemptRow.class);
        when(attempts.lockOwned(owner, ATTEMPT)).thenReturn(Optional.of(locked));
        when(locked.getDeviceStatus()).thenReturn(CaptureDeviceStatus.REVOKED);
        when(locked.getDeviceId()).thenReturn(device);
        when(locked.getPublicKey()).thenReturn(new byte[]{1});
        assertThatThrownBy(() -> access.lockVerified(owner, verified))
            .isInstanceOf(CaptureException.class).hasMessage("device_revoked");
        when(locked.getDeviceStatus()).thenReturn(CaptureDeviceStatus.ACTIVE);
        when(locked.getAttestationMode()).thenReturn(AttestationMode.LOCAL);
        assertThatThrownBy(() -> access.lockVerified(owner, verified))
            .isInstanceOf(CaptureException.class).hasMessage("device_registration_required");
        when(locked.getAttestationMode()).thenReturn(AttestationMode.STRICT);
        assertThatThrownBy(() -> access.lockVerified(owner, verified))
            .isInstanceOf(DeviceVerificationException.class).hasMessage("INVALID_DEVICE_SIGNATURE");
    }

    private String signature(int number) {
        return operation(number).get("body").get("signature").asString();
    }

    private JsonNode operation(int number) {
        for (JsonNode vector : vectors) {
            if (vector.get("operation").asInt() == number) {
                return vector;
            }
        }
        throw new AssertionError("Missing TVP1 vector for operation " + number);
    }
}
