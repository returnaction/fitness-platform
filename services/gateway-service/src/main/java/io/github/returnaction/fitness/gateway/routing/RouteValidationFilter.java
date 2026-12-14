package io.github.returnaction.fitness.gateway.routing;

import static org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher.withDefaults;

import io.github.returnaction.fitness.gateway.error.GatewayErrorCode;
import io.github.returnaction.fitness.gateway.error.GatewayErrorWriter;
import io.github.returnaction.fitness.gateway.readiness.LocalActuator;
import io.github.returnaction.fitness.gateway.request.RequestIdResolver;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.NonNull;
import org.springframework.http.HttpHeaders;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Выбирает операцию до проверки JWT и отклоняет неверные пути, методы и параметры. */
@Component
@RequiredArgsConstructor
public final class RouteValidationFilter extends OncePerRequestFilter {

    private final GatewayErrorWriter errorWriter;
    private final LocalActuator localActuator;
    private final Map<RequestMatcher, Map<String, GatewayRoute>> paths = indexRoutes();

    /** Сохраняет приоритет путей каталога и заранее сортирует методы для заголовка Allow. */
    private static Map<RequestMatcher, Map<String, GatewayRoute>> indexRoutes() {
        var methodsByPath = new LinkedHashMap<String, Map<String, GatewayRoute>>();
        for (GatewayRoute route : GatewayRouteCatalog.routes()) {
            methodsByPath.computeIfAbsent(route.path(), path -> new TreeMap<>()).put(route.method().name(), route);
        }
        var matcher = withDefaults();
        var paths = new LinkedHashMap<RequestMatcher, Map<String, GatewayRoute>>();
        methodsByPath.forEach((path, methods) -> paths.put(matcher.matcher(path), methods));
        return paths;
    }

    @Override
    protected boolean shouldNotFilter(@NonNull HttpServletRequest request) {
        return localActuator.matches(request);
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain chain) throws ServletException, IOException {
        var methods = methodsForPath(request);
        if (methods.isEmpty()) {
            errorWriter.write(response, HttpServletResponse.SC_NOT_FOUND, GatewayErrorCode.NOT_FOUND,
                    RequestIdResolver.getOrCreate(request));
            return;
        }
        GatewayRoute route = methods.get(request.getMethod());
        if (route == null) {
            response.setHeader(HttpHeaders.ALLOW, String.join(", ", methods.keySet()));
            errorWriter.write(response, HttpServletResponse.SC_METHOD_NOT_ALLOWED, GatewayErrorCode.METHOD_NOT_ALLOWED,
                    RequestIdResolver.getOrCreate(request));
            return;
        }
        if (request.getQueryString() != null && !hasPageParameters(request, route)) {
            errorWriter.write(response, HttpServletResponse.SC_BAD_REQUEST, GatewayErrorCode.INVALID_REQUEST,
                    RequestIdResolver.getOrCreate(request));
            return;
        }
        request.setAttribute(RouteAccessPolicy.ROUTE_ATTRIBUTE, route);
        try {
            chain.doFilter(request, response);
        } finally {
            request.removeAttribute(RouteAccessPolicy.ROUTE_ATTRIBUTE);
        }
    }

    /** Разрешает одиночные параметры страницы на двух маршрутах списка челленджей. */
    private boolean hasPageParameters(HttpServletRequest request, GatewayRoute route) {
        if (!route.options().contains(RouteOption.PAGINATION) || request.getQueryString().isEmpty()) {
            return false;
        }
        var parameters = request.getParameterMap();
        return !parameters.isEmpty() && parameters.entrySet().stream()
                .allMatch(entry -> entry.getValue().length == 1
                        && validPageValue(entry.getKey(), entry.getValue()[0]));
    }

    private static boolean validPageValue(String name, String value) {
        try {
            if (name.equals("limit")) {
                int limit = Integer.parseInt(value);
                return limit >= 20 && limit <= 100;
            }
            return name.equals("cursor") && UUID.fromString(value).toString().equalsIgnoreCase(value);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    /** Первый совпавший шаблон определяет методы, в частности /me имеет приоритет над /{challengeId}. */
    private Map<String, GatewayRoute> methodsForPath(HttpServletRequest request) {
        for (var entry : paths.entrySet()) {
            if (entry.getKey().matches(request)) {
                return entry.getValue();
            }
        }
        return Map.of();
    }
}
