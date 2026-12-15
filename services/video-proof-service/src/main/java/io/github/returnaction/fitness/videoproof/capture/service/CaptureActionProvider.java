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
        return choose(getAvailableActions());
    }

    /** Исключает первое действие до случайного выбора второго. */
    public CaptureAction finalAction(CaptureAction initial) {
        return choose(getAvailableActions().stream().filter(action -> action != initial).toList());
    }

    /** Выбирает равновероятно из переданных вариантов. */
    private CaptureAction choose(List<CaptureAction> actions) {
        return actions.get(random.nextInt(actions.size()));
    }
}
