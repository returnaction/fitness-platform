package io.github.returnaction.fitness.videoproof.capture.dto;

import static io.github.returnaction.fitness.videoproof.capture.dto.CaptureCommitmentRequest.HASH;

import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import io.github.returnaction.fitness.videoproof.capture.dto.CaptureCommitmentRequest.Int64;
import io.github.returnaction.fitness.videoproof.device.dto.BinaryTextDeserializer;
import io.github.returnaction.fitness.videoproof.shared.web.json.StrictIntegerDeserializer;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.annotation.JsonDeserialize;

/** Состав записи TVP1. Число медиачастей не включает init, размер включает его. */
public record CaptureManifest(
    @NotNull UUID attemptId,
    @NotNull UUID deviceId,
    @NotNull UUID finalPromptId,
    @NotNull @Positive @JsonDeserialize(using = StrictIntegerDeserializer.class) Integer mediaPartCount,
    @NotNull @Positive @JsonDeserialize(using = Int64.class) Long totalDurationMs,
    @NotNull @Positive @JsonDeserialize(using = Int64.class) Long totalBytes,
    @NotNull @Pattern(regexp = HASH) @JsonDeserialize(using = BinaryTextDeserializer.class) String lastCommitmentHash,
    @Size(min = 2) @JsonSetter(contentNulls = Nulls.FAIL) List<@Valid Part> parts
) {
    /** Фиксирует порядок подписанных данных. Отсутствующий список не пройдёт проверку размера. */
    public CaptureManifest {
        parts = parts == null ? List.of() : List.copyOf(parts);
    }

    /** Ссылка на принятое описание по номеру и хешу. */
    public record Part(
        @NotNull @Min(-1) @JsonDeserialize(using = StrictIntegerDeserializer.class) Integer partNumber,
        @NotNull @Pattern(regexp = HASH) @JsonDeserialize(using = BinaryTextDeserializer.class) String commitmentHash
    ) {
        /** Не включает хеш в диагностическое сообщение. */
        @Override
        public String toString() {
            return "Part[partNumber=" + partNumber + "]";
        }
    }

    /** Оставляет только количество медиачастей. */
    @Override
    public String toString() {
        return "CaptureManifest[mediaPartCount=" + mediaPartCount + "]";
    }
}
