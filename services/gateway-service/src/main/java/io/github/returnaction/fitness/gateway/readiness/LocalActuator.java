package io.github.returnaction.fitness.gateway.readiness;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.stereotype.Component;

import java.util.Set;

/** Пропускает только локальные проверки самого Gateway, включая период загрузки JWKS. */
@Component
public final class LocalActuator implements RequestMatcher {

    private static final Set<String> LOOPBACK = Set.of("127.0.0.1", "::1", "0:0:0:0:0:0:0:1");
    private static final Set<String> PATHS = Set.of("/actuator/health", "/actuator/health/liveness",
            "/actuator/health/readiness", "/actuator/info", "/actuator/prometheus");

    @Override
    public boolean matches(HttpServletRequest request) {
        return "GET".equals(request.getMethod())
                && PATHS.contains(request.getRequestURI().substring(request.getContextPath().length()))
                && LOOPBACK.contains(request.getRemoteAddr())
                && LOOPBACK.contains(request.getLocalAddr());
    }
}
