package io.github.returnaction.fitness.challenge.shared.web;

import io.github.returnaction.fitness.challenge.publication.controller.ChallengeController;
import io.github.returnaction.fitness.challenge.discovery.controller.ChallengeDiscoveryController;
import io.github.returnaction.fitness.challenge.publication.controller.ChallengeOperationController;
import jakarta.servlet.http.HttpServletRequest;
import java.beans.PropertyEditorSupport;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.servlet.HandlerMapping;

/** Проверяет UUID в путях Challenge, курсоре страницы и ключе вступления. */
@ControllerAdvice(assignableTypes = {ChallengeDiscoveryController.class, ChallengeController.class, ChallengeOperationController.class})
public class ChallengePathBinding {

    /** Принимает полную запись UUID в любом регистре. */
    @InitBinder({"challengeId", "operationId", "Idempotency-Key", "cursor"})
    public void bindUuid(WebDataBinder binder, HttpServletRequest request) {
        // Полную запись ключа требуем при вступлении. Публикация использует стандартное преобразование Spring.
        if ("Idempotency-Key".equals(binder.getObjectName())
            && !(request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE) instanceof Map<?, ?> variables
                && variables.containsKey("challengeId"))) {
            return;
        }
        binder.registerCustomEditor(UUID.class, new PropertyEditorSupport() {
            @Override
            public void setAsText(String text) {
                UUID id = UUID.fromString(text);
                if (!id.toString().equalsIgnoreCase(text)) {
                    throw new IllegalArgumentException("Expected full UUID");
                }
                setValue(id);
            }
        });
    }
}
