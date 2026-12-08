package io.github.returnaction.fitness.accounts.profile.grpc;

import io.github.returnaction.fitness.accounts.profile.repository.ProfileRepository;
import io.github.returnaction.fitness.accounts.profile.repository.projection.PublicProfileProjection;
import io.github.returnaction.fitness.contracts.accounts.profile.publicdata.v1.PublicProfileServiceGrpc;
import io.github.returnaction.fitness.contracts.accounts.profile.publicdata.v1.PublicProfileResult;
import io.github.returnaction.fitness.contracts.accounts.profile.publicdata.v1.ResolvePublicProfileIdsRequest;
import io.github.returnaction.fitness.contracts.accounts.profile.publicdata.v1.ResolvePublicProfileIdsResponse;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/** Возвращает Challenge публичные профили в порядке подтверждённого состава. */
@Component
@RequiredArgsConstructor
public final class PublicProfileGrpcService extends PublicProfileServiceGrpc.PublicProfileServiceImplBase {
    private final ProfileRepository profiles;

    /** Проверяет пакет и отвечает одной строкой на каждый входной UUID. */
    @Override
    public void resolvePublicProfileIds(ResolvePublicProfileIdsRequest request,
                                       StreamObserver<ResolvePublicProfileIdsResponse> observer) {
        Set<UUID> ids = new LinkedHashSet<>();
        try {
            canonicalId(request.getRequestId());
            for (String value : request.getUserIdsList()) {
                if (!ids.add(canonicalId(value))) {
                    observer.onError(Status.INVALID_ARGUMENT.withDescription("DUPLICATE_USER_ID").asRuntimeException());
                    return;
                }
            }
        } catch (IllegalArgumentException invalid) {
            observer.onError(Status.INVALID_ARGUMENT.withDescription("INVALID_UUID").asRuntimeException());
            return;
        }
        if (ids.isEmpty()) {
            observer.onError(Status.INVALID_ARGUMENT.withDescription("EMPTY_USER_IDS").asRuntimeException());
            return;
        }
        Map<UUID, PublicProfileProjection> found = new HashMap<>();
        try {
            for (PublicProfileProjection row : profiles.findPublicProfiles(ids.toArray(UUID[]::new))) {
                found.put(row.getUserId(), row);
            }
        } catch (DataAccessException failure) {
            observer.onError(Status.UNAVAILABLE.asRuntimeException());
            return;
        }
        ResolvePublicProfileIdsResponse.Builder response = ResolvePublicProfileIdsResponse.newBuilder();
        for (UUID id : ids) {
            PublicProfileResult.Builder item = response.addItemsBuilder().setUserId(id.toString());
            PublicProfileProjection row = found.get(id);
            if (row == null) {
                item.setStatus(PublicProfileResult.Status.NOT_FOUND);
            } else {
                item.setStatus(PublicProfileResult.Status.FOUND)
                    .setPublicProfileId(row.getPublicProfileId().toString()).setNickname(row.getNickname());
            }
        }
        observer.onNext(response.build());
        observer.onCompleted();
    }

    /** Проверяет полную запись UUID строчными буквами. */
    private static UUID canonicalId(String value) {
        UUID id = UUID.fromString(value);
        if (!id.toString().equals(value)) {
            throw new IllegalArgumentException("Invalid UUID");
        }
        return id;
    }
}
