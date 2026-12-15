package io.github.returnaction.fitness.videoproof.upload.repository.projection;

/** Версия передачи после ожидания всех конкурентных подтверждений. */
public interface LockedUploadRow extends UploadSubmissionRow {
    long getVersion();
}
