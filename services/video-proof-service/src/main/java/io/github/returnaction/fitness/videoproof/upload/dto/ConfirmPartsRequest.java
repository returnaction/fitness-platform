package io.github.returnaction.fitness.videoproof.upload.dto;

import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import io.github.returnaction.fitness.videoproof.shared.web.json.StrictIntegerDeserializer;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.annotation.JsonDeserialize;

/** Номера из подписанного манифеста и необязательные подсказки для поиска конкретных версий. */
public record ConfirmPartsRequest(@JsonSetter(contentNulls = Nulls.FAIL) List<Part> parts) {
    /** Пустую партию и отсутствие списка отклоняем вместе при проверке лимита. */
    public ConfirmPartsRequest {
        parts = parts == null ? List.of() : List.copyOf(parts);
    }

    /** Отсутствие versionId допустимо, явный JSON null и преобразование чисел в строки запрещены. */
    public record Part(@JsonDeserialize(using = StrictIntegerDeserializer.class) Integer partNumber,
                       JsonNode versionId) {
        /** Проверяет типы без приведения скалярных значений JSON. */
        public boolean valid() {
            return partNumber != null && (versionId == null || versionId.isString() && !versionId.asString().isBlank());
        }

        /** При потере ответа PUT версию определяет сервер. */
        public String hint() {
            return versionId == null ? null : versionId.asString();
        }
    }
}
