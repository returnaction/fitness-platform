package io.github.returnaction.fitness.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.google.protobuf.Descriptors.Descriptor;
import com.google.protobuf.Descriptors.FieldDescriptor;
import com.google.protobuf.Timestamp;
import io.github.returnaction.fitness.contracts.accounts.profile.creation.v1.ProfileCreationServiceGrpc;
import io.github.returnaction.fitness.contracts.accounts.profile.creation.v1.CreateProfileIfAbsentRequest;
import io.github.returnaction.fitness.contracts.challenge.review.admission.v1.ChallengeReviewAdmissionGrpc;
import io.github.returnaction.fitness.contracts.challenge.review.admission.v1.CheckReviewAdmissionRequest;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadRequest;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadResponse;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ChallengeTaskAccessServiceGrpc;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.CheckTaskAccessRequest;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.CheckTaskAccessResponse;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ProofTaskSnapshot;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ProofTaskTarget;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ProofUploadAuthorization;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.TaskAccessDecision;
import io.github.returnaction.fitness.contracts.coins.wallet.creation.v1.WalletCreationServiceGrpc;
import io.github.returnaction.fitness.contracts.coins.wallet.creation.v1.CreateWalletIfAbsentRequest;
import io.github.returnaction.fitness.contracts.identity.session.v1.IdentitySessionServiceGrpc;
import io.github.returnaction.fitness.contracts.moderation.playback.access.v1.ModerationPlaybackAccessGrpc;
import io.github.returnaction.fitness.contracts.moderation.playback.access.v1.PlaybackDenialCode;
import io.github.returnaction.fitness.contracts.video.proof.analysis.v1.CountPushUpsResponse;
import io.github.returnaction.fitness.contracts.video.proof.analysis.v1.VideoProofAnalysisGrpc;
import io.github.returnaction.fitness.contracts.video.review.events.v1.VideoReviewEventsGrpc;
import org.junit.jupiter.api.Test;

/**
 * Проверяет, что исходные .proto создают ожидаемые Java message и gRPC service
 * stubs.
 */
class GrpcContractsGenerationTest {

    @Test
    void generatesTaskAccessDecisionWithOptionalChallenge() {
        assertEquals("fitness.challenge.task.access.v1.ChallengeTaskAccessService/CheckTaskAccess",
                ChallengeTaskAccessServiceGrpc.getCheckTaskAccessMethod().getFullMethodName());
        assertFields(CheckTaskAccessRequest.getDescriptor(), "user_id:STRING", "task_id:STRING");
        assertFields(CheckTaskAccessResponse.getDescriptor(),
                "decision:TaskAccessDecision", "server_time:google.protobuf.Timestamp",
                "deadline_at:google.protobuf.Timestamp", "challenge_id:STRING");
        CheckTaskAccessResponse denied = CheckTaskAccessResponse.newBuilder()
                .setDecision(TaskAccessDecision.UNAVAILABLE)
                .setServerTime(Timestamp.newBuilder().setSeconds(1_797_177_600L))
                .build();
        assertFalse(denied.hasDeadlineAt());
        assertFalse(denied.hasChallengeId());
        assertEquals(2, denied.getDecisionValue());
    }

    @Test
    void generatesProofUploadWithVersionedTaskSnapshot() {
        assertEquals("fitness.challenge.task.access.v1.ChallengeTaskAccessService/BeginProofUpload",
                ChallengeTaskAccessServiceGrpc.getBeginProofUploadMethod().getFullMethodName());
        assertFields(BeginProofUploadRequest.getDescriptor(),
                "operation_id:STRING", "submission_id:STRING", "task_id:STRING", "user_id:STRING");
        assertFields(BeginProofUploadResponse.getDescriptor(),
                "operation_id:STRING", "outcome:BeginProofUploadOutcome", "authorization:ProofUploadAuthorization");
        assertFields(ProofUploadAuthorization.getDescriptor(),
                "authorization_id:STRING", "submission_id:STRING", "challenge_id:STRING",
                "participant_id:STRING", "task_id:STRING", "upload_started_at:google.protobuf.Timestamp",
                "task_deadline_at:google.protobuf.Timestamp", "upload_deadline_at:google.protobuf.Timestamp",
                "task_snapshot_version:INT32", "task_snapshot:ProofTaskSnapshot");
        assertFields(ProofTaskSnapshot.getDescriptor(),
                "day_number:INT32", "exercise_id:INT32", "variation_id:INT32", "exercise_name:STRING",
                "variation_name:STRING", "description:STRING", "instructions:STRING", "target:ProofTaskTarget");
        assertFields(ProofTaskTarget.getDescriptor(), "metric:STRING", "value:INT64", "unit:STRING");
        assertEquals(BeginProofUploadOutcome.TASK_DEADLINE_PASSED, BeginProofUploadOutcome.forNumber(4));
    }

    /** Позиции в списке соответствуют номерам полей v1 начиная с единицы. */
    private static void assertFields(Descriptor message, String... expected) {
        for (int index = 0; index < expected.length; index++) {
            int number = index + 1;
            FieldDescriptor field = message.findFieldByNumber(number);
            String location = message.getName() + " #" + number;
            assertNotNull(field, location);
            assertFalse(field.isRepeated(), location);
            String type = switch (field.getType()) {
                case ENUM -> field.getEnumType().getName();
                case MESSAGE -> field.getMessageType().getFullName()
                        .replace(message.getFile().getPackage() + ".", "");
                default -> field.getType().name();
            };
            assertEquals(expected[index], field.getName() + ":" + type, location);
        }
    }

    @Test
    void generatesVideoReviewContracts() {
        assertEquals("fitness.video.review.events.v1.VideoReviewEvents/DeliverBatch",
                VideoReviewEventsGrpc.getDeliverBatchMethod().getFullMethodName());
        assertEquals("fitness.challenge.review.admission.v1.ChallengeReviewAdmission/CheckReviewAdmission",
                ChallengeReviewAdmissionGrpc.getCheckReviewAdmissionMethod().getFullMethodName());
        assertEquals("fitness.video.proof.analysis.v1.VideoProofAnalysis/CountPushUps",
                VideoProofAnalysisGrpc.getCountPushUpsMethod().getFullMethodName());
        assertEquals("fitness.moderation.playback.access.v1.ModerationPlaybackAccess/CheckPlaybackAccess",
                ModerationPlaybackAccessGrpc.getCheckPlaybackAccessMethod().getFullMethodName());

        assertFields(CountPushUpsResponse.getDescriptor(),
                "ok:PushUpEstimate", "no_estimate:google.protobuf.Empty", "disabled:google.protobuf.Empty",
                "not_recognized_version:STRING");
        assertEquals(4, CountPushUpsResponse.getDescriptor().getOneofs().getFirst().getFieldCount());
        assertFields(CheckReviewAdmissionRequest.getDescriptor(),
                "request_id:STRING", "admission_id:STRING", "admission_version:INT64",
                "submission_id:STRING", "task_id:STRING");
        assertEquals(PlaybackDenialCode.ADMISSION_INACTIVE, PlaybackDenialCode.forNumber(3));
    }

    @Test
    void generatesIdentitySessionContract() {
        assertEquals("fitness.identity.session.v1.IdentitySessionService/CheckSession",
                IdentitySessionServiceGrpc.getCheckSessionMethod().getFullMethodName());
    }

    @Test
    void generatesProfileCreationContract() {
        CreateProfileIfAbsentRequest request = CreateProfileIfAbsentRequest.newBuilder()
                .setRequestId("00000000-0000-4000-8000-000000000001")
                .setRegistrationOperationId("00000000-0000-4000-8000-000000000002")
                .setUserId("00000000-0000-4000-8000-000000000003")
                .build();

        assertEquals("00000000-0000-4000-8000-000000000003", request.getUserId());
        assertEquals("fitness.accounts.profile.creation.v1.ProfileCreationService/CreateProfileIfAbsent",
                ProfileCreationServiceGrpc.getCreateProfileIfAbsentMethod().getFullMethodName());
    }

    @Test
    void generatesWalletCreationContract() {
        CreateWalletIfAbsentRequest request = CreateWalletIfAbsentRequest.newBuilder()
                .setRequestId("00000000-0000-4000-8000-000000000001")
                .setRegistrationOperationId("00000000-0000-4000-8000-000000000002")
                .setUserId("00000000-0000-4000-8000-000000000003")
                .build();

        assertEquals("00000000-0000-4000-8000-000000000003", request.getUserId());
        assertEquals("fitness.coins.wallet.creation.v1.WalletCreationService/CreateWalletIfAbsent",
                WalletCreationServiceGrpc.getCreateWalletIfAbsentMethod().getFullMethodName());
    }
}
