package io.github.returnaction.fitness.challenge.publication.service;

import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeRequest;
import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeResponse;
import io.github.returnaction.fitness.challenge.publication.dto.OperationResponse;
import io.github.returnaction.fitness.challenge.publication.dto.PendingChallengeResponse;
import io.github.returnaction.fitness.challenge.publication.dto.PublicationResult;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeCreationOperationEntity;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeCreationOperationState;
import io.github.returnaction.fitness.challenge.publication.exception.IdempotencyKeyConflictException;
import io.github.returnaction.fitness.challenge.publication.exception.InsufficientCoinsException;
import io.github.returnaction.fitness.challenge.publication.exception.OperationNotFoundException;
import io.github.returnaction.fitness.challenge.publication.exception.ScheduledStartPassedException;
import io.github.returnaction.fitness.challenge.publication.grpc.CoinReservationClient;
import io.github.returnaction.fitness.challenge.publication.grpc.InvalidCoinsResponseException;
import io.github.returnaction.fitness.challenge.publication.repository.ChallengeCreationOperationRepository;
import io.github.returnaction.fitness.challenge.shared.web.error.ApiErrorResponse;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReason;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import tools.jackson.databind.ObjectMapper;

import java.security.MessageDigest;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class ChallengePublicationService {

    private final ChallengeCreationOperationRepository operationRepository;
    private final PublicationRequestFingerprint requestFingerprint;
    private final PublicationPreparationService preparation;
    private final CoinReservationClient coins;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final PublicationTransactionService transactions;

    public boolean hasOperation(UUID author, UUID key) {
        return operationRepository.existsByCreatorUserIdAndIdempotencyKey(author, key);
    }

    public PublicationResult publish(UUID author, UUID idempotencyKey, CreateChallengeRequest request, String token) {
        // 1. Вычисляем отпечаток заявки, чтобы сравнить её с предыдущей. Для сравнения
        //    берём дни по их номерам, а задания внутри дня — по их позициям.
        byte[] fingerprint = requestFingerprint.calculate(request);

        // 2. Проверяем, отправлял ли этот автор заявку с таким ключом раньше.
        Optional<ChallengeCreationOperationEntity> previous =
            operationRepository.findByCreatorAndKey(author, idempotencyKey);
        if (previous.isPresent()) {
            ChallengeCreationOperationEntity operation = previous.get();
            // Если автор изменил условия, для них нужен новый ключ.
            if (!MessageDigest.isEqual(operation.getRequestFingerprint(), fingerprint)) {
                throw new IdempotencyKeyConflictException();
            }
            // Это та же заявка. Возвращаем её текущий результат, даже если дата старта уже прошла.
            return publicationResult(operation);
        }

        // 3. Для новой заявки проверяем программу и берём из каталога данные выбранных упражнений.
        PublicationPayload payload = preparation.prepare(request, token);

        // 4. Сохраняем заявку и данные упражнений, чтобы после сбоя продолжить с этого места.
        PublicationTransactionService.Prepared prepared = transactions.prepare(author, idempotencyKey, fingerprint, payload);
        if (!prepared.created()) {
            // Пока мы проверяли программу, другой запрос успел сохранить ту же заявку.
            // Возвращаем её результат, чтобы не резервировать ставку повторно.
            return publicationResult(prepared.operation());
        }

        // 5. Просим Coins зарезервировать ставку автора. После подтверждения ещё раз проверяем
        //    время старта и публикуем челлендж, если старт ещё не прошёл.
        return completePublication(prepared.operation());
    }

    private PublicationResult completePublication(ChallengeCreationOperationEntity operation) {
        try {
            // Reserve, finalize and, if the start has passed, release the stake.
            for (int step = 0; step < 3; step++) {
                ChallengeCreationOperationState previousState = operation.getState();
                advance(operation.getId());
                operation = operationRepository.findById(operation.getId()).orElseThrow();
                if (previousState == operation.getState() || operation.getNextAttemptAt() == null) {
                    break;
                }
            }
        } catch (DataAccessException | TransactionException ex) {
            return PendingChallengeResponse.from(operation.getId());
        }
        return publicationResult(operation);
    }

    public OperationResponse status(UUID author, UUID id, String requestId) {
        var operation = operationRepository.findByIdAndCreatorUserId(id, author)
            .orElseThrow(OperationNotFoundException::new);
        return switch (operation.getState()) {
            case PENDING_RESERVE, RESERVED, RELEASING -> new OperationResponse(id, "PENDING", null, null);
            case SUCCEEDED ->
                new OperationResponse(id, "SUCCEEDED", CreateChallengeResponse.from(operation.getChallengeId()), null);
            case FAILED -> {
                String message = switch (operation.getFailureCode()) {
                    case "insufficient_coins" -> "Недостаточно монет для ставки.";
                    case "scheduled_start_passed" ->
                        "Время старта уже наступило. Ставка возвращена. Выберите новое время старта.";
                    default -> throw new IllegalStateException("Unknown publication failure code");
                };
                yield new OperationResponse(id, "FAILED", null, new ApiErrorResponse.Error(operation.getFailureCode(),
                    message, List.of(), requestId));
            }
        };
    }

    private PublicationResult publicationResult(ChallengeCreationOperationEntity operation) {
        return switch (operation.getState()) {
            case PENDING_RESERVE, RESERVED, RELEASING -> PendingChallengeResponse.from(operation.getId());
            case SUCCEEDED -> CreateChallengeResponse.from(operation.getChallengeId());
            case FAILED -> {
                throw switch (operation.getFailureCode()) {
                    case "insufficient_coins" -> new InsufficientCoinsException();
                    case "scheduled_start_passed" -> new ScheduledStartPassedException();
                    default -> new IllegalStateException("Unknown publication failure code");
                };
            }
        };
    }

    public void advance(UUID id) {
        var claimed = transactions.claim(id);
        if (claimed.isEmpty()) {
            return;
        }
        var operation = claimed.get();
        if (!operation.getCreatedAt().plus(5, ChronoUnit.MINUTES).isAfter(clock.instant())) {
            log.warn("Publication pending for five minutes: operation={}", id);
        }
        try {
            switch (operation.getState()) {
                case PENDING_RESERVE -> reserve(operation);
                case RESERVED -> transactions.finalizeReserved(id);
                case RELEASING -> release(operation);
                default -> {
                }
            }
        } catch (InvalidCoinsResponseException ex) {
            transactions.requireReview(id, operation.getState(), "invalid_coins_response");
        } catch (StatusRuntimeException ex) {
            Status status = ex.getStatus();
            String reason = switch (status.getCode()) {
                case UNAVAILABLE, DEADLINE_EXCEEDED, INTERNAL, UNKNOWN, CANCELLED, ABORTED, RESOURCE_EXHAUSTED -> null;
                case FAILED_PRECONDITION -> switch (status.getDescription()) {
                    case "hold_challenge_mismatch", "hold_not_releasable", "stake_set_sealed" -> status.getDescription();
                    case null, default -> "failed_precondition";
                };
                case ALREADY_EXISTS -> "operation_id_conflict";
                case NOT_FOUND -> "hold_not_found";
                default -> status.getCode().name().toLowerCase(Locale.ROOT);
            };
            if (reason != null) {
                transactions.requireReview(id, operation.getState(), reason);
            }
        }
    }

    private void release(ChallengeCreationOperationEntity operation) {
        coins.release(operation.getReleaseOperationId(), operation.getHoldId(),
            operation.getChallengeId(), ReleaseReason.JOIN_NOT_CONFIRMED);
        transactions.confirmRelease(operation.getId());
    }

    private void reserve(ChallengeCreationOperationEntity operation) {
        var id = operation.getId();
        var payload = mapper.readValue(operation.getPublicationPayload(), PublicationPayload.class);
        var result = coins.reserve(id, operation.getCreatorUserId(), operation.getChallengeId(), payload.program().stakeAmount());
        switch (result.getOutcome()) {
            case RESERVED -> transactions.recordReserve(id, UUID.fromString(result.getHoldId()), false);
            case INSUFFICIENT_FUNDS -> transactions.recordReserve(id, null, true);
            case ACTIVE_HOLD_EXISTS -> transactions.requireReview(id, operation.getState(), "active_hold_exists");
            default -> transactions.requireReview(id, operation.getState(), "invalid_coins_response");
        }
    }
}
