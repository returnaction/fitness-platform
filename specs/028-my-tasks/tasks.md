# Задачи: Мои задания

> **Спецификация:** [028 — Мои задания](spec.md)  
> **План:** [план реализации](plan.md)  
> **Статус:** approved

## Подготовка

- [x] Согласован [макет](my-tasks.html) с третьей вкладкой и границей Start task.
- [ ] **T001. Закрепить контракт.** После 027 сверить доступные поля со схемой дней. Добавить в OpenAPI одну операцию из [spec.md](spec.md#api-и-контракты), примеры двух турниров, пустого результата и ошибки. Обязательный `currentDay` каждой группы содержит `tasks` с `minItems: 1`. Вынести ответное задание карточки в `components/schemas/PublishedTask` и сослаться на него из обоих GET. Сохранить ограничения существующей карточки и отдельную входную схему `Task` публикации.

Пример поля `currentDay.tasks` в My Tasks после выделения общей схемы в `challenge-v1.yaml`.

```yaml
tasks:
  type: array
  minItems: 1
  maxItems: 10
  items:
    $ref: '#/components/schemas/PublishedTask'
```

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

- [ ] **T003. Прочитать задания в Challenge.** [Java-код по файлам](#t003-код-чтения-my-tasks). Реализовать [путь от контроллера до репозитория и обратно](plan.md#путь-запроса-в-challenge-service). В `MyTasksService` один раз получить `clock.instant()` и передать это значение в `findCurrentTasks(playerId, now)` и в ответ. Выполнить один SELECT с интерфейсом `MyTaskRow` без `select new`, в `@Transactional(readOnly = true)`. Не вводить `databaseTime()`, отдельный `ChallengeSchedule` или повышенную изоляцию. Собрать группы по UUID и переиспользовать `PublishedTaskReader` в публичной карточке без изменения её JSON.
  - [ ] На PostgreSQL подтвердить один SQL SELECT для двух турниров Бори, без дополнительных чтений при сборке DTO. Чужие задания и задания выбывшего участника не возвращаются.
  - [ ] Подготовить данные по 027 с участием `ACTIVE` и последовательными интервалами ровно по 24 часа. Зафиксировать `Clock` и проверить время непосредственно перед 19:05 и ровно в 19:05. Проверить `AWAITING_DECISION` и `serverTime` при пустой выдаче.
  - [ ] Проверить, что день без упражнений, отсутствующая граница и истёкший последний день исключают соответствующую группу. Если заданий нет ни в одном турнире, вернуть `items: []`.
  - [ ] Сверить JSON одного задания в карточке и в My Tasks. Отдельно проверить `PublishedTaskReader` на двух снимках с разными целями. Ожидается цель из `target_snapshot`.
  - [ ] После подключения обработчика проверить успешный GET через Gateway и Spring Security на данных игрока (HTTP 200).

### T003. Код чтения My Tasks

Ниже приведён согласованный вариант для реализации. Корень путей — `services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/`. Для новых файлов приведены классы целиком, для существующих — изменения внутри класса. До выполнения T003 этот раздел остаётся проектом кода.

**Пример Бори.** Контроллер получает UUID из сессии. Сервис запрашивает открытые задания дуэли и группы на один момент. Репозиторий возвращает строки, сервис собирает две группы с тремя заданиями, Spring отдаёт JSON. Порядок чтения кода — контроллер, сервис, запрос, преобразование в ответ.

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
import io.github.returnaction.fitness.challenge.discovery.repository.MyTasksRepository;
import io.github.returnaction.fitness.challenge.discovery.repository.projection.MyTaskRow;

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
    private final MyTasksRepository myTasksRepository;
    private final PublishedTaskReader taskReader;

    /** Возвращает задания активных турниров игрока на один момент времени. */
    @Transactional(readOnly = true)
    public MyTasksResponse getMyTasks(UUID playerId) {
        Instant now = clock.instant();
        List<MyTaskRow> tasks = myTasksRepository.findCurrentTasks(playerId, now);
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

    /** Возвращает задания открытых дней в порядке срока, турнира и позиции. */
    @Query("""
        select challenge.id          as challengeId,
               challenge.title       as challengeTitle,
               programDay.dayNumber  as dayNumber,
               programDay.opensAt    as opensAt,
               programDay.deadlineAt as deadlineAt,
               task                  as task
          from ChallengeParticipantEntity participant
          join participant.challenge challenge
          join challenge.days programDay
          join programDay.tasks task
         where participant.userId = :playerId
           and participant.status in (ACTIVE, AWAITING_DECISION)
           and challenge.status = ACTIVE
           and programDay.opensAt <= :now
           and :now < programDay.deadlineAt
         order by programDay.deadlineAt, challenge.id, task.position
        """)
    List<MyTaskRow> findCurrentTasks(@Param("playerId") UUID playerId,
                                     @Param("now") Instant now);
}
```

Одна строка соответствует одному открытому заданию. Расписание записано при старте по 027, включая общую границу соседних дней. В JPQL проверяется только принадлежность текущего момента сохранённому интервалу. Для порядка групп важны `order by` и `LinkedHashMap`.

#### `discovery/repository/projection/MyTaskRow.java`

```java
package io.github.returnaction.fitness.challenge.discovery.repository.projection;

import io.github.returnaction.fitness.challenge.program.entity.ChallengeTaskEntity;
import java.time.Instant;
import java.util.UUID;

/** Одно опубликованное задание и сведения об открытом дне его турнира. */
public interface MyTaskRow {

    UUID getChallengeId();
    String getChallengeTitle();
    short getDayNumber();
    Instant getOpensAt();
    Instant getDeadlineAt();
    ChallengeTaskEntity getTask();
}
```

#### `discovery/service/PublishedTaskReader.java`

```java
package io.github.returnaction.fitness.challenge.discovery.service;

import io.github.returnaction.fitness.challenge.discovery.dto.PublishedTask;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeTaskEntity;
import io.github.returnaction.fitness.challenge.program.snapshot.TaskSnapshot;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Читает опубликованное задание для карточки и My Tasks из двух JSON-снимков. */
@Component
@RequiredArgsConstructor
public class PublishedTaskReader {

    private final ObjectMapper objectMapper;

    /** Читает инструкцию и цель, сохранённые при публикации. */
    public PublishedTask read(ChallengeTaskEntity task) {
        TaskSnapshot exercise = objectMapper.readValue(task.getExerciseSnapshot(), TaskSnapshot.class);
        TaskSnapshot.Target target = objectMapper.readValue(task.getTargetSnapshot(), TaskSnapshot.Target.class);

        return new PublishedTask(
            task.getId(),
            task.getPosition(),
            exercise.exerciseId(),
            exercise.variationId(),
            exercise.exerciseName(),
            exercise.variationName(),
            exercise.description(),
            exercise.instructions(),
            target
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

    /** Турнир с доступными сейчас заданиями игрока. */
    public record ChallengeTasks(UUID challengeId, String title, CurrentDay currentDay) {
        public ChallengeTasks {
            Objects.requireNonNull(currentDay);
        }
    }

    /** Границы дня передаются в UTC, упражнения идут в порядке position. */
    public record CurrentDay(int dayNumber, Instant opensAt, Instant deadlineAt, List<PublishedTask> tasks) {
        public CurrentDay {
            tasks = List.copyOf(tasks);
            if (tasks.isEmpty()) {
                throw new IllegalArgumentException("Для текущего дня требуется хотя бы одно задание");
            }
        }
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

В `discovery/service/ChallengeQueryService.java` внедрить общий `PublishedTaskReader` из того же пакета. Удалить прежнюю зависимость `ObjectMapper`, приватный метод `task(...)` и его лишние импорты. Сохранить остальные шаги и текущую транзакцию чтения карточки.

```java
private final PublishedTaskReader taskReader;
```

```java
List<ChallengeDetail.Day> days = challengeRepo.findProgram(challengeId).stream()
    .map(day -> new ChallengeDetail.Day(
        day.getDayNumber(),
        day.getOpensAt(),
        day.getDeadlineAt(),
        day.getTasks().stream().map(taskReader::read).toList()))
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
