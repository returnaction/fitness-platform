package io.github.returnaction.fitness.videoproof.processing.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.rabbitmq.client.Channel;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingClaim;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingJobTransactions;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingWorker;
import io.github.returnaction.fitness.videoproof.processing.storage.ProcessingCredentials;
import io.github.returnaction.fitness.videoproof.processing.workspace.ProcessingWorkspace;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.dao.DataAccessResourceFailureException;

class ProcessingListenerTest {
    private final UUID id = UUID.randomUUID();
    private final Channel channel = mock(Channel.class);
    private final ProcessingWorker worker = mock(ProcessingWorker.class);
    private final ProcessingJobTransactions transactions = mock(ProcessingJobTransactions.class);
    private final ProcessingWorkspace workspace = mock(ProcessingWorkspace.class);
    private final SimpleMessageListenerContainer container = mock(SimpleMessageListenerContainer.class);
    private final ProcessingCredentials credentials = mock(ProcessingCredentials.class);
    private final ProcessingListener listener = new ProcessingListener(
        transactions, worker, workspace, credentials, container);

    @BeforeEach
    void resume() {
        when(workspace.clean(any())).thenReturn(true);
        when(credentials.available()).thenReturn(true);
        listener.resume();
    }

    @Test
    void returnsDeliveryWithoutClaimWhenOldRequestStillHasNoAnswer() throws IOException {
        ProcessingListener restarted = new ProcessingListener(transactions, worker, workspace, credentials, container);
        when(workspace.clean(any())).thenReturn(false);
        restarted.resume();
        restarted.onMessage(delivery(), channel);
        verify(channel).basicReject(17, true);
        verifyNoInteractions(transactions, worker);
    }

    @Test
    void pausesAndReturnsDeliveryWhenKeysDisappearAfterStartup() throws IOException {
        when(credentials.available()).thenReturn(false);
        listener.onMessage(delivery(), channel);
        assertThat(listener.paused()).isTrue();
        verify(container).stop(any(Runnable.class));
        verify(channel).basicReject(17, true);
        verifyNoMoreInteractions(channel);
        verifyNoInteractions(transactions, worker);
    }

    private Message delivery() {
        Message message = ProcessingMessage.create(id);
        message.getMessageProperties().setReceivedDeliveryMode(MessageDeliveryMode.PERSISTENT);
        message.getMessageProperties().setDeliveryTag(17);
        return message;
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{}", "[]", "null", "{", "{\"jobId\":123}", "{\"jobId\":\"1-1-1-1-1\"}",
        "{\"jobId\":\"invalid\"}", "{\"jobId\":\"ID\",\"extra\":1}", "{\"jobId\":\"ID\",\"jobId\":\"ID\"}",
        "{\"jobId\":\"ID\"}{}"})
    void rejectsMalformedBodyWithoutRequeue(String body) throws IOException {
        Message message = new Message(body.replace("ID", id.toString()).getBytes(StandardCharsets.UTF_8),
            delivery().getMessageProperties());
        listener.onMessage(message, channel);
        verify(channel).basicReject(17, false);
        verifyNoMoreInteractions(channel);
        verifyNoInteractions(transactions, worker);
    }

    @Test
    void enforcesUtf8ByteLimitAndEnvelope() {
        Message message = delivery();
        MessageProperties properties = message.getMessageProperties();
        String body = new String(message.getBody(), StandardCharsets.UTF_8);
        byte[] limit = body.concat(" ".repeat(1024 - body.length())).getBytes(StandardCharsets.UTF_8);
        assertThat(ProcessingMessage.read(new Message(limit, properties))).contains(id);
        assertThat(ProcessingMessage.read(new Message((body + " ".repeat(1025 - body.length()))
            .getBytes(StandardCharsets.UTF_8), properties))).isEmpty();
        assertThat(ProcessingMessage.read(new Message(body.getBytes(StandardCharsets.UTF_16LE), properties))).isEmpty();
        properties.setType("video.processing.v2");
        assertThat(ProcessingMessage.read(message)).isEmpty();
        properties.setType("video.processing.v1");
        properties.setContentType("text/plain");
        assertThat(ProcessingMessage.read(message)).isEmpty();
        properties.setContentType("application/json");
        properties.setReceivedDeliveryMode(MessageDeliveryMode.NON_PERSISTENT);
        assertThat(ProcessingMessage.read(message)).isEmpty();
    }

    @Test
    void doesNotClaimWithoutAnAcknowledgementChannel() {
        assertThatIllegalStateException().isThrownBy(() -> listener.onMessage(delivery(), null));
        verifyNoInteractions(transactions, worker);
    }

    @Test
    void rejectsUnknownId() throws IOException {
        when(transactions.claim(id)).thenThrow(new NoSuchElementException());
        listener.onMessage(delivery(), channel);
        verify(channel).basicReject(17, false);
        verifyNoMoreInteractions(channel);
        verifyNoInteractions(worker);
    }

    @Test
    void leavesMessageUnacknowledgedOnDatabaseFailure() throws IOException {
        when(transactions.claim(id)).thenThrow(new DataAccessResourceFailureException("test"));
        listener.onMessage(delivery(), channel);
        verify(channel).abort();
        verifyNoMoreInteractions(channel);
        verifyNoInteractions(worker);
    }

    @Test
    void doesNotMistakeFailureDuringProcessingForUnknownJob() throws IOException {
        ProcessingClaim claim = new ProcessingClaim(id, 1, Instant.now());
        when(transactions.claim(id)).thenReturn(Optional.of(claim));
        doThrow(new NoSuchElementException()).when(worker).process(claim);
        listener.onMessage(delivery(), channel);
        verify(channel).abort();
        verifyNoMoreInteractions(channel);
    }
}
