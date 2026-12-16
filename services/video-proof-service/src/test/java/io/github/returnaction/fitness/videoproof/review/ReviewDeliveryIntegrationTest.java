package io.github.returnaction.fitness.videoproof.review;

import static io.github.returnaction.fitness.contracts.video.review.events.v1.DeliveryStatus.ACCEPTED;
import static io.github.returnaction.fitness.contracts.video.review.events.v1.DeliveryStatus.RETRY;
import static io.github.returnaction.fitness.videoproof.processing.service.ProcessingFixtures.pendingJob;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive;

import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliverBatchRequest;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliverBatchResponse;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliveryResult;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliveryStatus;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ReviewEvent;
import io.github.returnaction.fitness.contracts.video.review.events.v1.UploadFailureCode;
import io.github.returnaction.fitness.videoproof.playback.client.PlaybackAccessClient;
import io.github.returnaction.fitness.videoproof.preparation.client.ChallengeAccessClient;
import io.github.returnaction.fitness.videoproof.processing.service.PlaybackAsset;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingJobTransactions;
import io.github.returnaction.fitness.videoproof.review.configuration.ReviewDeliveryProperties;
import io.github.returnaction.fitness.videoproof.review.scheduler.ReviewDeliveryJob;
import io.grpc.Status;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Проверяет выборку и запись PostgreSQL до и после сетевого вызова на границе клиента Challenge. */
@Testcontainers
@ActiveProfiles("test")
@MockitoBean(types = TaskScheduler.class)
@MockitoBean(types = PlaybackAccessClient.class)
@SpringBootTest(properties = "video-proof.challenge.review-delivery.batch-size=3")
class ReviewDeliveryIntegrationTest {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.liquibase.url", POSTGRES::getJdbcUrl);
        registry.add("spring.liquibase.user", POSTGRES::getUsername);
        registry.add("spring.liquibase.password", POSTGRES::getPassword);
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private ProcessingJobTransactions processingJobTransactions;
    @Autowired private ReviewDeliveryJob reviewDeliveryJob;
    @MockitoBean private ChallengeAccessClient challengeAccessClient;

    @BeforeEach
    void clear() {
        jdbc.execute("truncate table trusted_capture_devices, video_proof_outbox cascade");
    }

    @Test
    void delaysRetryButContinuesAfterPartialAcknowledgement(@Autowired ScheduledTaskHolder tasks) {
        String method = ReviewDeliveryJob.class.getName() + ".deliver";
        assertThat(tasks.getScheduledTasks()).filteredOn(task -> method.equals(task.toString()))
            .singleElement().satisfies(task -> {
                FixedDelayTask delay = (FixedDelayTask) task.getTask();
                assertThat(delay.getInitialDelayDuration()).isEqualTo(Duration.ZERO);
                assertThat(delay.getIntervalDuration()).isEqualTo(Duration.ofSeconds(5));
            });
        for (int i = 0; i < 4; i++) {
            UUID job = pendingJob(jdbc);
            PlaybackAsset asset = new PlaybackAsset("private-key", "private-version", 1000, "ab".repeat(32), 3000);
            processingJobTransactions.succeed(processingJobTransactions.claim(job).orElseThrow(), asset);
        }
        // У всех событий одинаковое время, поэтому курсор обязан учитывать и event_id.
        jdbc.update("update video_proof_outbox set created_at = now()");
        List<List<ReviewEvent>> sent = new ArrayList<>();
        when(challengeAccessClient.deliverBatch(any())).thenAnswer(call -> {
            assertThat(isActualTransactionActive()).isFalse();
            List<ReviewEvent> events = call.<DeliverBatchRequest>getArgument(0).getEventsList();
            sent.add(events);
            return switch (sent.size()) {
                case 1 -> throw Status.DEADLINE_EXCEEDED.asRuntimeException();
                case 2 -> DeliverBatchResponse.newBuilder()
                    .addResults(result(events.get(1), ACCEPTED))
                    .addResults(result(events.getFirst(), RETRY))
                    .build();
                case 3 -> DeliverBatchResponse.newBuilder()
                    .addResults(result(events.getFirst(), ACCEPTED))
                    .addResults(result(sent.getFirst().getFirst(), ACCEPTED))
                    .build();
                default -> DeliverBatchResponse.newBuilder()
                    .addAllResults(events.stream().map(event -> result(event, ACCEPTED)).toList())
                    .build();
            };
        });
        reviewDeliveryJob.deliver();
        assertThat(sent).hasSize(1);
        assertThat(pending()).isEqualTo(4);
        reviewDeliveryJob.deliver();
        assertThat(sent).hasSize(3);
        List<ReviewEvent> original = sent.getFirst();
        assertThat(original).hasSize(3);
        assertThat(sent.get(1)).isEqualTo(original);
        assertThat(sent.get(2)).hasSize(1).doesNotContainAnyElementsOf(original);
        assertThat(pending()).isEqualTo(2);
        reviewDeliveryJob.deliver();
        reviewDeliveryJob.deliver();
        assertThat(sent).hasSize(4);
        assertThat(sent.get(3)).containsExactly(original.getFirst(), original.getLast());
        assertThat(pending()).isZero();
        assertThat(original).allSatisfy(event -> {
            assertThat(event.getProducer()).isEqualTo("video-proof");
            assertThat(event.getEventType()).isEqualTo("video.ready");
            assertThat(event.getSchemaVersion()).isOne();
            assertThat(event.getData().getVideoReady().getAssetGeneration()).isOne();
            assertThat(event.getCorrelationId()).isEqualTo(event.getData().getVideoReady().getSubmissionId());
            assertThat(event.hasOccurredAt()).isTrue();
        });
    }

    @Test
    void sendsConfirmedFailureAndRequiresUnambiguousAcknowledgement() {
        jdbc.execute("""
            insert into video_proof_outbox (event_id, event_type, schema_version, aggregate_id, payload, created_at)
            select gen_random_uuid(), 'video.upload_failed', 1, id,
                   jsonb_build_object('submissionId', id, 'authorizationId', gen_random_uuid(),
                       'taskId', gen_random_uuid(), 'failureCode', 'UPLOAD_DEADLINE_PASSED'), now()
              from (select gen_random_uuid() id) s
            """);
        when(challengeAccessClient.deliverBatch(any())).thenAnswer(call -> {
            ReviewEvent event = call.<DeliverBatchRequest>getArgument(0).getEvents(0);
            assertThat(event.getEventType()).isEqualTo("video.upload_failed");
            assertThat(event.getCorrelationId()).isEqualTo(event.getData().getVideoUploadFailed().getSubmissionId());
            assertThat(event.getData().getVideoUploadFailed().getFailureCode())
                .isEqualTo(UploadFailureCode.UPLOAD_DEADLINE_PASSED);
            return DeliverBatchResponse.newBuilder()
                .addResults(result(event, ACCEPTED))
                .addResults(result(event, RETRY))
                .build();
        });
        reviewDeliveryJob.deliver();
        assertThat(pending()).isOne();
    }

    private int pending() {
        return jdbc.queryForObject("select count(*) from video_proof_outbox where published_at is null", Integer.class);
    }

    private static DeliveryResult result(ReviewEvent event, DeliveryStatus status) {
        return DeliveryResult.newBuilder().setEventId(event.getEventId()).setStatus(status).build();
    }

    @EnableConfigurationProperties(ReviewDeliveryProperties.class)
    static class Settings {}

    @ParameterizedTest
    @ValueSource(strings = {"fixed-delay=0s", "batch-size=0", "batch-size=1001"})
    void rejectsInvalidSettings(String invalid) {
        new ApplicationContextRunner().withUserConfiguration(Settings.class).withPropertyValues(
                "video-proof.challenge.review-delivery.fixed-delay=5s",
                "video-proof.challenge.review-delivery.batch-size=20",
                "video-proof.challenge.review-delivery." + invalid)
            .run(started -> assertThat(started.getStartupFailure()).hasRootCauseInstanceOf(BindValidationException.class));
    }
}
