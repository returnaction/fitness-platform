package io.github.returnaction.fitness.videoproof.processing.service;

/** Синхронный обработчик T003. Возвращает управление после фиксации результата или следующего шага. */
public interface ProcessingWorker {
    void process(ProcessingClaim claim);

    /** До освобождения рабочего места проверяет владельца и подтверждение остановки. */
    void recover(ProcessingClaim expired);
}
