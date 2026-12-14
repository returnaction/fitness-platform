package io.github.returnaction.fitness.challenge.discovery.service;

import io.github.returnaction.fitness.challenge.discovery.client.AccountsProfileClient;
import io.github.returnaction.fitness.challenge.discovery.dto.ChallengeDetail;
import io.github.returnaction.fitness.challenge.discovery.dto.ParticipantProfile;
import io.github.returnaction.fitness.challenge.discovery.dto.PublishedChallengeSnapshot;
import io.github.returnaction.fitness.challenge.discovery.exception.DetailUnavailableException;
import io.github.returnaction.fitness.challenge.discovery.mapper.ChallengeDetailMapper;
import io.grpc.Deadline;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Дополняет снимок челленджа публичными профилями после закрытия транзакции.
 */
@Service
public class ChallengeDetailService {
    private final ChallengeQueryService challengeQueryService;
    private final AccountsProfileClient accountsProfileGrpcClient;
    private final ChallengeDetailMapper challengeDetailMapper;
    private final long timeoutMillis;

    public ChallengeDetailService(ChallengeQueryService challengeQueryService,
                                  AccountsProfileClient accountsProfileGrpcClient,
                                  ChallengeDetailMapper challengeDetailMapper,
                                  @Value("${challenge.accounts-grpc.deadline-seconds}") long timeoutSeconds) {
        this.challengeQueryService = challengeQueryService;
        this.accountsProfileGrpcClient = accountsProfileGrpcClient;
        this.challengeDetailMapper = challengeDetailMapper;
        this.timeoutMillis = TimeUnit.SECONDS.toMillis(timeoutSeconds);
    }

    /**
     * Возвращает программу и полный состав в пределах оставшегося времени запроса.
     */
    public ChallengeDetail getChallengeDetail(UUID challengeId, UUID player, String requestId, Long gatewayDeadlineMillis) {
        // Шаг 1: задаём срок для запроса профилей, пока ещё не начали читать БД.
        Deadline deadline = profileDeadline(gatewayDeadlineMillis);

        // Шаг 2: читаем из БД Challenge условия челленджа, программу и ID участников.
        PublishedChallengeSnapshot challengeSnapshot;
        try {
            challengeSnapshot = challengeQueryService.loadPublishedChallengeSnapshot(challengeId, player);
        } catch (DataAccessException | TransactionException failure) {
            throw new DetailUnavailableException("service_unavailable");
        }

        // Шаг 3: после закрытия транзакции одним запросом получаем в Accounts публичные ID и никнеймы.
        List<ParticipantProfile> participantProfiles =
            accountsProfileGrpcClient.fetchParticipantProfiles(challengeSnapshot.memberIds(), requestId, deadline);

        // Шаг 4: собираем карточку и отмечаем создателя в списке участников.
        return challengeDetailMapper.toDetail(challengeSnapshot, participantProfiles);
    }

    /**
     * Задаёт срок, до которого Challenge готов ждать профили участников от Accounts.
     *
     * <p>Если Gateway передал свой срок, метод считает, сколько времени осталось,
     * и выбирает меньшее из двух значений: этот остаток или таймаут вызова Accounts.
     * Если Gateway не передал срок, используется таймаут вызова Accounts.
     *
     * <p>Метод вызывается до чтения карточки из БД. Пока Challenge читает карточку,
     * время уже идёт. Когда он обратится в Accounts, ждать можно будет только
     * оставшееся время.
     *
     * @param gatewayDeadlineMillis момент, до которого Gateway ждёт ответ,
     *                              в миллисекундах Unix-времени, или {@code null}
     * @return крайний срок для gRPC-вызова в Accounts
     */
    private Deadline profileDeadline(Long gatewayDeadlineMillis) {
        long budget = gatewayDeadlineMillis == null ? timeoutMillis
            : Math.min(timeoutMillis, Math.max(0, gatewayDeadlineMillis) - System.currentTimeMillis());
        return Deadline.after(budget, TimeUnit.MILLISECONDS);
    }
}
