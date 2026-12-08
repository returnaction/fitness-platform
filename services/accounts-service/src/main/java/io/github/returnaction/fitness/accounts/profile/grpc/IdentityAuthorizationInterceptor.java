package io.github.returnaction.fitness.accounts.profile.grpc;

import io.grpc.Status;

/** Разрешает создание профилей только сервису Identity. */
public final class IdentityAuthorizationInterceptor extends ProfileAuthorizationInterceptor {
    public IdentityAuthorizationInterceptor() {
        super("spiffe://fitness.local/identity-service", Status.PERMISSION_DENIED);
    }
}
