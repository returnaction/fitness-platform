package io.github.returnaction.fitness.identity.registration.config;

import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class RegistrationRetryPropertiesTest {

    @ParameterizedTest
    @CsvSource({"0, 60, 0.1", "5, 4, 0.1", "5, 60, -0.1", "5, 60, 1.1"})
    void rejectsInvalidSettingsWhenCreatingConfiguration(double initial, double max, double jitter) {
        assertThatIllegalArgumentException().isThrownBy(() -> new RegistrationRetryProperties(initial, max, jitter));
    }
}
