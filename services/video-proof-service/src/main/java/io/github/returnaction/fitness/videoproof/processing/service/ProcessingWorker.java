package io.github.returnaction.fitness.videoproof.processing.service;

/** Синхронный обработчик T003. Возвращает управление после фиксации результата или следующего шага. */
public interface ProcessingWorker {
    void process(ProcessingClaim claim);

    /** Восстанавливает истёкшего владельца в БД независимо от готовности папки. */
    void recover(ProcessingClaim expired);
}
