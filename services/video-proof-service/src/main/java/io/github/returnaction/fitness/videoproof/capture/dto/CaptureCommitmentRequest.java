package io.github.returnaction.fitness.videoproof.capture.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.github.returnaction.fitness.videoproof.device.dto.BinaryTextDeserializer;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

/** Подписанное описание части без самих байтов записи. */
public record CaptureCommitmentRequest(
    @NotNull @Min(-1) @JsonDeserialize(using = Int32.class) Integer partNumber,
    @NotNull @Positive @JsonDeserialize(using = Int64.class) Long sizeBytes,
    @NotNull @PositiveOrZero @JsonDeserialize(using = Int32.class) Integer durationMs,
    @NotNull @Pattern(regexp = HASH) @JsonDeserialize(using = BinaryTextDeserializer.class) String sha256,
    @JsonProperty(required = true) @Pattern(regexp = HASH)
    @JsonDeserialize(using = BinaryTextDeserializer.class) String previousCommitmentHash,
    @NotBlank @JsonDeserialize(using = BinaryTextDeserializer.class) String signature
) {
    // Последние два бита 43-го символа Base64URL для 32 байт должны быть нулями.
    private static final String HASH = "[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]";

    /** Только служебная часть имеет нулевую длительность и начинает цепочку. */
    @AssertTrue
    private boolean isPartConsistent() {
        return partNumber != null && durationMs != null && (partNumber == -1
            ? durationMs == 0 && previousCommitmentHash == null
            : durationMs > 0 && previousCommitmentHash != null);
    }

    @Override
    public String toString() {
        return "CaptureCommitmentRequest[partNumber=" + partNumber + "]";
    }

    /** Не допускает округления JSON-дроби до другого подписанного числа. */
    static final class Int32 extends ValueDeserializer<Integer> {
        @Override
        public Integer deserialize(JsonParser parser, DeserializationContext context) {
            if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                return context.reportInputMismatch(Integer.class, "Expected int32");
            }
            return parser.getIntValue();
        }
    }

    /** Не допускает преобразования строки или дроби в подписанный размер. */
    static final class Int64 extends ValueDeserializer<Long> {
        @Override
        public Long deserialize(JsonParser parser, DeserializationContext context) {
            if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                return context.reportInputMismatch(Long.class, "Expected int64");
            }
            return parser.getLongValue();
        }
    }
}
