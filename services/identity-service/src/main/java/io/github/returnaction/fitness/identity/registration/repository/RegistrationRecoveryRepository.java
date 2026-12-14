package io.github.returnaction.fitness.identity.registration.repository;

import io.github.returnaction.fitness.identity.registration.exception.RecoveryConflictException;
import io.github.returnaction.fitness.identity.registration.model.RegistrationRecoveryState;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class RegistrationRecoveryRepository {

    private final EntityManager entityManager;

    public RegistrationRecoveryState find(UUID id, boolean lock) {
        String sql = "SELECT id, status, version, recovery_blocked_at, last_error_code "
                + "FROM registration_operations WHERE id = :id" + (lock ? " FOR UPDATE" : "");
        var rows = entityManager.createNativeQuery(sql).setParameter("id", id).getResultList();
        if (rows.isEmpty())
            throw new RecoveryConflictException("not_found");
        return toState((Object[]) rows.getFirst());
    }

    public Optional<RegistrationRecoveryState> resume(UUID operationId) {
        Object[] row = (Object[]) entityManager.createNativeQuery("""
                UPDATE registration_operations
                SET recovery_blocked_at = NULL, last_error_code = NULL,
                    next_retry_at = clock_timestamp(), lease_owner = NULL, lease_until = NULL,
                    lease_version = lease_version + 1, version = version + 1, updated_at = clock_timestamp()
                WHERE id = :id AND (lease_until IS NULL OR lease_until <= clock_timestamp())
                RETURNING id, status, version, recovery_blocked_at, last_error_code
                """).setParameter("id", operationId).getSingleResultOrNull();
        return Optional.ofNullable(row).map(this::toState);
    }

    private RegistrationRecoveryState toState(Object[] row) {
        return new RegistrationRecoveryState(
                (UUID) row[0],
                (String) row[1],
                ((Number) row[2]).longValue(),
                (Instant) row[3],
                (String) row[4]);
    }

    public void writeAudit(UUID operationId, UUID actorUserId, String reason, String previousErrorCode) {
        entityManager.createNativeQuery("""
                INSERT INTO registration_recovery_audit
                    (id, operation_id, actor_user_id, reason, previous_error_code)
                VALUES (:id, :operationId, :actor, :reason, :error)
                """)
                .setParameter("id", UUID.randomUUID())
                .setParameter("operationId", operationId)
                .setParameter("actor", actorUserId)
                .setParameter("reason", reason)
                .setParameter("error", previousErrorCode)
                .executeUpdate();
    }
}
