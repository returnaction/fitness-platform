package io.github.returnaction.fitness.gateway.error;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.ServletException;
import java.net.SocketTimeoutException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;

class GatewayErrorControllerTest {

    @Test
    void reusesGeneratedRequestIdAndRecognizesNestedSocketTimeout() {
        var controller = new GatewayErrorController();
        var request = new MockHttpServletRequest();
        var error = controller.error(request);
        assertThat(error.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        String id = error.getHeaders().getFirst("X-Request-Id");
        assertThat(UUID.fromString(id).toString()).isEqualTo(id);

        request.setAttribute(RequestDispatcher.ERROR_EXCEPTION, new ServletException(new SocketTimeoutException()));
        var timeout = controller.error(request);

        assertThat(timeout.getStatusCode()).isEqualTo(HttpStatus.GATEWAY_TIMEOUT);
        assertThat(timeout.getHeaders().getFirst("X-Request-Id")).isEqualTo(id);
        assertThat(timeout.getBody().error().requestId()).isEqualTo(id);
        assertThat(timeout.getBody().error().code()).isEqualTo("upstream_timeout");
    }
}
