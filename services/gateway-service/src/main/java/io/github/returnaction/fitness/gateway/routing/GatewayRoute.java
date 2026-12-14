package io.github.returnaction.fitness.gateway.routing;

import java.util.Objects;
import java.util.Set;
import org.springframework.http.HttpMethod;

/** Операция Gateway с адресатом, уровнем доступа и правилами передачи запроса. */
public record GatewayRoute(HttpMethod method,
                           String path,
                           UpstreamId upstream,
                           RouteAccess access,
                           Set<RouteOption> options) {

    public GatewayRoute(HttpMethod method, String path, UpstreamId upstream, RouteAccess access, RouteOption... options) {
        this(method, path, upstream, access, Set.of(options));
    }

    public GatewayRoute {
        Objects.requireNonNull(method, "Route method is required");
        Objects.requireNonNull(path, "Route path is required");
        Objects.requireNonNull(upstream, "Route upstream is required");
        Objects.requireNonNull(access, "Route access is required");
        options = Set.copyOf(options);
        if (!path.startsWith("/")) {
            throw new IllegalArgumentException("Route path must start with a slash");
        }
    }
}
