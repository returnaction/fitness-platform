package io.github.returnaction.fitness.videoproof.capture.repository.projection;

import io.github.returnaction.fitness.videoproof.capture.entity.CaptureAttemptState;
import io.github.returnaction.fitness.videoproof.device.entity.CaptureDeviceStatus;
import io.github.returnaction.fitness.videoproof.device.security.AttestationMode;
import java.time.Instant;
import java.util.UUID;

/** Условия попытки и привязка устройства для сверки до и после блокировки. */
public interface AttemptRow {
    UUID getAttemptId();
    UUID getChallengeId();
    long getVersion();
    UUID getTaskId();
    UUID getDeviceId();
    UUID getOperationId();
    CaptureAttemptState getState();
    Instant getTaskDeadlineAt();
    Instant getCreatedAt();
    Instant getStartedAt();
    Instant getLastActivityAt();
    Instant getFinishedAt();
    Instant getSealedAt();
    String getFailureCode();
    String getSettings();
    CaptureDeviceStatus getDeviceStatus();
    AttestationMode getAttestationMode();
    byte[] getPublicKey();
}
