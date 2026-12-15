package io.github.returnaction.fitness.videoproof.processing.messaging;

import io.github.returnaction.fitness.videoproof.processing.service.ProcessingJobTransactions;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingWorker;
import java.util.Optional;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class ProcessingQueueConfiguration {

    @Bean
    Queue processingQueue() {
        return QueueBuilder.durable(ProcessingMessage.QUEUE)
            .maxLength(100).overflow(QueueBuilder.Overflow.rejectPublish).build();
    }

    /** До подключения обработчика T003 оставляем сообщения в очереди и не расходуем попытки. */
    @Bean
    SimpleMessageListenerContainer processingListener(ConnectionFactory connectionFactory,
            ProcessingJobTransactions transactions, Optional<ProcessingWorker> worker) {
        SimpleMessageListenerContainer container = new SimpleMessageListenerContainer(connectionFactory);
        container.setQueueNames(ProcessingMessage.QUEUE);
        container.setAcknowledgeMode(AcknowledgeMode.MANUAL);
        container.setPrefetchCount(1);
        container.setDeBatchingEnabled(false);
        container.setMissingQueuesFatal(false);
        container.setAutoStartup(worker.isPresent());
        worker.ifPresent(handler -> container.setMessageListener(new ProcessingListener(transactions, handler)));
        return container;
    }
}
