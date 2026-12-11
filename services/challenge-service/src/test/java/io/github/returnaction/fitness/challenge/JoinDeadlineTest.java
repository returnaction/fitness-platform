package io.github.returnaction.fitness.challenge;

import io.github.returnaction.fitness.challenge.program.entity.ChallengeJoinOperationEntity;
import io.github.returnaction.fitness.challenge.program.repository.JoinOperationRepository;
import io.github.returnaction.fitness.challenge.join.service.JoinTransactions;
import io.github.returnaction.fitness.challenge.start.service.ChallengeStartService;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeEntity;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStartMode;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStatus;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeVisibility;
import io.github.returnaction.fitness.challenge.program.repository.ChallengeParticipantRepository;
import io.github.returnaction.fitness.challenge.program.repository.ChallengeRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.*;

class JoinDeadlineTest {
    @Test
    void exactDeadlineUnderLockRequiresReturnOfTheHold() {
        var operations = mock(JoinOperationRepository.class);
        var participants = mock(ChallengeParticipantRepository.class);
        var challenges = mock(ChallengeRepository.class);
        var operation = mock(ChallengeJoinOperationEntity.class);
        var group = mock(ChallengeEntity.class);
        UUID id = UUID.randomUUID();
        UUID groupId = UUID.randomUUID();
        UUID player = UUID.randomUUID();
        Instant deadline = Instant.parse("2026-12-01T18:00:00Z");
        when(operations.lockOperation(id)).thenReturn(operation);
        when(operation.getStatus()).thenReturn(ChallengeJoinOperationEntity.Phase.RESERVED);
        when(operation.getChallengeId()).thenReturn(groupId);
        when(operation.getUserId()).thenReturn(player);
        when(challenges.lockById(groupId)).thenReturn(Optional.of(group));
        when(group.getId()).thenReturn(groupId);
        when(group.getVisibility()).thenReturn(ChallengeVisibility.PUBLIC);
        when(group.getStatus()).thenReturn(ChallengeStatus.OPEN);
        when(group.getStartMode()).thenReturn(ChallengeStartMode.AT_SCHEDULE);
        when(group.getScheduledStartAt()).thenReturn(deadline);
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenReturn(deadline);

        new JoinTransactions(operations, challenges, participants, mock(ChallengeStartService.class), clock)
            .confirmParticipationOrPrepareRelease(id);

        var order = inOrder(challenges, operations, clock, operation);
        order.verify(challenges).lockById(groupId);
        order.verify(clock).instant();
        order.verify(operation).release("scheduled_start_passed", deadline);
        verify(operation, never()).confirm();
        verify(participants, never()).save(any());
    }
}
