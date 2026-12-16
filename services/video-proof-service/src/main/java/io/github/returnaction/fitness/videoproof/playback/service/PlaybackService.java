package io.github.returnaction.fitness.videoproof.playback.service;

import com.google.protobuf.util.Timestamps;
import io.github.returnaction.fitness.contracts.moderation.playback.access.v1.CheckPlaybackAccessRequest;
import io.github.returnaction.fitness.contracts.moderation.playback.access.v1.CheckPlaybackAccessResponse;
import io.github.returnaction.fitness.contracts.moderation.playback.access.v1.PlaybackGrant;
import io.github.returnaction.fitness.videoproof.playback.client.PlaybackAccessClient;
import io.github.returnaction.fitness.videoproof.playback.configuration.ModerationGrpcProperties;
import io.github.returnaction.fitness.videoproof.playback.dto.PlaybackResponse;
import io.github.returnaction.fitness.videoproof.playback.exception.PlaybackNotFoundException;
import io.github.returnaction.fitness.videoproof.playback.exception.PlaybackUnavailableException;
import io.github.returnaction.fitness.videoproof.playback.repository.PlaybackAssetRepository;
import io.github.returnaction.fitness.videoproof.processing.service.PlaybackAsset;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingFailure;
import io.github.returnaction.fitness.videoproof.processing.storage.PlaybackStorage;
import io.grpc.StatusRuntimeException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** При каждом обращении заново проверяет доступ, затем выдаёт ссылку на точную версию файла. */
@Service
@RequiredArgsConstructor
public class PlaybackService {
    private static final int GENERATION = 1;

    private final PlaybackAccessClient playbackAccessClient;
    private final ModerationGrpcProperties moderationGrpcProperties;
    private final PlaybackAssetRepository playbackAssetRepo;
    private final PlaybackStorage playbackStorage;
    private final Clock clock;

    /** Между gRPC и S3 только короткая транзакция чтения собственной БД. */
    public PlaybackResponse issue(UUID userId, UUID sessionId, String requestId, UUID assetId,
                                  UUID caseId, Long deadlineMillis) {
        CheckPlaybackAccessRequest request = CheckPlaybackAccessRequest.newBuilder()
            .setRequestId(requestId)
            .setSubjectUserId(userId.toString())
            .setSessionId(sessionId.toString())
            .setCaseId(caseId.toString())
            .setAssetId(assetId.toString())
            .setAssetGeneration(GENERATION)
            .build();

        Instant start = clock.instant();
        Duration budget = Duration.ofSeconds(moderationGrpcProperties.deadlineSeconds());
        Instant deadline = deadlineMillis == null ? start.plus(budget) : Instant.ofEpochMilli(deadlineMillis);
        long timeoutMillis = Math.min(budget.toMillis(), Duration.between(start, deadline).toMillis());
        if (timeoutMillis <= 0) {
            throw new PlaybackUnavailableException();
        }

        UUID submissionId = checkAccess(request, timeoutMillis, start);
        PlaybackAsset asset = playbackAssetRepo.findAccepted(assetId, submissionId)
            .orElseThrow(PlaybackNotFoundException::new);
        try {
            return playbackStorage.issueLink(submissionId, asset, deadline);
        } catch (ProcessingFailure failure) {
            throw new PlaybackUnavailableException();
        }
    }

    /** Неизвестный ответ или неполный ALLOW не доказывают право и не подтверждают отказ. */
    private UUID checkAccess(CheckPlaybackAccessRequest request, long timeoutMillis, Instant start) {
        try {
            CheckPlaybackAccessResponse response = playbackAccessClient.check(request, timeoutMillis);
            if (response.hasDeny()) {
                switch (response.getDeny()) {
                    case CASE_CLOSED, ADMISSION_INACTIVE, ASSET_MISMATCH -> throw new PlaybackNotFoundException();
                    default -> throw new PlaybackUnavailableException();
                }
            }
            PlaybackGrant grant = response.getAllow();
            if (!grant.getCaseId().equals(request.getCaseId()) || !grant.getAssetId().equals(request.getAssetId())
                || grant.getAssetGeneration() != GENERATION || grant.getAdmissionVersion() < 1
                || !grant.hasCheckedAt() || !Timestamps.isValid(grant.getCheckedAt())) {
                throw new PlaybackUnavailableException();
            }
            Instant checkedAt = Instant.ofEpochSecond(grant.getCheckedAt().getSeconds(), grant.getCheckedAt().getNanos());
            if (checkedAt.toEpochMilli() < start.toEpochMilli() || checkedAt.toEpochMilli() > clock.millis()) {
                throw new PlaybackUnavailableException();
            }
            canonicalUuid(grant.getAdmissionId());
            return canonicalUuid(grant.getSubmissionId());
        } catch (StatusRuntimeException | IllegalArgumentException malformedOrUnavailable) {
            throw new PlaybackUnavailableException();
        }
    }

    /** Проверяет обязательные ID, которых нет в исходном запросе. */
    private static UUID canonicalUuid(String value) {
        UUID id = UUID.fromString(value);
        if (!id.toString().equalsIgnoreCase(value)) {
            throw new PlaybackUnavailableException();
        }
        return id;
    }
}
