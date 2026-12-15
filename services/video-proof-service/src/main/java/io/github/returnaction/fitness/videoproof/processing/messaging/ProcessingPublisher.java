package io.github.returnaction.fitness.videoproof.processing.messaging;

import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class ProcessingPublisher {
    private final RabbitTemplate rabbitTemplate;
    private final AmqpAdmin amqpAdmin;
    private final Queue processingQueue;

    /** Брокер может подтвердить приём и одновременно вернуть сообщение без маршрута. */
    public boolean publish(UUID jobId) {
        CorrelationData receipt = new CorrelationData();
        try {
            rabbitTemplate.send("", processingQueue.getName(), ProcessingMessage.create(jobId), receipt);
            boolean accepted = receipt.getFuture().get(5, TimeUnit.SECONDS).ack();
            if (receipt.getReturned() != null) {
                // RabbitAdmin объявляет очередь при подключении. Она могла исчезнуть при живом соединении.
                amqpAdmin.declareQueue(processingQueue);
                return false;
            }
            return accepted;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        } catch (AmqpException | ExecutionException | TimeoutException unavailable) {
            log.warn("Нет подтверждения публикации задачи сборки: {}", unavailable.getClass().getSimpleName());
            return false;
        }
    }
}
