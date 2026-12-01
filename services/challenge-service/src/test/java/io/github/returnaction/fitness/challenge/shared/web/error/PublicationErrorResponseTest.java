package io.github.returnaction.fitness.challenge.shared.web.error;

import io.github.returnaction.fitness.challenge.publication.exception.IdempotencyKeyConflictException;
import io.github.returnaction.fitness.challenge.publication.exception.InsufficientCoinsException;
import io.github.returnaction.fitness.challenge.publication.exception.OperationNotFoundException;
import io.github.returnaction.fitness.challenge.publication.exception.ScheduledStartPassedException;
import io.github.returnaction.fitness.challenge.shared.web.RequestIdFilter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.stream.Stream;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class PublicationErrorResponseTest {

    private static final String REQUEST_ID = "fe5cd5fd-401b-4d11-8261-e04b51e04237";

    @Test
    void returnsGenericNotFoundForUnavailableOperation() throws Exception {
        assertError(get("/api/v1/challenge-operations/310d54a6-b054-4c00-a1d4-bb7dea563cb8"),
            new OperationNotFoundException(), 404, "operation_not_found", "Операция не найдена.");
    }

    @ParameterizedTest
    @MethodSource("conflicts")
    void returnsPublicationConflict(RuntimeException exception, String code, String message) throws Exception {
        assertError(post("/api/v1/challenges"), exception, 409, code, message);
    }

    private static Stream<Arguments> conflicts() {
        return Stream.of(
            Arguments.of(new InsufficientCoinsException(), "insufficient_coins",
                "Недостаточно монет."),
            Arguments.of(new IdempotencyKeyConflictException(), "idempotency_key_conflict",
                "Этот ключ уже использован с другими данными."),
            Arguments.of(new ScheduledStartPassedException(), "scheduled_start_passed",
                "Время старта уже наступило. Ставка возвращена. Выберите новое время старта."));
    }

    private void assertError(MockHttpServletRequestBuilder request, RuntimeException failure,
                             int statusCode, String code, String message) throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new FailingController(failure))
            .setControllerAdvice(new ApiExceptionHandler(org.mockito.Mockito.mock()))
            .addFilters(new RequestIdFilter())
            .build();

        mvc.perform(request.header("X-Request-Id", REQUEST_ID))
            .andExpect(status().is(statusCode))
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(header().string("X-Request-Id", REQUEST_ID))
            .andExpect(jsonPath("$.error.requestId").value(REQUEST_ID))
            .andExpect(jsonPath("$.error.code").value(code))
            .andExpect(jsonPath("$.error.message").value(message))
            .andExpect(jsonPath("$.error.details").isEmpty());
    }

    @RestController
    private static class FailingController {
        private final RuntimeException failure;

        FailingController(RuntimeException failure) {
            this.failure = failure;
        }

        @GetMapping("/api/v1/challenge-operations/{operationId}")
        void getOperation() {
            throw failure;
        }

        @PostMapping("/api/v1/challenges")
        void publish() {
            throw failure;
        }
    }
}
