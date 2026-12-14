package io.github.returnaction.fitness.identity.session.model;

import io.github.returnaction.fitness.identity.session.exception.AuthenticationFailureException.Reason;

/** Результат ротации. Ошибка передаётся наружу после сохранения возможного отзыва сессии. */
public record RefreshTokenResult(Reason failure, String accessToken, String refreshToken, long sessionRemainingSeconds) {

    /** Возвращает причину отказа без выпуска токенов. */
    public static RefreshTokenResult failed(Reason reason) {
        return new RefreshTokenResult(reason, null, null, 0);
    }

    @Override
    public String toString() {
        return "RefreshTokenResult[redacted]";
    }
}
