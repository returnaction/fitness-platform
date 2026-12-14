package io.github.returnaction.fitness.videoproof.capture.repository.projection;

import java.time.Instant;

/** Сохранённый результат для запрошенного номера и условия для следующей части. */
public interface CommitmentChainRow {
    Instant getReceivedAt();
    byte[] getAcceptedHash();
    int getExpectedNumber();
    byte[] getLastHash();
    long getDurationMs();
    boolean getFinalIssued();
}
