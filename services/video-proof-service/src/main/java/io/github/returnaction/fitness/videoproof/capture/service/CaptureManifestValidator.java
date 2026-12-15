package io.github.returnaction.fitness.videoproof.capture.service;

import io.github.returnaction.fitness.videoproof.capture.dto.CaptureManifest;
import io.github.returnaction.fitness.videoproof.capture.dto.CaptureManifest.Part;
import io.github.returnaction.fitness.videoproof.capture.entity.CapturePromptPhase;
import io.github.returnaction.fitness.videoproof.capture.exception.CaptureException;
import io.github.returnaction.fitness.videoproof.capture.repository.projection.CommitmentPartRow;
import io.github.returnaction.fitness.videoproof.capture.repository.projection.PromptRow;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import org.springframework.stereotype.Component;

/** Сверяет манифест с фазами и упорядоченными описаниями одной заблокированной попытки. */
@Component
public class CaptureManifestValidator {
    private static final int HASH_BYTES = 32;
    private static final Base64.Decoder BASE64_URL = Base64.getUrlDecoder();

    /** Кодирует операцию 9 в сетевом порядке. Подпись охватывает фактически переданный список. */
    static byte[] signingBytes(CaptureManifest manifest) {
        byte[] prefix = CaptureAccess.message("VIDEO_PROOF_FINISH_V1",
            manifest.attemptId(), manifest.deviceId(), manifest.finalPromptId());
        int headerSize = prefix.length + 2 * Integer.BYTES + 2 * Long.BYTES + HASH_BYTES;
        int partsSize = Math.multiplyExact(manifest.parts().size(), Integer.BYTES + HASH_BYTES);
        ByteBuffer bytes = ByteBuffer.allocate(Math.addExact(headerSize, partsSize))
            .put(prefix)
            .putInt(manifest.mediaPartCount())
            .putLong(manifest.totalDurationMs())
            .putLong(manifest.totalBytes())
            .put(BASE64_URL.decode(manifest.lastCommitmentHash()))
            .putInt(manifest.parts().size());
        for (Part part : manifest.parts()) {
            bytes.putInt(part.partNumber()).put(BASE64_URL.decode(part.commitmentHash()));
        }
        return bytes.array();
    }

    /** Для первой фиксации нужны завершённый INITIAL и выданный, ещё не подтверждённый FINAL. */
    void validatePrompts(CaptureManifest manifest, List<PromptRow> prompts) {
        boolean initialCompleted = false;
        boolean finalPending = false;
        for (PromptRow prompt : prompts) {
            if (prompt.getPhase() == CapturePromptPhase.INITIAL) {
                initialCompleted = prompt.getCompletedAt() != null;
            } else if (prompt.getPhase() == CapturePromptPhase.FINAL) {
                finalPending = prompt.getCompletedAt() == null && manifest.finalPromptId().equals(prompt.getPromptId());
            }
        }
        if (!initialCompleted || !finalPending) {
            throw new CaptureException("invalid_capture_state");
        }
    }

    /** Сверяет весь комплект за один проход. Для init база гарантирует нулевую длительность. */
    public void validateParts(CaptureManifest manifest, List<? extends CommitmentPartRow> accepted,
                              int maxDurationSeconds) {
        List<Part> parts = manifest.parts();
        if (parts.size() != accepted.size() || manifest.mediaPartCount() != parts.size() - 1
            || !manifest.lastCommitmentHash().equals(parts.getLast().commitmentHash())) {
            throw new CaptureException("invalid_manifest");
        }

        long totalBytes = 0;
        long durationMs = 0;
        for (int index = 0; index < parts.size(); index++) {
            Part part = parts.get(index);
            CommitmentPartRow row = accepted.get(index);
            if (part.partNumber() != index - 1 || row.getPartNumber() != part.partNumber()
                || !Arrays.equals(row.getCommitmentHash(), BASE64_URL.decode(part.commitmentHash()))) {
                throw new CaptureException("invalid_manifest");
            }
            try {
                totalBytes = Math.addExact(totalBytes, row.getSizeBytes());
                durationMs = Math.addExact(durationMs, row.getDurationMs());
            } catch (ArithmeticException overflow) {
                throw new CaptureException("invalid_manifest");
            }
        }
        if (durationMs != manifest.totalDurationMs() || durationMs > maxDurationSeconds * 1000L
            || totalBytes != manifest.totalBytes()) {
            throw new CaptureException("invalid_manifest");
        }
    }
}
