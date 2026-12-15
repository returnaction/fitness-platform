package io.github.returnaction.fitness.videoproof.processing.repository.projection;

import io.github.returnaction.fitness.videoproof.capture.repository.projection.CommitmentPartRow;

/** Описание из манифеста с подтверждённой версией. Несовпавшая пара остаётся в выборке. */
public interface ProcessingPartRow extends CommitmentPartRow {
    boolean isConfirmed();
    String getObjectKey();
    String getObjectVersion();
    String getSha256();
}
