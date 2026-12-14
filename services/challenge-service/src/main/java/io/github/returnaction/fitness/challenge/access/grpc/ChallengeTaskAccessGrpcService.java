package io.github.returnaction.fitness.challenge.access.grpc;

import com.google.protobuf.Timestamp;
import io.github.returnaction.fitness.challenge.access.dto.TaskAccessDecision;
import io.github.returnaction.fitness.challenge.access.service.ChallengeTaskAccessService;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ChallengeTaskAccessServiceGrpc;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.CheckTaskAccessRequest;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.CheckTaskAccessResponse;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.TaskAccessDecision.ALLOWED;
import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.TaskAccessDecision.DEADLINE_PASSED;
import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.TaskAccessDecision.UNAVAILABLE;

/** Принимает от Video Proof запросы на проверку доступа к заданию. */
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
            userId = parseUuid(request.getUserId());
            taskId = parseUuid(request.getTaskId());
        } catch (IllegalArgumentException exception) {
            responseObserver.onError(Status.INVALID_ARGUMENT.asRuntimeException());
            return;
        }

        Optional<TaskAccessDecision> decision;
        try {
            decision = challengeTaskAccessService.checkTaskAccess(userId, taskId);
        } catch (RuntimeException exception) {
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

    /** Отклоняет в том числе сокращённые записи, которые принимает UUID.fromString. */
    private UUID parseUuid(String value) {
        UUID uuid = UUID.fromString(value);
        if (!uuid.toString().equalsIgnoreCase(value)) {
            throw new IllegalArgumentException("Invalid UUID");
        }
        return uuid;
    }

    /** Время решения обязательно при любом успешном RPC. */
    private CheckTaskAccessResponse toResponse(TaskAccessDecision decision) {
        CheckTaskAccessResponse.Builder response = CheckTaskAccessResponse.newBuilder()
            .setServerTime(timestamp(decision.serverTime()));
        switch (decision.outcome()) {
            case ALLOWED -> response.setDecision(ALLOWED)
                .setDeadlineAt(timestamp(decision.deadlineAt()))
                .setChallengeId(decision.challengeId().toString());
            case UNAVAILABLE -> response.setDecision(UNAVAILABLE);
            case DEADLINE_PASSED -> response.setDecision(DEADLINE_PASSED);
        }
        return response.build();
    }

    /** Сохраняет наносекунды серверного времени и срока. */
    private Timestamp timestamp(Instant instant) {
        return Timestamp.newBuilder().setSeconds(instant.getEpochSecond()).setNanos(instant.getNano()).build();
    }
}
