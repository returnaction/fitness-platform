package io.github.returnaction.fitness.gateway.forwarding;

import io.github.returnaction.fitness.gateway.request.RequestIdResolver;
import io.github.returnaction.fitness.gateway.routing.RouteAccess;
import io.github.returnaction.fitness.gateway.routing.RouteAccessPolicy;
import io.github.returnaction.fitness.gateway.routing.RouteOption;
import io.github.returnaction.fitness.gateway.timeout.RequestDeadlineFilter;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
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
    private static final List<String> ALLOWED_HEADERS = List.of(HttpHeaders.CONTENT_TYPE,
            HttpHeaders.ACCEPT, "Idempotency-Key");
    private static final List<String> AUTHORIZATION_HEADER = List.of(HttpHeaders.AUTHORIZATION);
    private static final List<String> DEVICE_HEADERS = List.of("X-Device-Id", "X-Device-Signature");

    @Override
    public HttpHeaders apply(HttpHeaders headers, ServerRequest request) {
        var route = Objects.requireNonNull(accessPolicy.currentRoute(request.servletRequest()),
                "Forwarding requires a validated gateway route");
        HttpHeaders forwarded = new HttpHeaders();
        copyHeaders(headers, forwarded, ALLOWED_HEADERS);
        if (route.options().contains(RouteOption.DEVICE_HEADERS)) {
            copyHeaders(headers, forwarded, DEVICE_HEADERS);
        }
        if (route.access() == RouteAccess.AUTHENTICATED) {
            copyHeaders(headers, forwarded, AUTHORIZATION_HEADER);
        }
        if (route.options().contains(RouteOption.FORWARD_DEADLINE)) {
            long remaining = RequestDeadlineFilter.requireDeadline(request.servletRequest()).remainingNanos();
            forwarded.set("X-Request-Deadline-Millis", Long.toString(Instant.now().plusNanos(remaining).toEpochMilli()));
        }
        forwarded.set(REQUEST_ID_HEADER, RequestIdResolver.getOrCreate(request.servletRequest()));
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
}
