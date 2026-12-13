package io.github.returnaction.fitness.videoproof.shared.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.jspecify.annotations.NonNull;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Передаёт ошибки из фильтров Spring Security в обработчик HTTP-ошибок Video Proof, чтобы клиент получал
 * привычный формат ответа.
 */
@Component
public class SecurityExceptionHandler implements AuthenticationEntryPoint, AccessDeniedHandler {

    private final HandlerExceptionResolver exceptionResolver;

    /**
     * Получает обработчик исключений Spring MVC, которому можно передать ошибку ещё до входа в
     * контроллер.
     */
    public SecurityExceptionHandler(@Qualifier("handlerExceptionResolver") HandlerExceptionResolver exceptionResolver) {
        this.exceptionResolver = exceptionResolver;
    }

    /**
     * Обрабатывает отказ на входе в защищённый маршрут. Для пути, закрытого правилом доступа, передаёт
     * ошибку запрета, в остальных случаях — ошибку аутентификации.
     */
    @Override
    public void commence(@NonNull HttpServletRequest request,
                         @NonNull HttpServletResponse response,
                         @NonNull AuthenticationException exception) {
        if (exception instanceof InsufficientAuthenticationException) {
            // Аутентификационный фильтр сам обрабатывает отсутствующий Bearer на маршрутах API.
            // Здесь denyAll отклонил запрос к закрытому пути.
            resolve(request, response, new AccessDeniedException("Access denied"));
            return;
        }
        resolve(request, response, exception);
    }

    /**
     * Передаёт отказ в доступе обработчику HTTP-ошибок.
     */
    @Override
    public void handle(@NonNull HttpServletRequest request,
                       @NonNull HttpServletResponse response,
                       @NonNull AccessDeniedException exception) {

        resolve(request, response, exception);
    }

    /**
     * Запрещает кеширование ошибки и передаёт её Spring MVC, если ответ ещё можно записать. Если
     * обработчик не найден, выставляет HTTP 500.
     */
    private void resolve(HttpServletRequest request, HttpServletResponse response, Exception exception) {

        if (response.isCommitted()) {
            return;
        }
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");

        if (exceptionResolver.resolveException(request, response, null, exception) == null && !response.isCommitted()) {
            response.resetBuffer();
            response.setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
        }
    }
}
