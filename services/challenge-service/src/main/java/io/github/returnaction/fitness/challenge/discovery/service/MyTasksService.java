package io.github.returnaction.fitness.challenge.discovery.service;

import io.github.returnaction.fitness.challenge.discovery.dto.MyTasksResponse;
import io.github.returnaction.fitness.challenge.discovery.dto.MyTasksResponse.ChallengeTasks;
import io.github.returnaction.fitness.challenge.discovery.dto.MyTasksResponse.CurrentDay;
import io.github.returnaction.fitness.challenge.discovery.dto.PublishedTask;
import io.github.returnaction.fitness.challenge.discovery.repository.MyTasksRepository;
import io.github.returnaction.fitness.challenge.discovery.repository.projection.MyTaskRow;
import io.github.returnaction.fitness.challenge.progress.service.TaskProgressService;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Читает личную выдачу одного игрока на один момент серверного времени. */
@Service
@RequiredArgsConstructor
public class MyTasksService {

    private final Clock clock;
    private final MyTasksRepository myTasksRepo;
    private final PublishedTaskReader taskReader;

    /** Возвращает задания активных турниров игрока на один момент времени. */
    @Transactional(readOnly = true)
    public MyTasksResponse getMyTasks(UUID playerId) {
        Instant now = clock.instant();
        List<MyTaskRow> tasks = myTasksRepo.findCurrentTasks(playerId, now, TaskProgressService.appealCutoff(now));
        List<ChallengeTasks> challenges = groupByChallenge(tasks);

        return new MyTasksResponse(now, challenges);
    }

    /** Объединяет задания по турнирам в порядке, заданном запросом. */
    private List<ChallengeTasks> groupByChallenge(List<MyTaskRow> tasks) {
        Map<UUID, List<MyTaskRow>> tasksByChallenge = new LinkedHashMap<>();

        for (MyTaskRow task : tasks) {
            tasksByChallenge.computeIfAbsent(task.getChallengeId(), id -> new ArrayList<>())
                .add(task);
        }

        return tasksByChallenge.values().stream()
            .map(this::toChallengeTasks)
            .toList();
    }

    /** У всех заданий группы общий турнир и один открытый день по правилам 027. */
    private ChallengeTasks toChallengeTasks(List<MyTaskRow> tasks) {
        MyTaskRow firstTask = tasks.getFirst();
        List<PublishedTask> publishedTasks = tasks.stream()
            .map(MyTaskRow::getTask)
            .map(taskReader::read)
            .toList();

        CurrentDay currentDay = new CurrentDay(
            firstTask.getDayNumber(),
            firstTask.getOpensAt(),
            firstTask.getDeadlineAt(),
            publishedTasks
        );

        return new ChallengeTasks(
            firstTask.getChallengeId(),
            firstTask.getChallengeTitle(),
            currentDay
        );
    }
}
