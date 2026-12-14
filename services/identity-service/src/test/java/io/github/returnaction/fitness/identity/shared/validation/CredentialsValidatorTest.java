package io.github.returnaction.fitness.identity.shared.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.returnaction.fitness.identity.shared.exception.CredentialsValidationException;
import org.junit.jupiter.api.Test;

class CredentialsValidatorTest {

    private final CredentialsValidator validator = new CredentialsValidator();

    @Test
    void countsUnicodeCodePointsWithoutChangingThePassword() {
        String password = "🏆".repeat(128);
        var credentials = validator.validate("  Player@Example.COM  ", password);

        assertThat(credentials.emailCanonical()).isEqualTo("player@example.com");
        assertThat(credentials.password()).isEqualTo(password);
        assertThatThrownBy(() -> validator.validate("player@example.com", password + "x"))
                .isInstanceOf(CredentialsValidationException.class);
    }
}
