package io.github.returnaction.fitness.gateway.routing;

import io.github.returnaction.fitness.gateway.readiness.LocalActuator;

import io.github.returnaction.fitness.gateway.error.GatewayErrorCode;
import static org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher.withDefaults;

import io.github.returnaction.fitness.gateway.error.GatewayErrorWriter;
import io.github.returnaction.fitness.gateway.request.RequestIdResolver;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpMethod;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.NonNull;
import org.springframework.http.HttpHeaders;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@RequiredArgsConstructor
public final class RouteValidationFilter extends OncePerRequestFilter {

    private final GatewayErrorWriter errorWriter;
    private final LocalActuator localActuator;
    private final List<RouteMatcher> routes = createRouteMatchers();
    private static final RequestMatcher DISCOVERY = withDefaults().matcher(HttpMethod.GET, "/api/v1/challenges");
    private static final RequestMatcher MY_CHALLENGES = withDefaults().matcher(HttpMethod.GET, "/api/v1/challenges/me");
    private static final Set<String> PAGE_PARAMETERS = Set.of("cursor", "limit");

    private static List<RouteMatcher> createRouteMatchers() {
        var paths = withDefaults();
        return GatewayRouteCatalog.routes()
                .stream()
                .map(definition -> new RouteMatcher(paths.matcher(definition.path()), definition.method().name()))
                .toList();
    }

    @Override
    protected boolean shouldNotFilter(@NonNull HttpServletRequest request) {
        return localActuator.matches(request);
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain chain) throws ServletException, IOException {
        List<String> allowedMethods = allowedMethods(request);
        if (allowedMethods.isEmpty()) {
            errorWriter.write(response, HttpServletResponse.SC_NOT_FOUND, GatewayErrorCode.NOT_FOUND,
                    RequestIdResolver.getOrCreate(request));
            return;
        }
        if (!allowedMethods.contains(request.getMethod())) {
            response.setHeader(HttpHeaders.ALLOW, String.join(", ", allowedMethods));
            errorWriter.write(response, HttpServletResponse.SC_METHOD_NOT_ALLOWED, GatewayErrorCode.METHOD_NOT_ALLOWED,
                    RequestIdResolver.getOrCreate(request));
            return;
        }
        if (request.getQueryString() != null && !hasPageParameters(request)) {
            errorWriter.write(response, HttpServletResponse.SC_BAD_REQUEST, GatewayErrorCode.INVALID_REQUEST,
                    RequestIdResolver.getOrCreate(request));
            return;
        }
        chain.doFilter(request, response);
    }

    /** Разрешает одиночные параметры страницы на двух маршрутах списка челленджей. */
    private boolean hasPageParameters(HttpServletRequest request) {
        boolean personal = MY_CHALLENGES.matches(request);
        if ((!personal && !DISCOVERY.matches(request)) || request.getQueryString().isEmpty()) {
            return false;
        }
        return !request.getParameterMap().isEmpty() && request.getParameterMap().entrySet().stream()
                .allMatch(entry -> PAGE_PARAMETERS.contains(entry.getKey()) && entry.getValue().length == 1
                        && validPageValue(entry.getKey(), entry.getValue()[0], personal));
    }

    private static boolean validPageValue(String name, String value, boolean personal) {
        try {
            if (name.equals("limit")) {
                int limit = Integer.parseInt(value);
                return limit >= 20 && limit <= 100;
            }
            return !personal || UUID.fromString(value).toString().equalsIgnoreCase(value);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private List<String> allowedMethods(HttpServletRequest request) {
        return routes.stream()
                .filter(route -> route.matcher().matches(request))
                .map(RouteMatcher::method)
                .distinct()
                .sorted()
                .toList();
    }

    private record RouteMatcher(RequestMatcher matcher, String method) {
    }
}
