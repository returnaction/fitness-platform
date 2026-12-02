package io.github.returnaction.fitness.challenge;

import io.github.returnaction.fitness.challenge.join.exception.JoinRejectedException;
import io.github.returnaction.fitness.challenge.join.repository.JoinOperationRepository;
import io.github.returnaction.fitness.challenge.join.service.JoinTransactions;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeEntity;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeVisibility;
import io.github.returnaction.fitness.challenge.publication.repository.ChallengeParticipantRepository;
import io.github.returnaction.fitness.challenge.publication.repository.ChallengeRepository;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class JoinVisibilityTest {
    @Test
    void newKeyForPrivateGroupHidesPendingAttempt() {
        var operations = mock(JoinOperationRepository.class);
        var challenges = mock(ChallengeRepository.class);
        var group = mock(ChallengeEntity.class);
        UUID groupId = UUID.randomUUID();
        UUID player = UUID.randomUUID();
        UUID newKey = UUID.randomUUID();
        when(challenges.lockForJoin(groupId)).thenReturn(Optional.of(group));
        when(group.getVisibility()).thenReturn(ChallengeVisibility.PRIVATE);
        when(operations.hasPending(player, groupId)).thenReturn(true);

        var transactions = new JoinTransactions(operations, challenges, mock(ChallengeParticipantRepository.class));
        var failure = assertThrows(JoinRejectedException.class, () -> transactions.register(player, groupId, newKey));
        assertEquals("challenge_not_found", failure.getMessage());
    }
}
