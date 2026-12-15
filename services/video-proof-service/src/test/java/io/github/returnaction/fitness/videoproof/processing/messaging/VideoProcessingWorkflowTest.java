package io.github.returnaction.fitness.videoproof.processing.messaging;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.rabbitmq.client.Channel;
import io.github.returnaction.fitness.videoproof.processing.configuration.ProcessingProperties;
import io.github.returnaction.fitness.videoproof.processing.service.PlaybackAsset;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingClaim;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingError;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingFailure;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingJobTransactions;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingSource;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingSourceReader;
import io.github.returnaction.fitness.videoproof.processing.service.VideoProcessingWorker;
import io.github.returnaction.fitness.videoproof.processing.storage.PlaybackStorage;
import io.github.returnaction.fitness.videoproof.processing.storage.ProcessingCredentials;
import io.github.returnaction.fitness.videoproof.processing.workspace.ProcessingWorkspace;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;

/** Порядок вызовов от одной доставки до подтверждения зафиксированного исхода. */
class VideoProcessingWorkflowTest {
    private final UUID jobId = UUID.randomUUID();
    private final Instant now = Instant.parse("2026-12-15T00:00:00Z");
    private final Instant deadline = now.plusSeconds(900);
    private final ProcessingClaim first = new ProcessingClaim(jobId, 1, deadline);
    private final ProcessingClaim reconciliation = new ProcessingClaim(jobId, 5, null);
    private final ProcessingSource source = new ProcessingSource(UUID.randomUUID(), 1000, List.of());
    private final PlaybackAsset asset = new PlaybackAsset("key", "version", 100, "ab".repeat(32), 1100);
    private final ProcessingJobTransactions transactions = mock(ProcessingJobTransactions.class);
    private final ProcessingSourceReader reader = mock(ProcessingSourceReader.class);
    private final PlaybackStorage storage = mock(PlaybackStorage.class);
    private final ProcessingWorkspace workspace = mock(ProcessingWorkspace.class);
    private final Channel channel = mock(Channel.class);
    private final SimpleMessageListenerContainer container = mock(SimpleMessageListenerContainer.class);
    private final ProcessingProperties properties = new ProcessingProperties("work", Duration.ofSeconds(5),
        Duration.ofSeconds(30), Duration.ofMinutes(15), "access", "secret");
    private final VideoProcessingWorker worker = new VideoProcessingWorker(
        transactions,
        reader,
        storage,
        workspace,
        properties,
        Clock.fixed(now, ZoneOffset.UTC)
    );

    @BeforeEach
    void prepare() {
        when(reader.read(jobId)).thenReturn(source);
        when(workspace.source()).thenReturn(Path.of("source.mp4"));
        when(workspace.playback()).thenReturn(Path.of("playback.mp4"));
    }

    @Test
    void acceptsDurationAtToleranceAndCommitsBeforeAck() throws IOException {
        when(workspace.assemble(first)).thenReturn(1100L);
        when(storage.save(first, source, Path.of("playback.mp4"), 1100, deadline)).thenReturn(asset);
        when(workspace.clean(any())).thenReturn(true);
        deliver(first);
        InOrder order = inOrder(transactions, reader, storage, workspace, channel);
        order.verify(workspace).clean(any());
        order.verify(transactions).claim(jobId);
        order.verify(reader).read(jobId);
        order.verify(storage).download(source, Path.of("source.mp4"), deadline);
        order.verify(workspace).assemble(first);
        order.verify(storage).save(first, source, Path.of("playback.mp4"), 1100, deadline);
        order.verify(transactions).succeed(first, asset);
        order.verify(workspace).clean(any());
        order.verify(channel).basicAck(17, false);
    }

    @Test
    void pausesConsumptionBeforeAcknowledgingTimeout() throws IOException {
        when(workspace.clean(any())).thenReturn(true, false);
        when(workspace.assemble(first)).thenThrow(new ProcessingFailure(ProcessingError.TIMEOUT, true));
        deliver(first);
        InOrder order = inOrder(transactions, container, channel);
        order.verify(transactions).fail(first, ProcessingError.TIMEOUT, true);
        order.verify(container).stop(any(Runnable.class));
        order.verify(channel).basicAck(17, false);
        verify(storage, never()).save(any(), any(), any(), anyLong(), any());
    }

    @ParameterizedTest
    @ValueSource(longs = {899, 1101})
    void rejectsIncorrectDurationBeforePut(long duration) {
        when(workspace.assemble(first)).thenReturn(duration);
        worker.process(first);
        verify(transactions).fail(first, ProcessingError.INVALID_MEDIA, false);
        verify(storage, never()).save(any(), any(), any(), anyLong(), any());
    }

    @ParameterizedTest
    @EnumSource(value = ProcessingError.class, names = {"INVALID_MEDIA", "NO_SPACE", "WORKER_UNAVAILABLE"})
    void preservesMediaFailureWithoutPut(ProcessingError error) {
        when(workspace.assemble(first)).thenThrow(new ProcessingFailure(error));
        worker.process(first);
        verify(transactions).fail(first, error, false);
        verify(storage, never()).save(any(), any(), any(), anyLong(), any());
    }

    @Test
    void recoversOnRetryAndFinalReconciliationWithoutDownloadOrPut() {
        ProcessingClaim retry = new ProcessingClaim(jobId, 3, deadline);
        for (ProcessingClaim claim : List.of(retry, reconciliation)) {
            when(storage.recover(claim, source, deadline)).thenReturn(Optional.of(asset));
            worker.process(claim);
            verify(storage).recover(claim, source, deadline);
            verify(transactions).succeed(claim, asset);
        }
        verifyNoMoreInteractions(storage, transactions);
        verifyNoInteractions(workspace);
    }

    @Test
    void neverStartsSixthAttemptWhenRecoveryIsEmpty() {
        when(storage.recover(reconciliation, source, deadline)).thenReturn(Optional.empty());
        worker.process(reconciliation);
        verify(storage).recover(reconciliation, source, deadline);
        verify(transactions).fail(reconciliation, ProcessingError.RECOVERY_UNCONFIRMED, false);
        verifyNoMoreInteractions(storage, transactions);
        verifyNoInteractions(workspace);
    }

    @Test
    void distinguishesLostPutReplyAndExpiredAttemptFromConfirmedFailure() {
        ProcessingClaim last = new ProcessingClaim(jobId, 5, deadline);
        when(workspace.assemble(last)).thenReturn(1000L);
        when(storage.save(last, source, Path.of("playback.mp4"), 1000, deadline))
            .thenThrow(new ProcessingFailure(ProcessingError.S3_UNAVAILABLE, true));
        worker.process(last);
        verify(transactions).fail(last, ProcessingError.S3_UNAVAILABLE, true);
        worker.recover(last);
        verify(transactions).fail(last, ProcessingError.TIMEOUT, true);
    }

    private void deliver(ProcessingClaim claim) throws IOException {
        ProcessingCredentials credentials = mock(ProcessingCredentials.class);
        when(credentials.available()).thenReturn(true);
        ProcessingListener listener = new ProcessingListener(transactions, worker, workspace, credentials, container);
        listener.resume();
        Message message = ProcessingMessage.create(jobId);
        message.getMessageProperties().setReceivedDeliveryMode(MessageDeliveryMode.PERSISTENT);
        message.getMessageProperties().setDeliveryTag(17);
        when(transactions.claim(jobId)).thenReturn(Optional.of(claim));
        listener.onMessage(message, channel);
    }
}
