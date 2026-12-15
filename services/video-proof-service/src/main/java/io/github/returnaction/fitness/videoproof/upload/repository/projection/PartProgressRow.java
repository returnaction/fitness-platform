package io.github.returnaction.fitness.videoproof.upload.repository.projection;

/** Одна ожидаемая часть и наличие подтверждения на момент получения блокировки. */
public interface PartProgressRow {
    int getPartNumber();
    long getSizeBytes();
    boolean isConfirmed();
}
