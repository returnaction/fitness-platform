package io.github.returnaction.fitness.videoproof.upload.scheduler;

import io.github.returnaction.fitness.videoproof.upload.configuration.UploadRecoveryProperties;
import io.github.returnaction.fitness.videoproof.upload.repository.ConfirmationRepository;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** После истечения срока передаёт серверу проверку результата без участия телефона. */
@Component
@RequiredArgsConstructor
public class UploadDeadlineJob {
    private final ConfirmationRepository confirmationRepo;
    private final UploadRecoveryProperties uploadRecoveryProperties;
    private final Clock clock;

    /** Переводит одну партию в VERIFYING. Сам срок не доказывает отказ. */
    @Scheduled(fixedDelayString = "${video-proof.upload.recovery.deadline-delay}")
    @Transactional
    public void expire() {
        confirmationRepo.expire(clock.instant().truncatedTo(ChronoUnit.MICROS), uploadRecoveryProperties.deadlineBatchSize());
    }
}
