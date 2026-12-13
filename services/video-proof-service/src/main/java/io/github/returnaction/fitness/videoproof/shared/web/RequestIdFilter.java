package io.github.returnaction.fitness.videoproof.shared.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Связывает HTTP-запрос, ответ и записи журнала одним ID. По этому ID можно найти в журнале запрос
 * конкретного игрока, например при регистрации устройства.
 */
public class RequestIdFilter extends OncePerRequestFilter {

    public static final String REQUEST_ID_ATTRIBUTE = "request_id";
    private static final String REQUEST_ID_HEADER = "X-Request-Id";

    /**
     * Сопровождает запрос одним идентификатором.
     *
     * <ol>
     *   <li>Читает входящий заголовок или получает новый ID.</li>
     *   <li>Добавляет ID в атрибут запроса, заголовок ответа и контекст журнала.</li>
     *   <li>Вызывает дальнейшую цепочку фильтров и по завершении освобождает запись в контексте
     *       журнала.</li>
     * </ol>
     */
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
        FilterChain filterChain) throws ServletException, IOException {

        String requestId = RequestIdResolver.parseOrGenerate(request.getHeader(REQUEST_ID_HEADER)).toString();
        request.setAttribute(REQUEST_ID_ATTRIBUTE, requestId);
        response.setHeader(REQUEST_ID_HEADER, requestId);

        try (MDC.MDCCloseable ignored = MDC.putCloseable(REQUEST_ID_ATTRIBUTE, requestId)) {
            filterChain.doFilter(request, response);
        }
    }
}
