package io.github.returnaction.fitness.moderation.admission.repository.projection;

import java.util.UUID;

/** Текущая версия под блокировкой отправки и результат сравнения данных без оболочки события. */
public interface AdmissionGuard {
    UUID getAdmissionId();
    long getHighestVersion();
    boolean getSamePayload();
    int getAnalysisTimeouts();
}
