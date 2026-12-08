package io.github.returnaction.fitness.challenge.discovery.client;

import io.github.returnaction.fitness.challenge.discovery.dto.ChallengeDetail.Participant;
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
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

/** Получает и проверяет полный пакет публичных профилей через mTLS. */
@Component
@Lazy
@Slf4j
public final class PublicProfileClient {
    private final ManagedChannel channel;
    private final PublicProfileServiceGrpc.PublicProfileServiceBlockingStub stub;

    /** Создаёт канал с удостоверением Challenge без повторов вызова. */
    public PublicProfileClient(@Value("${challenge.accounts-grpc.host}") String host,
                               @Value("${challenge.accounts-grpc.port}") int port,
                               @Value("${challenge.accounts-grpc.certificate}") String certificate,
                               @Value("${challenge.accounts-grpc.private-key}") String privateKey,
                               @Value("${challenge.accounts-grpc.trust-certificate}") String trust) throws IOException {
        channel = NettyChannelBuilder.forAddress(host, port).disableRetry()
            // Полный состав приходит одним protobuf-сообщением.
            .maxInboundMessageSize(Integer.MAX_VALUE)
            .sslContext(GrpcSslContexts.forClient().trustManager(new File(trust))
                .keyManager(new File(certificate), new File(privateKey)).build())
            .build();
        stub = PublicProfileServiceGrpc.newBlockingStub(channel);
    }

    /** Возвращает состав только после проверки всех результатов одного RPC. */
    public List<Participant> resolve(List<UUID> members, UUID creator, String requestId, Deadline deadline) {
        long started = System.nanoTime();
        ResolvePublicProfileIdsRequest request = ResolvePublicProfileIdsRequest.newBuilder()
            .setRequestId(requestId).addAllUserIds(members.stream().map(UUID::toString).toList()).build();
        try {
            ResolvePublicProfileIdsResponse response = stub.withDeadline(deadline).resolvePublicProfileIds(request);
            List<Participant> result = participants(request, response, creator);
            log.info("resolve_profiles request_id={} count={} duration_ms={} outcome=ok", requestId, members.size(),
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
            return result;
        } catch (StatusRuntimeException | InvalidProfileResult failure) {
            String reason = failure instanceof StatusRuntimeException rpc ? rpc.getStatus().getCode().name()
                : failure.getMessage();
            log.warn("resolve_profiles request_id={} count={} duration_ms={} outcome=failure reason={}", requestId,
                members.size(), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started), reason);
            throw new DetailUnavailableException("profile_unavailable");
        }
    }

    /** Сверяет порядок, статус и публичные поля каждой строки. */
    private static List<Participant> participants(ResolvePublicProfileIdsRequest request,
                                                  ResolvePublicProfileIdsResponse response, UUID creator) {
        if (response.getItemsCount() != request.getUserIdsCount()) {
            throw new InvalidProfileResult("INVALID_COUNT");
        }
        List<Participant> result = new ArrayList<>(response.getItemsCount());
        Set<String> memberIds = new HashSet<>(request.getUserIdsList());
        Set<UUID> publicIds = new HashSet<>();
        for (int index = 0; index < response.getItemsCount(); index++) {
            PublicProfileResult item = response.getItems(index);
            if (!item.getUserId().equals(request.getUserIds(index))) {
                throw new InvalidProfileResult("INVALID_USER_ID");
            }
            if (item.getStatus() == PublicProfileResult.Status.NOT_FOUND && !item.hasNickname()
                && !item.hasPublicProfileId()) {
                throw new InvalidProfileResult("PROFILE_REPAIR_REQUIRED");
            }
            String nickname = item.getNickname();
            if (item.getStatus() != PublicProfileResult.Status.FOUND || nickname.isBlank()
                || nickname.codePointCount(0, nickname.length()) > 30 || !item.hasPublicProfileId()) {
                throw new InvalidProfileResult("INVALID_FIELDS");
            }
            UUID publicId = publicId(item.getPublicProfileId());
            if (memberIds.contains(item.getPublicProfileId())) {
                throw new InvalidProfileResult("INTERNAL_ID_AS_PUBLIC_ID");
            }
            if (!publicIds.add(publicId)) {
                throw new InvalidProfileResult("DUPLICATE_PUBLIC_ID");
            }
            result.add(new Participant(publicId, nickname, item.getUserId().equals(creator.toString())));
        }
        return result;
    }

    /** Проверяет каноническую запись, исключая полученное значение из диагностики. */
    private static UUID publicId(String value) {
        UUID id;
        try {
            id = UUID.fromString(value);
        } catch (IllegalArgumentException invalid) {
            throw new InvalidProfileResult("INVALID_PUBLIC_ID");
        }
        if (!id.toString().equals(value)) {
            throw new InvalidProfileResult("INVALID_PUBLIC_ID");
        }
        return id;
    }

    /** Несоответствие ответа контракту с безопасным диагностическим кодом. */
    private static final class InvalidProfileResult extends RuntimeException {
        private InvalidProfileResult(String reason) {
            super(reason);
        }
    }

    /** Закрывает канал при остановке Challenge. */
    @PreDestroy
    public void close() {
        channel.shutdownNow();
    }
}
