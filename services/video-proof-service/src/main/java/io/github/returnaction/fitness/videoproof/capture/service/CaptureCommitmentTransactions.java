package io.github.returnaction.fitness.videoproof.capture.service;

import io.github.returnaction.fitness.videoproof.capture.dto.CaptureCommitmentResponse;
import io.github.returnaction.fitness.videoproof.capture.dto.CaptureSettings;
import io.github.returnaction.fitness.videoproof.capture.entity.CaptureAttemptState;
import io.github.returnaction.fitness.videoproof.capture.exception.CaptureException;
import io.github.returnaction.fitness.videoproof.capture.exception.UnexpectedPartNumberException;
import io.github.returnaction.fitness.videoproof.capture.repository.CaptureCommitmentRepository;
import io.github.returnaction.fitness.videoproof.capture.repository.projection.AttemptRow;
import io.github.returnaction.fitness.videoproof.capture.repository.projection.CommitmentChainRow;
import io.github.returnaction.fitness.videoproof.capture.service.CaptureCommitmentService.VerifiedPart;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Фиксирует описание и время активности в одной транзакции. */
@Service
@RequiredArgsConstructor
public class CaptureCommitmentTransactions {
    private final CaptureAccess access;
    private final CaptureCommitmentRepository commitments;
    private final ObjectMapper json;
    private final Clock clock;

    /** После ожидания блокировки отдельный SELECT видит уже зафиксированную конкурентом часть. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CaptureCommitmentResponse accept(UUID userId, AttemptRow verified, VerifiedPart part) {
        AttemptRow attempt = access.lockVerified(userId, verified);
        UUID id = attempt.getAttemptId();
        CommitmentChainRow chain = commitments.readChain(id, part.number());
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (chain.getReceivedAt() != null) {
            if (!Arrays.equals(chain.getAcceptedHash(), part.commitmentHash())) {
                throw new CaptureException("commitment_conflict");
            }
            return new CaptureCommitmentResponse(id, part.number(), chain.getReceivedAt(), now);
        }

        CaptureSettings settings = json.readValue(attempt.getSettings(), CaptureSettings.class);
        checkCapture(attempt, settings, chain.getFinalIssued(), now);
        checkPart(part, chain, settings);
        commitments.insert(id, part.number(), part.sizeBytes(), part.durationMs(), part.fileHash(),
            part.previousHash(), part.commitmentHash(), part.signature(), now);
        commitments.markActivity(id, now);
        return new CaptureCommitmentResponse(id, part.number(), now, now);
    }

    /** Запас после выдачи FINAL не продлевает срок задания и таймаут без подтверждений. */
    private void checkCapture(AttemptRow attempt, CaptureSettings settings, boolean finalIssued, Instant now) {
        if (attempt.getState() != CaptureAttemptState.CAPTURING) {
            throw new CaptureException("invalid_capture_state");
        }
        if (!now.isBefore(attempt.getTaskDeadlineAt())) {
            throw new CaptureException("task_deadline_passed");
        }
        Instant deadline = attempt.getStartedAt().plusSeconds(settings.maxDurationSeconds());
        if (finalIssued) {
            deadline = deadline.plusSeconds(settings.finishGracePeriodSeconds());
        }
        if (!now.isBefore(deadline)
            || !now.isBefore(attempt.getLastActivityAt().plusSeconds(settings.networkTimeoutSeconds()))) {
            throw new CaptureException("capture_timeout");
        }
    }

    /** Длительность считаем только для новых описаний, включая короткий последний фрагмент. */
    private void checkPart(VerifiedPart part, CommitmentChainRow chain, CaptureSettings settings) {
        long sizeLimit = part.number() == -1 ? settings.maxInitSizeBytes() : settings.maxMediaPartSizeBytes();
        if (part.sizeBytes() > sizeLimit || chain.getDurationMs() + part.durationMs() > settings.maxDurationSeconds() * 1000L) {
            throw new CaptureException("invalid_request");
        }
        if (part.number() != chain.getExpectedNumber()) {
            throw new UnexpectedPartNumberException(chain.getExpectedNumber());
        }
        if (!Arrays.equals(part.previousHash(), chain.getLastHash())) {
            throw new CaptureException("invalid_commitment_chain");
        }
    }
}
