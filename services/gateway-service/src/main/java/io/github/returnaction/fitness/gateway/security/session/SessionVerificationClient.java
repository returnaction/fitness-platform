package io.github.returnaction.fitness.gateway.security.session;

import io.github.returnaction.fitness.gateway.timeout.RequestDeadline;

public interface SessionVerificationClient {

    /**
     * Принимает проверенные sub и sid из JWT и созданный Gateway идентификатор запроса.
     * true — Identity подтвердил ACTIVE; false — подтвердил INVALID. Технический
     * отказ завершается исключением, а не false.
     */
    boolean isActive(String userId, String sessionId, String requestId, RequestDeadline deadline);
}
