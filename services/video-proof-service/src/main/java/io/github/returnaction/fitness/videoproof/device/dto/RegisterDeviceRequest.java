package io.github.returnaction.fitness.videoproof.device.dto;

import static io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException.Reason.INVALID_REQUEST;

import io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.annotation.JsonDeserialize;

/** Ответ Android на одноразовое значение сервера. Цепочка начинается с сертификата ключа. */
public record RegisterDeviceRequest(
    @NotNull @JsonDeserialize(using = ChallengeIdDeserializer.class)
    UUID registrationChallengeId,
    @NotNull @Size(min = 1, max = 10) @JsonDeserialize(contentUsing = BinaryTextDeserializer.class)
    List<@NotEmpty String> certificateChain,
    @NotEmpty @JsonDeserialize(using = BinaryTextDeserializer.class)
    String signature
) {
    private static final Base64.Encoder BASE64_URL = Base64.getUrlEncoder().withoutPadding();

    /** Сохраняет порядок и оставляет проверку null-элементов Bean Validation. */
    public RegisterDeviceRequest {
        certificateChain = certificateChain == null ? null : Collections.unmodifiableList(new ArrayList<>(certificateChain));
    }

    /** Возвращает байты сертификатов в порядке, переданном клиентом. */
    public List<byte[]> decodedChain() {
        return certificateChain.stream().map(RegisterDeviceRequest::decode).toList();
    }

    /** Возвращает байты подписи для проверки владения ключом. */
    public byte[] decodedSignature() {
        return decode(signature);
    }

    /** Декодер JDK принимает дополнение и ненулевые остаточные биты. Обратное кодирование их выявляет. */
    private static byte[] decode(String text) {
        byte[] bytes;
        try {
            bytes = Base64.getUrlDecoder().decode(text);
        } catch (IllegalArgumentException failure) {
            throw new DeviceVerificationException(INVALID_REQUEST);
        }
        if (!BASE64_URL.encodeToString(bytes).equals(text)) {
            throw new DeviceVerificationException(INVALID_REQUEST);
        }
        return bytes;
    }

    /** Исключает из журналов и идентификатор операции, и доказательства владения ключом. */
    @Override
    public String toString() {
        return "RegisterDeviceRequest[redacted]";
    }
}
