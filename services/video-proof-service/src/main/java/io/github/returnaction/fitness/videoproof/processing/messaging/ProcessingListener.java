package io.github.returnaction.fitness.videoproof.processing.messaging;

import com.rabbitmq.client.Channel;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingClaim;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingError;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingJobTransactions;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingWorker;
import io.github.returnaction.fitness.videoproof.processing.storage.ProcessingCredentials;
import io.github.returnaction.fitness.videoproof.processing.workspace.ProcessingWorkspace;
import java.io.IOException;
import java.time.Duration;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.amqp.rabbit.listener.api.ChannelAwareMessageListener;

/** Только проверенный дубль или зафиксированный исход обработки разрешает ACK. */
@RequiredArgsConstructor
@Slf4j
public final class ProcessingListener implements ChannelAwareMessageListener {
    private final ProcessingJobTransactions processingJobTransactions;
    private final ProcessingWorker processingWorker;
    private final ProcessingWorkspace processingWorkspace;
    private final ProcessingCredentials processingCredentials;
    private final SimpleMessageListenerContainer processingListener;
    private volatile boolean paused = true;
    private volatile boolean stopping;

    /** Диспетчер пропускает проходы до первой проверки папки и пока нет подтверждения остановки. */
    public boolean paused() {
        return paused;
    }

    /** Сначала завершаем уборку, даже если ключи сборки временно недоступны. */
    public synchronized void resume() {
        if (stopping) {
            return;
        }
        if (paused && (!cleanWorkspace() || !processingCredentials.available())) {
            return;
        }
        paused = false;
        processingListener.start();
    }

    /** Подтверждение нехватки места могло поступить уже после фиксации повтора. */
    private boolean cleanWorkspace() {
        return processingWorkspace.clean(owner -> processingJobTransactions.fail(owner, ProcessingError.NO_SPACE, false));
    }

    /** Останавливает потребителя без ожидания собственного завершения в потоке обработки. */
    private synchronized void release() {
        paused = true;
        try {
            paused = !cleanWorkspace();
        } finally {
            if (paused) {
                pause();
            }
        }
    }

    private synchronized void pause() {
        paused = true;
        stopping = true;
        processingListener.stop(() -> stopping = false);
    }

    /** Проверяет барьер до захвата задачи и снимает запрос только после завершения обработки. */
    @Override
    public void onMessage(Message message, @Nullable Channel channel) throws IOException {
        if (channel == null) {
            throw new IllegalStateException("Для ручного подтверждения требуется канал RabbitMQ");
        }
        long tag = message.getMessageProperties().getDeliveryTag();
        if (paused) {
            channel.basicReject(tag, true);
            return;
        }
        Optional<UUID> jobId = ProcessingMessage.read(message);
        if (jobId.isEmpty()) {
            channel.basicReject(tag, false);
            return;
        }
        // Файлы могли исчезнуть после старта. Возвращаем доставку до расходования попытки.
        if (!processingCredentials.available()) {
            pause();
            channel.basicReject(tag, true);
            return;
        }
        try {
            Optional<ProcessingClaim> claim;
            try {
                claim = processingJobTransactions.claim(jobId.get());
            } catch (NoSuchElementException unknown) {
                channel.basicReject(tag, false);
                return;
            }
            if (claim.isPresent()) {
                try {
                    processingWorker.process(claim.get());
                } finally {
                    release();
                }
            }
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
