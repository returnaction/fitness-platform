package io.github.returnaction.fitness.challenge.publication.validation;

import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeRequest;
import io.github.returnaction.fitness.challenge.publication.exception.InvalidProgramException;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ChallengeProgramValidationTest {
    private static final String VALID = """
        {"title":"Training","visibility":"PUBLIC","mode":"HEAD_TO_HEAD","stakeAmount":10,
         "participants":{"min":2,"max":2},"start":{"mode":"AT_SCHEDULE","scheduledAt":"2099-01-01T00:00:00Z",
         "extension":{"maxCount":0,"intervalSeconds":null}},"days":[{"dayNumber":1,"tasks":[
         {"position":1,"exerciseId":3,"variationId":7,"metric":"REPETITIONS","targetValue":10}]}]}
        """;
    private final JsonMapper mapper = JsonMapper.builder().build();

    private final ChallengeProgramValidator validator = new ChallengeProgramValidator(
        Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC));

    @Test
    void countsUnicodeCodePoints() {
        CreateChallengeRequest request = mapper.readValue(VALID.replace("Training", "🏋".repeat(100)), CreateChallengeRequest.class);
        try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
            assertThat(factory.getValidator().validate(request)).isEmpty();
        }
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "\"maxCount\":0|\"maxCount\":1|start.extension.maxCount",
        "\"intervalSeconds\":null|\"intervalSeconds\":1|start.extension.intervalSeconds",
        "\"targetValue\":10|\"targetValue\":0|days[0].tasks[0].targetValue",
        "\"position\":1|\"position\":11|days[0].tasks[0].position"
    })
    void rejectsInvalidDtoField(String before, String after, String field) {
        CreateChallengeRequest request = mapper.readValue(VALID.replace(before, after), CreateChallengeRequest.class);
        try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
            assertThat(factory.getValidator().validate(request))
                .extracting(error -> error.getPropertyPath().toString()).containsExactly(field);
        }
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "PUBLIC|PRIVATE|visibility",
        "\"max\":2|\"max\":3|participants.max",
        "2099-|2001-|start.scheduledAt",
        "\"dayNumber\":1|\"dayNumber\":2|days[0].dayNumber"
    })
    void rejectsInvalidProgram(String before, String after, String field) {
        CreateChallengeRequest request = mapper.readValue(VALID.replace(before, after), CreateChallengeRequest.class);
        assertThatThrownBy(() -> validator.validateNew(request))
            .isInstanceOfSatisfying(InvalidProgramException.class, ex ->
                assertThat(ex.getErrors()).extracting("field").containsExactly(field));
    }

    @Test
    void reportsPastDateOnlyOnceForWhenFull() {
        String body = VALID.replace("AT_SCHEDULE", "WHEN_FULL").replace("2099-", "2001-");
        CreateChallengeRequest request = mapper.readValue(body, CreateChallengeRequest.class);
        assertThatThrownBy(() -> validator.validateNew(request))
            .isInstanceOfSatisfying(InvalidProgramException.class, ex ->
                assertThat(ex.getErrors()).singleElement().satisfies(error -> {
                    assertThat(error.getField()).isEqualTo("start.scheduledAt");
                    assertThat(error.getCode()).isEqualTo("invalid_value");
                }));
    }
}
