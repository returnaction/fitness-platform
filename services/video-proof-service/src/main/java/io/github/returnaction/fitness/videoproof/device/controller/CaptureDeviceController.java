package io.github.returnaction.fitness.videoproof.device.controller;

import io.github.returnaction.fitness.videoproof.device.dto.RegisterDeviceRequest;
import io.github.returnaction.fitness.videoproof.device.dto.RegisterDeviceResponse;
import io.github.returnaction.fitness.videoproof.device.dto.RegistrationChallengeResponse;
import io.github.returnaction.fitness.videoproof.device.service.DeviceRegistrationResult;
import io.github.returnaction.fitness.videoproof.device.service.DeviceRegistrationService;
import io.github.returnaction.fitness.videoproof.device.service.RegistrationChallengeResult;
import io.github.returnaction.fitness.videoproof.device.service.RegistrationChallengeService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Принимает запросы регистрации устройства авторизованного игрока.
 */
@RestController
@RequestMapping("/api/v1/video-proof/devices")
@RequiredArgsConstructor
public class CaptureDeviceController {

    private final DeviceRegistrationService deviceRegistrationService;
    private final RegistrationChallengeService registrationChallengeService;

    /**
     * Возвращает 201 при новой выдаче и 200 при повторе с тем же ключом.
     */
    @PostMapping("/registration-challenges")
    public ResponseEntity<RegistrationChallengeResponse> createDeviceRegistrationChallenge(
        @AuthenticationPrincipal UUID userId,
        @RequestHeader("Idempotency-Key") UUID idempotencyKey) {

        RegistrationChallengeResult result = registrationChallengeService.issue(userId, idempotencyKey);
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
            .cacheControl(CacheControl.noStore())
            .body(result.response());
    }

    /** Возвращает 201 после регистрации ключа или 200 при подтверждённом повторе. */
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<RegisterDeviceResponse> registerCaptureDevice(
        @AuthenticationPrincipal UUID userId,
        @Valid @RequestBody RegisterDeviceRequest request) {

        DeviceRegistrationResult result = deviceRegistrationService.registerDevice(userId, request);
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
            .cacheControl(CacheControl.noStore())
            .body(result.response());
    }
}
