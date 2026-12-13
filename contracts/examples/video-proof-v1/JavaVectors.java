import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.cert.CertificateFactory;
import java.util.Base64;
import java.util.UUID;

/** Кодирует поля синтетического запроса независимо от Kotlin. */
final class JavaVectors {
    private final ByteArrayOutputStream output = new ByteArrayOutputStream();

    static byte[] hash(byte[] bytes) throws GeneralSecurityException {
        return MessageDigest.getInstance("SHA-256").digest(bytes);
    }

    static byte[] decode(JsonElement element) {
        return Base64.getUrlDecoder().decode(element.getAsString());
    }

    static PublicKey certificateKey(JsonObject registration) throws GeneralSecurityException {
        byte[] der = decode(registration.getAsJsonArray("certificateChain").get(0));
        return CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(der)).getPublicKey();
    }

    private void ascii(String value) {
        output.writeBytes(value.getBytes(StandardCharsets.US_ASCII));
    }

    private void uuid(String value) {
        UUID id = UUID.fromString(value);
        int64(id.getMostSignificantBits());
        int64(id.getLeastSignificantBits());
    }

    private void int32(int value) {
        output.writeBytes(ByteBuffer.allocate(Integer.BYTES).putInt(value).array());
    }

    private void int64(long value) {
        output.writeBytes(ByteBuffer.allocate(Long.BYTES).putLong(value).array());
    }

    private void commitment(JsonObject body) {
        int32(body.get("partNumber").getAsInt());
        int64(body.get("sizeBytes").getAsLong());
        int32(body.get("durationMs").getAsInt());
        output.writeBytes(decode(body.get("sha256")));
        JsonElement previous = body.get("previousCommitmentHash");
        output.write(previous.isJsonNull() ? 0 : 1);
        if (!previous.isJsonNull()) {
            output.writeBytes(decode(previous));
        }
    }

    private void finish(JsonObject manifest) {
        ascii("VIDEO_PROOF_FINISH_V1");
        uuid(manifest.get("attemptId").getAsString());
        uuid(manifest.get("deviceId").getAsString());
        uuid(manifest.get("finalPromptId").getAsString());
        int32(manifest.get("mediaPartCount").getAsInt());
        int64(manifest.get("totalDurationMs").getAsLong());
        int64(manifest.get("totalBytes").getAsLong());
        output.writeBytes(decode(manifest.get("lastCommitmentHash")));
        JsonArray parts = manifest.getAsJsonArray("parts");
        int32(parts.size());
        for (JsonElement element : parts) {
            JsonObject part = element.getAsJsonObject();
            int32(part.get("partNumber").getAsInt());
            output.writeBytes(decode(part.get("commitmentHash")));
        }
    }

    static byte[] encode(JsonObject example, JsonObject request) throws GeneralSecurityException {
        JavaVectors message = new JavaVectors();
        int operation = request.get("operation").getAsInt();
        String[] path = request.get("path").getAsString().split("/");
        switch (operation) {
            case 3 -> {
                JsonObject body = request.getAsJsonObject("body");
                message.ascii("VIDEO_PROOF_DEVICE_REGISTRATION_V1");
                message.uuid(body.get("registrationChallengeId").getAsString());
                message.output.writeBytes(decode(example.get("challenge")));
                message.output.writeBytes(hash(certificateKey(body).getEncoded()));
            }
            case 5, 6, 7, 8, 10 -> {
                message.ascii(switch (operation) {
                    case 5 -> "VIDEO_PROOF_CAPTURE_START_V1";
                    case 6 -> "VIDEO_PROOF_PROMPT_COMPLETE_V1";
                    case 7 -> "VIDEO_PROOF_COMMITMENT_V1";
                    case 8 -> "VIDEO_PROOF_FINAL_PROMPT_V1";
                    default -> "VIDEO_PROOF_ABORT_V1";
                });
                message.uuid(path[5]);
                if (operation == 6) {
                    message.uuid(path[7]);
                }
                message.uuid(example.get("deviceId").getAsString());
                JsonObject body = request.getAsJsonObject("body");
                if (operation == 7) {
                    message.commitment(body);
                }
                if (operation == 10) {
                    message.ascii(body.get("reason").getAsString());
                }
            }
            case 9 -> message.finish(request.getAsJsonObject("body").getAsJsonObject("manifest"));
            case 11, 12, 13, 14 -> {
                message.ascii("VIDEO_PROOF_REQUEST_V1");
                message.output.write(operation);
                message.uuid(request.getAsJsonObject("headers").get("X-Device-Id").getAsString());
                message.uuid(path[5]);
                message.output.writeBytes(hash(request.get("rawBody").getAsString().getBytes(StandardCharsets.UTF_8)));
            }
            default -> throw new IllegalArgumentException("Unknown operation");
        }
        return message.output.toByteArray();
    }
}
