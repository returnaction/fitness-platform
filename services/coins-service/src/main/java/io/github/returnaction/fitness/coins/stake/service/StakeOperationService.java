package io.github.returnaction.fitness.coins.stake.service;

import io.github.returnaction.fitness.coins.stake.entity.CoinStakeOperationId;
import io.github.returnaction.fitness.coins.stake.exception.StakeOperationConflictException;
import io.github.returnaction.fitness.coins.stake.repository.CoinStakeOperationRepository;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReservedCoinsResponse;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReserveCoinsForParticipationResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;

/** Сохраняет результаты резервирования и возврата ставки и сверяет параметры повторных команд. */
@Service
@RequiredArgsConstructor
class StakeOperationService {

    private final CoinStakeOperationRepository coinStakeOperationRepo;
    private final ObjectMapper objectMapper;

    /** Вычисляет хеш параметров команды в том же формате, что и у сохранённых операций. */
    byte[] requestHash(String parameters) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(parameters.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    /** Возвращает сохранённый результат. Повтор с изменёнными параметрами отклоняет. */
    Optional<JsonNode> findResult(CoinStakeOperationId operationId, byte[] requestHash) {
        return coinStakeOperationRepo.findById(operationId).map(operation -> {
            if (!Arrays.equals(operation.getRequestHash(), requestHash)) {
                throw new StakeOperationConflictException();
            }
            return objectMapper.readTree(operation.getResult());
        });
    }

    /** Сохраняет результат команды. У отказа нет идентификатора резерва. */
    void saveReservation(CoinStakeOperationId operationId, UUID challengeId, byte[] requestHash,
                         ReserveCoinsForParticipationResponse response) {
        ObjectNode result = objectMapper.createObjectNode();
        result.put("joinOperationId", response.getJoinOperationId());
        result.put("outcome", response.getOutcome().name());
        if (response.hasHoldId()) {
            result.put("holdId", response.getHoldId());
        }
        saveResult(operationId, challengeId, requestHash, result);
    }

    /** Сохраняет подтверждение возврата с идентификатором исходного резерва. */
    void saveRelease(CoinStakeOperationId operationId, UUID challengeId, byte[] requestHash,
                     ReleaseReservedCoinsResponse response) {
        ObjectNode result = objectMapper.createObjectNode();
        result.put("releaseOperationId", response.getReleaseOperationId());
        result.put("holdId", response.getHoldId());
        result.put("outcome", response.getOutcome().name());
        saveResult(operationId, challengeId, requestHash, result);
    }

    /** Записывает результат в транзакции кошелька. При конфликте ключа изменения откатываются. */
    private void saveResult(CoinStakeOperationId operationId, UUID challengeId, byte[] requestHash, ObjectNode result) {
        int inserted = coinStakeOperationRepo.insertResultIfAbsent(
            operationId.getKind().name(), operationId.getId(), challengeId,
            requestHash, objectMapper.writeValueAsString(result));
        if (inserted == 0) {
            throw new StakeOperationConflictException();
        }
    }
}
