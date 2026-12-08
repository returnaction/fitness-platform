package io.github.returnaction.fitness.challenge;

import io.github.returnaction.fitness.challenge.join.exception.JoinRejectedException;
import io.github.returnaction.fitness.challenge.discovery.service.ChallengeDetailSnapshot;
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
    void privateDetailHasSameErrorAsUnknownAndDoesNotReadProgramOrMembers() {
        var challenges = mock(ChallengeRepository.class);
        var members = mock(ChallengeParticipantRepository.class);
        var snapshots = new ChallengeDetailSnapshot(challenges, members, new tools.jackson.databind.ObjectMapper());
        var group = mock(ChallengeEntity.class);
        UUID groupId = UUID.randomUUID();
        when(group.getVisibility()).thenReturn(ChallengeVisibility.PRIVATE);
        when(challenges.findById(groupId)).thenReturn(Optional.of(group));
        for (UUID id : java.util.List.of(groupId, UUID.randomUUID())) {
            var failure = assertThrows(JoinRejectedException.class, () -> snapshots.read(id));
            assertEquals("challenge_not_found", failure.getMessage());
            verify(challenges, never()).findProgram(id);
        }
        verifyNoInteractions(members);
    }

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
