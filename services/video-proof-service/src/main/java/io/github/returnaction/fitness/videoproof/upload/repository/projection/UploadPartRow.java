package io.github.returnaction.fitness.videoproof.upload.repository.projection;

/** Условия PUT из принятого описания и наличие уже проверенной версии. */
public interface UploadPartRow {
    int getPartNumber();
    long getSizeBytes();
    byte[] getSha256();
    boolean isConfirmed();
}
