package io.github.returnaction.fitness.videoproof.submission.service;

import static io.github.returnaction.fitness.videoproof.capture.entity.CaptureAttemptState.SEALED;

import io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadRequest;
import io.github.returnaction.fitness.videoproof.preparation.client.ChallengeAccessClient;
import io.github.returnaction.fitness.videoproof.preparation.client.ChallengeUnavailableException;
import io.github.returnaction.fitness.videoproof.submission.service.AuthorizationDecision.Blocked;
import io.github.returnaction.fitness.videoproof.submission.service.AuthorizationDecision.Granted;
import io.grpc.StatusRuntimeException;
import java.sql.SQLException;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

/** Запрашивает разрешение после commit SEALED. Сеть не удерживает транзакцию Video Proof. */
@Service
@RequiredArgsConstructor
@Slf4j
public class ProofUploadAuthorizationService {
    private final ChallengeAccessClient challengeAccessClient;
    private final VideoSubmissionTransactions videoSubmissionTransactions;

    /** Использует ту же четвёрку идентификаторов в первом finish и в каждом фоновом повторе. */
    public AuthorizationResult authorize(SealedAttempt attempt, Long deadlineMillis) {
        BeginProofUploadRequest request = BeginProofUploadRequest.newBuilder()
            .setOperationId(attempt.beginOperationId().toString())
            .setSubmissionId(attempt.pendingSubmissionId().toString())
            .setTaskId(attempt.taskId().toString())
            .setUserId(attempt.userId().toString())
            .build();
        AuthorizationDecision decision;
        try {
            decision = AuthorizationDecision.from(attempt, challengeAccessClient.beginProofUpload(request, deadlineMillis));
        } catch (ChallengeUnavailableException expiredBudget) {
            // SEALED уже зафиксирован. Фоновая команда не зависит от срока HTTP-запроса.
            return current(attempt);
        } catch (StatusRuntimeException failure) {
            switch (failure.getStatus().getCode()) {
                case INVALID_ARGUMENT -> decision = new Blocked("INVALID_REQUEST");
                case UNAUTHENTICATED, PERMISSION_DENIED -> decision = new Blocked("SERVICE_ACCESS_DENIED");
                default -> {
                    return current(attempt);
                }
            }
        }
        try {
            return videoSubmissionTransactions.apply(attempt, decision);
        } catch (DataAccessException | TransactionException failure) {
            UUID expectedId = decision instanceof Granted grant ? grant.authorizationId() : null;
            AuthorizationResult result = videoSubmissionTransactions.current(attempt, expectedId);
            if (result.state() == SEALED && failure.getMostSpecificCause() instanceof SQLException sql
                    && "23505".equals(sql.getSQLState())) {
                return videoSubmissionTransactions.apply(attempt, new Blocked("OPERATION_ID_CONFLICT"));
            }
            log.warn("Перечитан результат передачи после ошибки записи operation_id={} state={}",
                attempt.beginOperationId(), result.state());
            return result;
        }
    }

    /** Повторный finish только читает сохранённое состояние, даже при заблокированном восстановлении. */
    public AuthorizationResult current(SealedAttempt attempt) {
        return videoSubmissionTransactions.current(attempt, null);
    }
}
