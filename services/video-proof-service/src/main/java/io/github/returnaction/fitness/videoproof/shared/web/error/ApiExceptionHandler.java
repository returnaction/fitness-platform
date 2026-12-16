package io.github.returnaction.fitness.videoproof.shared.web.error;

import io.github.returnaction.fitness.videoproof.capture.exception.CaptureException;
import io.github.returnaction.fitness.videoproof.capture.exception.UnexpectedPartNumberException;
import io.github.returnaction.fitness.videoproof.device.exception.DeviceRegistrationConflictException;
import io.github.returnaction.fitness.videoproof.device.exception.RegistrationChallengeConsumedException;
import io.github.returnaction.fitness.videoproof.device.exception.RegistrationChallengeExpiredException;
import io.github.returnaction.fitness.videoproof.device.exception.RegistrationChallengeNotFoundException;
import io.github.returnaction.fitness.videoproof.device.exception.RegistrationRateLimitExceededException;
import io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException;
import io.github.returnaction.fitness.videoproof.playback.exception.PlaybackNotFoundException;
import io.github.returnaction.fitness.videoproof.playback.exception.PlaybackUnavailableException;
import io.github.returnaction.fitness.videoproof.preparation.client.ChallengeUnavailableException;
import io.github.returnaction.fitness.videoproof.preparation.exception.TaskNotFoundException;
import io.github.returnaction.fitness.videoproof.preparation.exception.TaskPreparationConflictException;
import io.github.returnaction.fitness.videoproof.shared.web.RequestIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** Формирует одинаковые ответы для ошибок до и внутри MVC. */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final String NO_STORE = "no-store";

    /** Только при пропуске части номер должен быть на одном уровне с error. */
    record UnexpectedPartNumberResponse(ApiErrorResponse.Error error, int expectedPartNumber) {
    }

    @ExceptionHandler(UnexpectedPartNumberException.class)
    ResponseEntity<UnexpectedPartNumberResponse> handleMissingPart(UnexpectedPartNumberException failure,
                                                                  HttpServletRequest request) {
        ApiErrorResponse body = errorBody("unexpected_part_number", "Сначала отправьте описание предыдущей части",
            List.of(), request);
        return ResponseEntity.status(HttpStatus.CONFLICT).header(HttpHeaders.CACHE_CONTROL, NO_STORE)
            .body(new UnexpectedPartNumberResponse(body.error(), failure.getExpectedPartNumber()));
    }

    /** При отсутствии ресурса не раскрывает принадлежность другому игроку. */
    @ExceptionHandler(CaptureException.class)
    ResponseEntity<ApiErrorResponse> handleCapture(CaptureException failure, HttpServletRequest request) {
        String code = failure.getMessage();
        HttpStatus status = switch (code) {
            case "invalid_request" -> HttpStatus.BAD_REQUEST;
            case "invalid_manifest" -> HttpStatus.UNPROCESSABLE_CONTENT;
            case "capture_attempt_not_found", "capture_prompt_not_found", "device_not_found",
                "submission_not_found" -> HttpStatus.NOT_FOUND;
            case "service_unavailable" -> HttpStatus.SERVICE_UNAVAILABLE;
            default -> HttpStatus.CONFLICT;
        };
        return response(status, code, "Не удалось выполнить операцию записи.", List.of(), request);
    }

    /** Для чужого и отсутствующего задания ответ одинаковый. */
    @ExceptionHandler(TaskNotFoundException.class)
    ResponseEntity<ApiErrorResponse> handleTaskNotFound(HttpServletRequest request) {
        return response(HttpStatus.NOT_FOUND, "task_not_found", "Task not found.", List.of(), request);
    }

    /** Возвращает подтверждённую причину отказа при подготовке задания. */
    @ExceptionHandler(TaskPreparationConflictException.class)
    ResponseEntity<ApiErrorResponse> handlePreparationConflict(TaskPreparationConflictException failure,
                                                              HttpServletRequest request) {
        return response(HttpStatus.CONFLICT, failure.getCode(), failure.getMessage(), List.of(), request);
    }

    /** Не раскрывает наличие регистрационного значения у другого игрока. */
    @ExceptionHandler(RegistrationChallengeNotFoundException.class)
    ResponseEntity<ApiErrorResponse> handleChallengeNotFound(HttpServletRequest request) {
        return response(HttpStatus.NOT_FOUND, "registration_challenge_not_found",
            "Регистрационное значение не найдено.", List.of(), request);
    }

    /** Возвращает код конфликта без данных прежней регистрации. */
    @ExceptionHandler(DeviceRegistrationConflictException.class)
    ResponseEntity<ApiErrorResponse> handleDeviceConflict(DeviceRegistrationConflictException failure,
                                                         HttpServletRequest request) {
        return response(HttpStatus.CONFLICT, failure.getCode(),
            "Не удалось подтвердить регистрацию устройства.", List.of(), request);
    }

    /** Отличает ошибку формата от недействительного доказательства и временного сбоя проверки. */
    @ExceptionHandler(DeviceVerificationException.class)
    ResponseEntity<ApiErrorResponse> handleDeviceVerification(DeviceVerificationException failure,
                                                             HttpServletRequest request) {
        return switch (failure.reason()) {
            case INVALID_REQUEST -> handleInvalidRequest(request);
            case INVALID_DEVICE_SIGNATURE -> response(HttpStatus.UNPROCESSABLE_CONTENT, "invalid_device_signature",
                "Подпись устройства недействительна.", List.of(), request);
            case DEVICE_ATTESTATION_FAILED -> response(HttpStatus.UNPROCESSABLE_CONTENT, "device_attestation_failed",
                "Ключ устройства не прошёл аттестацию.", List.of(), request);
            case ATTESTATION_UNAVAILABLE -> response(HttpStatus.SERVICE_UNAVAILABLE, "attestation_unavailable",
                "Проверка аттестации временно недоступна.", List.of(), request);
            case SERVICE_UNAVAILABLE -> handleUnavailable(request);
        };
    }

    /** Сообщает о погашении значения при регистрации устройства. */
    @ExceptionHandler(RegistrationChallengeConsumedException.class)
    ResponseEntity<ApiErrorResponse> handleRegistrationChallengeConsumed(HttpServletRequest request) {
        return response(HttpStatus.CONFLICT, "registration_challenge_consumed",
            "Регистрационное значение уже использовано.", List.of(), request);
    }

    /** По прежнему ключу повтора нельзя получить новое значение. */
    @ExceptionHandler(RegistrationChallengeExpiredException.class)
    ResponseEntity<ApiErrorResponse> handleRegistrationChallengeExpired(HttpServletRequest request) {
        return response(HttpStatus.GONE, "registration_challenge_expired",
            "Срок действия запроса регистрации истёк.", List.of(), request);
    }

    /** Передаёт клиенту срок ожидания до освобождения квоты выдачи или проверки. */
    @ExceptionHandler(RegistrationRateLimitExceededException.class)
    ResponseEntity<ApiErrorResponse> handleRegistrationRateLimit(RegistrationRateLimitExceededException failure,
                                                                 HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
            .header(HttpHeaders.RETRY_AFTER, Long.toString(failure.getRetryAfterSeconds()))
            .header(HttpHeaders.CACHE_CONTROL, NO_STORE)
            .body(errorBody("registration_rate_limit_exceeded",
                "Превышен лимит запросов регистрации устройства.", List.of(), request));
    }

    /** Причину отказа Moderation не передаём клиенту. */
    @ExceptionHandler(PlaybackNotFoundException.class)
    ResponseEntity<ApiErrorResponse> handlePlaybackNotFound(HttpServletRequest request) {
        return response(HttpStatus.NOT_FOUND, "not_found", "Запись недоступна.", List.of(), request);
    }

    /** При сбое доступа к данным или проверки допуска скрывает детали БД и gRPC. */
    @ExceptionHandler({DataAccessException.class, TransactionException.class, ChallengeUnavailableException.class,
        PlaybackUnavailableException.class})
    ResponseEntity<ApiErrorResponse> handleUnavailable(HttpServletRequest request) {
        return response(HttpStatus.SERVICE_UNAVAILABLE, "service_unavailable", "Service unavailable.", List.of(), request);
    }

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
    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ApiErrorResponse> handleAccessDenied(HttpServletRequest request) {
        return response(HttpStatus.FORBIDDEN, "forbidden", "Access denied.", List.of(), request);
    }

    /**
     * Возвращает HTTP 400 при неверном формате запроса.
     */
    @ExceptionHandler({MethodArgumentTypeMismatchException.class, ServletRequestBindingException.class,
        HttpMessageNotReadableException.class, MethodArgumentNotValidException.class, HttpMediaTypeNotSupportedException.class})
    ResponseEntity<ApiErrorResponse> handleInvalidRequest(HttpServletRequest request) {
        return response(HttpStatus.BAD_REQUEST, "invalid_request", "Check the request format.", List.of(), request);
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
