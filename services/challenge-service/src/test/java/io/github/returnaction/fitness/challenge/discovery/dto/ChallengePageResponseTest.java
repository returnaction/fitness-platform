package io.github.returnaction.fitness.challenge.discovery.dto;

import io.github.returnaction.fitness.challenge.program.entity.ChallengeMode;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStartMode;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ChallengePageResponseTest {

    @Test
    void retainsOrderedItemsWhenTheSourceListChanges() {
        var first = card(1);
        var second = card(2);
        var rows = new ArrayList<>(List.of(first, second, card(3)));
        var page = new ChallengePageResponse<>(rows.subList(0, 2), second.challengeId());

        rows.set(0, rows.getLast());

        assertThat(page.items()).containsExactly(first, second);
    }

    @Test
    void itemsCannotBeRemovedThroughTheAccessor() {
        var first = card(1);
        var page = new ChallengePageResponse<>(new ArrayList<>(List.of(first)), null);

        assertThatThrownBy(() -> page.items().removeFirst())
                .isInstanceOf(UnsupportedOperationException.class);
        assertThat(page.items()).containsExactly(first);
    }

    private static JoinableChallenge card(int id) {
        return new JoinableChallenge(new UUID(0, id), "Group " + id, ChallengeMode.GROUP,
                10, 1, 2, ChallengeStartMode.WHEN_FULL, null);
    }
}
