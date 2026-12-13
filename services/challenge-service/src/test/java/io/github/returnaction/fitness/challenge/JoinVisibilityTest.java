package io.github.returnaction.fitness.challenge;

import io.github.returnaction.fitness.challenge.discovery.exception.ChallengeNotFoundException;
import io.github.returnaction.fitness.challenge.join.exception.JoinRejectedException;
import io.github.returnaction.fitness.challenge.discovery.service.ChallengeQueryService;
import io.github.returnaction.fitness.challenge.program.repository.JoinOperationRepository;
import io.github.returnaction.fitness.challenge.join.service.JoinTransactions;
import io.github.returnaction.fitness.challenge.start.service.ChallengeStartService;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeEntity;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeVisibility;
import io.github.returnaction.fitness.challenge.program.repository.ChallengeParticipantRepository;
import io.github.returnaction.fitness.challenge.program.repository.ChallengeRepository;
import io.github.returnaction.fitness.challenge.discovery.service.PublishedTaskReader;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class JoinVisibilityTest {
    @Test
    void missingChallengeDoesNotReadProgramOrMembers() {
        var challenges = mock(ChallengeRepository.class);
        var members = mock(ChallengeParticipantRepository.class);
        ChallengeQueryService queryService = new ChallengeQueryService(challenges, members, mock(PublishedTaskReader.class));
        UUID groupId = UUID.randomUUID();
        when(challenges.findById(groupId)).thenReturn(Optional.empty());

        assertThrows(ChallengeNotFoundException.class, () -> queryService.loadPublishedChallengeSnapshot(groupId, UUID.randomUUID()));
        verify(challenges, never()).findProgram(groupId);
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
        when(challenges.lockById(groupId)).thenReturn(Optional.of(group));
        when(group.getVisibility()).thenReturn(ChallengeVisibility.PRIVATE);
        when(operations.hasPending(player, groupId)).thenReturn(true);

        var transactions = new JoinTransactions(operations, challenges, mock(ChallengeParticipantRepository.class),
            mock(ChallengeStartService.class), Clock.systemUTC());
        var failure = assertThrows(JoinRejectedException.class, () -> transactions.register(player, groupId, newKey));
        assertEquals("challenge_not_found", failure.getMessage());
    }
}
