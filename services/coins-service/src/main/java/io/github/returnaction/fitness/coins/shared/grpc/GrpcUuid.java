package io.github.returnaction.fitness.coins.shared.grpc;

import java.util.UUID;

/**
 * Проверяет и преобразует UUID, полученные в gRPC-запросах.
 */
public final class GrpcUuid {

    private GrpcUuid() {
    }

    public static UUID parse(String value) {
        UUID uuid = UUID.fromString(value);

        if (!uuid.toString().equals(value)) {
            throw new IllegalArgumentException("Noncanonical UUID");
        }

        return uuid;
    }
}
