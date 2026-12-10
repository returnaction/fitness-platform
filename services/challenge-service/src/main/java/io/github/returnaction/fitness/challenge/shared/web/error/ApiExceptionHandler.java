package io.github.returnaction.fitness.challenge.shared.web.error;

import io.github.returnaction.fitness.challenge.discovery.exception.ChallengeDetailStatusException;
import io.github.returnaction.fitness.challenge.discovery.exception.ChallengeNotFoundException;
import io.github.returnaction.fitness.challenge.discovery.exception.DetailUnavailableException;
import io.github.returnaction.fitness.challenge.join.exception.JoinRejectedException;
import io.github.returnaction.fitness.challenge.publication.exception.CatalogForbiddenException;
import io.github.returnaction.fitness.challenge.publication.exception.CatalogUnauthenticatedException;
import io.github.returnaction.fitness.challenge.publication.exception.CatalogUnavailableException;
import io.github.returnaction.fitness.challenge.publication.exception.IdempotencyKeyConflictException;
import io.github.returnaction.fitness.challenge.publication.exception.InsufficientCoinsException;
import io.github.returnaction.fitness.challenge.publication.exception.InvalidProgramException;
import io.github.returnaction.fitness.challenge.publication.exception.OperationNotFoundException;
import io.github.returnaction.fitness.challenge.publication.exception.ScheduledStartPassedException;
import io.github.returnaction.fitness.challenge.publication.service.ChallengePublicationService;
import io.github.returnaction.fitness.challenge.shared.web.RequestIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.exc.MismatchedInputException;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * Превращает ошибки HTTP API Challenge в единый ответ с кодом ошибки и requestId.
 * Технические подробности не отправляются клиенту. Ответы с ошибками не кешируются,
 * даже если ошибка возникла до выполнения MVC-interceptors.
 */
@RequiredArgsConstructor
@Slf4j
@RestControllerAdvice
public class ApiExceptionHandler {

    private final ChallengePublicationService publications;

    private static final String NO_STORE = "no-store";

    @ExceptionHandler(ChallengeNotFoundException.class)
    ResponseEntity<ApiErrorResponse> handleChallengeNotFound(HttpServletRequest request) {
        return response(HttpStatus.NOT_FOUND, "challenge_not_found", "Челлендж не найден.", List.of(), request);
    }

    @ExceptionHandler(ChallengeDetailStatusException.class)
    ResponseEntity<ApiErrorResponse> handleChallengeDetailStatus(HttpServletRequest request) {
        return response(HttpStatus.CONFLICT, "recruitment_closed",
            "Карточка недоступна в текущем статусе челленджа.", List.of(), request);
    }

    /**
     * Возвращает код отказа чтения карточки с идентификатором запроса.
     */
    @ExceptionHandler(DetailUnavailableException.class)
    ResponseEntity<ApiErrorResponse> handleDetailUnavailable(DetailUnavailableException failure, HttpServletRequest request) {
        return response(HttpStatus.SERVICE_UNAVAILABLE, failure.getMessage(),
            "Карточка временно недоступна.", List.of(), request);
    }

    /**
     * Возвращает причину отказа во вступлении.
     */
    @ExceptionHandler(JoinRejectedException.class)
    ResponseEntity<ApiErrorResponse> handleJoinRejected(JoinRejectedException exception, HttpServletRequest request) {
        String code = exception.getMessage();
        HttpStatus status = "challenge_not_found".equals(code) ? HttpStatus.NOT_FOUND : HttpStatus.CONFLICT;
        return response(status, code, JoinRejectedException.description(code), List.of(), request);
    }

    /**
     * Возвращает 503, если не удалось открыть транзакцию или пропало соединение с БД.
     */
    @ExceptionHandler({CannotCreateTransactionException.class, DataAccessResourceFailureException.class})
    ResponseEntity<ApiErrorResponse> handleDatabaseUnavailable(HttpServletRequest request) {

        return response(
            HttpStatus.SERVICE_UNAVAILABLE,
            "service_unavailable",
            "База данных временно недоступна",
            List.of(),
            request);
    }

    @ExceptionHandler(JpaSystemException.class)
    ResponseEntity<ApiErrorResponse> handleJpaFailure(JpaSystemException failure, HttpServletRequest request) {
        // Потеря соединения может сорвать и откат: наружу выходит ошибка завершения транзакции.
        if (failure.getCause() instanceof org.hibernate.TransactionException
            && failure.getMostSpecificCause() instanceof java.sql.SQLException sql
            && (sql.getSQLState() == null || sql.getSQLState().startsWith("08"))) {
            return handleDatabaseUnavailable(request);
        }
        return handleUnexpected(failure, request);
    }

    // Неверный формат запроса, в том числе отсутствующий Idempotency-Key или ключ не в формате UUID.

    /**
     * Возвращает HTTP 400, если обязательный заголовок отсутствует или параметр запроса имеет неверный
     * формат.
     */
    @ExceptionHandler(
        {
            MethodArgumentTypeMismatchException.class,
            HandlerMethodValidationException.class,
            ServletRequestBindingException.class
        })
    ResponseEntity<ApiErrorResponse> handleInvalidRequest(HttpServletRequest request) {
        return response(HttpStatus.BAD_REQUEST, "invalid_request", "Check the request format.", List.of(), request);
    }

    /**
     * Разбирает ошибку чтения тела запроса.
     *
     * <ol>
     *   <li>Если Jackson не сообщил об ошибке привязки поля, возвращает HTTP 400.</li>
     *   <li>Если автор уже использовал этот ключ, возвращает конфликт.</li>
     *   <li>Для новой заявки восстанавливает путь к полю из ответа Jackson и передаёт нарушение в ответ о
     *       неверной программе.</li>
     * </ol>
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ApiErrorResponse> handleUnreadable(HttpMessageNotReadableException exception,
                                                      HttpServletRequest request) {
        if (request.getRequestURI().endsWith("/joins") || !(exception.getCause() instanceof MismatchedInputException mismatch)) {
            return handleInvalidRequest(request);
        }
        if (hasPreviousPublication(request)) {
            return handleIdempotencyKeyConflict(request);
        }
        StringBuilder path = new StringBuilder();
        for (JacksonException.Reference part : mismatch.getPath()) {
            if (part.getPropertyName() == null) {
                path.append('[').append(part.getIndex()).append(']');
            } else {
                if (!path.isEmpty()) {
                    path.append('.');
                }
                path.append(part.getPropertyName());
            }
        }
        String field = path.isEmpty() ? "program" : path.toString();
        String code = switch (field) {
            case "start.scheduledAt" -> "invalid_format";
            case "start.extension.intervalSeconds" -> mismatch.getOriginalMessage().startsWith("Missing required")
                ? "required" : "invalid_value";
            default -> "invalid_value";
        };
        return handleProgram(new InvalidProgramException(field, code), request);
    }

    /**
     * По автору из контекста и ключу из заголовка проверяет, была ли такая заявка. Используется, когда
     * контроллер ещё не получил корректный DTO.
     */
    private boolean hasPreviousPublication(HttpServletRequest request) {
        if (!(request.getUserPrincipal() instanceof Authentication authentication)
            || !(authentication.getPrincipal() instanceof UUID author)) {
            return false;
        }
        String header = request.getHeader("Idempotency-Key");
        if (header == null) {
            return false;
        }
        try {
            UUID key = UUID.fromString(header.trim());
            return publications.hasOperation(author, key);
        } catch (IllegalArgumentException invalidKey) {
            return false;
        }
    }

    // Тело прочитано, но поля не прошли валидацию. Значения полей и тексты исключений не возвращаем.

    /**
     * При ошибках проверки DTO возвращает конфликт для ранее занятого ключа. Для новой заявки формирует
     * список полей, которые нужно исправить.
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ApiErrorResponse> handleValidation(MethodArgumentNotValidException exception,
                                                      HttpServletRequest request) {
        if (hasPreviousPublication(request)) {
            return handleIdempotencyKeyConflict(request);
        }
        return validationResponse(exception.getBindingResult().getFieldErrors(), request);
    }

    /**
     * Передаёт нарушения правил программы в ответ с путями полей и кодами ошибок.
     */
    @ExceptionHandler(InvalidProgramException.class)
    ResponseEntity<ApiErrorResponse> handleProgram(InvalidProgramException exception, HttpServletRequest request) {
        return validationResponse(exception.getErrors(), request);
    }

    /**
     * Собирает HTTP 422: для каждого нарушения включает путь поля и публичный код, по которому клиент
     * может показать подсказку.
     */
    private ResponseEntity<ApiErrorResponse> validationResponse(List<FieldError> errors, HttpServletRequest request) {
        List<ApiErrorResponse.ErrorDetail> details = errors.stream()
            .map(field -> new ApiErrorResponse.ErrorDetail(field.getField(), validationCode(field.getCode())))
            .toList();
        return response(HttpStatus.UNPROCESSABLE_CONTENT, "validation_error", "Check the submitted data.", details,
            request);
    }

    /**
     * Возвращает HTTP 415, когда формат тела запроса не поддерживается, и сохраняет заголовки Spring со
     * сведениями о поддерживаемых форматах.
     */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ApiErrorResponse> handleUnsupportedMediaType(HttpMediaTypeNotSupportedException exception,
                                                                HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
            .headers(exception.getHeaders())
            .header(HttpHeaders.CACHE_CONTROL, NO_STORE)
            .body(errorBody("unsupported_media_type", "Content type is not supported.", List.of(), request));
    }

    /**
     * Возвращает HTTP 405 и заголовки Spring с разрешёнными методами для этого пути.
     */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<ApiErrorResponse> handleMethodNotAllowed(HttpRequestMethodNotSupportedException exception,
                                                            HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
            .headers(exception.getHeaders())
            .header(HttpHeaders.CACHE_CONTROL, NO_STORE)
            .body(errorBody("method_not_allowed", "HTTP method is not supported.", List.of(), request));
    }

    // Клиент не принимает доступный формат ответа: не пытаемся отправить ему JSON с ошибкой.

    /**
     * Возвращает HTTP 406 с пустым телом, если клиент не принимает доступный формат ответа.
     */
    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    ResponseEntity<Void> handleNotAcceptable() {
        return ResponseEntity.status(HttpStatus.NOT_ACCEPTABLE)
            .header(HttpHeaders.CACHE_CONTROL, NO_STORE)
            .build();
    }

    /**
     * Возвращает HTTP 401 с заголовком Bearer, когда Challenge или Catalog отклонил аутентификацию.
     */
    @ExceptionHandler({AuthenticationException.class, CatalogUnauthenticatedException.class})
    ResponseEntity<ApiErrorResponse> handleAuthentication(HttpServletRequest request) {

        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
            .header(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
            .header(HttpHeaders.CACHE_CONTROL, NO_STORE)
            .body(errorBody("unauthenticated", "Authentication required.", List.of(), request));
    }

    /**
     * Возвращает HTTP 403, если доступ запрещён в Challenge или Catalog.
     */
    @ExceptionHandler({AccessDeniedException.class, CatalogForbiddenException.class})
    ResponseEntity<ApiErrorResponse> handleAccessDenied(HttpServletRequest request) {
        return response(HttpStatus.FORBIDDEN, "forbidden", "Access denied.", List.of(), request);
    }

    /**
     * Возвращает одинаковый HTTP 404 для неизвестной заявки и для заявки другого автора.
     */
    @ExceptionHandler(OperationNotFoundException.class)
    ResponseEntity<ApiErrorResponse> handleOperationNotFound(HttpServletRequest request) {
        return response(HttpStatus.NOT_FOUND, "operation_not_found",
            "Операция не найдена.", List.of(), request);
    }

    /**
     * Сообщает автору кодом HTTP 409, что средств на ставку не хватило.
     */
    @ExceptionHandler(InsufficientCoinsException.class)
    ResponseEntity<ApiErrorResponse> handleInsufficientCoins(HttpServletRequest request) {
        return response(HttpStatus.CONFLICT, "insufficient_coins",
            "Недостаточно монет.", List.of(), request);
    }

    /**
     * Возвращает HTTP 409, когда тот же автор использовал прежний ключ с другим содержимым.
     */
    @ExceptionHandler(IdempotencyKeyConflictException.class)
    ResponseEntity<ApiErrorResponse> handleIdempotencyKeyConflict(HttpServletRequest request) {
        return response(HttpStatus.CONFLICT, "idempotency_key_conflict",
            "Этот ключ уже использован с другими данными.", List.of(), request);
    }

    /**
     * Сообщает автору, что время старта уже наступило, а зарезервированная ставка возвращена.
     */
    @ExceptionHandler(ScheduledStartPassedException.class)
    ResponseEntity<ApiErrorResponse> handleScheduledStartPassed(HttpServletRequest request) {
        return response(HttpStatus.CONFLICT, "scheduled_start_passed",
            "Время старта уже наступило. Ставка возвращена. Выберите новое время старта.", List.of(), request);
    }

    /**
     * Записывает ID запроса в журнал и возвращает HTTP 503, когда каталог упражнений временно недоступен.
     */
    @ExceptionHandler(CatalogUnavailableException.class)
    ResponseEntity<ApiErrorResponse> handleCatalogUnavailable(HttpServletRequest request) {
        log.warn("Exercise Catalog temporarily unavailable, request_id={}", requestId(request));
        return response(HttpStatus.SERVICE_UNAVAILABLE, "catalog_unavailable",
            "Exercise catalog is temporarily unavailable.", List.of(), request);
    }

    /**
     * При неожиданном сбое записывает в журнал ID запроса, типы исключений и стек вызовов. Клиенту
     * возвращает общий HTTP 500 без внутренних подробностей.
     */
    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiErrorResponse> handleUnexpected(Exception exception, HttpServletRequest request) {

        // Пишем тип ошибки, тип причины и места вызовов, но не сообщения исключений:
        // сообщения могут содержать SQL, параметры запроса и другие приватные данные.
        Throwable cause = exception.getCause();
        log.error("Unhandled request failure, request_id={}, error_type={}, cause_type={}, stack_trace={}",
            requestId(request), exception.getClass().getName(),
            cause == null ? "none" : cause.getClass().getName(),
            Arrays.toString(exception.getStackTrace()));

        return response(HttpStatus.INTERNAL_SERVER_ERROR, "internal_error", "Unexpected server error.", List.of(),
            request);
    }

    /**
     * Переводит название нарушения в короткий код для клиента, например ограничение размера в {@code
     * invalid_length}.
     */
    private String validationCode(String constraint) {
        return switch (constraint) {
            case "NotNull", "NotBlank", "NotEmpty", "required" -> "required";
            case "Size", "CodePointLength", "invalid_length" -> "invalid_length";
            case "Pattern", "Email", "invalid_format" -> "invalid_format";
            case "Min", "Max", "DecimalMin", "DecimalMax", "Positive", "PositiveOrZero", "Negative", "NegativeOrZero",
                 "out_of_range" -> "out_of_range";
            case null, default -> "invalid_value";
        };
    }

    /**
     * Собирает HTTP-ответ с выбранным статусом, телом ошибки и запретом кеширования.
     */
    private ResponseEntity<ApiErrorResponse> response(HttpStatus status,
                                                      String code,
                                                      String message,
                                                      List<ApiErrorResponse.ErrorDetail> details,
                                                      HttpServletRequest request) {

        return ResponseEntity.status(status)
            .header(HttpHeaders.CACHE_CONTROL, NO_STORE)
            .body(errorBody(code, message, details, request));
    }

    /**
     * Объединяет код, сообщение, сведения о полях и ID текущего запроса в тело ошибки.
     */
    private ApiErrorResponse errorBody(String code,
                                       String message,
                                       List<ApiErrorResponse.ErrorDetail> details,
                                       HttpServletRequest request) {

        return new ApiErrorResponse(new ApiErrorResponse.Error(code, message, details, requestId(request)));
    }

    /**
     * Читает ID, который входной фильтр уже присвоил запросу.
     */
    private String requestId(HttpServletRequest request) {
        return (String) request.getAttribute(RequestIdFilter.REQUEST_ID_ATTRIBUTE);
    }
}
