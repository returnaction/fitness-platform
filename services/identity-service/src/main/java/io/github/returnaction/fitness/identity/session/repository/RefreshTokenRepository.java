package io.github.returnaction.fitness.identity.session.repository;

import io.github.returnaction.fitness.identity.session.model.RefreshSessionState;
import io.github.returnaction.fitness.identity.session.model.RefreshTokenState;
import io.github.returnaction.fitness.identity.session.model.SessionAndUserIds;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class RefreshTokenRepository {

    private final EntityManager entityManager;

    public SessionAndUserIds findSessionAndUserIds(UUID id) {
        var rows = entityManager.createNativeQuery("""
                SELECT s.id, s.user_id FROM refresh_tokens t
                JOIN auth_sessions s ON s.id=t.session_id WHERE t.id=:id
                """).setParameter("id", id).getResultList();
        if (rows.isEmpty())
            return null;
        Object[] row = (Object[]) rows.getFirst();
        return new SessionAndUserIds((UUID) row[0], (UUID) row[1]);
    }

    public String lockUser(UUID id) {
        var rows = entityManager.createNativeQuery("SELECT status FROM users WHERE id=:id FOR UPDATE")
                .setParameter("id", id)
                .getResultList();
        return rows.isEmpty() ? null : (String) rows.getFirst();
    }

    public RefreshSessionState lockSession(UUID id, UUID userId) {
        var rows = entityManager.createNativeQuery("""
                SELECT expires_at, revoked_at, clock_timestamp() FROM auth_sessions
                WHERE id=:id AND user_id=:user FOR UPDATE
                """).setParameter("id", id).setParameter("user", userId).getResultList();
        if (rows.isEmpty())
            return null;
        Object[] row = (Object[]) rows.getFirst();
        return new RefreshSessionState((Instant) row[0], (Instant) row[1], (Instant) row[2]);
    }

    public RefreshTokenState lockToken(UUID id, UUID sessionId) {
        var rows = entityManager.createNativeQuery("""
                SELECT secret_hash, used_at, revoked_at, expires_at FROM refresh_tokens
                WHERE id=:id AND session_id=:session FOR UPDATE
                """).setParameter("id", id).setParameter("session", sessionId).getResultList();
        if (rows.isEmpty())
            return null;
        Object[] row = (Object[]) rows.getFirst();
        return new RefreshTokenState((byte[]) row[0], (Instant) row[1], (Instant) row[2], (Instant) row[3]);
    }

    public void revokeSession(UUID id) {
        entityManager
                .createNativeQuery(
                        "UPDATE auth_sessions SET revoked_at=clock_timestamp() WHERE id=:id AND revoked_at IS NULL")
                .setParameter("id", id)
                .executeUpdate();
    }

    public void revokeAllSessions(UUID userId) {
        entityManager
                .createNativeQuery("UPDATE auth_sessions SET revoked_at=clock_timestamp() "
                        + "WHERE user_id=:userId AND revoked_at IS NULL AND expires_at > clock_timestamp()")
                .setParameter("userId", userId)
                .executeUpdate();
    }

    public void insertToken(UUID id, UUID sessionId, byte[] hash, Instant expires) {
        entityManager.createNativeQuery("""
                INSERT INTO refresh_tokens (id, session_id, secret_hash, expires_at)
                VALUES (:id, :session, :hash, :expires)
                """)
                .setParameter("id", id)
                .setParameter("session", sessionId)
                .setParameter("hash", hash)
                .setParameter("expires", expires)
                .executeUpdate();
    }

    public void markUsed(UUID id, UUID replacement) {
        entityManager.createNativeQuery(
                "UPDATE refresh_tokens SET used_at=clock_timestamp(), replaced_by_token_id=:replacement WHERE id=:id")
                .setParameter("replacement", replacement)
                .setParameter("id", id)
                .executeUpdate();
    }
}
