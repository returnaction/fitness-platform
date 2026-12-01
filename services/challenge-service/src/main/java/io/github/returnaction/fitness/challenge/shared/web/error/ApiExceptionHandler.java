package io.github.returnaction.fitness.challenge.shared.web.error;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.exc.MismatchedInputException;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import io.github.returnaction.fitness.challenge.publication.service.ChallengePublicationService;
import lombok.RequiredArgsConstructor;
import io.github.returnaction.fitness.challenge.publication.catalog.CatalogForbiddenException;
import io.github.returnaction.fitness.challenge.publication.catalog.CatalogUnauthenticatedException;
import io.github.returnaction.fitness.challenge.publication.catalog.CatalogUnavailableException;
import io.github.returnaction.fitness.challenge.publication.exception.IdempotencyKeyConflictException;
import io.github.returnaction.fitness.challenge.publication.exception.InsufficientCoinsException;
import io.github.returnaction.fitness.challenge.publication.exception.OperationNotFoundException;
import io.github.returnaction.fitness.challenge.publication.exception.ScheduledStartPassedException;
import io.github.returnaction.fitness.challenge.shared.web.RequestIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import io.github.returnaction.fitness.challenge.publication.exception.InvalidProgramException;
import org.springframework.validation.FieldError;
import java.util.Arrays;
import java.util.List;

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

    // Неверный формат запроса, в том числе отсутствующий Idempotency-Key или ключ не в формате UUID.
    @ExceptionHandler(
        {
            MethodArgumentTypeMismatchException.class,
            MissingRequestHeaderException.class
        })
    ResponseEntity<ApiErrorResponse> handleInvalidRequest(HttpServletRequest request) {
        return response(HttpStatus.BAD_REQUEST, "invalid_request", "Check the request format.", List.of(), request);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ApiErrorResponse> handleUnreadable(HttpMessageNotReadableException exception,
                                                       HttpServletRequest request) {
        if (!(exception.getCause() instanceof MismatchedInputException mismatch)) {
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
    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ApiErrorResponse> handleValidation(MethodArgumentNotValidException exception,
                                                      HttpServletRequest request) {
        if (hasPreviousPublication(request)) {
            return handleIdempotencyKeyConflict(request);
        }
        return validationResponse(exception.getBindingResult().getFieldErrors(), request);
    }

    @ExceptionHandler(InvalidProgramException.class)
    ResponseEntity<ApiErrorResponse> handleProgram(InvalidProgramException exception, HttpServletRequest request) {
        return validationResponse(exception.getErrors(), request);
    }

    private ResponseEntity<ApiErrorResponse> validationResponse(List<FieldError> errors, HttpServletRequest request) {
        List<ApiErrorResponse.ErrorDetail> details = errors.stream()
            .map(field -> new ApiErrorResponse.ErrorDetail(field.getField(), validationCode(field.getCode())))
            .toList();
        return response(HttpStatus.UNPROCESSABLE_CONTENT, "validation_error", "Check the submitted data.", details,
            request);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ApiErrorResponse> handleUnsupportedMediaType(HttpMediaTypeNotSupportedException exception,
                                                                HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
            .headers(exception.getHeaders())
            .header(HttpHeaders.CACHE_CONTROL, NO_STORE)
            .body(errorBody("unsupported_media_type", "Content type is not supported.", List.of(), request));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<ApiErrorResponse> handleMethodNotAllowed(HttpRequestMethodNotSupportedException exception,
                                                            HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
            .headers(exception.getHeaders())
            .header(HttpHeaders.CACHE_CONTROL, NO_STORE)
            .body(errorBody("method_not_allowed", "HTTP method is not supported.", List.of(), request));
    }

    // Клиент не принимает доступный формат ответа: не пытаемся отправить ему JSON с ошибкой.
    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    ResponseEntity<Void> handleNotAcceptable() {
        return ResponseEntity.status(HttpStatus.NOT_ACCEPTABLE)
            .header(HttpHeaders.CACHE_CONTROL, NO_STORE)
            .build();
    }

    @ExceptionHandler({AuthenticationException.class, CatalogUnauthenticatedException.class})
    ResponseEntity<ApiErrorResponse> handleAuthentication(HttpServletRequest request) {

        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
            .header(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
            .header(HttpHeaders.CACHE_CONTROL, NO_STORE)
            .body(errorBody("unauthenticated", "Authentication required.", List.of(), request));
    }

    @ExceptionHandler({AccessDeniedException.class, CatalogForbiddenException.class})
    ResponseEntity<ApiErrorResponse> handleAccessDenied(HttpServletRequest request) {
        return response(HttpStatus.FORBIDDEN, "forbidden", "Access denied.", List.of(), request);
    }

    @ExceptionHandler(OperationNotFoundException.class)
    ResponseEntity<ApiErrorResponse> handleOperationNotFound(HttpServletRequest request) {
        return response(HttpStatus.NOT_FOUND, "operation_not_found",
            "Операция не найдена.", List.of(), request);
    }

    @ExceptionHandler(InsufficientCoinsException.class)
    ResponseEntity<ApiErrorResponse> handleInsufficientCoins(HttpServletRequest request) {
        return response(HttpStatus.CONFLICT, "insufficient_coins",
            "Недостаточно монет.", List.of(), request);
    }

    @ExceptionHandler(IdempotencyKeyConflictException.class)
    ResponseEntity<ApiErrorResponse> handleIdempotencyKeyConflict(HttpServletRequest request) {
        return response(HttpStatus.CONFLICT, "idempotency_key_conflict",
            "Этот ключ уже использован с другими данными.", List.of(), request);
    }

    @ExceptionHandler(ScheduledStartPassedException.class)
    ResponseEntity<ApiErrorResponse> handleScheduledStartPassed(HttpServletRequest request) {
        return response(HttpStatus.CONFLICT, "scheduled_start_passed",
            "Время старта уже наступило. Ставка возвращена. Выберите новое время старта.", List.of(), request);
    }

    @ExceptionHandler(CatalogUnavailableException.class)
    ResponseEntity<ApiErrorResponse> handleCatalogUnavailable(HttpServletRequest request) {
        log.warn("Exercise Catalog temporarily unavailable, request_id={}", requestId(request));
        return response(HttpStatus.SERVICE_UNAVAILABLE, "catalog_unavailable",
            "Exercise catalog is temporarily unavailable.", List.of(), request);
    }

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

    private ResponseEntity<ApiErrorResponse> response(HttpStatus status,
                                                      String code,
                                                      String message,
                                                      List<ApiErrorResponse.ErrorDetail> details,
                                                      HttpServletRequest request) {

        return ResponseEntity.status(status)
            .header(HttpHeaders.CACHE_CONTROL, NO_STORE)
            .body(errorBody(code, message, details, request));
    }

    private ApiErrorResponse errorBody(String code,
                                       String message,
                                       List<ApiErrorResponse.ErrorDetail> details,
                                       HttpServletRequest request) {

        return new ApiErrorResponse(new ApiErrorResponse.Error(code, message, details, requestId(request)));
    }

    private String requestId(HttpServletRequest request) {
        return (String) request.getAttribute(RequestIdFilter.REQUEST_ID_ATTRIBUTE);
    }
}
