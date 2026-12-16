package io.github.returnaction.fitness.videoproof.processing.service;

import io.github.returnaction.fitness.videoproof.processing.configuration.ProcessingProperties;
import io.github.returnaction.fitness.videoproof.processing.repository.ProcessingJobRepository;
import io.github.returnaction.fitness.videoproof.processing.repository.projection.ProcessingJobRow;
import io.github.returnaction.fitness.videoproof.processing.repository.projection.ProcessingOwnerRow;
import io.github.returnaction.fitness.videoproof.review.repository.ReviewOutboxRepository;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Короткие транзакции до обращения к RabbitMQ или обработчику видео. */
@Service
@RequiredArgsConstructor
public class ProcessingJobTransactions {
    private final ProcessingJobRepository processingJobRepo;
    private final ReviewOutboxRepository reviewOutboxRepo;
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

    /** Принимает проверенную версию один раз. Смена владельца делает ответ устаревшим. */
    @Transactional
    public void succeed(ProcessingClaim claim, PlaybackAsset asset) {
        Optional<ProcessingOwnerRow> current = processingJobRepo.lockOwner(claim.jobId(), claim.attemptCount());
        if (current.isEmpty() || !owns(claim, current.get())) {
            return;
        }
        ProcessingOwnerRow owner = current.get();
        if (owner.isExpired()) {
            scheduleFailure(claim, ProcessingError.TIMEOUT, true);
            return;
        }
        requireOne(processingJobRepo.finish(claim.jobId(), "SUCCEEDED", null, 0));
        requireOne(processingJobRepo.insertAsset(UUID.randomUUID(), owner.getSubmissionId(), asset.objectKey(),
            asset.objectVersion(), asset.sizeBytes(), asset.sha256(), asset.durationMs()));
        requireOne(reviewOutboxRepo.insertReady(owner.getSubmissionId()));
    }

    /** Поздний NO_SPACE той же попытки отменяет отложенный повтор до освобождения рабочего места. */
    @Transactional
    public void fail(ProcessingClaim claim, ProcessingError error, boolean uncertain) {
        Optional<ProcessingOwnerRow> current = processingJobRepo.lockOwner(claim.jobId(), claim.attemptCount());
        if (current.isEmpty()) {
            return;
        }
        ProcessingOwnerRow owner = current.get();
        if (error == ProcessingError.NO_SPACE && ("RETRY_WAIT".equals(owner.getState())
                || "RECONCILING".equals(owner.getState()) || owns(claim, owner))) {
            block(claim, error);
        } else if (!owns(claim, owner)) {
            return;
        } else if (owner.isExpired()) {
            scheduleFailure(claim, ProcessingError.TIMEOUT, true);
        } else {
            scheduleFailure(claim, error, uncertain);
        }
    }

    /** У последнего запуска и сверки номер совпадает, но менять результат может только текущий шаг. */
    private static boolean owns(ProcessingClaim claim, ProcessingOwnerRow owner) {
        return (claim.reconciling() ? "RECONCILING" : "RUNNING").equals(owner.getState());
    }

    /** После неопределённого пятого запуска разрешена только сверка, без шестой сборки. */
    private void scheduleFailure(ProcessingClaim claim, ProcessingError error, boolean uncertain) {
        if (claim.reconciling()) {
            block(claim, uncertain ? ProcessingError.RECOVERY_UNCONFIRMED : error);
        } else if (error == ProcessingError.INVALID_MEDIA || error == ProcessingError.INTEGRITY_FAILED) {
            block(claim, error);
        } else if (claim.attemptCount() < 5) {
            int minutes = 1 << (claim.attemptCount() - 1);
            requireOne(processingJobRepo.finish(claim.jobId(), "RETRY_WAIT", error.name(), minutes));
        } else if (uncertain) {
            requireOne(processingJobRepo.finish(claim.jobId(), "RECONCILING", error.name(), 15));
        } else {
            block(claim, error);
        }
    }

    /** Причина остаётся в БД, автоматической отправки больше нет. */
    private void block(ProcessingClaim claim, ProcessingError error) {
        requireOne(processingJobRepo.finish(claim.jobId(), "BLOCKED", error.name(), 0));
    }

    /** Пропущенная запись откатывает транзакцию до подтверждения сообщения. */
    private static void requireOne(int count) {
        if (count != 1) {
            throw new DataIntegrityViolationException("Не сохранён результат сборки");
        }
    }

    private static ProcessingClaim claimFrom(ProcessingJobRow row) {
        return new ProcessingClaim(row.getJobId(), row.getAttemptCount(), row.getLeaseUntil());
    }
}
