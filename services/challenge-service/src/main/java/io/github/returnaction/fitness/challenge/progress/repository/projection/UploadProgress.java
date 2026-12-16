package io.github.returnaction.fitness.challenge.progress.repository.projection;

/** Состояние текущего задания и наличие пропусков в предыдущие дни. */
public record UploadProgress(String status, boolean missedPreviousTask) {
}
