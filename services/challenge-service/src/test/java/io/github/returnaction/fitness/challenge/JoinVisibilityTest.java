package io.github.returnaction.fitness.challenge;

import io.github.returnaction.fitness.challenge.discovery.exception.ChallengeNotFoundException;
import io.github.returnaction.fitness.challenge.join.exception.JoinRejectedException;
import io.github.returnaction.fitness.challenge.discovery.service.ChallengeQueryService;
import io.github.returnaction.fitness.challenge.program.repository.JoinOperationRepository;
import io.github.returnaction.fitness.challenge.join.service.JoinTransactions;
import io.github.returnaction.fitness.challenge.start.service.ChallengeStartService;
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
    void missingChallengeDoesNotStartJoin() {
        ChallengeRepository challenges = mock(ChallengeRepository.class);
        JoinOperationRepository operations = mock(JoinOperationRepository.class);
        UUID groupId = UUID.randomUUID();
        UUID player = UUID.randomUUID();
        when(challenges.lockById(groupId)).thenReturn(Optional.empty());

        JoinTransactions transactions = new JoinTransactions(operations, challenges, mock(ChallengeParticipantRepository.class),
            mock(ChallengeStartService.class), Clock.systemUTC());
        JoinRejectedException failure = assertThrows(JoinRejectedException.class,
            () -> transactions.register(player, groupId, UUID.randomUUID()));
        assertEquals("challenge_not_found", failure.getMessage());
        verify(operations, never()).hasPending(player, groupId);
    }
}
