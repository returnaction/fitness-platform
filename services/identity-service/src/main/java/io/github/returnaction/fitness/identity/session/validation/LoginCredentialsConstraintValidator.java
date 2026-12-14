package io.github.returnaction.fitness.identity.session.validation;

import io.github.returnaction.fitness.identity.session.dto.LoginRequest;
import io.github.returnaction.fitness.identity.shared.validation.CredentialsValidator;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import lombok.RequiredArgsConstructor;

/**
 * Проверяет правила email и пароля, которые не выражаются стандартными
 * аннотациями.
 */
@RequiredArgsConstructor
public class LoginCredentialsConstraintValidator implements ConstraintValidator<ValidLoginCredentials, LoginRequest> {

    private final CredentialsValidator validator;

    @Override
    public boolean isValid(LoginRequest request, ConstraintValidatorContext context) {
        if (request == null) {
            return true;
        }
        var errors = validator.violations(request.email(), request.password());
        if (errors.isEmpty()) {
            return true;
        }
        context.disableDefaultConstraintViolation();
        for (var error : errors) {
            context.buildConstraintViolationWithTemplate(error.code())
                    .addPropertyNode(error.field())
                    .addConstraintViolation();
        }
        return false;
    }
}
