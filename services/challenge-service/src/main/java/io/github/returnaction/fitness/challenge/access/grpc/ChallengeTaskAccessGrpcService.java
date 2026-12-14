package io.github.returnaction.fitness.challenge.access.grpc;

import com.google.protobuf.Timestamp;
import io.github.returnaction.fitness.challenge.access.dto.TaskAccessResult;
import io.github.returnaction.fitness.challenge.access.service.ChallengeTaskAccessService;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ChallengeTaskAccessServiceGrpc;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.CheckTaskAccessRequest;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.CheckTaskAccessResponse;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.TaskAccessDecision;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** Принимает от Video Proof запросы на проверку доступа к заданию. */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChallengeTaskAccessGrpcService extends
    ChallengeTaskAccessServiceGrpc.ChallengeTaskAccessServiceImplBase {

    private final ChallengeTaskAccessService challengeTaskAccessService;

    /** Возвращает решение участнику. Существование чужого задания не раскрывается. */
    @Override
    public void checkTaskAccess(CheckTaskAccessRequest request,
                                StreamObserver<CheckTaskAccessResponse> responseObserver) {
        UUID userId;
        UUID taskId;
        try {
            userId = UUID.fromString(request.getUserId());
            taskId = UUID.fromString(request.getTaskId());
        } catch (IllegalArgumentException exception) {
            responseObserver.onError(Status.INVALID_ARGUMENT.asRuntimeException());
            return;
        }

        Optional<TaskAccessResult> decision;
        try {
            decision = challengeTaskAccessService.checkTaskAccess(userId, taskId);
        } catch (RuntimeException exception) {
            Throwable cause = exception.getCause();
            log.error("CheckTaskAccess failed, error_type={}, cause_type={}",
                exception.getClass().getName(), cause == null ? "none" : cause.getClass().getName());
            responseObserver.onError(Status.INTERNAL.withCause(exception).asRuntimeException());
            return;
        }

        if (decision.isEmpty()) {
            responseObserver.onError(Status.NOT_FOUND.asRuntimeException());
            return;
        }
        responseObserver.onNext(toResponse(decision.get()));
        responseObserver.onCompleted();
    }

    /** Время решения обязательно при любом успешном RPC. */
    private CheckTaskAccessResponse toResponse(TaskAccessResult decision) {
        CheckTaskAccessResponse.Builder response = CheckTaskAccessResponse.newBuilder()
            .setServerTime(timestamp(decision.serverTime()));
        switch (decision.outcome()) {
            case ALLOWED -> response.setDecision(TaskAccessDecision.ALLOWED)
                .setDeadlineAt(timestamp(decision.deadlineAt()))
                .setChallengeId(decision.challengeId().toString());
            case UNAVAILABLE -> response.setDecision(TaskAccessDecision.UNAVAILABLE);
            case DEADLINE_PASSED -> response.setDecision(TaskAccessDecision.DEADLINE_PASSED);
        }
        return response.build();
    }

    /** Сохраняет наносекунды серверного времени и срока. */
    private Timestamp timestamp(Instant instant) {
        return Timestamp.newBuilder().setSeconds(instant.getEpochSecond()).setNanos(instant.getNano()).build();
    }
}
