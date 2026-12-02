package io.github.returnaction.fitness.challenge.publication.service;

import io.github.returnaction.fitness.challenge.publication.client.coins.CoinReservationClient;
import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeRequest;
import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeResponse;
import io.github.returnaction.fitness.challenge.publication.dto.OperationResponse;
import io.github.returnaction.fitness.challenge.publication.dto.PendingChallengeResponse;
import io.github.returnaction.fitness.challenge.publication.dto.PublicationResult;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeCreationOperationEntity;
import io.github.returnaction.fitness.challenge.publication.exception.InsufficientCoinsException;
import io.github.returnaction.fitness.challenge.publication.exception.InvalidCoinsResponseException;
import io.github.returnaction.fitness.challenge.publication.exception.OperationNotFoundException;
import io.github.returnaction.fitness.challenge.publication.exception.ScheduledStartPassedException;
import io.github.returnaction.fitness.challenge.publication.repository.ChallengeCreationOperationRepository;
import io.github.returnaction.fitness.challenge.shared.web.error.ApiErrorResponse;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReason;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReserveCoinsForParticipationResponse;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static io.github.returnaction.fitness.challenge.publication.entity.ChallengeCreationOperationState.PENDING_RESERVE;
import static io.github.returnaction.fitness.challenge.publication.entity.ChallengeCreationOperationState.RELEASING;
import static io.github.returnaction.fitness.challenge.publication.entity.ChallengeCreationOperationState.RESERVED;

/**
 * Ведёт публикацию от заявки автора до создания челленджа. Запрос пользователя начинает публикацию. Если
 * ответ Coins задержался или сервис перезапустился, планировщик обращается сюда же, чтобы продолжить с
 * сохранённого шага.
 */
@Service
@RequiredArgsConstructor
public class ChallengePublicationService {

    private final ChallengeCreationOperationRepository operationRepository;
    private final PublicationRequestFingerprint requestFingerprint;
    private final PublicationPreparationService preparation;
    private final CoinReservationClient coins;
    private final ObjectMapper mapper;
    private final PublicationTransactionService transactions;

    /**
     * Проверяет, использовал ли этот автор ключ раньше. Обработчику ошибок это нужно, когда Spring
     * отклоняет тело запроса ещё до входа в {@code publish}.
     */
    public boolean hasOperation(UUID author, UUID key) {
        return operationRepository.existsByCreatorUserIdAndIdempotencyKey(author, key);
    }

    /**
     * Обрабатывает нажатие «Опубликовать».
     *
     * <ol>
     *   <li>Ищет заявку автора по ключу и сравнивает содержимое. Для повтора сразу возвращает текущий
     *       результат, а при изменённой программе сообщает о конфликте.</li>
     *   <li>Для новой заявки проверяет программу и один раз запрашивает Catalog, чтобы сохранить сведения
     *       о выбранных упражнениях.</li>
     *   <li>Записывает заявку со снимками в PostgreSQL. Если другой запрос успел первым, возвращает
     *       результат его заявки.</li>
     *   <li>Для своей новой заявки запускает резерв ставки и создание челленджа. Если работа ещё идёт,
     *       возвращает ID операции для проверки статуса.</li>
     * </ol>
     */
    public PublicationResult publish(UUID author, UUID idempotencyKey, CreateChallengeRequest request, String token) {
        byte[] fingerprint = requestFingerprint.calculate(request);
        Optional<ChallengeCreationOperationEntity> previous = operationRepository.findByCreatorAndKey(author, idempotencyKey);
        if (previous.isPresent()) {
            // Повтор можно вернуть даже после даты старта и при недоступном Catalog.
            ChallengeCreationOperationEntity operation = previous.get();
            PublicationRequestFingerprint.requireMatch(operation.getRequestFingerprint(), fingerprint);
            return publicationResult(operation);
        }

        PublicationPayload payload = preparation.validateProgramAndCollectSnapshots(request, token);
        PublicationTransactionService.Registration registration =
            transactions.savePublicationRequest(author, idempotencyKey, fingerprint, payload);
        if (!registration.createdByThisRequest()) {
            // Параллельный POST первым сохранил заявку и начал публикацию.
            return publicationResult(registration.operation());
        }

        return publishNewChallenge(registration.operation().getId());
    }

    /**
     * Пытается закончить новую публикацию в рамках текущего POST.
     *
     * <ol>
     *   <li>Запрашивает резерв ставки и перечитывает заявку: за время ожидания её мог продолжить
     *       планировщик.</li>
     *   <li>При подтверждённом резерве пробует создать челлендж. Если за это время наступил старт,
     *       переходит к возврату ставки.</li>
     *   <li>Возвращает результат из сохранённого состояния. При сбое чтения или фиксации транзакции
     *       отдаёт ID заявки, по которому позже можно узнать итог.</li>
     * </ol>
     */
    private PublicationResult publishNewChallenge(UUID id) {
        try {
            reserveAuthorStake(id);
            ChallengeCreationOperationEntity operation = loadOperation(id);

            if (operation.getState() == RESERVED) {
                finalizeReservedPublication(id);
                operation = loadOperation(id);
            }
            if (operation.getState() == RELEASING) {
                releaseAuthorStake(id);
                operation = loadOperation(id);
            }
            return publicationResult(operation);
        } catch (DataAccessException | TransactionException ex) {
            // После потери подтверждения COMMIT только чтение из БД покажет результат.
            return PendingChallengeResponse.from(id);
        }
    }

    /**
     * Планировщик продолжает с последнего зафиксированного шага.
     *
     * <ol>
     *   <li>Если заявка ждёт резерва, повторяет команду Coins с прежним ID.</li>
     *   <li>Если резерв уже подтверждён, пробует создать челлендж.</li>
     *   <li>Если ожидается возврат, повторяет команду возврата. Завершённая заявка больше не требует
     *       действий.</li>
     * </ol>
     */
    public void resumePublication(UUID id) {
        switch (loadOperation(id).getState()) {
            case PENDING_RESERVE -> reserveAuthorStake(id);
            case RESERVED -> finalizeReservedPublication(id);
            case RELEASING -> releaseAuthorStake(id);
            case SUCCEEDED, FAILED -> {
            }
        }
    }

    /**
     * Читает заявку по её внутреннему ID, чтобы принять решение по последней сохранённой записи.
     */
    private ChallengeCreationOperationEntity loadOperation(UUID id) {
        return operationRepository.findById(id).orElseThrow();
    }

    /**
     * Просит Coins зарезервировать ставку автора.
     *
     * <ol>
     *   <li>Под блокировкой проверяет, можно ли начать попытку. Транзакция этой проверки завершается до
     *       вызова Coins.</li>
     *   <li>Берёт сумму из сохранённой программы и передаёт Coins ID заявки как ID денежной команды.</li>
     *   <li>Записывает подтверждённый резерв или отказ из-за нехватки средств. Неоднозначный ответ
     *       обрабатывает по правилам повтора и ручной сверки.</li>
     * </ol>
     */
    private void reserveAuthorStake(UUID id) {
        Optional<ChallengeCreationOperationEntity> attempt = transactions.tryStartAttempt(id, PENDING_RESERVE);
        if (attempt.isEmpty()) {
            return;
        }
        ChallengeCreationOperationEntity operation = attempt.get();
        PublicationPayload payload = mapper.readValue(operation.getPublicationPayload(), PublicationPayload.class);
        try {
            ReserveCoinsForParticipationResponse result = coins.reserve(id, operation.getCreatorUserId(),
                operation.getChallengeId(), payload.program().stakeAmount());
            switch (result.getOutcome()) {
                case RESERVED -> transactions.confirmReservation(id, UUID.fromString(result.getHoldId()));
                case INSUFFICIENT_FUNDS -> transactions.rejectInsufficientFunds(id);
                case ACTIVE_HOLD_EXISTS -> transactions.requireReview(id, PENDING_RESERVE, "active_hold_exists");
                default -> transactions.requireReview(id, PENDING_RESERVE, "invalid_coins_response");
            }
        } catch (InvalidCoinsResponseException | StatusRuntimeException failure) {
            handleCoinsFailure(operation, failure);
        }
    }

    /**
     * Начинает попытку создания челленджа, только если заявка всё ещё ждёт финализации и подошло время
     * попытки. Саму запись выполняет транзакционный сервис.
     */
    private void finalizeReservedPublication(UUID id) {
        if (transactions.tryStartAttempt(id, RESERVED).isPresent()) {
            transactions.finalizeReservedPublication(id);
        }
    }

    /**
     * Возвращает ставку, когда создание челленджа сорвалось после резерва.
     *
     * <ol>
     *   <li>Проверяет, что заявка ждёт возврата и попытка разрешена.</li>
     *   <li>Отправляет в Coins сохранённые ID команды и резерва. При повторе используются те же ID.</li>
     *   <li>После подтверждения отмечает возврат в заявке. При ошибке выясняет, возможен ли
     *       автоматический повтор.</li>
     * </ol>
     */
    private void releaseAuthorStake(UUID id) {
        Optional<ChallengeCreationOperationEntity> attempt = transactions.tryStartAttempt(id, RELEASING);
        if (attempt.isEmpty()) {
            return;
        }
        ChallengeCreationOperationEntity operation = attempt.get();
        try {
            coins.release(operation.getReleaseOperationId(), operation.getHoldId(),
                operation.getChallengeId(), ReleaseReason.JOIN_NOT_CONFIRMED);
            transactions.confirmRelease(id);
        } catch (InvalidCoinsResponseException | StatusRuntimeException failure) {
            handleCoinsFailure(operation, failure);
        }
    }

    /**
     * Разбирает сбой вызова Coins. При временной ошибке остаётся в силе назначенный повтор. При
     * противоречивом ответе или окончательной ошибке сохраняет причину для ручной сверки.
     */
    private void handleCoinsFailure(ChallengeCreationOperationEntity operation, RuntimeException failure) {
        String reason = failure instanceof StatusRuntimeException rpc
            ? reviewReason(rpc.getStatus()) : "invalid_coins_response";
        if (reason != null) {
            transactions.requireReview(operation.getId(), operation.getState(), reason);
        }
    }

    /**
     * Определяет по gRPC-статусу, почему заявке нужна ручная сверка. Для временного сбоя возвращает
     * {@code null}, чтобы планировщик мог повторить шаг.
     */
    private String reviewReason(Status status) {
        return switch (status.getCode()) {
            case UNAVAILABLE, DEADLINE_EXCEEDED, INTERNAL, UNKNOWN, CANCELLED, ABORTED, RESOURCE_EXHAUSTED -> null;
            case FAILED_PRECONDITION -> switch (status.getDescription()) {
                case "hold_challenge_mismatch", "hold_not_releasable", "stake_set_sealed" -> status.getDescription();
                case null, default -> "failed_precondition";
            };
            case ALREADY_EXISTS -> "operation_id_conflict";
            case NOT_FOUND -> "hold_not_found";
            default -> status.getCode().name().toLowerCase(Locale.ROOT);
        };
    }

    /**
     * Показывает автору состояние его заявки по ID.
     *
     * <ol>
     *   <li>Ищет по ID заявки вместе с ID автора. Для чужой и отсутствующей заявки ответ одинаков.</li>
     *   <li>Для незавершённой заявки возвращает статус ожидания, для успешной — данные челленджа, для
     *       отказа — причину и ID текущего HTTP-запроса.</li>
     * </ol>
     */
    public OperationResponse<CreateChallengeResponse> status(UUID author, UUID id, String requestId) {
        ChallengeCreationOperationEntity operation = operationRepository.findByIdAndCreatorUserId(id, author)
            .orElseThrow(OperationNotFoundException::new);
        return switch (operation.getState()) {
            case PENDING_RESERVE, RESERVED, RELEASING -> new OperationResponse<>(id, "PENDING", null, null);
            case SUCCEEDED ->
                new OperationResponse<>(id, "SUCCEEDED", CreateChallengeResponse.from(operation.getChallengeId()), null);
            case FAILED -> {
                String message = switch (operation.getFailureCode()) {
                    case "insufficient_coins" -> "Недостаточно монет для ставки.";
                    case "scheduled_start_passed" ->
                        "Время старта уже наступило. Ставка возвращена. Выберите новое время старта.";
                    default -> throw new IllegalStateException("Unknown publication failure code");
                };
                yield new OperationResponse<>(id, "FAILED", null, new ApiErrorResponse.Error(operation.getFailureCode(),
                    message, List.of(), requestId));
            }
        };
    }

    /**
     * Выбирает результат POST по состоянию заявки: данные челленджа при успехе или ссылку на статус при
     * ожидании. Для сохранённого отказа поднимает исключение с его причиной.
     */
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
}
