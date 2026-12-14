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
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;
import tools.jackson.databind.deser.jdk.UUIDDeserializer;

/** Ответ Android на одноразовое значение сервера. Цепочка начинается с сертификата ключа. */
public record RegisterDeviceRequest(
    @NotNull @JsonDeserialize(using = ChallengeId.class) UUID registrationChallengeId,
    @NotNull @Size(min = 1, max = 10) @JsonDeserialize(contentUsing = BinaryText.class)
    List<@NotEmpty String> certificateChain,
    @NotEmpty @JsonDeserialize(using = BinaryText.class) String signature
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

    /** По умолчанию Jackson также принимает UUID в Base64 и отбрасывает пробелы. */
    static final class ChallengeId extends UUIDDeserializer {
        /** Передаёт штатному разбору UUID только полную строковую запись. */
        @Override
        public UUID deserialize(JsonParser parser, DeserializationContext context) {
            if (!parser.hasToken(JsonToken.VALUE_STRING) || parser.getString().length() != 36) {
                return context.reportInputMismatch(UUID.class, "Expected UUID");
            }
            return super._deserialize(parser.getString(), context);
        }
    }

    /** Запрещает автоматическое преобразование чисел и логических значений JSON в строки Base64URL. */
    static final class BinaryText extends ValueDeserializer<String> {
        /** Читает строку без преобразований типа или содержимого. */
        @Override
        public String deserialize(JsonParser parser, DeserializationContext context) {
            if (!parser.hasToken(JsonToken.VALUE_STRING)) {
                return context.reportInputMismatch(String.class, "Expected string");
            }
            return parser.getString();
        }
    }
}
