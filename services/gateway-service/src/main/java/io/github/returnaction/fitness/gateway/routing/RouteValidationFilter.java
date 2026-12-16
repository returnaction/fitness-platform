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
        if (!validQuery(request, route)) {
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

    /** Для просмотра обязателен один caseId. Только списки принимают параметры страницы. */
    private static boolean validQuery(HttpServletRequest request, GatewayRoute route) {
        boolean playback = route.options().contains(RouteOption.PLAYBACK_CASE);
        if (request.getQueryString() == null) {
            return !playback;
        }
        if (request.getQueryString().isEmpty()) {
            return false;
        }
        if (playback) {
            Map<String, String[]> parameters = request.getParameterMap();
            String[] ids = parameters.get("caseId");
            return parameters.size() == 1 && ids != null && ids.length == 1 && validUuid(ids[0]);
        }
        if (!route.options().contains(RouteOption.PAGINATION)) {
            return false;
        }
        Map<String, String[]> parameters = request.getParameterMap();
        return !parameters.isEmpty() && parameters.entrySet().stream()
                .allMatch(entry -> entry.getValue().length == 1
                        && validPageValue(route.upstream(), entry.getKey(), entry.getValue()[0]));
    }

    /** Moderation разбирает непрозрачный курсор сама, в Challenge курсор является UUID. */
    private static boolean validPageValue(UpstreamId upstream, String name, String value) {
        boolean review = upstream == UpstreamId.MODERATION;
        if (name.equals("limit")) {
            try {
                int limit = Integer.parseInt(value);
                return limit >= (review ? 1 : 20) && limit <= 100;
            } catch (NumberFormatException invalid) {
                return false;
            }
        }
        return name.equals("cursor") && (review ? !value.isEmpty() : validUuid(value));
    }

    /** Не принимает сокращённые UUID. */
    private static boolean validUuid(String value) {
        try {
            return UUID.fromString(value).toString().equalsIgnoreCase(value);
        } catch (IllegalArgumentException invalid) {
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
