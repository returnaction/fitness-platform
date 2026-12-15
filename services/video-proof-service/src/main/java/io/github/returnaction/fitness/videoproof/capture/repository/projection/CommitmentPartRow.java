package io.github.returnaction.fitness.videoproof.capture.repository.projection;

/** Состав принятой части для проверки итогов и хешей манифеста. */
public interface CommitmentPartRow {
    int getPartNumber();
    int getDurationMs();
    long getSizeBytes();
    byte[] getCommitmentHash();
}
