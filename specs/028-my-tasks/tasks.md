# Задачи: Мои задания

> **Спецификация:** [028 — Мои задания](spec.md)  
> **План:** [план реализации](plan.md)  
> **Статус:** approved

## Подготовка

- [x] Согласован [макет](my-tasks.html) с третьей вкладкой и границей Start task.
- [ ] **T001. Закрепить контракт.** После 027 сверить доступные поля со схемой дней. Добавить в OpenAPI одну операцию из [spec.md](spec.md#api-и-контракты), примеры двух турниров, пустого результата и ошибки. Обязательный `currentDay` каждой группы содержит `tasks` с `minItems: 1`.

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
  - [ ] Проверить, что день без упражнений, отсутствующие или противоречивые даты и истёкший турнир исключают соответствующую группу. При пересечении двух дней проверить также случай, когда у одного дня нет упражнений. Вторая корректная группа остаётся в выдаче. Если доступных заданий нет ни в одном турнире, вернуть `items: []`.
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/** Читает личную выдачу одного игрока на один момент серверного времени. */
@Service
@RequiredArgsConstructor
public class MyTasksService {

    private final Clock clock;
    private final MyTasksRepository repository;
    private final PublishedTaskMapper taskMapper;

    /** Для всего ответа выполняется один вызов часов и один SELECT. */
    @Transactional(readOnly = true)
    public MyTasksResponse getMyTasks(UUID playerId) {
        Instant serverTime = clock.instant();
        List<MyTaskRow> rows = repository.findMyTasks(playerId, serverTime);

        Map<UUID, List<MyTaskRow>> rowsByChallenge = rows.stream()
            .collect(Collectors.groupingBy(MyTaskRow::getChallengeId, LinkedHashMap::new, Collectors.toList()));

        List<ChallengeTasks> items = rowsByChallenge.values().stream()
            .filter(group -> hasExpectedWindow(group.getFirst()))
            .map(this::toChallengeTasks)
            .toList();

        return new MyTasksResponse(serverTime, items);
    }

    /** Запрос вернул для группы один открытый день и по одной строке на задание. */
    private ChallengeTasks toChallengeTasks(List<MyTaskRow> rows) {
        MyTaskRow first = rows.getFirst();
        List<PublishedTask> tasks = rows.stream()
            .map(MyTaskRow::getTask)
            .map(taskMapper::toPublishedTask)
            .toList();

        CurrentDay day = new CurrentDay(
            first.getDayNumber(), first.getOpensAt(), first.getDeadlineAt(), tasks);
        return new ChallengeTasks(first.getChallengeId(), first.getTitle(), day);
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
               d.dayNumber    as dayNumber,
               d.opensAt      as opensAt,
               d.deadlineAt   as deadlineAt,
               t              as task
          from ChallengeParticipantEntity p
          join p.challenge c
          join c.days d
          join d.tasks t
         where p.userId = :playerId
           and p.status in (ACTIVE, AWAITING_DECISION)
           and c.status = ACTIVE
           and d.opensAt <= :serverTime
           and :serverTime < d.deadlineAt
           and not exists (
               select other.id from ChallengeDayEntity other
                where other.challenge = c
                  and other.id <> d.id
                  and other.opensAt <= :serverTime
                  and :serverTime < other.deadlineAt
           )
         order by d.deadlineAt, c.id, t.position
        """)
    List<MyTaskRow> findMyTasks(@Param("playerId") UUID playerId,
                                @Param("serverTime") Instant serverTime);
}
```

Каждая строка представляет доступное по времени задание участника. Проверка `not exists` исключает неоднозначное расписание, если в тот же момент открыт второй день. `LinkedHashMap` сохраняет порядок турниров из SQL. При сборке ответа mapper читает поля выбранного задания.

#### `discovery/repository/projection/MyTaskRow.java`

```java
package io.github.returnaction.fitness.challenge.discovery.repository.projection;

import io.github.returnaction.fitness.challenge.program.entity.ChallengeTaskEntity;
import java.time.Instant;
import java.util.UUID;

/** Одно опубликованное задание и сведения об открытом дне его турнира. */
public interface MyTaskRow {

    UUID getChallengeId();
    String getTitle();
    Instant getStartedAt();
    Short getDurationDays();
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
