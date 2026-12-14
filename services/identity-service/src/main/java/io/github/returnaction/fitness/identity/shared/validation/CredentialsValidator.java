package io.github.returnaction.fitness.identity.shared.validation;

import io.github.returnaction.fitness.identity.shared.exception.CredentialsValidationException;
import io.github.returnaction.fitness.identity.shared.model.ValidatedCredentials;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;

/** Нормализует email и проверяет правила v1, не изменяя пароль. */
@Component
public class CredentialsValidator {

    public ValidatedCredentials validate(String email, String password) {
        String trimmed = email == null ? null : email.strip();
        var errors = violations(trimmed, password);
        if (!errors.isEmpty()) {
            throw new CredentialsValidationException(errors);
        }
        return normalize(trimmed, password);
    }

    /** Проверяет оба поля, сохраняя порядок ошибок для клиента. */
    public List<CredentialsValidationException.Violation> violations(String trimmedEmail, String password) {
        List<CredentialsValidationException.Violation> violations = new ArrayList<>();
        if (trimmedEmail == null) {
            violations.add(new CredentialsValidationException.Violation("email", "required"));
        } else if (trimmedEmail.length() > 254 || !hasValidEmailStructure(trimmedEmail)) {
            violations.add(new CredentialsValidationException.Violation("email", "invalid_format"));
        }
        validatePassword(password, violations);
        return violations;
    }

    /** Приводит проверенный ASCII-адрес к нижнему регистру. */
    public ValidatedCredentials normalize(String trimmedEmail, String password) {
        return new ValidatedCredentials(trimmedEmail.toLowerCase(Locale.ROOT), password);
    }

    private boolean hasValidEmailStructure(String email) {

        int separator = email.indexOf('@');
        return separator > 0 && separator < email.length() - 1 && separator == email.lastIndexOf('@')
                && email.chars().allMatch(character -> character >= '!' && character <= '~');
    }

    private void validatePassword(String password, List<CredentialsValidationException.Violation> violations) {
        if (password == null) {
            violations.add(new CredentialsValidationException.Violation("password", "required"));
            return;
        }
        int characterCount = password.codePointCount(0, password.length());
        if (characterCount < 1 || characterCount > 128) {
            violations.add(new CredentialsValidationException.Violation("password", "invalid_length"));
        }
    }
}
