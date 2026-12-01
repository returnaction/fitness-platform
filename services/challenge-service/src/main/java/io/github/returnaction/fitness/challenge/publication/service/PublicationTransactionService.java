package io.github.returnaction.fitness.challenge.publication.service;

import io.github.returnaction.fitness.challenge.publication.catalog.TaskSnapshot;
import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeRequest;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeCreationOperationEntity;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeCreationOperationState;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeDayEntity;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeEntity;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeParticipantEntity;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeTaskEntity;
import io.github.returnaction.fitness.challenge.publication.repository.ChallengeCreationOperationRepository;
import io.github.returnaction.fitness.challenge.publication.repository.ChallengeDayRepository;
import io.github.returnaction.fitness.challenge.publication.repository.ChallengeParticipantRepository;
import io.github.returnaction.fitness.challenge.publication.repository.ChallengeRepository;
import io.github.returnaction.fitness.challenge.publication.repository.ChallengeTaskRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
@Slf4j
@RequiredArgsConstructor
public class PublicationTransactionService {
    private final ChallengeRepository challenges;
    private final ChallengeDayRepository days;
    private final ChallengeTaskRepository tasks;
    private final ChallengeParticipantRepository participants;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final ChallengeCreationOperationRepository operations;

    public record Registration(ChallengeCreationOperationEntity operation, boolean createdByThisRequest) {
    }

    @Transactional
    public Registration savePublicationRequest(UUID author, UUID idempotencyKey, byte[] fingerprint,
                                               PublicationPayload payload) {
        int inserted = operations.insertPending(UUID.randomUUID(), author, idempotencyKey, fingerprint,
            UUID.randomUUID(), mapper.writeValueAsString(payload));
        ChallengeCreationOperationEntity operation =
            operations.findByCreatorAndKey(author, idempotencyKey).orElseThrow();
        PublicationRequestFingerprint.requireMatch(operation.getRequestFingerprint(), fingerprint);
        return new Registration(operation, inserted == 1);
    }

    @Transactional
    public Optional<ChallengeCreationOperationEntity> tryStartAttempt(UUID id, ChallengeCreationOperationState expectedState) {
        ChallengeCreationOperationEntity operation = operations.lockOperation(id).orElseThrow();
        Instant now = clock.instant();
        if (operation.getState() != expectedState || !operation.availableAt(now)) {
            return Optional.empty();
        }
        if (!operation.getCreatedAt().plusSeconds(300).isAfter(now)) {
            log.warn("Publication pending for five minutes: operation={}", id);
        }
        operation.beginAttempt(now);
        return Optional.of(operation);
    }

    @Transactional
    public void confirmReservation(UUID id, UUID holdId) {
        ChallengeCreationOperationEntity operation = operations.lockOperation(id).orElseThrow();
        if (operation.awaitsResult(ChallengeCreationOperationState.PENDING_RESERVE)) {
            operation.reserved(holdId, clock.instant());
        }
    }

    @Transactional
    public void rejectInsufficientFunds(UUID id) {
        ChallengeCreationOperationEntity operation = operations.lockOperation(id).orElseThrow();
        if (operation.awaitsResult(ChallengeCreationOperationState.PENDING_RESERVE)) {
            operation.failed("insufficient_coins", clock.instant());
        }
    }

    @Transactional
    public void finalizeReservedPublication(UUID id) {
        ChallengeCreationOperationEntity operation = operations.lockOperation(id).orElseThrow();
        if (!operation.awaitsResult(ChallengeCreationOperationState.RESERVED)) {
            return;
        }

        PublicationPayload payload = mapper.readValue(operation.getPublicationPayload(), PublicationPayload.class);
        Instant now = clock.instant();
        Instant scheduledStart = payload.program().start().scheduledAt();
        // Время старта могло наступить, пока Coins подтверждал резерв.
        if (scheduledStart != null && !scheduledStart.isAfter(now)) {
            operation.beginRelease(now);
            return;
        }

        UUID challengeId = operation.getChallengeId();
        UUID authorId = operation.getCreatorUserId();
        saveOpenChallenge(challengeId, authorId, payload.program(), now);
        saveProgramDaysAndTasks(challengeId, payload, now);
        participants.save(new ChallengeParticipantEntity(UUID.randomUUID(), challengeId, authorId, now));
        operation.succeeded(now);
    }

    private void saveOpenChallenge(UUID challengeId, UUID authorId, CreateChallengeRequest program, Instant now) {
        challenges.save(new ChallengeEntity(challengeId, authorId, program.title(), program.description(),
            program.mode(), program.stakeAmount(), program.participants().min(), program.participants().max(),
            (short) program.days().size(), program.start().mode(), program.start().scheduledAt(), now));
    }

    private void saveProgramDaysAndTasks(UUID challengeId, PublicationPayload payload, Instant now) {
        List<CreateChallengeRequest.Day> programDays = payload.program().days();
        for (int dayIndex = 0; dayIndex < programDays.size(); dayIndex++) {
            CreateChallengeRequest.Day day = programDays.get(dayIndex);
            UUID dayId = UUID.randomUUID();
            days.save(new ChallengeDayEntity(dayId, challengeId, day.dayNumber().shortValue(), null, null, now));
            List<TaskSnapshot> snapshots = payload.snapshots().get(dayIndex);
            for (int taskIndex = 0; taskIndex < day.tasks().size(); taskIndex++) {
                TaskSnapshot snapshot = snapshots.get(taskIndex);
                short position = day.tasks().get(taskIndex).position().shortValue();
                tasks.save(new ChallengeTaskEntity(UUID.randomUUID(), dayId, position,
                    snapshot.exerciseId(), snapshot.variationId(), snapshot.target().value(),
                    mapper.writeValueAsString(snapshot.target()), mapper.writeValueAsString(snapshot), now));
            }
        }
    }

    @Transactional
    public void requireReview(UUID id, ChallengeCreationOperationState expected, String reason) {
        ChallengeCreationOperationEntity op = operations.lockOperation(id).orElseThrow();
        if (op.awaitsResult(expected)) {
            op.requireReview(reason, clock.instant());
            log.warn("Publication requires review: operation={}, challenge={}, hold={}, reason={}",
                id, op.getChallengeId(), op.getHoldId(), reason);
        }
    }

    @Transactional
    public void confirmRelease(UUID id) {
        ChallengeCreationOperationEntity op = operations.lockOperation(id).orElseThrow();
        if (op.awaitsResult(ChallengeCreationOperationState.RELEASING)) {
            op.failed(op.getFailureCode(), clock.instant());
        }
    }
}
