package io.github.returnaction.fitness.challenge.discovery.service;

import io.github.returnaction.fitness.challenge.discovery.client.PublicProfileClient;
import io.github.returnaction.fitness.challenge.discovery.dto.ChallengeDetail;
import io.github.returnaction.fitness.challenge.discovery.exception.DetailUnavailableException;
import io.grpc.Deadline;
import lombok.extern.slf4j.Slf4j;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

/** Дополняет снимок челленджа публичными профилями после закрытия транзакции. */
@Slf4j
@Service
public class ChallengeDetailService {
    private final ChallengeDetailSnapshot snapshots;
    private final ObjectProvider<PublicProfileClient> profiles;
    private final long timeoutMillis;

    public ChallengeDetailService(ChallengeDetailSnapshot snapshots, ObjectProvider<PublicProfileClient> profiles,
                                  @Value("${challenge.accounts-grpc.deadline-seconds}") long timeoutSeconds) {
        this.snapshots = snapshots;
        this.profiles = profiles;
        this.timeoutMillis = TimeUnit.SECONDS.toMillis(timeoutSeconds);
    }

    /** Возвращает программу и полный состав в пределах оставшегося времени запроса. */
    public ChallengeDetail read(UUID id, String requestId, Long gatewayDeadlineMillis) {
        long budget = gatewayDeadlineMillis == null ? timeoutMillis
            : Math.min(timeoutMillis, Math.max(0, gatewayDeadlineMillis) - System.currentTimeMillis());
        Deadline deadline = Deadline.after(budget, TimeUnit.MILLISECONDS);
        ChallengeDetailSnapshot.Snapshot snapshot;
        try {
            snapshot = snapshots.read(id);
        } catch (DataAccessException | TransactionException failure) {
            throw new DetailUnavailableException("service_unavailable");
        }
        PublicProfileClient client;
        long started = System.nanoTime();
        try {
            client = profiles.getObject();
        } catch (BeanCreationException unavailable) {
            log.warn("resolve_profiles request_id={} count={} duration_ms={} outcome=failure reason=CLIENT_CONFIGURATION",
                requestId, snapshot.memberIds().size(), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
            throw new DetailUnavailableException("profile_unavailable");
        }
        List<ChallengeDetail.Participant> roster = client.resolve(snapshot.memberIds(), snapshot.creator(),
            requestId, deadline);
        return snapshot.withProfiles(roster);
    }
}
