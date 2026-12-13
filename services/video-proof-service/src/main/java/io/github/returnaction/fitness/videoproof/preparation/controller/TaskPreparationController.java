package io.github.returnaction.fitness.videoproof.preparation.controller;

import io.github.returnaction.fitness.videoproof.preparation.dto.TaskPreparationResponse;
import io.github.returnaction.fitness.videoproof.preparation.service.TaskPreparationService;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Возвращает текущее состояние выполнения задания авторизованным игроком. */
@RestController
@RequestMapping("/api/v1/video-proof/tasks")
public class TaskPreparationController {

    private static final Pattern TASK_ID = Pattern.compile(
        "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private final TaskPreparationService taskPreparationService;

    public TaskPreparationController(TaskPreparationService taskPreparationService) {
        this.taskPreparationService = taskPreparationService;
    }

    /**
     * Определяет следующий экран без создания попытки и выдачи ссылок.
     * Проверяет полную форму UUID до преобразования, поскольку UUID.fromString
     * принимает и сокращённые значения вроде 1-2-3-4-5.
     */
    @GetMapping("/{taskId}/preparation")
    public TaskPreparationResponse getTaskPreparation(
            @AuthenticationPrincipal UUID userId,
            @PathVariable String taskId,
            @RequestHeader(value = "X-Request-Deadline-Millis", required = false) Long deadlineMillis)
            throws ServletRequestBindingException {
        if (!TASK_ID.matcher(taskId).matches()) {
            throw new ServletRequestBindingException("Invalid task UUID.");
        }
        return taskPreparationService.getTaskPreparation(userId, UUID.fromString(taskId), deadlineMillis);
    }
}
