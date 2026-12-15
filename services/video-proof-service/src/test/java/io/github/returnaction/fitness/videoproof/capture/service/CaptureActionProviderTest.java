package io.github.returnaction.fitness.videoproof.capture.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.returnaction.fitness.videoproof.capture.entity.CaptureAction;
import java.security.SecureRandom;
import java.util.EnumSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/** Перебирает индексы выбора, чтобы покрытие не зависело от случайной последовательности. */
class CaptureActionProviderTest {

    /** Из четырёх возможных INITIAL для каждого остаются ровно три других FINAL. */
    @Test
    void everyInitialAllowsEveryOtherActionAsFinal() {
        CaptureActionProvider provider = new CaptureActionProvider();
        SecureRandom random = mock(SecureRandom.class);
        ReflectionTestUtils.setField(provider, "random", random);
        when(random.nextInt(4)).thenReturn(0, 1, 2, 3);

        Set<CaptureAction> initialActions = EnumSet.noneOf(CaptureAction.class);
        for (int index = 0; index < 4; index++) {
            CaptureAction initial = provider.initialAction();
            initialActions.add(initial);
            when(random.nextInt(3)).thenReturn(0, 1, 2);
            Set<CaptureAction> finals = EnumSet.noneOf(CaptureAction.class);
            for (int choice = 0; choice < 3; choice++) {
                finals.add(provider.finalAction(initial));
            }
            assertThat(finals).isEqualTo(EnumSet.complementOf(EnumSet.of(initial)));
        }
        assertThat(initialActions).containsExactlyInAnyOrder(CaptureAction.TURN_HEAD_LEFT,
            CaptureAction.TURN_HEAD_RIGHT, CaptureAction.BLINK_TWICE, CaptureAction.RAISE_OPEN_PALM);
    }
}
