package io.github.returnaction.fitness.challenge.proof.service;

import io.github.returnaction.fitness.challenge.proof.dto.ProofAuthorizationResult;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.stereotype.Service;

/** После отката из-за гонки за идентификатор один раз читает результат в новой транзакции. */
@Service
@RequiredArgsConstructor
public class ProofAuthorizationService {

    private static final Set<String> UNIQUE_KEYS = Set.of(
        "challenge_proof_authorizations_unique_operation",
        "challenge_proof_authorizations_unique_submission",
        "challenge_proof_authorizations_unique_participant_task"
    );

    private final ProofAuthorizationTransactions transactions;

    /** Вызов через Spring завершается только после фиксации выдачи или отката. */
    public ProofAuthorizationResult beginProofUpload(UUID operationId, UUID submissionId, UUID taskId, UUID userId) {
        try {
            return transactions.issue(operationId, submissionId, taskId, userId);
        } catch (RuntimeException exception) {
            if (!isAuthorizationConflict(exception)) {
                throw exception;
            }
            return transactions.recover(operationId, submissionId, taskId, userId);
        }
    }

    /** Отличает конфликт ключей команды от остальных ошибок целостности, включая коллизию первичного ключа. */
    private boolean isAuthorizationConflict(Throwable exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof ConstraintViolationException violation) {
                return "23505".equals(violation.getSQLState()) && violation.getConstraintName() != null
                    && UNIQUE_KEYS.contains(violation.getConstraintName());
            }
        }
        return false;
    }
}
