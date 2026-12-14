package io.github.returnaction.fitness.gateway.error;

import io.github.returnaction.fitness.gateway.timeout.HttpDeadlineScope;
import java.net.SocketTimeoutException;

/** Общие признаки транспортной ошибки для servlet-фильтра и Spring MVC. */
public final class TransportFailure {

    private TransportFailure() {
    }

    /** Проверяет общий срок запроса и таймаут сокета в цепочке причин. */
    public static boolean isTimeout(HttpDeadlineScope scope, Throwable failure) {
        return (scope != null && scope.timedOut()) || causedBy(failure, SocketTimeoutException.class);
    }

    /** Учитывает исходное исключение и обёртки HTTP-клиента. */
    public static boolean causedBy(Throwable failure, Class<? extends Throwable> type) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (type.isInstance(current)) {
                return true;
            }
        }
        return false;
    }
}
