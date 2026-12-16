package io.github.returnaction.fitness.moderation.shared.web.error;

import io.github.returnaction.fitness.moderation.review.exception.ReviewException;
import io.github.returnaction.fitness.moderation.shared.web.RequestIdFilter;
import io.grpc.StatusRuntimeException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import tools.jackson.databind.exc.MismatchedInputException;

/** Преобразует ошибки фильтров и MVC в безопасные ответы v1. */
@Slf4j
@RestControllerAdvice
public class ApiExceptionHandler {

    /** Передаёт причину отказа без содержимого карточки. */
    @ExceptionHandler(ReviewException.class)
    ResponseEntity<ApiErrorResponse> review(ReviewException failure, HttpServletRequest request) {
        String code = failure.getMessage();
        return switch (code) {
            case "invalid_request" -> invalid(request);
            case "invalid_cursor" -> response(400, code, "Неверный курсор.", request);
            case "case_not_found" -> response(404, code, "Карточка недоступна.", request);
            case "validation_error" -> validation(request);
            case "dependency_unavailable" -> unavailable(request);
            case "case_conflict", "admission_inactive", "idempotency_key_conflict" ->
                response(409, code, "Конфликт команды. Обновите очередь.", request);
            default -> unexpected(failure, request);
        };
    }

    /** Требует Bearer при отсутствии аутентификации. */
    @ExceptionHandler(AuthenticationException.class)
    ResponseEntity<ApiErrorResponse> unauthorized(HttpServletRequest request) {
        return response(401, "unauthenticated", "Требуется вход.", request);
    }

    /** Отказывает при недостаточных правах. */
    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ApiErrorResponse> forbidden(HttpServletRequest request) {
        return response(403, "forbidden", "Недостаточно прав.", request);
    }

    /** Отличает ошибку формата наблюдения от ошибки разбора запроса. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ApiErrorResponse> malformed(HttpMessageNotReadableException failure, HttpServletRequest request) {
        if (failure.getCause() instanceof MismatchedInputException mismatch && mismatch.getPath().stream()
                .anyMatch(field -> "observed".equals(field.getPropertyName()))) {
            return validation(request);
        }
        return invalid(request);
    }

    /** Параметры, заголовок или тело вне контракта. */
    @ExceptionHandler({HandlerMethodValidationException.class, MethodArgumentTypeMismatchException.class,
        ServletRequestBindingException.class, HttpMediaTypeNotSupportedException.class})
    ResponseEntity<ApiErrorResponse> invalid(HttpServletRequest request) {
        return response(400, "invalid_request", "Неверный запрос.", request);
    }

    /** Возвращает 422 для ошибочного решения. */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ApiErrorResponse> validation(HttpServletRequest request) {
        return response(422, "validation_error", "Проверьте поля решения.", request);
    }

    /** Зависимость не подтвердила доступность или право. */
    @ExceptionHandler({StatusRuntimeException.class, DataAccessResourceFailureException.class,
        CannotCreateTransactionException.class})
    ResponseEntity<ApiErrorResponse> unavailable(HttpServletRequest request) {
        return response(503, "dependency_unavailable", "Повторите запрос позже.", request);
    }

    /** Не пишет в лог входные поля, SQL или исключение с телом запроса. */
    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiErrorResponse> unexpected(Exception failure, HttpServletRequest request) {
        log.error("Ошибка проверки видео request_id={} type={}",
            request.getAttribute(RequestIdFilter.REQUEST_ID_ATTRIBUTE), failure.getClass().getName());
        return response(500, "internal_error", "Не удалось выполнить запрос.", request);
    }

    /** Отключает кеширование ошибок до и после входа в MVC. */
    private ResponseEntity<ApiErrorResponse> response(int status, String code, String message,
                                                      HttpServletRequest request) {
        String id = (String) request.getAttribute(RequestIdFilter.REQUEST_ID_ATTRIBUTE);
        ResponseEntity.BodyBuilder response = ResponseEntity.status(status).header(HttpHeaders.CACHE_CONTROL, "no-store");
        if (status == 401) {
            response.header(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        }
        return response.body(new ApiErrorResponse(new ApiErrorResponse.Error(code, message, List.of(), id)));
    }
}
