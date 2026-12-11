# Задачи: Мои задания

> **Спецификация:** [028 — Мои задания](spec.md)  
> **План:** [план реализации](plan.md)  
> **Статус:** approved

## Подготовка

- [x] Согласован [макет](my-tasks.html) с третьей вкладкой и границей Start task.
- [ ] **T001. Закрепить контракт.** После 027 сверить доступные поля со схемой дней. Добавить в OpenAPI одну операцию из [spec.md](spec.md#api-и-контракты), примеры двух турниров, пустого результата, недоступного расписания и ошибки.

## Реализация

- [ ] **T002. Разрешить новый GET в Gateway и Challenge.** Зарегистрировать `GET /api/v1/challenges/me/tasks` как `AUTHENTICATED` в Gateway и в `x-gateway-policy.protected-paths` контракта. В Spring Security самого `challenge-service` добавить `.requestMatchers(HttpMethod.GET, "/api/v1/challenges/me/tasks").authenticated()` перед `.anyRequest().denyAll()`. Проверить сопоставление маршрута, требование действительной сессии и отказ Gateway при лишних `userId`, `limit` или `cursor`. Прежние GET списка и карточки оставляют свои правила.

При выполнении T002 добавить элемент рядом с маршрутом `/me` в `services/gateway-service/src/main/java/io/github/returnaction/fitness/gateway/routing/GatewayRouteCatalog.java`.

```java
new GatewayRoute(GET, "/api/v1/challenges/me/tasks", UpstreamId.CHALLENGE, AUTHENTICATED),
```

В `shared/security/SecurityConfiguration.java` сервиса Challenge добавить правило в цепочку перед общим запретом.

```java
.requestMatchers(HttpMethod.GET, "/api/v1/challenges/me/tasks").authenticated()
```

- [ ] **T003. Прочитать задания в Challenge.** [Java-код по файлам](#t003-код-чтения-my-tasks). Реализовать [путь от контроллера до репозитория и обратно](plan.md#путь-запроса-в-challenge-service). В `MyTasksService` один раз получить `clock.instant()` и передать это значение в `findMyTasks` и в ответ. Выполнить один SELECT с интерфейсом `MyTaskRow` без `select new`, в `@Transactional(readOnly = true)`. Не вводить `databaseTime()`, отдельный `ChallengeSchedule` или повышенную изоляцию. Собрать группы по UUID и переиспользовать `PublishedTaskMapper` в публичной карточке без изменения её JSON.
  - [ ] На PostgreSQL подтвердить один SQL SELECT для двух турниров Бори, без дополнительных чтений при сборке DTO. Чужие задания и задания выбывшего участника не возвращаются.
  - [ ] С `Clock.fixed(...)` проверить выдачу непосредственно до 19:05 и ровно в 19:05. Проверить `serverTime` и при пустом списке.
  - [ ] Различить открытый день без упражнений, некорректное расписание у одного из турниров и завершение последнего дня. Повторный GET ничего не записывает.
  - [ ] После подключения обработчика проверить успешный GET через Gateway и Spring Security на данных игрока (HTTP 200).

### T003. Код чтения My Tasks

Ниже приведён согласованный вариант для реализации. Корень путей — `services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/`. Для новых файлов приведены классы целиком, для существующих — изменения внутри класса. До выполнения T003 этот раздел остаётся проектом кода.

**Пример Бори.** Контроллер получает UUID из сессии. Сервис запрашивает расписания дуэли и группы на один момент. Репозиторий возвращает строки, сервис собирает две группы с тремя заданиями, Spring отдаёт JSON. Порядок чтения кода — контроллер, сервис, запрос, преобразование в ответ.

#### `discovery/controller/ChallengeDiscoveryController.java`

Добавить импорты, поле и обработчик в существующий контроллер. На классе уже есть `@RequestMapping("/api/v1/challenges")` и `@RequiredArgsConstructor`.

```java
import io.github.returnaction.fitness.challenge.discovery.dto.MyTasksResponse;
import io.github.returnaction.fitness.challenge.discovery.service.MyTasksService;
```

```java
private final MyTasksService myTasksService;

/** Возвращает текущие задания игрока во всех его активных турнирах. */
@GetMapping("/me/tasks")
public MyTasksResponse getMyTasks(@AuthenticationPrincipal UUID playerId) {
    return myTasksService.getMyTasks(playerId);
}
```

#### `discovery/service/MyTasksService.java`

```java
package io.github.returnaction.fitness.challenge.discovery.service;

import io.github.returnaction.fitness.challenge.discovery.dto.MyTasksResponse;
import io.github.returnaction.fitness.challenge.discovery.dto.MyTasksResponse.ChallengeTasks;
import io.github.returnaction.fitness.challenge.discovery.dto.MyTasksResponse.CurrentDay;
import io.github.returnaction.fitness.challenge.discovery.dto.PublishedTask;
import io.github.returnaction.fitness.challenge.discovery.mapper.PublishedTaskMapper;
import io.github.returnaction.fitness.challenge.discovery.repository.MyTasksRepository;
import io.github.returnaction.fitness.challenge.discovery.repository.projection.MyTaskRow;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/** Читает личную выдачу одного игрока на один момент серверного времени. */
@Service
@RequiredArgsConstructor
public class MyTasksService {

    private static final Comparator<ChallengeTasks> BY_DEADLINE_THEN_ID =
        Comparator.comparing(MyTasksService::deadline, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(group -> group.challengeId().toString());

    private final Clock clock;
    private final MyTasksRepository repository;
    private final PublishedTaskMapper taskMapper;

    /** Для всего ответа выполняется один вызов часов и один SELECT. */
    @Transactional(readOnly = true)
    public MyTasksResponse getMyTasks(UUID playerId) {
        Instant serverTime = clock.instant();
        List<MyTaskRow> rows = repository.findMyTasks(playerId, serverTime);

        Map<UUID, List<MyTaskRow>> rowsByChallenge = rows.stream()
            .collect(Collectors.groupingBy(MyTaskRow::getChallengeId));

        List<ChallengeTasks> items = rowsByChallenge.values().stream()
            .map(group -> toChallengeTasks(group, serverTime))
            .flatMap(Optional::stream)
            .sorted(BY_DEADLINE_THEN_ID)
            .toList();

        return new MyTasksResponse(serverTime, items);
    }

    /** Пустой Optional означает, что последний день корректно завершился. */
    private Optional<ChallengeTasks> toChallengeTasks(List<MyTaskRow> rows, Instant serverTime) {
        MyTaskRow challenge = rows.getFirst();
        List<MyTaskRow> openRows = rows.stream()
            .filter(row -> isOpenAt(row, serverTime))
            .toList();

        if (openRows.isEmpty() && hasFinished(challenge, rows, serverTime)) {
            return Optional.empty();
        }
        if (openRows.isEmpty()) {
            return unavailable(challenge);
        }

        MyTaskRow day = openRows.getFirst();
        boolean overlappingDays = openRows.stream()
            .anyMatch(row -> !day.getDayId().equals(row.getDayId()));
        if (overlappingDays || !hasExpectedWindow(day)) {
            return unavailable(challenge);
        }

        List<PublishedTask> tasks = openRows.stream()
            .map(MyTaskRow::getTask)
            .filter(Objects::nonNull)
            .map(taskMapper::toPublishedTask)
            .toList();

        CurrentDay currentDay = new CurrentDay(
            day.getDayNumber(), day.getOpensAt(), day.getDeadlineAt(), tasks);
        return Optional.of(ChallengeTasks.available(
            challenge.getChallengeId(), challenge.getTitle(), currentDay));
    }

    /** В момент срока уже начинается следующий день, если он есть в программе. */
    private static boolean isOpenAt(MyTaskRow row, Instant time) {
        return row.getDayId() != null
            && row.getOpensAt() != null && !time.isBefore(row.getOpensAt())
            && row.getDeadlineAt() != null && time.isBefore(row.getDeadlineAt());
    }

    /** Проверяет записанные границы дня по фактическому старту из 027. */
    private static boolean hasExpectedWindow(MyTaskRow day) {
        if (day.getStartedAt() == null || day.getDayNumber() == null
                || day.getDayNumber() < 1 || day.getDayNumber() > day.getDurationDays()) {
            return false;
        }
        Instant open = day.getStartedAt().plus(Duration.ofDays(day.getDayNumber() - 1L));
        return open.equals(day.getOpensAt())
            && open.plus(Duration.ofDays(1)).equals(day.getDeadlineAt());
    }

    /** При отсутствии открытых дней JOIN возвращает по одной строке на день программы. */
    private static boolean hasFinished(MyTaskRow challenge, List<MyTaskRow> rows, Instant time) {
        if (challenge.getStartedAt() == null) {
            return false;
        }
        Instant end = challenge.getStartedAt().plus(Duration.ofDays(challenge.getDurationDays()));
        return !time.isBefore(end)
            && rows.size() == challenge.getDurationDays()
            && rows.stream().allMatch(MyTasksService::hasExpectedWindow);
    }

    private static Optional<ChallengeTasks> unavailable(MyTaskRow challenge) {
        return Optional.of(ChallengeTasks.unavailable(challenge.getChallengeId(), challenge.getTitle()));
    }

    private static Instant deadline(ChallengeTasks group) {
        return group.currentDay() == null ? null : group.currentDay().deadlineAt();
    }
}
```

#### `discovery/repository/MyTasksRepository.java`

```java
package io.github.returnaction.fitness.challenge.discovery.repository;

import io.github.returnaction.fitness.challenge.discovery.repository.projection.MyTaskRow;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeEntity;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Читает участия, расписание и задания открытых дней одним запросом. */
public interface MyTasksRepository extends Repository<ChallengeEntity, UUID> {

    @Query("""
        select c.id           as challengeId,
               c.title        as title,
               c.startedAt    as startedAt,
               c.durationDays as durationDays,
               d.id           as dayId,
               d.dayNumber    as dayNumber,
               d.opensAt      as opensAt,
               d.deadlineAt   as deadlineAt,
               t              as task
          from ChallengeParticipantEntity p
          join p.challenge c
          left join c.days d
          left join d.tasks t
                 on d.opensAt <= :serverTime
                and d.deadlineAt > :serverTime
         where p.userId = :playerId
           and p.status in (ACTIVE, AWAITING_DECISION)
           and c.status = ACTIVE
         order by c.id, d.dayNumber, t.position
        """)
    List<MyTaskRow> findMyTasks(@Param("playerId") UUID playerId,
                                @Param("serverTime") Instant serverTime);
}
```

Условие времени стоит в `ON`. Благодаря этому сохраняются строки дней без упражнений и группы без расписания. Для будущих дней придут даты, а в поле `task` будет `null`. При сборке ответа mapper читает только поля полученной сущности, не обращаясь к её ленивым связям.

#### `discovery/repository/projection/MyTaskRow.java`

```java
package io.github.returnaction.fitness.challenge.discovery.repository.projection;

import io.github.returnaction.fitness.challenge.program.entity.ChallengeTaskEntity;
import java.time.Instant;
import java.util.UUID;

/** Строка результата JPQL. При LEFT JOIN поля отсутствующего дня или задания могут быть null. */
public interface MyTaskRow {

    UUID getChallengeId();
    String getTitle();
    Instant getStartedAt();
    Short getDurationDays();
    UUID getDayId();
    Short getDayNumber();
    Instant getOpensAt();
    Instant getDeadlineAt();
    ChallengeTaskEntity getTask();
}
```

#### `discovery/mapper/PublishedTaskMapper.java`

```java
package io.github.returnaction.fitness.challenge.discovery.mapper;

import io.github.returnaction.fitness.challenge.discovery.dto.PublishedTask;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeTaskEntity;
import io.github.returnaction.fitness.challenge.program.snapshot.TaskSnapshot;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Собирает одинаковое представление задания для карточки и для My Tasks. */
@Component
@RequiredArgsConstructor
public class PublishedTaskMapper {

    private final ObjectMapper objectMapper;

    /** Читает инструкцию и цель, сохранённые при публикации. */
    public PublishedTask toPublishedTask(ChallengeTaskEntity entity) {
        TaskSnapshot exercise = objectMapper.readValue(entity.getExerciseSnapshot(), TaskSnapshot.class);
        TaskSnapshot.Target target = objectMapper.readValue(entity.getTargetSnapshot(), TaskSnapshot.Target.class);

        return new PublishedTask(
            entity.getId(), entity.getPosition(), exercise.exerciseId(), exercise.variationId(),
            exercise.exerciseName(), exercise.variationName(), exercise.description(),
            exercise.instructions(), target
        );
    }
}
```

#### `discovery/dto/PublishedTask.java`

```java
package io.github.returnaction.fitness.challenge.discovery.dto;

import io.github.returnaction.fitness.challenge.program.snapshot.TaskSnapshot;
import java.util.UUID;

/** Одно опубликованное задание. taskId обозначает пункт программы конкретного турнира. */
public record PublishedTask(
    UUID taskId,
    short position,
    short exerciseId,
    short variationId,
    String exerciseName,
    String variationName,
    String description,
    String instructions,
    TaskSnapshot.Target target
) {}
```

#### `discovery/dto/MyTasksResponse.java`

```java
package io.github.returnaction.fitness.challenge.discovery.dto;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Задания всех подходящих турниров игрока на момент serverTime. */
public record MyTasksResponse(Instant serverTime, List<ChallengeTasks> items) {

    public MyTasksResponse {
        items = List.copyOf(items);
    }

    /** Группа одного турнира. Поле currentDay обязательно в JSON, включая значение null. */
    public record ChallengeTasks(UUID challengeId, String title,
                                 ScheduleStatus scheduleStatus, CurrentDay currentDay) {

        public static ChallengeTasks available(UUID challengeId, String title, CurrentDay day) {
            return new ChallengeTasks(challengeId, title, ScheduleStatus.AVAILABLE, Objects.requireNonNull(day));
        }

        public static ChallengeTasks unavailable(UUID challengeId, String title) {
            return new ChallengeTasks(challengeId, title, ScheduleStatus.UNAVAILABLE, null);
        }
    }

    /** Границы дня передаются в UTC, упражнения идут в порядке position. */
    public record CurrentDay(int dayNumber, Instant opensAt, Instant deadlineAt, List<PublishedTask> tasks) {
        public CurrentDay {
            tasks = List.copyOf(tasks);
        }
    }

    public enum ScheduleStatus {
        AVAILABLE, UNAVAILABLE
    }
}
```

#### Публичная карточка

В `discovery/dto/ChallengeDetail.java` заменить тип заданий у вложенного `Day`. Удалить прежний вложенный `Task` после перевода ссылок на `PublishedTask`. Поля JSON остаются прежними.

```java
public record Day(short dayNumber, Instant opensAt, Instant deadlineAt, List<PublishedTask> tasks) {
    public Day {
        tasks = List.copyOf(tasks);
    }
}
```

В `discovery/service/ChallengeQueryService.java` внедрить `discovery.mapper.PublishedTaskMapper` вместо `ObjectMapper` и удалить прежний приватный метод `task(...)`. Остальной код метода чтения карточки, включая его текущий уровень изоляции, сохранить.

```java
private final PublishedTaskMapper taskMapper;
```

```java
List<ChallengeDetail.Day> days = challengeRepo.findProgram(challengeId).stream()
    .map(day -> new ChallengeDetail.Day(
        day.getDayNumber(),
        day.getOpensAt(),
        day.getDeadlineAt(),
        day.getTasks().stream().map(taskMapper::toPublishedTask).toList()))
    .toList();
```


- [ ] **T004. Добавить My Tasks во Flutter.** В существующем [разделе Challenges](../../apps/mobile/lib/features/challenges/challenges_screen.dart) добавить третий вариант вкладки и отдельное содержимое для My Tasks. Оставить ChallengeList и его пагинацию для Find и My Challenges. Проверить, что My Tasks вызывает только GET заданий и успешный ответ заменяет прошлую выдачу. В примере Бори одним чтением показать два турнира и три упражнения. Различать пустой результат и ошибку. Проверить жест «потянуть вниз» на экране без строк. Если Боря в 19:00 остался на пустой вкладке, старт группы в 19:05 не запускает новый GET. После жеста выполняется один GET и появляются задания. Push и периодический опрос для обнаружения новых турниров не реализовывать. При смене аккаунта сбрасывать выдачу.
- [ ] **T005. Открыть подробности по taskId.** Показать турнир, день, инструкцию, цель, местный срок и Start task. Сохранить переход к полной программе и возврат. Обновлять данные на известной границе показанного задания и после возврата из фона. Нажатие Start task показывает только локальную подсказку «Начать выполнение пока нельзя». Проверить отсутствие сетевого вызова. Создание сессии, попытки, камеру, загрузку и серверный маршрут старта не реализовывать.

## Проверка и выпуск

- [ ] **T006. Проверить путь Бори.** Пройти [критерии готовности](spec.md#критерии-готовности) в тестах и на телефоне. Проверить различие целей 20 и 10, планку 60 секунд, смену дня и исключение заданий только того турнира, из которого игрок выбыл.
- [ ] **T007. Зафиксировать результат.** Сверить контракт, записать выполненные проверки и ограничения. Изменить статус на implemented только после приёмки. Выпуск и слияние — отдельно.

## Связанные Pull Request

| Задача | Ветка | Pull Request | Статус |
| --- | --- | --- | --- |
| Документация 028 | `53-challenge-drafts-spec` | — | Спецификация согласована, реализация не начата. |
