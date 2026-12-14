package io.github.returnaction.fitness.identity.registration.worker;

import io.github.returnaction.fitness.identity.registration.grpc.WalletCreationClient;
import io.github.returnaction.fitness.identity.registration.model.RegistrationLease;
import io.github.returnaction.fitness.identity.registration.repository.RegistrationLeaseRepository;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Обрабатывает одну уже арендованную операцию без транзакции во время gRPC. */
@Component
@RequiredArgsConstructor
public class WalletCreationProcessor {

    private final WalletCreationClient client;
    private final RegistrationLeaseRepository leases;

    public void process(RegistrationLease lease) {
        try {
            client.createWalletIfAbsent(UUID.randomUUID(), lease.operationId(), lease.userId());
        } catch (StatusRuntimeException exception) {
            Status.Code code = exception.getStatus().getCode();
            boolean retry = switch (code) {
                case UNAVAILABLE, DEADLINE_EXCEEDED, RESOURCE_EXHAUSTED, ABORTED, INTERNAL -> true;
                default -> false;
            };
            leases.recordFailure(lease, retry, "COINS_" + code.name());
            return;
        } catch (IllegalStateException exception) {
            leases.recordFailure(lease, false, "COINS_INVALID_RESPONSE");
            return;
        }
        leases.completeRegistrationAndActivateUser(lease);
    }
}
