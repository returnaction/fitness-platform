package io.github.returnaction.fitness.challenge.discovery.client;

import io.github.returnaction.fitness.challenge.discovery.dto.ParticipantProfile;
import io.github.returnaction.fitness.challenge.discovery.exception.DetailUnavailableException;
import io.github.returnaction.fitness.contracts.accounts.profile.publicdata.v1.PublicProfileResult;
import io.github.returnaction.fitness.contracts.accounts.profile.publicdata.v1.PublicProfileServiceGrpc;
import io.github.returnaction.fitness.contracts.accounts.profile.publicdata.v1.ResolvePublicProfileIdsRequest;
import io.github.returnaction.fitness.contracts.accounts.profile.publicdata.v1.ResolvePublicProfileIdsResponse;
import io.grpc.Deadline;
import io.grpc.ManagedChannel;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Получает и проверяет полный пакет публичных профилей через mTLS.
 */
@Component
public final class AccountsProfileClient {
    private final ManagedChannel channel;
    private final PublicProfileServiceGrpc.PublicProfileServiceBlockingStub stub;

    /**
     * Создаёт канал с удостоверением Challenge без повторов вызова.
     */
    @Autowired
    public AccountsProfileClient(@Value("${challenge.accounts-grpc.host}") String host,
                                 @Value("${challenge.accounts-grpc.port}") int port,
                                 @Value("${challenge.accounts-grpc.certificate}") String certificate,
                                 @Value("${challenge.accounts-grpc.private-key}") String privateKey,
                                 @Value("${challenge.accounts-grpc.trust-certificate}") String trustCertificate)
        throws IOException {
        this(NettyChannelBuilder.forAddress(host, port)
            .disableRetry()
            .maxInboundMessageSize(Integer.MAX_VALUE)
            .sslContext(GrpcSslContexts.forClient()
                .trustManager(new File(trustCertificate))
                .keyManager(new File(certificate), new File(privateKey))
                .build())
            .build());
    }

    private AccountsProfileClient(ManagedChannel channel) {
        this.channel = channel;
        this.stub = PublicProfileServiceGrpc.newBlockingStub(channel);
    }

    /**
     * Закрывает канал при остановке Challenge.
     */
    @PreDestroy
    public void close() {
        channel.shutdownNow();
    }

    /**
     * Получает публичные профили одним запросом в порядке переданных ID.
     */
    public List<ParticipantProfile> fetchParticipantProfiles(List<UUID> memberIds,
                                                             String requestId,
                                                             Deadline deadline) {

        var builder = ResolvePublicProfileIdsRequest.newBuilder().setRequestId(requestId);
        for (UUID memberId : memberIds) {
            builder.addUserIds(memberId.toString());
        }
        ResolvePublicProfileIdsRequest request = builder.build();

        try {
            ResolvePublicProfileIdsResponse response = stub.withDeadline(deadline).resolvePublicProfileIds(request);
            return toProfiles(memberIds, request, response.getItemsList());
        } catch (StatusRuntimeException | IllegalArgumentException failure) {
            throw new DetailUnavailableException("profile_unavailable");
        }
    }

    /**
     * Сверяет порядок, статус и публичные поля каждой строки.
     */
    private static List<ParticipantProfile> toProfiles(List<UUID> memberIds,
                                                       ResolvePublicProfileIdsRequest request,
                                                       List<PublicProfileResult> items) {

        if (items.size() != memberIds.size()) throw new DetailUnavailableException("profile_unavailable");

        List<ParticipantProfile> profiles = new ArrayList<>(items.size());

        for (int index = 0; index < items.size(); index++) {
            UUID userId = memberIds.get(index);
            PublicProfileResult item = items.get(index);

            if (!request.getUserIds(index).equals(item.getUserId()) ||
                item.getStatus() != PublicProfileResult.Status.FOUND ||
                item.getNickname().isBlank() ||
                !item.hasPublicProfileId()) {
                throw new DetailUnavailableException("profile_unavailable");
            }
            UUID publicProfileId = UUID.fromString(item.getPublicProfileId());
            profiles.add(new ParticipantProfile(userId, publicProfileId, item.getNickname()));
        }
        return profiles;
    }
}
