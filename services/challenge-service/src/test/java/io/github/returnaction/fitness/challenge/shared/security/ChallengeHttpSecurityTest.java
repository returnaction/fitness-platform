package io.github.returnaction.fitness.challenge.shared.security;

import io.github.returnaction.fitness.challenge.publication.service.ChallengePublicationService;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.github.returnaction.fitness.challenge.shared.web.RequestIdFilter;
import io.github.returnaction.fitness.challenge.shared.web.configuration.ServletFiltersConfiguration;
import io.github.returnaction.fitness.challenge.shared.web.error.ApiExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.core.Ordered;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import jakarta.servlet.Filter;
import jakarta.servlet.ServletException;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringJUnitWebConfig(ChallengeHttpSecurityTest.Config.class)
class ChallengeHttpSecurityTest {

    private static final UUID AUTHOR = UUID.randomUUID();
    private static final String PUBLICATION = "/api/v1/challenges";
    private static final String MY_TASKS = "/api/v1/challenges/me/tasks";
    @MockitoBean
    private ChallengePublicationService publications;
    private MockMvc mvc;

    @BeforeEach
    void setUp(@Autowired WebApplicationContext context,
               @Autowired FilterRegistrationBean<RequestIdFilter> requestIdRegistration,
               @Autowired @Qualifier("springSecurityFilterChain") Filter securityChain) {
        mvc = MockMvcBuilders.webAppContextSetup(context)
            .addFilters(requestIdRegistration.getFilter(), securityChain)
            .build();
    }

    @Test
    void registersRequestIdBeforeSecurityForAllPaths(@Autowired FilterRegistrationBean<RequestIdFilter> registration) {
        assertThat(registration.getOrder()).isEqualTo(Ordered.HIGHEST_PRECEDENCE);
        assertThat(registration.getUrlPatterns()).containsExactly("/*");
    }

    @Test
    void exposesAuthorOnBothRoutesWithoutCreatingSession() throws Exception {
        String bearer = bearer(AUTHOR.toString());
        MvcResult publication = mvc.perform(post(PUBLICATION).header("Authorization", bearer))
            .andExpect(status().isOk()).andExpect(content().string(AUTHOR.toString())).andReturn();
        assertThat(publication.getRequest().getSession(false)).isNull();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();

        mvc.perform(get("/api/v1/challenge-operations/" + UUID.randomUUID()).header("Authorization", bearer))
            .andExpect(status().isOk()).andExpect(content().string(AUTHOR.toString()));
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void securityAllowsMyTasksGetForAuthenticatedPlayer() throws Exception {
        mvc.perform(get(MY_TASKS).header("Authorization", bearer(AUTHOR.toString())))
            .andExpect(status().isOk()).andExpect(content().string(AUTHOR.toString()));
    }

    @Test
    void securityRejectsMyTasksGetWithoutBearer() throws Exception {
        mvc.perform(get(MY_TASKS))
            .andExpect(status().isUnauthorized())
            .andExpect(header().string("WWW-Authenticate", "Bearer"))
            .andExpect(jsonPath("$.error.code").value("unauthenticated"));
    }

    @Test
    void securityDeniesMyTasksPostForAuthenticatedPlayer() throws Exception {
        mvc.perform(post(MY_TASKS).header("Authorization", bearer(AUTHOR.toString())))
            .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.code").value("forbidden"));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"malformed", "invalid-subject"})
    void rejectsMissingOrInvalidAuthentication(String input) throws Exception {
        String requestId = UUID.randomUUID().toString();
        MockHttpServletRequestBuilder request = post(PUBLICATION).header("X-Request-Id", requestId);
        if (input != null) {
            request.header("Authorization", input.equals("malformed") ? "Bearer malformed" : bearer(input));
        }
        mvc.perform(request)
            .andExpect(status().isUnauthorized())
            .andExpect(header().string("WWW-Authenticate", "Bearer"))
            .andExpect(jsonPath("$.error.requestId").value(requestId))
            .andExpect(jsonPath("$.error.code").value("unauthenticated"));
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void deniesUnlistedMethodAndAllowsPublicHealth() throws Exception {
        mvc.perform(put(PUBLICATION).header("Authorization", bearer(AUTHOR.toString())))
            .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.code").value("forbidden"));
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
    }

    @Test
    void clearsAuthenticationWhenDownstreamThrows(@Autowired SecurityExceptionHandler errors) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", PUBLICATION);
        request.addHeader("Authorization", bearer(AUTHOR.toString()));
        ChallengeAuthenticationFilter filter = new ChallengeAuthenticationFilter(errors);
        assertThatThrownBy(() -> filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {
            assertThat(SecurityContextHolder.getContext().getAuthentication().getPrincipal()).isEqualTo(AUTHOR);
            throw new ServletException("test failure");
        })).isInstanceOf(ServletException.class).hasMessage("test failure");
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    private static String bearer(String subject) throws Exception {
        SignedJWT jwt =
            new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), new JWTClaimsSet.Builder().subject(subject).build());
        jwt.sign(new MACSigner(new byte[32]));
        return "Bearer " + jwt.serialize();
    }

    @TestConfiguration
    @EnableWebMvc
    @EnableWebSecurity
    @Import({ServletFiltersConfiguration.class, SecurityConfiguration.class, SecurityExceptionHandler.class,
        ApiExceptionHandler.class, Probe.class})
    static class Config {
    }

    @TestComponent
    @RestController
    static class Probe {
        @GetMapping(MY_TASKS)
        String myTasks(@AuthenticationPrincipal UUID player) {
            return player.toString();
        }

        @PostMapping(PUBLICATION)
        String publish(@AuthenticationPrincipal UUID author) {
            return author.toString();
        }

        @GetMapping("/api/v1/challenge-operations/{operationId}")
        String operation(@AuthenticationPrincipal UUID author) {
            return author.toString();
        }

        @GetMapping("/actuator/health")
        String health() {
            return "UP";
        }
    }
}
