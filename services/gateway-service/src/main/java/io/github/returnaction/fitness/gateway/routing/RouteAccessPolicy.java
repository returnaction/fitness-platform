package io.github.returnaction.fitness.gateway.routing;

import jakarta.servlet.http.HttpServletRequest;
import org.jspecify.annotations.Nullable;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.stereotype.Component;

/** Проверяет доступ по операции, выбранной до аутентификации. Без маршрута доступ закрыт. */
@Component
public final class RouteAccessPolicy {

    static final String ROUTE_ATTRIBUTE = GatewayRoute.class.getName();

    private final RequestMatcher publicRequests = request -> matches(request, RouteAccess.PUBLIC);
    private final RequestMatcher protectedRequests = request -> matches(request, RouteAccess.AUTHENTICATED);

    public RequestMatcher publicRequests() {
        return publicRequests;
    }

    public RequestMatcher protectedRequests() {
        return protectedRequests;
    }

    /** Возвращает выбранную операцию или null для запросов вне каталога. */
    public @Nullable GatewayRoute currentRoute(HttpServletRequest request) {
        return (GatewayRoute) request.getAttribute(ROUTE_ATTRIBUTE);
    }

    private boolean matches(HttpServletRequest request, RouteAccess access) {
        GatewayRoute route = currentRoute(request);
        return route != null && route.access() == access;
    }
}
