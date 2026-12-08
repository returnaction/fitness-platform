package io.github.returnaction.fitness.challenge.shared.web;

import io.github.returnaction.fitness.challenge.join.controller.ChallengeJoinController;
import io.github.returnaction.fitness.challenge.publication.controller.ChallengeOperationController;
import io.github.returnaction.fitness.challenge.discovery.controller.ChallengeDetailController;
import java.beans.PropertyEditorSupport;
import java.util.UUID;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.InitBinder;

/** Проверяет UUID в путях вступления и чтения операции до вызова контроллера. */
@ControllerAdvice(assignableTypes = {ChallengeDetailController.class, ChallengeJoinController.class, ChallengeOperationController.class})
public class ChallengePathBinding {

    /** Принимает полную запись UUID в любом регистре. */
    @InitBinder({"challengeId", "operationId"})
    public void bindPathId(WebDataBinder binder) {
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
