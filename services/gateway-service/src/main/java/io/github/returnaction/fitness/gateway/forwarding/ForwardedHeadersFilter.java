package io.github.returnaction.fitness.gateway.forwarding;

import io.github.returnaction.fitness.gateway.request.RequestIdFilter;
import io.github.returnaction.fitness.gateway.routing.GatewayRoutesConfiguration;
import io.github.returnaction.fitness.gateway.routing.RouteAccessPolicy;
import io.github.returnaction.fitness.gateway.timeout.RequestDeadlineFilter;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.cloud.gateway.server.mvc.filter.HttpHeadersFilter.RequestHttpHeadersFilter;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.function.ServerRequest;

@Component
@Order
@RequiredArgsConstructor
public final class ForwardedHeadersFilter implements RequestHttpHeadersFilter {

    private final RouteAccessPolicy accessPolicy;

    private static final String REQUEST_ID_HEADER = "X-Request-Id";
    private static final List<String> ALLOWED_HEADERS = List.of(HttpHeaders.AUTHORIZATION, HttpHeaders.CONTENT_TYPE,
            HttpHeaders.ACCEPT, "Idempotency-Key");
    private static final List<String> DEVICE_HEADERS = List.of("X-Device-Id", "X-Device-Signature");

    @Override
    public HttpHeaders apply(HttpHeaders headers, ServerRequest request) {
        HttpHeaders forwarded = new HttpHeaders();
        copyHeaders(headers, forwarded, ALLOWED_HEADERS);
        if (Boolean.TRUE.equals(request.attributes().get(GatewayRoutesConfiguration.DEVICE_HEADERS_ALLOWED))) {
            copyHeaders(headers, forwarded, DEVICE_HEADERS);
        }
        if (accessPolicy.publicRequests().matches(request.servletRequest())) {
            forwarded.remove(HttpHeaders.AUTHORIZATION);
        }
        // В каталоге GET с taskId — подготовка задания, с challengeId — карточка турнира.
        if (request.method().name().equals("GET")
                && (request.pathVariables().containsKey("challengeId") || request.pathVariables().containsKey("taskId"))) {
            long remaining = RequestDeadlineFilter.requireDeadline(request.servletRequest()).remainingNanos();
            forwarded.set("X-Request-Deadline-Millis", Long.toString(Instant.now().plusNanos(remaining).toEpochMilli()));
        }
        forwarded.set(REQUEST_ID_HEADER, requireRequestId(request));
        forwarded.set("X-Forwarded-For", request.servletRequest().getRemoteAddr());
        return forwarded;
    }

    /** Переносит только разрешённые для маршрута заголовки без добавления значений от Gateway. */
    private static void copyHeaders(HttpHeaders headers, HttpHeaders forwarded, List<String> names) {
        for (String name : names) {
            List<String> values = headers.get(name);
            if (values != null) {
                forwarded.put(name, List.copyOf(values));
            }
        }
    }

    private static String requireRequestId(ServerRequest request) {
        Object value = request.servletRequest().getAttribute(RequestIdFilter.REQUEST_ID_ATTRIBUTE);
        if (!(value instanceof String requestId) || requestId.isBlank()) {
            throw new IllegalStateException("RequestIdFilter must provide request_id before proxying");
        }
        return requestId;
    }
}
