package io.github.returnaction.fitness.videoproof.processing.service;

import io.github.returnaction.fitness.videoproof.processing.configuration.ProcessingProperties;
import io.github.returnaction.fitness.videoproof.processing.repository.ProcessingJobRepository;
import io.github.returnaction.fitness.videoproof.processing.repository.projection.ProcessingJobRow;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Короткие транзакции до обращения к RabbitMQ или обработчику видео. */
@Service
@RequiredArgsConstructor
public class ProcessingJobTransactions {
    private final ProcessingJobRepository processingJobRepo;
    private final ProcessingProperties processingProperties;

    @Transactional
    public Optional<UUID> reserveDispatch() {
        return processingJobRepo.reserveDispatch();
    }

    /** Неизвестный ID отклоняется. Ранний повтор и дубль известной задачи подтверждаются без запуска. */
    @Transactional
    public Optional<ProcessingClaim> claim(UUID jobId) {
        String state = processingJobRepo.lockState(jobId).orElseThrow();
        return switch (state) {
            case "PENDING", "RETRY_WAIT" -> processingJobRepo.start(jobId, processingProperties.jobTimeout().toMillis())
                .map(ProcessingJobTransactions::claimFrom);
            case "RECONCILING" -> processingJobRepo.reconciliation(jobId).map(ProcessingJobTransactions::claimFrom);
            default -> Optional.empty();
        };
    }

    /** Это только кандидаты. Восстановление должно сверить номер и подтвердить остановку запуска. */
    @Transactional(readOnly = true)
    public List<ProcessingClaim> expired() {
        return processingJobRepo.expired().stream().map(ProcessingJobTransactions::claimFrom).toList();
    }

    private static ProcessingClaim claimFrom(ProcessingJobRow row) {
        return new ProcessingClaim(row.getJobId(), row.getAttemptCount(), row.getLeaseUntil());
    }
}
