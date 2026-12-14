package io.github.returnaction.fitness.gateway;

import io.github.returnaction.fitness.gateway.readiness.LocalActuator;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

class LocalActuatorTest {

    private final LocalActuator actuator = new LocalActuator();

    @Test
    void forwardedHeadersCannotGrantRemoteAccess() {
        var request = new MockHttpServletRequest("GET", "/actuator/prometheus");
        request.setRemoteAddr("192.0.2.1");
        request.addHeader("X-Forwarded-For", "127.0.0.1");
        assertThat(actuator.matches(request)).isFalse();

        request.setRemoteAddr("127.0.0.1");
        request.setLocalAddr("192.0.2.2");
        assertThat(actuator.matches(request)).isFalse();
    }

    @Test
    void onlyListedGetRequestsAreLocalProbes() {
        var request = new MockHttpServletRequest("GET", "/actuator/health/readiness");
        request.setRemoteAddr("::1");
        request.setLocalAddr("0:0:0:0:0:0:0:1");
        assertThat(actuator.matches(request)).isTrue();
        request.setMethod("POST");
        assertThat(actuator.matches(request)).isFalse();
        request.setMethod("GET");
        request.setRequestURI("/actuator/env");
        assertThat(actuator.matches(request)).isFalse();
        request.setRequestURI("/api/v1/auth/login");
        assertThat(actuator.matches(request)).isFalse();
    }
}
