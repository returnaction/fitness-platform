package io.github.returnaction.fitness.challenge.access.grpc;

import com.google.protobuf.Timestamp;
import io.github.returnaction.fitness.challenge.access.service.ChallengeTaskAccessService;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeParticipantStatus;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStatus;
import io.github.returnaction.fitness.challenge.program.snapshot.TaskSnapshotReader;
import io.github.returnaction.fitness.challenge.progress.repository.TaskProgressRepository;
import io.github.returnaction.fitness.challenge.progress.repository.projection.UploadProgress;
import io.github.returnaction.fitness.challenge.proof.entity.ChallengeProofAuthorizationEntity;
import io.github.returnaction.fitness.challenge.proof.mapper.ProofAuthorizationMapper;
import io.github.returnaction.fitness.challenge.proof.repository.ChallengeProofAuthorizationRepository;
import io.github.returnaction.fitness.challenge.proof.repository.projection.ProofTaskContext;
import io.github.returnaction.fitness.challenge.proof.service.ProofAuthorizationService;
import io.github.returnaction.fitness.challenge.proof.service.ProofAuthorizationTransactions;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadRequest;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadResponse;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ProofTaskSnapshot;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ProofTaskTarget;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ProofUploadAuthorization;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.SimpleTransactionStatus;
import tools.jackson.databind.json.JsonMapper;

import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome.AUTHORIZED;
import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome.OPERATION_ID_CONFLICT;
import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome.TASK_DEADLINE_PASSED;
import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome.TASK_NOT_FOUND;
import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome.TASK_UNAVAILABLE;
import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome.UPLOAD_ALREADY_STARTED;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/** Проверяет весь путь от строковых UUID до ответа gRPC с подменой хранилища и часов. */
@ExtendWith(MockitoExtension.class)
@SpringJUnitConfig
class BeginProofUploadGrpcTest {

    @TestConfiguration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @Import({ProofAuthorizationTransactions.class, ProofAuthorizationService.class, ChallengeTaskAccessGrpcService.class})
    static class Config {
        @Bean
        ProofAuthorizationMapper proofAuthorizationMapper() {
            return new ProofAuthorizationMapper(new TaskSnapshotReader(JsonMapper.builder().build()));
        }
    }

    private static final Instant OPENS = Instant.parse("2026-12-11T18:30:00Z");
    private static final Instant DEADLINE = Instant.parse("2026-12-11T19:05:00Z");

    private final UUID userId = UUID.randomUUID();
    private final UUID participantId = UUID.randomUUID();
    private final UUID challengeId = UUID.randomUUID();
    private final UUID taskId = UUID.randomUUID();
    private final UUID operationId = UUID.randomUUID();
    private final UUID submissionId = UUID.randomUUID();
    private final UUID authorizationId = UUID.randomUUID();
    private final BeginProofUploadRequest request = BeginProofUploadRequest.newBuilder()
        .setOperationId(operationId.toString().toUpperCase(java.util.Locale.ROOT))
        .setSubmissionId(submissionId.toString()).setTaskId(taskId.toString()).setUserId(userId.toString()).build();

    @MockitoBean Clock clock;
    @MockitoBean ChallengeTaskAccessService challengeTaskAccessService;
    @MockitoBean ChallengeProofAuthorizationRepository challengeProofAuthorizationRepo;
    @MockitoBean TaskProgressRepository taskProgressRepo;
    @MockitoBean PlatformTransactionManager platformTransactionManager;
    @Mock ProofTaskContext task;
    @Mock StreamObserver<BeginProofUploadResponse> observer;
    @Mock UploadProgress uploadProgress;
    @Autowired ChallengeTaskAccessGrpcService grpc;
    @Autowired ProofAuthorizationTransactions transactions;

    @Test
    void recoveryWithoutMatchingAuthorizationCannotIssueAnotherOne() {
        context();
        assertThatThrownBy(() -> transactions.recover(operationId, submissionId, taskId, userId))
            .isInstanceOf(IllegalStateException.class);
        verify(challengeProofAuthorizationRepo, never()).save(any());
        verifyNoInteractions(clock);
        verify(platformTransactionManager).rollback(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "invalid"})
    void rejectsEachInvalidIdBeforeOpeningTransaction(String value) {
        for (BeginProofUploadRequest invalid : List.of(
            request.toBuilder().setOperationId(value).build(),
            request.toBuilder().setSubmissionId(value).build(),
            request.toBuilder().setTaskId(value).build(),
            request.toBuilder().setUserId(value).build())) {
            grpc.beginProofUpload(invalid, observer);
        }
        verify(observer, org.mockito.Mockito.times(4)).onError(
            argThat(error -> Status.fromThrowable(error).getCode() == Status.Code.INVALID_ARGUMENT));
        verifyNoMoreInteractions(observer);
        verifyNoInteractions(platformTransactionManager, challengeProofAuthorizationRepo, clock);
    }

    @Test
    void absentParticipationIsABusinessOutcome() {
        when(platformTransactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        assertDenied(TASK_NOT_FOUND);
        verify(challengeProofAuthorizationRepo).lockTask(userId, taskId);
        verifyNoMoreInteractions(challengeProofAuthorizationRepo);
    }

    @Test
    void repositoryFailureIsNotAnInvalidArgument() {
        when(platformTransactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(challengeProofAuthorizationRepo.lockTask(userId, taskId)).thenThrow(new IllegalArgumentException());
        assertInternal();
        verify(platformTransactionManager).rollback(any());
    }

    @ParameterizedTest
    @EnumSource(ChallengeParticipantStatus.class)
    void checksEveryParticipantStatusAtOpening(ChallengeParticipantStatus status) {
        openDay(OPENS, ChallengeStatus.ACTIVE, status);
        switch (status) {
            case ACTIVE, AWAITING_DECISION -> assertAuthorized(OPENS);
            case JOINED, ELIMINATED, WINNER, COMPLETED -> assertDenied(TASK_UNAVAILABLE);
        }
    }

    @ParameterizedTest
    @EnumSource(value = ChallengeStatus.class, mode = EnumSource.Mode.EXCLUDE, names = "ACTIVE")
    void requiresActiveChallenge(ChallengeStatus status) {
        openDay(OPENS, status, ChallengeParticipantStatus.ACTIVE);
        assertDenied(TASK_UNAVAILABLE);
    }

    @Test
    void unscheduledDayIsUnavailable() {
        context();
        when(clock.instant()).thenReturn(OPENS);
        assertDenied(TASK_UNAVAILABLE);
    }

    @Test
    void futureDayIsUnavailable() {
        scheduledDay(OPENS.minusNanos(1));
        assertDenied(TASK_UNAVAILABLE);
    }

    @Test
    void lastNanosecondBeforeDeadlineIsTruncatedDown() {
        openDay(DEADLINE.minusNanos(1), ChallengeStatus.ACTIVE, ChallengeParticipantStatus.ACTIVE);
        assertAuthorized(DEADLINE.minusNanos(1000));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 2})
    void deadlineTakesPrecedenceOverStatus(int secondsLate) {
        scheduledDay(DEADLINE.plusSeconds(secondsLate));
        assertDenied(TASK_DEADLINE_PASSED);
        verify(task, never()).getParticipantStatus();
    }

    @Test
    void otherTransferForSameParticipantAndTask() {
        context();
        existing(UUID.randomUUID(), UUID.randomUUID());
        assertDenied(UPLOAD_ALREADY_STARTED);
        verifyNoInteractions(clock);
    }

    @Test
    void sameOperationWithChangedSubmissionConflicts() {
        context();
        existing(operationId, UUID.randomUUID());
        assertDenied(OPERATION_ID_CONFLICT);
        verifyNoInteractions(clock);
    }

    @Test
    void unreadableTargetRollsBackWithoutSendingAuthorization() {
        openDay(OPENS, ChallengeStatus.ACTIVE, ChallengeParticipantStatus.ACTIVE);
        prepareInsert();
        when(task.getTargetSnapshot()).thenReturn("[]");
        assertInternal();
        verify(platformTransactionManager).rollback(any());
        verify(platformTransactionManager, never()).commit(any());
    }

    @Test
    void commitFailureNeverSendsAuthorization() {
        openDay(OPENS, ChallengeStatus.ACTIVE, ChallengeParticipantStatus.ACTIVE);
        prepareInsert();
        when(task.getDayNumber()).thenReturn((short) 2);
        doThrow(new IllegalStateException()).when(platformTransactionManager).commit(any());
        assertInternal();
    }

    private void context() {
        when(platformTransactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(challengeProofAuthorizationRepo.lockTask(userId, taskId)).thenReturn(Optional.of(task));
        when(task.getParticipantId()).thenReturn(participantId);
        when(task.getTaskId()).thenReturn(taskId);
    }

    private void existing(UUID operation, UUID submission) {
        when(challengeProofAuthorizationRepo.findMatches(operationId, submissionId, participantId, taskId))
            .thenReturn(List.of(new ChallengeProofAuthorizationEntity(
                operation, submission, participantId, taskId, OPENS, DEADLINE)));
    }

    private void scheduledDay(Instant now) {
        context();
        when(clock.instant()).thenReturn(now);
        when(task.getOpensAt()).thenReturn(OPENS);
        when(task.getDeadlineAt()).thenReturn(DEADLINE);
    }

    private void openDay(Instant now, ChallengeStatus challenge, ChallengeParticipantStatus participant) {
        scheduledDay(now);
        when(taskProgressRepo.lockForUpload(participantId, taskId)).thenReturn(uploadProgress);
        if (challenge == ChallengeStatus.ACTIVE && (participant == ChallengeParticipantStatus.ACTIVE
            || participant == ChallengeParticipantStatus.AWAITING_DECISION)) {
            when(uploadProgress.getStatus()).thenReturn("NOT_STARTED");
        }
        when(task.getChallengeStatus()).thenReturn(challenge);
        when(task.getParticipantStatus()).thenReturn(participant);
    }

    /** Имитирует назначение UUID при persist, остальные поля формирует настоящий сервис. */
    private void prepareInsert() {
        when(task.getChallengeId()).thenReturn(challengeId);
        when(task.getExerciseSnapshot()).thenReturn("""
            {"schemaVersion":3,"exerciseId":2,"variationId":4,"exerciseName":"Push-ups",
             "variationName":"Narrow Grip","description":"Description","instructions":"Instructions",
             "target":{"metric":"REPETITIONS","value":2,"unit":"REP"}}
            """);
        when(task.getTargetSnapshot()).thenReturn("""
            {"metric":"REPETITIONS","value":15,"unit":"REP"}
            """);
        when(challengeProofAuthorizationRepo.save(any())).thenAnswer(call -> {
            ChallengeProofAuthorizationEntity entity = call.getArgument(0);
            ReflectionTestUtils.setField(entity, "id", authorizationId);
            return entity;
        });
    }

    /** Сравнивает все поля, в том числе цель из отдельного снимка и срок от конца дня. */
    private void assertAuthorized(Instant startedAt) {
        prepareInsert();
        when(task.getDayNumber()).thenReturn((short) 2);
        grpc.beginProofUpload(request, observer);
        BeginProofUploadResponse expected = BeginProofUploadResponse.newBuilder()
            .setOperationId(request.getOperationId()).setOutcome(AUTHORIZED)
            .setAuthorization(ProofUploadAuthorization.newBuilder()
                .setAuthorizationId(authorizationId.toString()).setSubmissionId(submissionId.toString())
                .setParticipantId(participantId.toString()).setTaskId(taskId.toString())
                .setChallengeId(challengeId.toString()).setUploadStartedAt(timestamp(startedAt))
                .setTaskDeadlineAt(timestamp(DEADLINE)).setUploadDeadlineAt(timestamp(DEADLINE.plusSeconds(3600)))
                .setTaskSnapshotVersion(1)
                .setTaskSnapshot(ProofTaskSnapshot.newBuilder().setDayNumber(2)
                    .setExerciseId(2).setVariationId(4).setExerciseName("Push-ups").setVariationName("Narrow Grip")
                    .setDescription("Description").setInstructions("Instructions")
                    .setTarget(ProofTaskTarget.newBuilder().setMetric("REPETITIONS").setValue(15).setUnit("REP"))))
            .build();
        InOrder order = inOrder(challengeProofAuthorizationRepo, taskProgressRepo, clock, platformTransactionManager, observer);
        order.verify(challengeProofAuthorizationRepo).findMatches(operationId, submissionId, participantId, taskId);
        order.verify(taskProgressRepo).lockForUpload(participantId, taskId);
        order.verify(clock).instant();
        order.verify(taskProgressRepo).startUpload(participantId, taskId);
        order.verify(challengeProofAuthorizationRepo).save(any());
        order.verify(platformTransactionManager).commit(any());
        order.verify(observer).onNext(expected);
        order.verify(observer).onCompleted();
        verifyNoMoreInteractions(observer, clock);
        verifyNoInteractions(challengeTaskAccessService);
    }

    private Timestamp timestamp(Instant value) {
        return Timestamp.newBuilder().setSeconds(value.getEpochSecond()).setNanos(value.getNano()).build();
    }

    /** Проверяет отсутствие блока разрешения при любом бизнес-отказе. */
    private void assertDenied(BeginProofUploadOutcome outcome) {
        grpc.beginProofUpload(request, observer);
        verify(observer).onNext(BeginProofUploadResponse.newBuilder()
            .setOperationId(request.getOperationId()).setOutcome(outcome).build());
        verify(observer).onCompleted();
        verifyNoMoreInteractions(observer);
        verify(challengeProofAuthorizationRepo, never()).save(any());
    }

    private void assertInternal() {
        grpc.beginProofUpload(request, observer);
        verify(observer).onError(argThat(error -> Status.fromThrowable(error).getCode() == Status.Code.INTERNAL));
        verifyNoMoreInteractions(observer);
    }
}
