package io.github.returnaction.fitness.identity.session.repository;

import io.github.returnaction.fitness.identity.session.model.SessionVerificationResult;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Читает актуальную сессию из собственной базы Identity без кеширования. */
@Repository
@RequiredArgsConstructor
public class SessionVerificationRepository {

    private final EntityManager entityManager;

    @Transactional(readOnly = true)
    public SessionVerificationResult check(UUID userId, UUID sessionId) {
        Object[] row = (Object[]) entityManager.createNativeQuery("""
                WITH checked AS MATERIALIZED (SELECT clock_timestamp() AS at)
                SELECT checked.at, EXISTS (
                    SELECT 1 FROM auth_sessions s JOIN users u ON u.id = s.user_id
                    WHERE s.id = :sessionId AND s.user_id = :userId
                      AND u.status = 'ACTIVE' AND s.revoked_at IS NULL AND s.expires_at > checked.at
                ) AS active FROM checked
                """).setParameter("sessionId", sessionId).setParameter("userId", userId).getSingleResult();
        return new SessionVerificationResult((Boolean) row[1], (Instant) row[0]);
    }
}
