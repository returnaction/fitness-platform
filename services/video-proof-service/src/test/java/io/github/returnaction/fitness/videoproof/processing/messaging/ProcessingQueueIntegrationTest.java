package io.github.returnaction.fitness.videoproof.processing.messaging;

import static io.github.returnaction.fitness.videoproof.processing.messaging.ProcessingMessage.QUEUE;
import static io.github.returnaction.fitness.videoproof.processing.service.ProcessingFixtures.pendingJob;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import static org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive;

import io.github.returnaction.fitness.videoproof.playback.client.PlaybackAccessClient;
import io.github.returnaction.fitness.videoproof.preparation.client.ChallengeAccessClient;
import io.github.returnaction.fitness.videoproof.processing.scheduler.ProcessingScheduler;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingClaim;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingWorker;
import io.github.returnaction.fitness.videoproof.processing.storage.ProcessingCredentials;
import io.github.returnaction.fitness.videoproof.processing.workspace.ProcessingWorkspace;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/** Настоящие PostgreSQL и RabbitMQ с правами T001. Обработчик имитирует только следующий шаг T003. */
@Testcontainers
@ActiveProfiles("test")
@MockitoBean(types = {TaskScheduler.class, ChallengeAccessClient.class})
@Import(ProcessingQueueIntegrationTest.Worker.class)
@MockitoBean(types = PlaybackAccessClient.class)
@SpringBootTest
class ProcessingQueueIntegrationTest {
    private static final String PASSWORD = UUID.randomUUID().toString();

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    @Container
    static final GenericContainer<?> RABBIT = new GenericContainer<>("rabbitmq:4.2.5-alpine")
        .withEnv("RABBITMQ_DEFAULT_USER", "video-proof")
        .withEnv("RABBITMQ_DEFAULT_PASS", PASSWORD)
        .withCopyFileToContainer(MountableFile.forHostPath("../../local/video-processing/advanced.config"),
            "/etc/rabbitmq/advanced.config")
        .withExposedPorts(5672);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.liquibase.url", POSTGRES::getJdbcUrl);
        registry.add("spring.liquibase.user", POSTGRES::getUsername);
        registry.add("spring.liquibase.password", POSTGRES::getPassword);
        registry.add("spring.rabbitmq.host", RABBIT::getHost);
        registry.add("spring.rabbitmq.port", RABBIT::getFirstMappedPort);
        registry.add("spring.rabbitmq.password", () -> PASSWORD);
    }

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private RabbitTemplate rabbit;
    @Autowired
    private AmqpAdmin admin;
    @Autowired
    private ProcessingScheduler scheduler;
    @MockitoSpyBean
    private ProcessingPublisher publisher;
    @Autowired
    private SimpleMessageListenerContainer listener;
    @Autowired
    private Worker worker;
    @MockitoBean
    private ProcessingWorkspace workspace;
    @MockitoBean
    private ProcessingCredentials credentials;

    @BeforeEach
    void reset() {
        listener.stop();
        admin.purgeQueue(QUEUE, false);
        jdbc.execute("truncate table trusted_capture_devices cascade");
        worker.reset();
        when(credentials.available()).thenReturn(true);
        when(workspace.clean(any())).thenReturn(true);
        scheduler.recover();
        listener.stop();
    }

    @Test
    void pausesAfterTimeoutAndResumesWithoutExpiredJobs() throws Exception {
        UUID timedOut = pendingJob(jdbc);
        scheduler.dispatch();
        when(workspace.clean(any())).thenReturn(false);
        worker.finish.countDown();
        listener.start();
        await().atMost(Duration.ofSeconds(15)).until(() -> !listener.isRunning() && queueDepth().equals("0\t0"));
        UUID waiting = pendingJob(jdbc);
        scheduler.recover();
        scheduler.dispatch();
        assertThat(jdbc.queryForObject("""
            select state='PENDING' and attempt_count=0 and next_dispatch_at=created_at
              from video_processing_jobs where id=?
            """, Boolean.class, waiting)).isTrue();
        assertThat(listener.isRunning()).isFalse();
        assertThat(publisher.publish(waiting)).isTrue();
        assertThat(queueDepth()).isEqualTo("1\t0");
        when(workspace.clean(any())).thenReturn(true);
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            scheduler.recover();
            assertThat(worker.calls.get()).isEqualTo(2);
        });
        await().atMost(Duration.ofSeconds(15)).until(() -> queueDepth().equals("0\t0"));
        assertThat(jdbc.queryForObject("""
            select count(*) from video_processing_jobs where id in (?,?) and state='RETRY_WAIT' and attempt_count=1
            """, Integer.class, timedOut, waiting)).isEqualTo(2);
    }

    @Test
    void registersIndependentFixedDelaysAndFindsExpiredOwner(@Autowired ScheduledTaskHolder tasks) {
        assertDelay(tasks, "dispatch", 5);
        assertDelay(tasks, "recover", 30);
        UUID id = pendingJob(jdbc);
        jdbc.update("""
            update video_processing_jobs set state='RUNNING', attempt_count=2, next_dispatch_at=null, lease_until=now()
             where id=?
            """, id);
        scheduler.recover();
        assertThat(worker.expired.jobId()).isEqualTo(id);
        assertThat(worker.expired.attemptCount()).isEqualTo(2);
    }

    private void assertDelay(ScheduledTaskHolder tasks, String method, int seconds) {
        String name = ProcessingScheduler.class.getName() + "." + method;
        assertThat(tasks.getScheduledTasks()).filteredOn(task -> name.equals(task.toString()))
            .singleElement().satisfies(task -> {
                FixedDelayTask delay = (FixedDelayTask) task.getTask();
                assertThat(delay.getInitialDelayDuration()).isEqualTo(Duration.ZERO);
                assertThat(delay.getIntervalDuration()).isEqualTo(Duration.ofSeconds(seconds));
            });
    }

    @Test
    void republishesLostMessageOnlyWhenDue() {
        UUID id = pendingJob(jdbc);
        doAnswer(invocation -> {
            assertThat(isActualTransactionActive()).isFalse();
            assertWaiting(id);
            return invocation.callRealMethod();
        }).when(publisher).publish(id);
        scheduler.dispatch();
        Message first = rabbit.receive(QUEUE, 5000);
        assertThat(ProcessingMessage.read(first)).contains(id);
        assertThat(new String(first.getBody(), StandardCharsets.UTF_8)).isEqualTo("{\"jobId\":\"" + id + "\"}");
        scheduler.dispatch();
        assertThat(rabbit.receive(QUEUE)).isNull();
        assertWaiting(id);
        makeDue(id);
        scheduler.dispatch();
        assertThat(ProcessingMessage.read(rabbit.receive(QUEUE, 5000))).contains(id);
        assertWaiting(id);
    }

    @Test
    void detectsUnroutableMessageAndOverflowWithoutEvictingOldest() {
        assertThat(admin.deleteQueue(QUEUE)).isTrue();
        assertThat(publisher.publish(UUID.randomUUID())).isFalse();
        UUID first = UUID.randomUUID();
        assertThat(publisher.publish(first)).isTrue();
        for (int i = 1; i < 100; i++) {
            assertThat(publisher.publish(UUID.randomUUID())).isTrue();
        }
        assertThat(publisher.publish(UUID.randomUUID())).isFalse();
        assertThat(ProcessingMessage.read(rabbit.receive(QUEUE, 5000))).contains(first);
    }

    @Test
    void resumesAfterBrokerOutageWithoutSpendingAttempt() throws Exception {
        assertThat(RABBIT.execInContainer("rabbitmqctl", "stop_app").getExitCode()).isZero();
        UUID id = pendingJob(jdbc);
        try {
            scheduler.dispatch();
            assertWaiting(id);
        } finally {
            assertThat(RABBIT.execInContainer("rabbitmqctl", "start_app").getExitCode()).isZero();
        }
        makeDue(id);
        scheduler.dispatch();
        assertThat(ProcessingMessage.read(rabbit.receive(QUEUE, 5000))).contains(id);
        assertWaiting(id);
    }

    private void assertWaiting(UUID id) {
        assertThat(jdbc.queryForObject("""
            select state='PENDING' and attempt_count=0 and next_dispatch_at=updated_at+interval '60 seconds'
              from video_processing_jobs where id=?
            """, Boolean.class, id)).isTrue();
    }

    private void makeDue(UUID id) {
        jdbc.update("update video_processing_jobs set next_dispatch_at=now() where id=?", id);
    }

    @Test
    void redeliversAfterFailedDatabaseClaimWithoutAnotherPublication() {
        UUID id = pendingJob(jdbc);
        // nextval переживёт откат первой попытки UPDATE. Повторная доставка сможет захватить задачу.
        jdbc.execute("""
            create sequence claim_calls;
            create function reject_first_claim() returns trigger language plpgsql as $$
            begin
                if nextval('claim_calls') = 1 then raise exception 'test claim failure'; end if;
                return new;
            end $$;
            create trigger fail_first before update on video_processing_jobs
              for each row when (new.state = 'RUNNING') execute function reject_first_claim()
            """);
        try {
            scheduler.dispatch();
            worker.finish.countDown();
            listener.start();
            await().atMost(Duration.ofSeconds(25)).until(() -> "RETRY_WAIT".equals(jdbc.queryForObject(
                "select state from video_processing_jobs where id=?", String.class, id)));
            assertThat(jdbc.queryForObject("select last_value from claim_calls", Long.class)).isEqualTo(2);
            assertThat(worker.calls.get()).isOne();
        } finally {
            listener.stop();
            jdbc.execute("drop trigger fail_first on video_processing_jobs; drop function reject_first_claim(); "
                + "drop sequence claim_calls");
        }
    }

    @Test
    void holdsOneDeliveryUntilCommitAndSkipsEarlyDuplicate() throws Exception {
        UUID id = pendingJob(jdbc);
        assertThat(publisher.publish(UUID.randomUUID())).isTrue();
        scheduler.dispatch();
        assertThat(publisher.publish(id)).isTrue();
        listener.start();
        try {
            assertThat(worker.started.await(15, TimeUnit.SECONDS)).isTrue();
            assertThat(jdbc.queryForObject("select state from video_processing_jobs where id=?", String.class, id))
                .isEqualTo("RUNNING");
            assertThat(queueDepth()).isEqualTo("1\t1");
        } finally {
            worker.finish.countDown();
        }
        await().atMost(Duration.ofSeconds(15)).until(() -> queueDepth().equals("0\t0"));
        assertThat(worker.calls.get()).isOne();
        assertThat(jdbc.queryForObject("select state from video_processing_jobs where id=?", String.class, id))
            .isEqualTo("RETRY_WAIT");
    }

    private String queueDepth() throws Exception {
        return RABBIT.execInContainer("rabbitmqctl", "-q", "list_queues", "--no-table-headers",
            "messages_ready", "messages_unacknowledged").getStdout().strip();
    }

    @TestComponent
    @Primary
    @RequiredArgsConstructor
    static class Worker implements ProcessingWorker {
        private final JdbcTemplate jdbc;
        private CountDownLatch started;
        private CountDownLatch finish;
        private final AtomicInteger calls = new AtomicInteger();
        private ProcessingClaim expired;

        void reset() {
            started = new CountDownLatch(1);
            finish = new CountDownLatch(1);
            calls.set(0);
            expired = null;
        }

        @Override
        public void process(ProcessingClaim claim) {
            assertThat(isActualTransactionActive()).isFalse();
            calls.incrementAndGet();
            started.countDown();
            try {
                assertThat(finish.await(30, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            }
            jdbc.update("""
                update video_processing_jobs set state='RETRY_WAIT', lease_until=null, last_error_code='TIMEOUT',
                       next_attempt_at=now()+interval '1 minute', next_dispatch_at=now()+interval '1 minute'
                 where id=? and state='RUNNING' and attempt_count=?
                """, claim.jobId(), claim.attemptCount());
        }

        @Override
        public void recover(ProcessingClaim claim) {
            assertThat(isActualTransactionActive()).isFalse();
            expired = claim;
        }
    }
}
