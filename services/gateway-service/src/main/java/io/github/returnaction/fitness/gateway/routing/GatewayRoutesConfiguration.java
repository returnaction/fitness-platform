package io.github.returnaction.fitness.gateway.routing;

import static org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.adaptCachedBody;
import static org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.uri;
import static org.springframework.cloud.gateway.server.mvc.handler.GatewayRouterFunctions.route;
import static org.springframework.cloud.gateway.server.mvc.handler.HandlerFunctions.http;
import static org.springframework.web.servlet.function.RequestPredicates.method;
import static org.springframework.web.servlet.function.RequestPredicates.path;

import io.github.returnaction.fitness.gateway.configuration.properties.UpstreamProperties;
import io.github.returnaction.fitness.gateway.error.GatewayErrorCode;
import io.github.returnaction.fitness.gateway.error.GatewayErrorWriter;
import io.github.returnaction.fitness.gateway.request.RequestIdResolver;
import java.io.ByteArrayInputStream;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.cloud.gateway.server.mvc.common.MvcUtils;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.web.servlet.function.HandlerFilterFunction;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;

@Configuration(proxyBeanMethods = false)
@RequiredArgsConstructor
public class GatewayRoutesConfiguration {

    private final GatewayErrorWriter gatewayErrorWriter;

    @Bean
    RouterFunction<ServerResponse> gatewayRoutes(UpstreamProperties upstreams) {
        List<GatewayRoute> routes = GatewayRouteCatalog.routes();
        GatewayRouteValidator.validate(routes, upstreams);
        return routes.stream()
                .map(definition -> createRoute(definition, upstreams))
                .reduce((left, right) -> left.and(right))
                .orElseThrow();
    }

    private RouterFunction<ServerResponse> createRoute(GatewayRoute definition, UpstreamProperties upstreams) {
        String routeId = definition.method().name() + " " + definition.path();
        RouterFunctions.Builder builder = route(routeId)
                .route(method(definition.method()).and(path(definition.path())), http())
                .before(uri(upstreams.baseUrl(definition.upstream()).toString()));
        if (definition.upstream() == UpstreamId.VIDEO_PROOF) {
            builder.filter(videoProofRequest(definition));
        }
        return builder.after((request, response) -> {
                    response.headers().set("X-Request-Id", RequestIdResolver.getOrCreate(request.servletRequest()));
                    return response;
                })
                .build();
    }

    /** Ограничивает в том числе chunked-запросы до обращения к владельцу и возвращает прокси исходные байты. */
    private HandlerFilterFunction<ServerResponse, ServerResponse> videoProofRequest(GatewayRoute route) {
        int limit = route.options().contains(RouteOption.DEVICE_REGISTRATION) ? 65_536 : 16_384;
        return (request, next) -> {
            byte[] body = request.servletRequest().getInputStream().readNBytes(limit + 1);
            if (body.length > limit) {
                return ServerResponse.status(413).build((incoming, response) -> {
                    response.setHeader(HttpHeaders.CONNECTION, "close");
                    gatewayErrorWriter.write(response, 413, GatewayErrorCode.REQUEST_TOO_LARGE,
                            RequestIdResolver.getOrCreate(incoming));
                    return null;
                });
            }
            MvcUtils.putAttribute(request, MvcUtils.CACHED_REQUEST_BODY_ATTR, new ByteArrayInputStream(body));
            ServerResponse response = next.handle(adaptCachedBody().apply(request));
            response.headers().setCacheControl("no-store");
            return response;
        };
    }

}
