package io.github.returnaction.fitness.videoproof.upload.controller;

import io.github.returnaction.fitness.videoproof.capture.exception.CaptureException;
import io.github.returnaction.fitness.videoproof.upload.dto.ConfirmPartsRequest;
import io.github.returnaction.fitness.videoproof.upload.dto.ConfirmPartsResponse;
import io.github.returnaction.fitness.videoproof.upload.dto.SubmissionResponse;
import io.github.returnaction.fitness.videoproof.upload.dto.UploadUrlsRequest;
import io.github.returnaction.fitness.videoproof.upload.dto.UploadUrlsResponse;
import io.github.returnaction.fitness.videoproof.upload.service.PartConfirmationService;
import io.github.returnaction.fitness.videoproof.upload.service.SubmissionQueryService;
import io.github.returnaction.fitness.videoproof.upload.service.UploadUrlService;
import java.util.UUID;
import org.springframework.http.CacheControl;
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
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

/** Принимает подписанную партию от исходного устройства владельца передачи. */
@RestController
@RequestMapping("/api/v1/video-proof/submissions")
public class UploadUrlController {
    private final UploadUrlService service;
    private final PartConfirmationService partConfirmationService;
    private final SubmissionQueryService submissionQueryService;
    private final ObjectReader urlsReader;
    private final ObjectReader confirmationReader;

    /** Одной подписи должен соответствовать один однозначный список номеров. */
    public UploadUrlController(UploadUrlService service, PartConfirmationService partConfirmationService,
                               SubmissionQueryService submissionQueryService, ObjectMapper mapper) {
        this.service = service;
        this.partConfirmationService = partConfirmationService;
        this.submissionQueryService = submissionQueryService;
        ObjectReader reader = mapper.reader()
            .with(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        this.urlsReader = reader.forType(UploadUrlsRequest.class);
        this.confirmationReader = reader.forType(ConfirmPartsRequest.class);
    }

    /** Сохраняет байты тела для проверки подписи, включая исходные пробелы JSON. */
    @PostMapping(value = "/{submissionId}/upload-urls", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<UploadUrlsResponse> issueUploadUrls(
        @AuthenticationPrincipal UUID userId, @PathVariable UUID submissionId,
        @RequestHeader("X-Device-Id") UUID deviceId, @RequestHeader("X-Device-Signature") String signature,
        @RequestBody byte[] body) {

        UploadUrlsRequest request = parse(urlsReader, body);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(service.issue(userId, submissionId, deviceId, signature, body, request));
    }

    /** Подтверждает одну партию по исходной подписи операции 13. */
    @PostMapping(value = "/{submissionId}/confirm-parts", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ConfirmPartsResponse> confirmParts(
        @AuthenticationPrincipal UUID userId, @PathVariable UUID submissionId,
        @RequestHeader("X-Device-Id") UUID deviceId, @RequestHeader("X-Device-Signature") String signature,
        @RequestBody byte[] body) {

        ConfirmPartsRequest request = parse(confirmationReader, body);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(partConfirmationService.confirm(userId, submissionId, deviceId, signature, body, request));
    }

    /** Возвращает прогресс по подписи операции 14 без запуска фоновой сверки. */
    @GetMapping("/{submissionId}")
    public ResponseEntity<SubmissionResponse> getVideoSubmission(
        @AuthenticationPrincipal UUID userId, @PathVariable UUID submissionId,
        @RequestHeader("X-Device-Id") UUID deviceId, @RequestHeader("X-Device-Signature") String signature) {

        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(submissionQueryService.read(userId, submissionId, deviceId, signature));
    }

    /** Отклоняет неверный JSON до блокировки регистрации. */
    private static <T> T parse(ObjectReader reader, byte[] body) {
        try {
            T request = reader.readValue(body);
            if (request == null) {
                throw new CaptureException("invalid_request");
            }
            return request;
        } catch (JacksonException invalidBody) {
            throw new CaptureException("invalid_request");
        }
    }
}
