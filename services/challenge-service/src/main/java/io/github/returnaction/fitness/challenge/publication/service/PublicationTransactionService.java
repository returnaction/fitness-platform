package io.github.returnaction.fitness.challenge.publication.service;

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
    public void finalizeReserved(UUID id) {
        var operation = operations.lockOperation(id).orElseThrow();
        if (operation.getState() != ChallengeCreationOperationState.RESERVED || operation.getReviewReason() != null) {
            return;
        }
        var now = clock.instant();
        var payload = mapper.readValue(operation.getPublicationPayload(), PublicationPayload.class);
        var program = payload.program();
        if (program.start().scheduledAt() != null && !program.start().scheduledAt().isAfter(now)) {
            operation.beginRelease(now);
            return;
        }
        var challenge = operation.getChallengeId();
        var author = operation.getCreatorUserId();
        challenges.save(new ChallengeEntity(challenge, author, program.title(), program.description(),
            program.mode(), program.stakeAmount(), program.participants().min(), program.participants().max(),
            (short) program.days().size(), program.start().mode(), program.start().scheduledAt(), now));
        for (int d = 0; d < program.days().size(); d++) {
            var day = program.days().get(d);
            var dayId = UUID.randomUUID();
            days.save(new ChallengeDayEntity(dayId, challenge, day.dayNumber().shortValue(), null, null, now));
            for (int t = 0; t < day.tasks().size(); t++) {
                var snapshot = payload.snapshots().get(d).get(t);
                tasks.save(new ChallengeTaskEntity(UUID.randomUUID(), dayId, day.tasks().get(t).position().shortValue(),
                    snapshot.exerciseId(), snapshot.variationId(), snapshot.target().value(),
                    mapper.writeValueAsString(snapshot.target()), mapper.writeValueAsString(snapshot), now));
            }
        }
        participants.save(new ChallengeParticipantEntity(UUID.randomUUID(), challenge, author, now));
        operation.succeeded(now);
    }

    @Transactional
    public void requireReview(UUID id, ChallengeCreationOperationState expected, String reason) {
        var op = operations.lockOperation(id).orElseThrow();
        if (op.getState() == expected && op.getReviewReason() == null) {
            op.requireReview(reason, clock.instant());
            log.warn("Publication requires review: operation={}, challenge={}, hold={}, reason={}",
                id, op.getChallengeId(), op.getHoldId(), reason);
        }
    }

    @Transactional
    public void confirmRelease(UUID id) {
        var op = operations.lockOperation(id).orElseThrow();
        if (op.getState() == ChallengeCreationOperationState.RELEASING && op.getReviewReason() == null) {
            op.failed(op.getFailureCode(), clock.instant());
        }
    }

    @Transactional
    public Optional<ChallengeCreationOperationEntity> tryStartAttempt(UUID id, ChallengeCreationOperationState expectedState) {
        ChallengeCreationOperationEntity operation = operations.lockOperation(id).orElseThrow();
        var now = clock.instant();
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
    public void recordReserve(UUID id, UUID hold, boolean insufficientFunds) {
        var operation = operations.lockOperation(id).orElseThrow();
        if (operation.getState() != ChallengeCreationOperationState.PENDING_RESERVE || operation.getReviewReason() != null) {
            return;
        }
        if (insufficientFunds) {
            operation.failed("insufficient_coins", clock.instant());
        } else {
            operation.reserved(hold, clock.instant());
        }
    }

    @Transactional
    public Registration savePublicationRequest(UUID author, UUID idempotencyKey, byte[] fingerprint,
                                               PublicationPayload payload) {
        int inserted = operations.insertPending(UUID.randomUUID(), author, idempotencyKey, fingerprint,
            UUID.randomUUID(), mapper.writeValueAsString(payload));
        var operation = operations.findByCreatorAndKey(author, idempotencyKey).orElseThrow();
        PublicationRequestFingerprint.requireMatch(operation.getRequestFingerprint(), fingerprint);
        return new Registration(operation, inserted == 1);
    }
}
