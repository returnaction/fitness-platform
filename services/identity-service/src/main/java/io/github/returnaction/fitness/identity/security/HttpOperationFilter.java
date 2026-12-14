package io.github.returnaction.fitness.identity.security;

import io.github.returnaction.fitness.identity.shared.web.ApiErrorResponse;
import io.github.returnaction.fitness.identity.shared.web.RequestIdFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectWriter;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.List;
import java.util.Set;

/**
 * Ограничивает список HTTP-операций и оставляет Actuator доступным только через loopback.
 */
public final class HttpOperationFilter extends OncePerRequestFilter {

    private static final Set<String> AUTH_PATHS = Set.of("/api/v1/auth/register", "/api/v1/auth/login",
            "/api/v1/auth/refresh", "/api/v1/auth/logout", "/api/v1/auth/logout-all");
    private static final Set<String> MANAGEMENT_PATHS = Set.of("/actuator/health", "/actuator/health/liveness",
            "/actuator/health/readiness", "/actuator/info", "/actuator/prometheus");
    private static final Set<String> LOOPBACK = Set.of("127.0.0.1", "::1", "0:0:0:0:0:0:0:1");
    private final ObjectWriter errorWriter;

    public HttpOperationFilter(JsonMapper mapper) {
        this.errorWriter = mapper.writerFor(ApiErrorResponse.class);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
        FilterChain chain) throws ServletException, IOException {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        boolean allowed = switch (request.getMethod()) {
            case "POST" -> AUTH_PATHS.contains(path);
            case "GET" -> "/.well-known/jwks.json".equals(path) || isLocalActuator(request, path);
            default -> false;
        };
        if (!allowed) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType("application/json");
            errorWriter.writeValue(response.getOutputStream(),
                    new ApiErrorResponse(new ApiErrorResponse.Error("forbidden", "Access denied.", List.of(),
                            (String) request.getAttribute(RequestIdFilter.REQUEST_ID_ATTRIBUTE))));
            return;
        }
        chain.doFilter(request, response);
    }

    private boolean isLocalActuator(HttpServletRequest request, String path) {
        return MANAGEMENT_PATHS.contains(path)
                && LOOPBACK.contains(request.getRemoteAddr())
                && LOOPBACK.contains(request.getLocalAddr());
    }
}
