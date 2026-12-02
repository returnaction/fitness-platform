package io.github.returnaction.fitness.challenge.publication.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.returnaction.fitness.challenge.shared.web.error.ApiErrorResponse;
import java.util.UUID;

/**
 * Ответ автору при запросе статуса. Для ожидания содержит ID и статус, для успеха добавляет результат, а
 * при отказе — причину.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record OperationResponse<T>(UUID operationId, String status, T result, ApiErrorResponse.Error error) {
}
