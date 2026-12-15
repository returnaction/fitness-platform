package io.github.returnaction.fitness.videoproof.processing.service;

import java.io.IOException;
import java.util.Locale;

/** Безопасная причина отказа и признак того, что результат мог сохраниться в S3. */
public final class ProcessingFailure extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final ProcessingError error;
    private final boolean uncertain;

    /** Сообщает о подтверждённой ошибке. */
    public ProcessingFailure(ProcessingError error) {
        this(error, false);
    }

    /** Не передаёт вызывающему коду пути, подписи и диагностику внешних процессов. */
    public ProcessingFailure(ProcessingError error, boolean uncertain) {
        super(error.name());
        this.error = error;
        this.uncertain = uncertain;
    }

    public ProcessingError error() {
        return error;
    }

    public boolean uncertain() {
        return uncertain;
    }

    /** JDK передаёт ошибку заполнения тома в системном тексте IOException на Windows и Linux. */
    public static ProcessingFailure localIo(IOException error) {
        String message = String.valueOf(error.getMessage()).toLowerCase(Locale.ROOT);
        boolean full = message.contains("no space left on device") || message.contains("not enough space on the disk")
            || message.contains("disk is full") || message.contains("недостаточно места на диске")
            || message.contains("на диске недостаточно места") || message.contains("диск заполнен");
        return new ProcessingFailure(full ? ProcessingError.NO_SPACE : ProcessingError.WORKER_UNAVAILABLE);
    }
}
