package io.github.returnaction.fitness.videoproof.capture.controller;

import io.github.returnaction.fitness.videoproof.capture.dto.AbortCaptureRequest;
import io.github.returnaction.fitness.videoproof.capture.dto.AbortCaptureResponse;
import io.github.returnaction.fitness.videoproof.capture.dto.CaptureAttemptStatusResponse;
import io.github.returnaction.fitness.videoproof.capture.dto.CreateCaptureAttemptRequest;
import io.github.returnaction.fitness.videoproof.capture.dto.CreateCaptureAttemptResponse;
import io.github.returnaction.fitness.videoproof.capture.dto.FinishCaptureRequest;
import io.github.returnaction.fitness.videoproof.capture.dto.FinishCaptureResponse;
import io.github.returnaction.fitness.videoproof.capture.dto.SignedCaptureRequest;
import io.github.returnaction.fitness.videoproof.capture.dto.StartCaptureResponse;
import io.github.returnaction.fitness.videoproof.capture.service.CaptureAttemptResult;
import io.github.returnaction.fitness.videoproof.capture.service.CaptureAttemptService;
import io.github.returnaction.fitness.videoproof.capture.service.CaptureFinishService;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Команды и восстановление состояния попытки владельца из проверенной сессии. */
@RestController
@RequestMapping("/api/v1/video-proof/capture-attempts")
@RequiredArgsConstructor
public class CaptureAttemptController {
    private final CaptureAttemptService service;
    private final CaptureFinishService captureFinishService;

    /** Для новой попытки возвращает 201, для повтора с сохранённым ключом 200. */
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<CreateCaptureAttemptResponse> createCaptureAttempt(
        @AuthenticationPrincipal UUID userId,
        @RequestHeader("Idempotency-Key") UUID key,
        @RequestHeader(value = "X-Request-Deadline-Millis", required = false) Long deadlineMillis,
        @Valid @RequestBody CreateCaptureAttemptRequest request) {

        CaptureAttemptResult result = service.create(userId, key, request, deadlineMillis);
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
            .cacheControl(CacheControl.noStore()).body(result.response());
    }

    /** Подтверждает старт и выдаёт сохранённое действие INITIAL. */
    @PostMapping(value = "/{attemptId}/start", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<StartCaptureResponse> startCapture(
        @AuthenticationPrincipal UUID userId, @PathVariable UUID attemptId,
        @Valid @RequestBody SignedCaptureRequest request) {

        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(service.start(userId, attemptId, request.signature()));
    }

    /** Возвращает передачу либо 202, пока сервер ожидает решения Challenge. */
    @PostMapping(value = "/{attemptId}/finish", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<FinishCaptureResponse> finishCapture(
        @AuthenticationPrincipal UUID userId, @PathVariable UUID attemptId,
        @RequestHeader("Idempotency-Key") UUID key,
        @RequestHeader(value = "X-Request-Deadline-Millis", required = false) Long deadlineMillis,
        @Valid @RequestBody FinishCaptureRequest request) {

        FinishCaptureResponse result = captureFinishService.finish(userId, attemptId, key, request, deadlineMillis);
        HttpStatus status = result instanceof FinishCaptureResponse.Pending ? HttpStatus.ACCEPTED : HttpStatus.OK;
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(result);
    }

    /** Завершает открытую попытку с причиной или возвращает результат прерывания. */
    @PostMapping(value = "/{attemptId}/abort", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<AbortCaptureResponse> abortCapture(
        @AuthenticationPrincipal UUID userId, @PathVariable UUID attemptId,
        @Valid @RequestBody AbortCaptureRequest request) {

        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.abort(userId, attemptId, request));
    }

    /** Возвращает состояние исходному устройству без изменения сроков. */
    @GetMapping("/{attemptId}")
    public ResponseEntity<CaptureAttemptStatusResponse> getCaptureAttempt(
        @AuthenticationPrincipal UUID userId, @PathVariable UUID attemptId,
        @RequestHeader("X-Device-Id") UUID deviceId, @RequestHeader("X-Device-Signature") String signature) {

        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(service.status(userId, attemptId, deviceId, signature));
    }
}
