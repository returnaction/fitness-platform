package io.github.returnaction.fitness.challenge.publication.validation;

import io.github.returnaction.fitness.challenge.publication.exception.InvalidProgramException;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.validation.beanvalidation.SpringValidatorAdapter;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.*;

class ChallengeProgramValidationTest {
    private static final String VALID = """
        {"title":"Training","visibility":"PUBLIC","mode":"HEAD_TO_HEAD","stakeAmount":10,
         "participants":{"min":2,"max":2},"start":{"mode":"AT_SCHEDULE","scheduledAt":"2099-01-01T00:00:00Z",
         "extension":{"maxCount":0,"intervalSeconds":null}},"days":[{"dayNumber":1,"tasks":[
         {"position":1,"exerciseId":3,"variationId":7,"metric":"REPETITIONS","targetValue":10}]}]}
        """;
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final PublicationRequestReader reader = new PublicationRequestReader(mapper);

    private void validate(String body) {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            new ChallengeProgramValidator(new SpringValidatorAdapter(factory.getValidator()), java.time.Clock.systemUTC())
                .validateNew(reader.read(mapper.readTree(body)));
        }
    }

    @Test
    void countsUnicodeCodePoints() {
        validate(VALID.replace("Training", "🏋".repeat(100)));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "PUBLIC|PRIVATE|visibility", "HEAD_TO_HEAD|UNKNOWN|mode", "\"max\":2|\"max\":3|participants.max",
        "2099-|2001-|start.scheduledAt", "00:00:00Z|00:00:00+03:00|start.scheduledAt",
        "\"maxCount\":0|\"maxCount\":1|start.extension.maxCount",
        "\"intervalSeconds\":null|\"intervalSeconds\":1|start.extension.intervalSeconds",
        "\"dayNumber\":1|\"dayNumber\":2|days[0].dayNumber",
        "\"targetValue\":10|\"targetValue\":1.5|days[0].tasks[0].targetValue",
        "\"targetValue\":10|\"targetValue\":0|days[0].tasks[0].targetValue",
        "\"position\":1|\"position\":11|days[0].tasks[0].position"
    })
    void identifiesInvalidField(String before, String after, String field) {
        assertThatThrownBy(() -> validate(VALID.replace(before, after)))
            .isInstanceOfSatisfying(InvalidProgramException.class, ex ->
                assertThat(ex.getErrors()).extracting("field").contains(field));
    }
}
