package io.github.returnaction.fitness.videoproof.capture.service;

import io.github.returnaction.fitness.videoproof.capture.entity.CaptureAction;
import java.security.SecureRandom;
import java.util.List;
import org.springframework.stereotype.Component;

/** Сервер выбирает действие только при первой выдаче подсказки. */
@Component
public class CaptureActionProvider {
    private static final List<CaptureAction> ACTIONS = List.of(CaptureAction.values());
    private final SecureRandom random = new SecureRandom();

    public List<CaptureAction> getAvailableActions() {
        return ACTIONS;
    }

    /** Равновероятный выбор из всех доступных действий. */
    public CaptureAction initialAction() {
        List<CaptureAction> actions = getAvailableActions();
        return actions.get(random.nextInt(actions.size()));
    }
}
