package io.github.returnaction.fitness.coins.dailyreward.service;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import io.github.returnaction.fitness.coins.dailyreward.config.DailyRewardProperties;
import io.github.returnaction.fitness.coins.dailyreward.dto.DailyRewardClaimResponse;
import io.github.returnaction.fitness.coins.dailyreward.entity.DailyRewardClaimEntity;
import io.github.returnaction.fitness.coins.dailyreward.entity.DailyRewardOutcome;
import io.github.returnaction.fitness.coins.dailyreward.entity.DailyRewardRequestEntity;
import io.github.returnaction.fitness.coins.dailyreward.repository.DailyRewardClaimRepository;
import io.github.returnaction.fitness.coins.dailyreward.repository.DailyRewardRequestRepository;
import io.github.returnaction.fitness.coins.shared.persistence.ConnectionFailures;
import io.github.returnaction.fitness.coins.shared.persistence.LockFailures;
import io.github.returnaction.fitness.coins.wallet.entity.LedgerEntryEntity;
import io.github.returnaction.fitness.coins.wallet.entity.LedgerEntryType;
import io.github.returnaction.fitness.coins.wallet.entity.WalletEntity;
import io.github.returnaction.fitness.coins.wallet.exception.CoinsUnavailableException;
import io.github.returnaction.fitness.coins.wallet.exception.WalletInvariantViolationException;
import io.github.returnaction.fitness.coins.wallet.repository.LedgerEntryRepository;
import io.github.returnaction.fitness.coins.wallet.repository.WalletRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

/**
 * Транзакционная часть ежедневной награды.
 *
 * <p>Кошелёк блокируется первым: это сериализует claim одного пользователя.
 * Claim, ledger, баланс и снимок идемпотентности фиксируются одной транзакцией.
 * Ожидание блокировки ограничено {@code lock_timeout}, чтобы не удерживать
 * соединение пула слишком долго.</p>
 */
@Service
@RequiredArgsConstructor
@SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "Spring-managed repositories and clock are shared")
public class DailyRewardClaimTransactionService {

    private final WalletRepository walletRepository;
    private final LedgerEntryRepository ledgerEntryRepository;
    private final DailyRewardClaimRepository dailyRewardClaimRepository;
    private final DailyRewardRequestRepository dailyRewardRequestRepository;
    private final DailyRewardProperties dailyRewardProperties;
    private final Clock clock;

    @Transactional(timeout = 5)
    public DailyRewardClaimResponse claimDailyReward(UUID userId, UUID idempotencyKey) {
        try {
            // Блокируем кошелёк, чтобы два запроса пользователя не начислили подарок одновременно.
            // Ждём блокировку не больше двух секунд и удерживаем её до конца транзакции.
            WalletEntity wallet = lockWallet(userId);

            // Пока мы ждали, другой запрос мог уже сохранить результат с этим ключом.
            Optional<DailyRewardRequestEntity> existingRequest = dailyRewardRequestRepository
                .findByUserIdAndIdempotencyKey(userId, idempotencyKey);
            if (existingRequest.isPresent()) {
                // Возвращаем сохранённый ответ: повторно начислять монеты не нужно.
                return existingRequest.get().getResponseSnapshot();
            }

            // Берём серверное время с точностью до микросекунд, как в PostgreSQL.
            Instant currentTime = clock.instant().truncatedTo(ChronoUnit.MICROS);
            Optional<DailyRewardClaimEntity> latestClaim = dailyRewardClaimRepository
                .findFirstByUserIdOrderByClaimedAtDesc(userId);
            if (latestClaim.isEmpty()) {
                return grantDailyReward(wallet, idempotencyKey, currentTime);
            }

            DailyRewardClaimEntity lastClaim = latestClaim.get();
            Instant nextClaimAt = DailyRewardAvailability.nextClaimAt(lastClaim.getClaimedAt());
            if (DailyRewardAvailability.isAvailable(currentTime, nextClaimAt)) {
                return grantDailyReward(wallet, idempotencyKey, currentTime);
            }

            // При повторе с тем же ключом возвращаем отказ, даже если за это время прошли 24 часа.
            DailyRewardClaimResponse response = DailyRewardClaimResponse.notYetAvailable(
                wallet.getAvailableBalance(), wallet.getLockedBalance(), nextClaimAt, currentTime);
            saveRequestResult(userId, idempotencyKey, DailyRewardOutcome.NOT_YET_AVAILABLE,
                lastClaim.getId(), response, currentTime);
            return response;
        } catch (PessimisticLockingFailureException | DataAccessResourceFailureException |
                 TransientDataAccessResourceException | QueryTimeoutException exception) {
            // При временной проблеме с БД или блокировкой сообщаем о недоступности; транзакция откатится.
            throw new CoinsUnavailableException(exception);
        } catch (JpaSystemException exception) {
            // Hibernate может обернуть ту же проблему. Остальные ошибки не скрываем под недоступностью.
            if (ConnectionFailures.causedByConnectionFailure(exception)
                || LockFailures.causedByLockConflict(exception)) {
                throw new CoinsUnavailableException(exception);
            }
            throw exception;
        }
    }

    private WalletEntity lockWallet(UUID userId) {
        // Ограничение ожидания действует только в текущей транзакции.
        walletRepository.configureTransactionLockTimeout();
        // Кошелёк должен уже существовать; его отсутствие считаем ошибкой состояния приложения.
        return walletRepository.findByIdForUpdate(userId).orElseThrow(WalletInvariantViolationException::new);
    }

    private DailyRewardClaimResponse grantDailyReward(WalletEntity wallet,
                                                      UUID idempotencyKey,
                                                      Instant currentTime) {
        // Берём сумму подарка из настроек сервера и рассчитываем новый баланс для ответа.
        UUID userId = wallet.getUserId();
        long rewardAmount = dailyRewardProperties.amount();
        long resultingAvailableBalance = wallet.getAvailableBalance() + rewardAmount;

        // Обновление в БД не меняет загруженный объект. Баланс для ответа рассчитан под блокировкой.
        walletRepository.incrementAvailableBalance(userId, rewardAmount, currentTime);

        UUID claimId = UUID.randomUUID();
        UUID ledgerEntryId = UUID.randomUUID();

        // Записываем в ledger, кому и сколько начислили. ID получения связывает запись с подарком.
        ledgerEntryRepository.save(new LedgerEntryEntity(
            ledgerEntryId, userId, claimId, 0, LedgerEntryType.DAILY_REWARD_CREDIT, rewardAmount, 0,
            null, null, currentTime));
        // Запоминаем время получения: от него будут отсчитываться следующие 24 часа.
        dailyRewardClaimRepository.save(
            new DailyRewardClaimEntity(claimId, userId, currentTime, rewardAmount, ledgerEntryId));

        // Готовим ответ с суммой награды, новыми балансами и временем следующего подарка.
        Instant nextClaimAt = DailyRewardAvailability.nextClaimAt(currentTime);
        DailyRewardClaimResponse response = DailyRewardClaimResponse.granted(
            rewardAmount,
            resultingAvailableBalance,
            wallet.getLockedBalance(),
            nextClaimAt,
            currentTime
        );
        // Сохраняем ответ для повтора с тем же ключом. Баланс и все записи фиксируются вместе.
        saveRequestResult(userId, idempotencyKey, DailyRewardOutcome.GRANTED, claimId, response, currentTime);
        return response;
    }

    private void saveRequestResult(UUID userId,
                                   UUID idempotencyKey,
                                   DailyRewardOutcome outcome,
                                   UUID claimId,
                                   DailyRewardClaimResponse response,
                                   Instant currentTime) {

        // Связываем пользователя и ключ с готовым ответом, чтобы вернуть его при повторном запросе.
        dailyRewardRequestRepository.save(new DailyRewardRequestEntity(
            UUID.randomUUID(), userId, idempotencyKey, outcome, claimId, response, currentTime));
    }
}
