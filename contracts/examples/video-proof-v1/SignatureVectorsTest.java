import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

/** Проверка формата подписи T004 на JVM, без доверия к тестовому сертификату в приложении. */
public final class SignatureVectorsTest {
    private static final KotlinVectors KOTLIN = KotlinVectors.INSTANCE;

    private static void require(boolean valid, String field) {
        if (!valid) {
            throw new AssertionError(field);
        }
    }

    private static boolean verify(byte[] bytes, byte[] signature, PublicKey key) throws GeneralSecurityException {
        Signature verifier = Signature.getInstance("SHA256withECDSA");
        verifier.initVerify(key);
        verifier.update(bytes);
        return verifier.verify(signature);
    }

    private static void checkSignatures(byte[] signature, byte[] javaBytes, byte[] kotlinBytes,
                                        PublicKey fixtureKey, KeyPair temporary) throws GeneralSecurityException {
        require(verify(javaBytes, signature, fixtureKey), "Java signature");
        require(KOTLIN.verify(kotlinBytes, signature, fixtureKey), "Kotlin signature");
        require(!verify(javaBytes, signature, temporary.getPublic()), "wrong signer");

        byte[] fromKotlin = KOTLIN.sign(kotlinBytes, temporary.getPrivate());
        require(verify(javaBytes, fromKotlin, temporary.getPublic()), "Kotlin to Java");
        Signature signer = Signature.getInstance("SHA256withECDSA");
        signer.initSign(temporary.getPrivate());
        signer.update(javaBytes);
        require(KOTLIN.verify(kotlinBytes, signer.sign(), temporary.getPublic()), "Java to Kotlin");
    }

    private static void checkMutations(int operation, byte[] bytes, byte[] signature,
                                       PublicKey key) throws GeneralSecurityException {
        // Отсчёт от конца подписываемых байтов исключает зависимость от длины префикса.
        byte[] changed = bytes.clone();
        changed[changed.length - 1] ^= 1;
        require(!verify(changed, signature, key), "changed signed field");
        if (operation == 9) {
            int pairSize = Integer.BYTES + 32;
            int lastPair = bytes.length - pairSize;
            changed = bytes.clone();
            System.arraycopy(bytes, lastPair, changed, lastPair - pairSize, pairSize);
            System.arraycopy(bytes, lastPair - pairSize, changed, lastPair, pairSize);
            require(!verify(changed, signature, key), "manifest order");
            changed = bytes.clone();
            changed["VIDEO_PROOF_FINISH_V1".length()] ^= 1;
            require(!verify(changed, signature, key), "manifest attemptId");
        }
        if (operation >= 11) {
            changed = bytes.clone();
            int resourceOffset = bytes.length - 32 - 16; // SHA-256 и предшествующий ему UUID ресурса
            changed[resourceOffset] ^= 1;
            require(!verify(changed, signature, key), "resource ID");
            for (int other = 11; other <= 14; other++) {
                if (operation != other) {
                    changed = bytes.clone();
                    changed["VIDEO_PROOF_REQUEST_V1".length()] = (byte) other;
                    require(!verify(changed, signature, key), "different HTTP operation");
                }
            }
        }
    }

    private static void checkHttp(JsonObject example, JsonObject request, PublicKey key) throws GeneralSecurityException {
        int operation = request.get("operation").getAsInt();
        String actual = request.get("method").getAsString() + " " + request.get("path").getAsString();
        String route = switch (operation) {
            case 11 -> "GET /api/v1/video-proof/capture-attempts/";
            case 12, 13 -> "POST /api/v1/video-proof/submissions/";
            case 14 -> "GET /api/v1/video-proof/submissions/";
            default -> throw new IllegalArgumentException("Unknown route");
        };
        String suffix = switch (operation) {
            case 12 -> "/upload-urls";
            case 13 -> "/confirm-parts";
            default -> "";
        };
        require(actual.matches(route + "[a-f0-9-]{36}" + suffix), "HTTP method and path");
        String raw = request.get("rawBody").getAsString();
        if (operation == 11 || operation == 14) {
            require(raw.isEmpty() && request.get("body").isJsonNull(), "GET body");
        } else {
            require(JsonParser.parseString(raw).equals(request.get("body")), "raw JSON");
            JsonObject changed = request.deepCopy();
            changed.addProperty("rawBody", raw + " ");
            byte[] signature = JavaVectors.decode(request.getAsJsonObject("headers").get("X-Device-Signature"));
            require(!verify(JavaVectors.encode(example, changed), signature, key), "reserialized body");
        }
    }

    private static void checkCommitment(JsonObject request, List<String> hashes) throws GeneralSecurityException {
        JsonObject body = request.getAsJsonObject("body");
        int number = body.get("partNumber").getAsInt();
        require(number == hashes.size() - 1, "part order");
        JsonElement previous = body.get("previousCommitmentHash");
        require(number < 0 ? previous.isJsonNull() : hashes.getLast().equals(previous.getAsString()), "chain");
        byte[] sample = new byte[body.get("sizeBytes").getAsInt()];
        Arrays.fill(sample, (byte) (number + 1));
        byte[] hash = JavaVectors.hash(sample);
        require(Arrays.equals(hash, JavaVectors.decode(body.get("sha256"))), "part hash");
        require(Base64.getEncoder().encodeToString(hash).equals(request.get("s3Checksum").getAsString()), "S3");
        hashes.add(request.get("signingSha256").getAsString());
    }

    private static void checkManifest(JsonObject request, List<String> hashes) {
        JsonObject manifest = request.getAsJsonObject("body").getAsJsonObject("manifest");
        require(hashes.getLast().equals(manifest.get("lastCommitmentHash").getAsString()), "last commitment");
        JsonArray parts = manifest.getAsJsonArray("parts");
        require(parts.size() == hashes.size(), "manifest count");
        require(parts.size() == manifest.get("mediaPartCount").getAsInt() + 1, "media count");
        for (int index = 0; index < parts.size(); index++) {
            JsonObject part = parts.get(index).getAsJsonObject();
            require(part.get("partNumber").getAsInt() == index - 1, "manifest order");
            require(hashes.get(index).equals(part.get("commitmentHash").getAsString()), "manifest hash");
        }
    }

    /** Проверяет примеры из vectors.json и печатает только число проверенных запросов. */
    public static void main(String[] args) throws Exception {
        JsonObject example = JsonParser.parseString(Files.readString(Path.of("vectors.json"))).getAsJsonObject();
        JsonArray vectors = example.getAsJsonArray("vectors");
        PublicKey key = JavaVectors.certificateKey(vectors.get(0).getAsJsonObject().getAsJsonObject("body"));
        require(Arrays.equals(key.getEncoded(), JavaVectors.decode(example.get("publicKeySpki"))), "SPKI");
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair temporary = generator.generateKeyPair();
        List<Integer> operations = new ArrayList<>();
        List<String> hashes = new ArrayList<>();
        long totalBytes = 0;
        long totalDurationMs = 0;
        for (JsonElement element : vectors) {
            JsonObject request = element.getAsJsonObject();
            int operation = request.get("operation").getAsInt();
            operations.add(operation);
            byte[] expected = JavaVectors.decode(request.get("signingBytes"));
            byte[] javaBytes = JavaVectors.encode(example, request);
            byte[] kotlinBytes = KOTLIN.encode(example, request);
            require(Arrays.equals(expected, javaBytes), "Java bytes " + operation);
            require(Arrays.equals(expected, kotlinBytes), "Kotlin bytes " + operation);
            require(Arrays.equals(JavaVectors.hash(expected), JavaVectors.decode(request.get("signingSha256"))), "hash");
            byte[] signature = JavaVectors.decode(operation < 11
                    ? request.getAsJsonObject("body").get("signature")
                    : request.getAsJsonObject("headers").get("X-Device-Signature"));
            checkSignatures(signature, javaBytes, kotlinBytes, key, temporary);
            checkMutations(operation, expected, signature, key);
            if (operation >= 11) {
                checkHttp(example, request, key);
            }
            if (operation == 7) {
                checkCommitment(request, hashes);
                JsonObject body = request.getAsJsonObject("body");
                totalBytes += body.get("sizeBytes").getAsLong();
                totalDurationMs += body.get("durationMs").getAsLong();
            }
            if (operation == 9) {
                checkManifest(request, hashes);
                JsonObject manifest = request.getAsJsonObject("body").getAsJsonObject("manifest");
                require(totalBytes == manifest.get("totalBytes").getAsLong(), "total bytes");
                require(totalDurationMs == manifest.get("totalDurationMs").getAsLong(), "total duration");
            }
        }
        require(operations.equals(List.of(3, 5, 6, 7, 7, 8, 7, 9, 10, 11, 12, 13, 14)), "coverage");
        System.out.println("TVP1 Kotlin / Java OK: " + vectors.size() + " vectors");
    }
}
