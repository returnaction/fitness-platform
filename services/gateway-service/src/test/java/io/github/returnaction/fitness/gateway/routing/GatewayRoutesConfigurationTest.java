package io.github.returnaction.fitness.gateway.routing;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.returnaction.fitness.gateway.configuration.properties.UpstreamProperties;
import java.net.URI;
import java.util.Map;
import org.junit.jupiter.api.Test;

class GatewayRoutesConfigurationTest {

    @Test
    void refusesToBuildRoutesWithoutRequiredUpstreams() {
        var configuration = new GatewayRoutesConfiguration();
        var empty = new UpstreamProperties(Map.of());
        var identityOnly = new UpstreamProperties(Map.of(UpstreamId.IDENTITY,
                new UpstreamProperties.Settings(URI.create("http://localhost:1"))));

        assertThatThrownBy(() -> configuration.gatewayRoutes(empty))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("IDENTITY");
        assertThatThrownBy(() -> configuration.gatewayRoutes(identityOnly))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ACCOUNT");
    }
}
