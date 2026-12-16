package io.github.returnaction.fitness.videoproof.playback.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.google.protobuf.util.Timestamps;
import io.github.returnaction.fitness.contracts.moderation.playback.access.v1.CheckPlaybackAccessResponse;
import io.github.returnaction.fitness.contracts.moderation.playback.access.v1.PlaybackDenialCode;
import io.github.returnaction.fitness.contracts.moderation.playback.access.v1.PlaybackGrant;
import io.github.returnaction.fitness.videoproof.playback.client.PlaybackAccessClient;
import io.github.returnaction.fitness.videoproof.playback.configuration.ModerationGrpcProperties;
import io.github.returnaction.fitness.videoproof.playback.exception.PlaybackNotFoundException;
import io.github.returnaction.fitness.videoproof.playback.exception.PlaybackUnavailableException;
import io.github.returnaction.fitness.videoproof.playback.repository.PlaybackAssetRepository;
import io.github.returnaction.fitness.videoproof.processing.storage.PlaybackStorage;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** Проверяет границы доверия к ответу Moderation и остаток времени Gateway. */
@ExtendWith(MockitoExtension.class)
class PlaybackServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");
    private static final UUID ASSET = UUID.randomUUID();
    private static final UUID CASE = UUID.randomUUID();
    @Mock private PlaybackAccessClient playbackAccessClient;
    @Mock private PlaybackAssetRepository playbackAssetRepo;
    @Mock private PlaybackStorage playbackStorage;
    private PlaybackService playbackService;

    @BeforeEach
    void setup() {
        playbackService = new PlaybackService(
            playbackAccessClient,
            new ModerationGrpcProperties("localhost", 9095, "test.crt", "test.key", "ca.crt", 5),
            playbackAssetRepo,
            playbackStorage,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    @Test
    void rejectsExpiredRequestBeforeRpc() {
        assertThatThrownBy(() -> issue(NOW.toEpochMilli())).isInstanceOf(PlaybackUnavailableException.class);
        verifyNoInteractions(playbackAccessClient, playbackAssetRepo, playbackStorage);
    }

    @ParameterizedTest
    @EnumSource(value = PlaybackDenialCode.class, names = {"CASE_CLOSED", "ASSET_MISMATCH", "ADMISSION_INACTIVE"})
    void hidesReasonForDenial(PlaybackDenialCode code) {
        when(playbackAccessClient.check(any(), anyLong()))
            .thenReturn(CheckPlaybackAccessResponse.newBuilder().setDeny(code).build());
        assertThatThrownBy(() -> issue(null)).isInstanceOf(PlaybackNotFoundException.class);
        verifyNoInteractions(playbackAssetRepo, playbackStorage);
    }

    @Test
    void rejectsIncompleteOrStaleGrantBeforeStorage() {
        PlaybackGrant grant = PlaybackGrant.newBuilder()
            .setCaseId(CASE.toString()).setAssetId(ASSET.toString()).setAssetGeneration(1)
            .setSubmissionId(UUID.randomUUID().toString()).setAdmissionId(UUID.randomUUID().toString())
            .setAdmissionVersion(1).setCheckedAt(Timestamps.fromMillis(NOW.toEpochMilli())).build();
        reject(grant.toBuilder().clearAdmissionId());
        reject(grant.toBuilder().clearSubmissionId());
        reject(grant.toBuilder().setAdmissionVersion(0));
        reject(grant.toBuilder().setAssetGeneration(2));
        reject(grant.toBuilder().setAssetId(UUID.randomUUID().toString()));
        reject(grant.toBuilder().setCaseId(UUID.randomUUID().toString()));
        reject(grant.toBuilder().clearCheckedAt());
        reject(grant.toBuilder().setCheckedAt(Timestamps.fromMillis(NOW.toEpochMilli() - 1)));
        verifyNoInteractions(playbackAssetRepo, playbackStorage);
    }

    private void reject(PlaybackGrant.Builder grant) {
        when(playbackAccessClient.check(any(), anyLong()))
            .thenReturn(CheckPlaybackAccessResponse.newBuilder().setAllow(grant).build());
        assertThatThrownBy(() -> issue(null)).isInstanceOf(PlaybackUnavailableException.class);
    }

    private void issue(Long deadlineMillis) {
        playbackService.issue(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID().toString(),
            ASSET, CASE, deadlineMillis);
    }
}
