package io.github.returnaction.fitness.videoproof.processing.service;

import io.github.returnaction.fitness.videoproof.processing.configuration.ProcessingProperties;
import io.github.returnaction.fitness.videoproof.processing.storage.PlaybackStorage;
import io.github.returnaction.fitness.videoproof.processing.workspace.ProcessingWorkspace;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** Выполняет одну захваченную задачу вне транзакций чтения и фиксации результата. */
@Service
@RequiredArgsConstructor
public class VideoProcessingWorker implements ProcessingWorker {
    private final ProcessingJobTransactions processingJobTransactions;
    private final ProcessingSourceReader processingSourceReader;
    private final PlaybackStorage playbackStorage;
    private final ProcessingWorkspace processingWorkspace;
    private final ProcessingProperties processingProperties;
    private final Clock clock;

    /** Ошибка БД уходит потребителю без подтверждения доставки. */
    @Override
    public void process(ProcessingClaim claim) {
        PlaybackAsset asset;
        try {
            asset = preparePlayback(claim);
        } catch (ProcessingFailure failure) {
            processingJobTransactions.fail(claim, failure.error(), failure.uncertain());
            return;
        }
        processingJobTransactions.succeed(claim, asset);
    }

    /** Проверяет результаты прошлых запусков до скачивания частей. Последняя сверка ничего не создаёт. */
    private PlaybackAsset preparePlayback(ProcessingClaim claim) {
        Instant deadline = claim.reconciling() ? clock.instant().plus(processingProperties.jobTimeout()) : claim.leaseUntil();
        ProcessingSource source = processingSourceReader.read(claim.jobId());
        if (claim.attemptCount() > 1) {
            Optional<PlaybackAsset> previous = playbackStorage.recover(claim, source, deadline);
            if (previous.isPresent()) {
                return previous.get();
            }
            if (claim.reconciling()) {
                throw new ProcessingFailure(ProcessingError.RECOVERY_UNCONFIRMED);
            }
        }
        playbackStorage.download(source, processingWorkspace.source(), deadline);
        long durationMs = processingWorkspace.assemble(claim);
        if (Math.abs(durationMs - source.durationMs()) > 100) {
            throw new ProcessingFailure(ProcessingError.INVALID_MEDIA);
        }
        return playbackStorage.save(claim, source, processingWorkspace.playback(), durationMs, deadline);
    }

    /** Исход PUT у прерванного запуска неизвестен. Номер и срок проверит БД под блокировкой. */
    @Override
    public void recover(ProcessingClaim expired) {
        processingJobTransactions.fail(expired, ProcessingError.TIMEOUT, true);
    }
}
