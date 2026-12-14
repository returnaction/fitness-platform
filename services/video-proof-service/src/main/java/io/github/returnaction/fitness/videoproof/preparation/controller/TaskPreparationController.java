package io.github.returnaction.fitness.videoproof.preparation.controller;

import io.github.returnaction.fitness.videoproof.preparation.dto.TaskPreparationResponse;
import io.github.returnaction.fitness.videoproof.preparation.service.TaskPreparationService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Возвращает текущее состояние выполнения задания авторизованным игроком.
 */
@RestController
@RequestMapping("/api/v1/video-proof/tasks")
@RequiredArgsConstructor
public class TaskPreparationController {

    private final TaskPreparationService taskPreparationService;

    /**
     * Определяет следующий экран без создания попытки и выдачи ссылок.
     */
    @GetMapping("/{taskId}/preparation")
    public TaskPreparationResponse getTaskPreparation(
        @AuthenticationPrincipal UUID userId,
        @PathVariable UUID taskId,
        @RequestHeader(value = "X-Request-Deadline-Millis", required = false) Long deadlineMillis) {

        return taskPreparationService.getTaskPreparation(userId, taskId, deadlineMillis);
    }
}
