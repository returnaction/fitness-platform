package io.github.returnaction.fitness.videoproof.processing.messaging;

import io.github.returnaction.fitness.videoproof.processing.service.ProcessingJobTransactions;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingWorker;
import io.github.returnaction.fitness.videoproof.processing.storage.ProcessingCredentials;
import io.github.returnaction.fitness.videoproof.processing.workspace.ProcessingWorkspace;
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

    /** Первую выдачу разрешает проверка папки в расписании восстановления. */
    @Bean
    SimpleMessageListenerContainer processingListener(ConnectionFactory connectionFactory) {
        SimpleMessageListenerContainer container = new SimpleMessageListenerContainer(connectionFactory);
        container.setQueueNames(ProcessingMessage.QUEUE);
        container.setAcknowledgeMode(AcknowledgeMode.MANUAL);
        container.setPrefetchCount(1);
        container.setDeBatchingEnabled(false);
        container.setMissingQueuesFatal(false);
        container.setAutoStartup(false);
        return container;
    }

    /** Назначает синхронного обработчика с ручным подтверждением доставки. */
    @Bean
    ProcessingListener processingMessageListener(ProcessingJobTransactions processingJobTransactions,
            ProcessingWorker processingWorker, ProcessingWorkspace processingWorkspace,
            ProcessingCredentials processingCredentials, SimpleMessageListenerContainer processingListener) {
        ProcessingListener listener = new ProcessingListener(
            processingJobTransactions,
            processingWorker,
            processingWorkspace,
            processingCredentials,
            processingListener
        );
        processingListener.setMessageListener(listener);
        return listener;
    }
}
