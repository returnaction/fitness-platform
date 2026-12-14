package io.github.returnaction.fitness.accounts.shared.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import io.github.returnaction.fitness.accounts.profile.exception.NicknameAlreadyTakenException;
import io.github.returnaction.fitness.accounts.profile.exception.ProfileVersionConflictException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

class ApiExceptionHandlerTest {

    private static final String REQUEST_ID = "2c160d4b-0f61-4702-99e1-99713d0c9326";
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new TestController())
                .setControllerAdvice(new ApiExceptionHandler())
                .addFilters(new RequestIdFilter())
                .build();
    }

    @Test
    void malformedAndEmptyBodiesReturnSafe400WithOriginalRequestId() throws Exception {
        for (String body : List.of("", "{broken-private-input")) {
            mvc.perform(post("/test/body").header("X-Request-Id", REQUEST_ID)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(header().string("X-Request-Id", REQUEST_ID))
                    .andExpect(jsonPath("$.error.requestId").value(REQUEST_ID))
                    .andExpect(jsonPath("$.error.code").value("invalid_request"))
                    .andExpect(jsonPath("$.error.details").isEmpty())
                    .andExpect(result -> assertThat(result.getResponse().getContentAsString())
                            .doesNotContain("broken-private-input", "HttpMessageNotReadableException"));
        }
    }

    @Test
    void unsupportedContentTypeReturns415() throws Exception {
        mvc.perform(post("/test/body").contentType(MediaType.TEXT_PLAIN).content("private"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.error.code").value("unsupported_media_type"))
                .andExpect(jsonPath("$.error.details").isEmpty());
    }

    @Test
    void unexpectedFailureReturnsSafe500AndSameGeneratedRequestId() throws Exception {
        var result = mvc.perform(get("/test/failure"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error.code").value("internal_error"))
                .andExpect(jsonPath("$.error.details").isEmpty())
                .andExpect(resultValue -> assertThat(resultValue.getResponse().getContentAsString())
                        .doesNotContain("secret-token", "SELECT", "IllegalStateException"))
                .andReturn();
        String id = result.getResponse().getHeader("X-Request-Id");
        assertThat(id).isNotBlank();
        jsonPath("$.error.requestId").value(id).match(result);
    }

    @Test
    void standardMethodAndAcceptErrorsDoNotBecome500() throws Exception {
        mvc.perform(get("/test/body"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", "POST"))
                .andExpect(jsonPath("$.error.code").value("method_not_allowed"));
        mvc.perform(post("/test/body").contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.IMAGE_PNG)
                .content("{\"name\":\"hello\"}")).andExpect(status().isNotAcceptable());
    }

    @Test
    void profileVersionConflictReturns409WithRequestId() throws Exception {
        mvc.perform(get("/test/profile-conflict").header("X-Request-Id", REQUEST_ID))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.error.code").value("profile_version_conflict"))
            .andExpect(jsonPath("$.error.details").isEmpty())
            .andExpect(jsonPath("$.error.requestId").value(REQUEST_ID));
    }

    @Test
    void occupiedNicknameReturnsSafe409WithRequestId() throws Exception {
        mvc.perform(get("/test/nickname-conflict").header("X-Request-Id", REQUEST_ID))
            .andExpect(status().isConflict())
            .andExpect(header().string("X-Request-Id", REQUEST_ID))
            .andExpect(jsonPath("$.error.code").value("nickname_already_taken"))
            .andExpect(jsonPath("$.error.message").value("Nickname is already taken."))
            .andExpect(jsonPath("$.error.details").isEmpty())
            .andExpect(jsonPath("$.error.requestId").value(REQUEST_ID))
            .andExpect(result -> assertThat(result.getResponse().getContentAsString())
                .doesNotContain("private-nickname", "SELECT", "Exception", "user_profiles_nickname_unique"));
    }

    @RestController
    static class TestController {
        @GetMapping("/test/nickname-conflict")
        void nicknameConflict() {
            throw new NicknameAlreadyTakenException(new IllegalStateException(
                "private-nickname; SELECT; user_profiles_nickname_unique"));
        }

        @GetMapping("/test/profile-conflict")
        void profileConflict() {
            throw new ProfileVersionConflictException();
        }


        @PostMapping(value = "/test/body", consumes = "application/json", produces = "application/json")
        Payload body(@RequestBody Payload payload) {
            return payload;
        }

        @GetMapping("/test/failure")
        void failure() {
            throw new IllegalStateException("SELECT private_data; secret-token");
        }
    }

    record Payload(String name) {
    }
}
