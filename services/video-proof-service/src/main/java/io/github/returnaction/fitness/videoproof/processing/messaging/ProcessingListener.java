package io.github.returnaction.fitness.videoproof.processing.messaging;

import com.rabbitmq.client.Channel;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingClaim;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingJobTransactions;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingWorker;
import java.io.IOException;
import java.time.Duration;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.listener.api.ChannelAwareMessageListener;

/** Только проверенный дубль или зафиксированный исход обработки разрешает ACK. */
@RequiredArgsConstructor
@Slf4j
final class ProcessingListener implements ChannelAwareMessageListener {
    private final ProcessingJobTransactions transactions;
    private final ProcessingWorker worker;

    @Override
    public void onMessage(Message message, @Nullable Channel channel) throws IOException {
        if (channel == null) {
            throw new IllegalStateException("Для ручного подтверждения требуется канал RabbitMQ");
        }
        long tag = message.getMessageProperties().getDeliveryTag();
        Optional<UUID> jobId = ProcessingMessage.read(message);
        if (jobId.isEmpty()) {
            channel.basicReject(tag, false);
            return;
        }
        try {
            Optional<ProcessingClaim> claim;
            try {
                claim = transactions.claim(jobId.get());
            } catch (NoSuchElementException unknown) {
                channel.basicReject(tag, false);
                return;
            }
            claim.ifPresent(worker::process);
            channel.basicAck(tag, false);
        } catch (RuntimeException failure) {
            // После abort контейнер сразу открывает новый канал. При длительном отказе БД ограничим повторы.
            log.warn("Прервана обработка задачи сборки: {}", failure.getClass().getSimpleName());
            try {
                Thread.sleep(Duration.ofSeconds(1));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                channel.abort();
            }
        }
    }
}
