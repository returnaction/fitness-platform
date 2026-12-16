package io.github.returnaction.fitness.moderation.review.controller;

import io.github.returnaction.fitness.moderation.review.dto.DecisionReceipt;
import io.github.returnaction.fitness.moderation.review.dto.DecisionRequest;
import io.github.returnaction.fitness.moderation.review.dto.ReviewDetail;
import io.github.returnaction.fitness.moderation.review.dto.ReviewPage;
import io.github.returnaction.fitness.moderation.review.exception.ReviewException;
import io.github.returnaction.fitness.moderation.review.service.DecisionService;
import io.github.returnaction.fitness.moderation.review.service.ReviewService;
import io.github.returnaction.fitness.moderation.shared.web.RequestIdFilter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Очередь, карточка и запись решения модератора. */
@RestController
@RequestMapping("/api/v1/moderation/review-cases")
@RequiredArgsConstructor
public class ReviewController {
    private final ReviewService reviewService;
    private final DecisionService decisionService;

    /** Возвращает текущую страницу OPEN. */
    @GetMapping
    public ReviewPage list(@RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit,
                           @RequestParam(required = false) String cursor) {
        return reviewService.list(limit, cursor);
    }

    /** Показывает карточку без назначения. */
    @GetMapping("/{id}")
    public ReviewDetail get(@PathVariable String id) {
        return reviewService.get(uuid(id));
    }

    /** Возвращает 201 и при точном повторе после потери ответа. */
    @PostMapping("/{id}/decisions")
    @ResponseStatus(HttpStatus.CREATED)
    public DecisionReceipt decide(@AuthenticationPrincipal UUID actor,
                                  @PathVariable String id,
                                  @RequestHeader("Idempotency-Key") String key,
                                  @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization,
                                  @RequestAttribute(RequestIdFilter.REQUEST_ID_ATTRIBUTE) UUID requestId,
                                  @Valid @RequestBody DecisionRequest command) {
        return decisionService.decide(actor, uuid(id), uuid(key), requestId, command, authorization);
    }

    /** UUID.fromString допускает сокращённые группы цифр, которых нет в HTTP-контракте. */
    private static UUID uuid(String value) {
        try {
            UUID id = UUID.fromString(value);
            if (id.toString().equalsIgnoreCase(value)) {
                return id;
            }
        } catch (IllegalArgumentException invalid) {
            throw new ReviewException("invalid_request");
        }
        throw new ReviewException("invalid_request");
    }
}
