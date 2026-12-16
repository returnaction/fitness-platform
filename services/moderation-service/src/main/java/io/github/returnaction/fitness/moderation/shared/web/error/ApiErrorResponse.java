package io.github.returnaction.fitness.moderation.shared.web.error;

import java.util.List;

/**
 * Тело HTTP-ответа об ошибке Moderation. Клиент читает причину и ID запроса из поля {@code error}.
 */
public record ApiErrorResponse(Error error) {

    /**
     * Причина ошибки для клиента: код, сообщение, нарушения отдельных полей и ID запроса для поиска в
     * журнале.
     */
    public record Error(String code, String message, List<ErrorDetail> details, String requestId) {

        /**
         * Копирует список нарушений, чтобы состав уже подготовленного ответа оставался неизменным.
         */
        public Error {
            details = List.copyOf(details);
        }
    }

    /**
     * Одна ошибка поля. Например, путь к цели задания показывает, какое значение в программе нужно
     * исправить.
     */
    public record ErrorDetail(String field, String code) {
    }
}
