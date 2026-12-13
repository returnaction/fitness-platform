package io.github.returnaction.fitness.challenge;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.github.returnaction.fitness.challenge.shared.web.RequestIdFilter;
import jakarta.servlet.Filter;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

abstract class ChallengeHttpTestSupport {
    @Autowired ObjectMapper mapper;
    @Autowired WebApplicationContext web;
    @Autowired @Qualifier("springSecurityFilterChain") private Filter security;

    static void configureDatabase(DynamicPropertyRegistry registry, PostgreSQLContainer postgres) {
        registry.add("spring.datasource.url", () -> CommitFaultDriver.PREFIX + postgres.getJdbcUrl());
        registry.add("spring.datasource.driver-class-name", () -> CommitFaultDriver.class.getName());
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.datasource.username", postgres::getUsername);
    }

    MockMvc mvc() {
        return MockMvcBuilders.webAppContextSetup(web)
            .addFilters(new RequestIdFilter(), security).build();
    }

    String bearer(UUID author) throws Exception {
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256),
            new JWTClaimsSet.Builder().subject(author.toString()).build());
        jwt.sign(new MACSigner(new byte[32]));
        return "Bearer " + jwt.serialize();
    }

    JsonNode discoveryPage(UUID player, String query) throws Exception {
        var response = mvc().perform(get("/api/v1/challenges" + query)
                .header("Authorization", bearer(player)))
            .andExpect(status().isOk()).andReturn().getResponse();
        return mapper.readTree(response.getContentAsByteArray());
    }
}
