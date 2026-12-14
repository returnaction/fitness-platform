package io.github.returnaction.fitness.identity.session.service;

import io.github.returnaction.fitness.identity.registration.repository.UserRoleRepository;
import io.github.returnaction.fitness.identity.registration.service.RegistrationSessionService;
import io.github.returnaction.fitness.identity.security.jwt.AccessTokenSigner;
import io.github.returnaction.fitness.identity.session.model.IssuedSession;
import io.github.returnaction.fitness.identity.session.model.IssuedTokens;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Создание сессии и подписание access token фиксируются вместе. */
@Service
@RequiredArgsConstructor
public class SessionTokenService {

    private final RegistrationSessionService sessions;
    private final AccessTokenSigner signer;
    private final UserRoleRepository roles;

    @Transactional
    public IssuedTokens createForRegistration(UUID operationId, String password) {
        return sign(sessions.create(operationId, password));
    }

    @Transactional
    public IssuedTokens createForLogin(UUID userId, String passwordHash, String upgradedHash) {
        return sign(sessions.createLogin(userId, passwordHash, upgradedHash));
    }

    /** Подписывает access-токен с актуальными ролями владельца новой сессии. */
    private IssuedTokens sign(IssuedSession session) {
        String access = signer.sign(session.userId(), session.sessionId(), session.expiresAt(),
                roles.findRoleCodesByUserId(session.userId()));

        return new IssuedTokens(access, session.refreshToken());
    }
}
