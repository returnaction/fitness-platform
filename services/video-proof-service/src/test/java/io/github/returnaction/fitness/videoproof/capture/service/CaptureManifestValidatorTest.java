package io.github.returnaction.fitness.videoproof.capture.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.returnaction.fitness.videoproof.capture.dto.CaptureManifest;
import io.github.returnaction.fitness.videoproof.capture.dto.CaptureManifest.Part;
import io.github.returnaction.fitness.videoproof.capture.dto.FinishCaptureRequest;
import io.github.returnaction.fitness.videoproof.capture.entity.CapturePromptPhase;
import io.github.returnaction.fitness.videoproof.capture.exception.CaptureException;
import io.github.returnaction.fitness.videoproof.capture.repository.projection.CommitmentPartRow;
import io.github.returnaction.fitness.videoproof.capture.repository.projection.PromptRow;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.json.JsonMapper;

class CaptureManifestValidatorTest {
    private static final UUID ATTEMPT = UUID.randomUUID();
    private static final UUID DEVICE = UUID.randomUUID();
    private static final UUID FINAL = UUID.randomUUID();
    private static final Part INIT = new Part(-1, "Ear3tueUA4aAPq6jRDgYLpKhXvGeM59Fktq-sgd-pPg");
    private static final Part MEDIA = new Part(0, "uwL6k7fPAHH0b-6r2cVZiBVmid5eJjyasvmYbA31qes");
    private static final CaptureManifest MANIFEST = manifest(1, 500L, 300L, MEDIA.commitmentHash(), INIT, MEDIA);

    private final CaptureManifestValidator validator = new CaptureManifestValidator();
    private final CommitmentPartRow init = row(INIT, 0, 100L);
    private final CommitmentPartRow media = row(MEDIA, 500, 200L);
    private final List<CommitmentPartRow> accepted = List.of(init, media);

    @Test
    void requiresCompletedInitialAndMatchingPendingFinal() {
        PromptRow initial = mock(PromptRow.class);
        PromptRow pending = mock(PromptRow.class);
        when(initial.getPhase()).thenReturn(CapturePromptPhase.INITIAL);
        when(pending.getPhase()).thenReturn(CapturePromptPhase.FINAL);
        when(pending.getPromptId()).thenReturn(FINAL);
        rejectsPrompts(initial, pending);
        when(initial.getCompletedAt()).thenReturn(Instant.EPOCH);
        rejectsPrompts(initial);
        rejectsPrompts(pending);
        validator.validatePrompts(MANIFEST, List.of(pending, initial));
        when(pending.getPromptId()).thenReturn(UUID.randomUUID());
        rejectsPrompts(initial, pending);
        when(pending.getPromptId()).thenReturn(FINAL);
        when(pending.getCompletedAt()).thenReturn(Instant.EPOCH);
        rejectsPrompts(initial, pending);
    }

    @Test
    void checksInitMediaOrderEveryHashTailAndTotals() {
        validator.validateParts(MANIFEST, accepted, 1);
        rejects(manifest(2, 500L, 300L, MEDIA.commitmentHash(), INIT, MEDIA));
        rejects(manifest(1, 501L, 300L, MEDIA.commitmentHash(), INIT, MEDIA));
        rejects(manifest(1, 500L, 200L, MEDIA.commitmentHash(), INIT, MEDIA));
        rejects(manifest(1, 500L, 300L, INIT.commitmentHash(), INIT, MEDIA));
        rejects(manifest(1, 500L, 300L, INIT.commitmentHash(), MEDIA, INIT));
        rejects(manifest(1, 500L, 300L, MEDIA.commitmentHash(), new Part(-1, MEDIA.commitmentHash()), MEDIA));
        rejects(manifest(1, 500L, 300L, INIT.commitmentHash(), INIT, INIT));
        rejects(manifest(1, 500L, 300L, MEDIA.commitmentHash(), INIT, new Part(1, MEDIA.commitmentHash())));
        rejects(manifest(2, 500L, 300L, MEDIA.commitmentHash(), INIT, MEDIA, MEDIA));
        assertThatThrownBy(() -> validator.validateParts(MANIFEST, List.of(init), 1))
            .isInstanceOf(CaptureException.class).hasMessage("invalid_manifest");
    }

    @Test
    void enforcesDurationLimitAndUsesCheckedLongSums() {
        when(media.getDurationMs()).thenReturn(1000);
        when(media.getSizeBytes()).thenReturn(3_000_000_000L);
        validator.validateParts(manifest(1, 1000L, 3_000_000_100L, MEDIA.commitmentHash(), INIT, MEDIA), accepted, 1);
        when(media.getDurationMs()).thenReturn(1001);
        rejects(manifest(1, 1001L, 3_000_000_100L, MEDIA.commitmentHash(), INIT, MEDIA));
        when(media.getSizeBytes()).thenReturn(Long.MAX_VALUE);
        rejects(MANIFEST);
    }

    @Test
    void rejectsMalformedFieldsBeforeSignatureAndKeepsSignedDataOutOfDiagnostics() {
        JsonMapper mapper = JsonMapper.builder().build();
        FinishCaptureRequest request = new FinishCaptureRequest(MANIFEST, "confidential");
        String body = mapper.writeValueAsString(request);
        assertThatThrownBy(() -> mapper.readValue(body.replace("\"parts\":[", "\"parts\":[null,"),
            FinishCaptureRequest.class)).isInstanceOf(DatabindException.class);
        assertThatThrownBy(() -> mapper.readValue(body.replace("\"totalDurationMs\":500", "\"totalDurationMs\":500.1"),
            FinishCaptureRequest.class)).isInstanceOf(DatabindException.class);
        assertThatThrownBy(() -> mapper.readValue(body.replace("\"mediaPartCount\":1", "\"mediaPartCount\":1.5"),
            FinishCaptureRequest.class)).isInstanceOf(DatabindException.class);
        assertThatThrownBy(() -> mapper.readValue(body.replace("\"partNumber\":0", "\"partNumber\":0.5"),
            FinishCaptureRequest.class)).isInstanceOf(DatabindException.class);
        try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
            assertThat(factory.getValidator().validate(request)).isEmpty();
            FinishCaptureRequest invalid = mapper.readValue(body.replace(INIT.commitmentHash(), "bad"),
                FinishCaptureRequest.class);
            assertThat(factory.getValidator().validate(invalid)).isNotEmpty();
        }
        assertThat(request.toString() + MANIFEST + INIT).doesNotContain("confidential", INIT.commitmentHash(),
            MEDIA.commitmentHash(), ATTEMPT.toString());
    }

    private void rejects(CaptureManifest manifest) {
        assertThatThrownBy(() -> validator.validateParts(manifest, accepted, 1))
            .isInstanceOf(CaptureException.class).hasMessage("invalid_manifest");
    }

    private void rejectsPrompts(PromptRow... prompts) {
        assertThatThrownBy(() -> validator.validatePrompts(MANIFEST, List.of(prompts)))
            .isInstanceOf(CaptureException.class).hasMessage("invalid_capture_state");
    }

    private static CaptureManifest manifest(int count, long durationMs, long bytes, String lastHash, Part... parts) {
        return new CaptureManifest(ATTEMPT, DEVICE, FINAL, count, durationMs, bytes, lastHash, List.of(parts));
    }

    private static CommitmentPartRow row(Part part, int durationMs, long bytes) {
        CommitmentPartRow row = mock(CommitmentPartRow.class);
        when(row.getPartNumber()).thenReturn(part.partNumber());
        when(row.getSizeBytes()).thenReturn(bytes);
        when(row.getDurationMs()).thenReturn(durationMs);
        when(row.getCommitmentHash()).thenReturn(Base64.getUrlDecoder().decode(part.commitmentHash()));
        return row;
    }
}
