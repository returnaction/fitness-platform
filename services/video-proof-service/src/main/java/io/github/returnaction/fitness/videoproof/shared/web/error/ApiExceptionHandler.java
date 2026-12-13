package io.github.returnaction.fitness.videoproof.shared.web.error;

import io.github.returnaction.fitness.videoproof.shared.web.RequestIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** Формирует одинаковые ответы для ошибок до и внутри MVC. */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final String NO_STORE = "no-store";

    /**
     * Возвращает HTTP 401 и указывает схему аутентификации Bearer.
     */
    @ExceptionHandler(AuthenticationException.class)
    ResponseEntity<ApiErrorResponse> handleAuthentication(HttpServletRequest request) {

        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
            .header(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
            .header(HttpHeaders.CACHE_CONTROL, NO_STORE)
            .body(errorBody("invalid_access_token", "Authentication required.", List.of(), request));
    }

    /** Для закрытых путей Spring Security отклоняет и анонимные, и авторизованные запросы. */
    @ExceptionHandler({AccessDeniedException.class, InsufficientAuthenticationException.class})
    ResponseEntity<ApiErrorResponse> handleAccessDenied(HttpServletRequest request) {
        return response(HttpStatus.FORBIDDEN, "forbidden", "Access denied.", List.of(), request);
    }

    /**
     * Возвращает HTTP 400 при неверном формате запроса.
     */
    @ExceptionHandler({InvalidRequestException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<ApiErrorResponse> handleInvalidRequest(HttpServletRequest request) {
        return response(HttpStatus.BAD_REQUEST, "invalid_request", "Check the request format.", List.of(), request);
    }

    /**
     * Возвращает HTTP 413 при превышении лимита размера тела запроса.
     */
    @ExceptionHandler(RequestTooLargeException.class)
    ResponseEntity<ApiErrorResponse> handleRequestTooLarge(HttpServletRequest request) {
        return response(HttpStatus.CONTENT_TOO_LARGE, "request_too_large", "Request could not be completed.",
            List.of(), request);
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
