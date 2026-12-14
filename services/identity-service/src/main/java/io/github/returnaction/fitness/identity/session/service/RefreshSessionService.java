package io.github.returnaction.fitness.identity.session.service;

import io.github.returnaction.fitness.identity.session.dto.RefreshResponse;
import io.github.returnaction.fitness.identity.session.exception.AuthenticationFailureException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** Преобразует результат после завершения транзакции ротации refresh. */
@Service
@RequiredArgsConstructor
public class RefreshSessionService {

    private final RefreshTokenService tokenService;

    public RefreshResponse refresh(String token) {
        var result = tokenService.refresh(token);
        if (result.failure() != null) {
            throw new AuthenticationFailureException(result.failure());
        }
        return new RefreshResponse(result.accessToken(), result.refreshToken(), "Bearer",
                (int) Math.min(900, result.sessionRemainingSeconds()), result.sessionRemainingSeconds());
    }
}
