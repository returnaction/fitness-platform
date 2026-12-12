# Задачи: Мои задания

> **Спецификация:** [028 — Мои задания](spec.md)  
> **План:** [план реализации](plan.md)  
> **Статус:** implemented

[Результаты B01–B20, F01–F13, сборки и ревью](verification.md).

## Подготовка

**Порядок работы для агента.** 028 зависит от расписания и статусов 027. Перед реализацией сверить их с фактическим кодом и схемой. Если нужной части 027 ещё нет, указать зависимость и не подменять её расчётом дня на телефоне. Работать в пределах разрешённой задачи.

1. Сначала T001 и [T002](#реализация), затем [T003, Java](#t003-код-чтения-my-tasks), [T004, вкладка](#t004-вкладка-my-tasks), [T005, подробности](#t005-подробности-задания) и [T006–T007, приёмка](#проверка-и-выпуск).
2. Брать за основу приведённые примеры. Сверить имена и типы после 027, объяснить существенные отступления. Переиспользовать текущий клиент, авторизацию, карточку и тему Flutter. Не добавлять зависимости, новые слои или миграции без конкретной необходимости.
3. Проверки [B01–B20](#проверки-сервера-и-контракта) и [F01–F13](#проверки-flutter) описывают ожидаемое поведение. Отмечать выполненное только после фактической проверки. Записать пропущенные сценарии и причины.
4. Для каждой проверки назвать действие или сбой, который приводит к исходному состоянию, и наблюдаемое последствие ошибки. Учитывать гарантии публикации, транзакции старта и схемы БД. Не создавать противоречивые данные прямым UPDATE, не вводить обработчики и статусы ради такого теста. Подмена сети, управляемое время и задержка ответа допустимы, когда воспроизводят реальное событие.

- [x] Согласован [макет](my-tasks.html) с третьей вкладкой и границей Start task.
- [x] **T001. Закрепить контракт.** После 027 сверить доступные поля со схемой дней. Добавить в OpenAPI одну операцию из [spec.md](spec.md#api-и-контракты) с `operationId: getMyTasks`, примеры двух турниров, пустого результата и ошибки. Обязательный `currentDay` каждой группы содержит `tasks` с `minItems: 1`. Вынести ответное задание карточки в `components/schemas/PublishedTask` и сослаться на него из обоих GET. Сохранить ограничения существующей карточки и отдельную входную схему `Task` публикации. В [Gateway OpenAPI](../../contracts/openapi/gateway-v1.yaml) добавить ссылку на путь из [Challenge OpenAPI](../../contracts/openapi/challenge-v1.yaml) и включить путь в `x-gateway-policy.protected-paths`. Проверить оба контракта.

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

- [x] **T002. Разрешить новый GET в Gateway и Challenge.** Зарегистрировать `GET /api/v1/challenges/me/tasks` как `AUTHENTICATED` в каталоге маршрутов Gateway по контракту T001. В Spring Security самого `challenge-service` добавить `.requestMatchers(HttpMethod.GET, "/api/v1/challenges/me/tasks").authenticated()` перед `.anyRequest().denyAll()`. Проверить сопоставление маршрута, требование действительной сессии и отказ Gateway при лишних `userId`, `limit` или `cursor`. Прежние GET списка и карточки оставляют свои правила.

При выполнении T002 добавить элемент рядом с маршрутом `/me` в `services/gateway-service/src/main/java/io/github/returnaction/fitness/gateway/routing/GatewayRouteCatalog.java`.

```java
new GatewayRoute(GET, "/api/v1/challenges/me/tasks", UpstreamId.CHALLENGE, AUTHENTICATED),
```

В `shared/security/SecurityConfiguration.java` сервиса Challenge добавить правило в цепочку перед общим запретом.

```java
.requestMatchers(HttpMethod.GET, "/api/v1/challenges/me/tasks").authenticated()
```

- [x] **T003. Прочитать задания в Challenge.** [Java-код по файлам](#t003-код-чтения-my-tasks). Реализовать [путь от контроллера до репозитория и обратно](plan.md#путь-запроса-в-challenge-service). В `MyTasksService` один раз получить `clock.instant()` и передать это значение в `findCurrentTasks(playerId, now)` и в ответ. Выполнить один SELECT с интерфейсом `MyTaskRow` без `select new`, в `@Transactional(readOnly = true)`. Не вводить `databaseTime()`, отдельный `ChallengeSchedule` или повышенную изоляцию. Собрать группы по UUID и переиспользовать `PublishedTaskReader` в публичной карточке без изменения её JSON.
  - [x] На PostgreSQL подтвердить один SQL SELECT для двух турниров Бори, без дополнительных чтений при сборке DTO. Сверить состав для Бори, Ани и Веры по B02, B06 и B12.
  - [x] Подготовить данные по 027 с участием `ACTIVE` и последовательными интервалами ровно по 24 часа. Зафиксировать `Clock` и проверить время непосредственно перед 19:05 и ровно в 19:05. Проверить `serverTime` при пустой выдаче и фактическое время открытия группы после задержки планировщика.
  - [x] На границе последнего дня дуэли проверить смену дня группы. После завершения обеих программ вернуть `items: []`.
  - [x] Сверить JSON одного задания в карточке и в My Tasks. Сравнить с сохранёнными при публикации `exercise_snapshot` и `target_snapshot` по B17–B18.
  - [x] После подключения обработчика проверить успешный GET через Gateway и Spring Security на данных игрока (HTTP 200).

### T003. Код чтения My Tasks

Ниже приведён согласованный вариант для реализации. Корень путей — `services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/`. Для новых файлов приведены классы целиком, для существующих — изменения внутри класса. Примеры фиксируют согласованный проект. В [реализованном запросе](../../services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/discovery/repository/MyTasksRepository.java) дополнительно учтена микросекундная точность PostgreSQL.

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

### T004. Вкладка My Tasks

- [x] **T004. Добавить My Tasks во Flutter.** Подключить отдельный список и одно чтение всех групп. Проверить вход, пустой экран с жестом вниз, ошибку, повтор и замену данных. Не затрагивать пагинацию остальных вкладок.

Пути T004–T005 указаны от [apps/mobile/lib/features/challenges/](../../apps/mobile/lib/features/challenges/). Ниже проект кода. Новые файлы показаны целиком, у существующих указаны места изменения. В T004 строки можно проверить без перехода. В T005 подключить обработчик выбора.

#### Ответ и цель упражнения

В [challenge_detail.dart](../../apps/mobile/lib/features/challenges/challenge_detail.dart) вынести форматирование цели из `ChallengeDay._exercise` в функцию уровня файла. Оба экрана используют одни обозначения.

```dart
String formatTaskGoal(Json target) {
  final unit = switch ((target['metric'], target['unit'])) {
    ('REPETITIONS', 'REP') => 'reps',
    ('DURATION', 'SECOND') => 'seconds',
    _ => throw const FormatException('Unknown exercise goal.'),
  };
  return '${target['value'] as int} $unit';
}
```

Внутри `ChallengeDay` заменить прежний метод целиком.

```dart
static ({String exercise, String variation, String goal}) _exercise(Json task) => (
  exercise: task['exerciseName'] as String,
  variation: task['variationName'] as String,
  goal: formatTaskGoal(task['target'] as Json),
);
```

Новый `my_tasks.dart`. У турнира здесь всегда один открытый день, поэтому его поля можно читать прямо из группы. JSON на сервере сохраняет вложенность `currentDay`. Для отображения достаточно полей ниже. Никаких запросов к каталогу при открытии инструкции.

```dart
import 'catalog.dart';
import 'challenge_detail.dart' show formatTaskGoal;

class MyTasksResponse {
  MyTasksResponse.fromJson(Json json)
    : serverTime = DateTime.parse(json['serverTime'] as String).toUtc(),
      items = List.unmodifiable(
        (json['items'] as List).cast<Json>().map(ChallengeTasks.fromJson),
      );

  final DateTime serverTime;
  final List<ChallengeTasks> items;

  ({ChallengeTasks group, MyTask task})? findTask(String taskId) {
    for (final group in items) {
      for (final task in group.tasks) {
        if (task.taskId == taskId) return (group: group, task: task);
      }
    }
    return null;
  }
}

class ChallengeTasks {
  ChallengeTasks.fromJson(Json json) : this._(json, json['currentDay'] as Json);

  ChallengeTasks._(Json json, Json day)
    : challengeId = json['challengeId'] as String,
      title = json['title'] as String,
      dayNumber = day['dayNumber'] as int,
      deadlineAt = DateTime.parse(day['deadlineAt'] as String).toUtc(),
      tasks = List.unmodifiable(
        (day['tasks'] as List).cast<Json>().map(MyTask.fromJson),
      ) {
    if (tasks.isEmpty) throw const FormatException('Empty task group.');
  }

  final String challengeId;
  final String title;
  final int dayNumber;
  final DateTime deadlineAt;
  final List<MyTask> tasks;
}

class MyTask {
  MyTask.fromJson(Json json)
    : taskId = json['taskId'] as String,
      exercise = json['exerciseName'] as String,
      variation = json['variationName'] as String,
      description = json['description'] as String,
      instructions = json['instructions'] as String,
      goal = formatTaskGoal(json['target'] as Json);

  final String taskId, exercise, variation, description, instructions, goal;
}
```

#### Авторизованный запрос

В [challenge_repository.dart](../../apps/mobile/lib/features/challenges/challenge_repository.dart) импортировать `my_tasks.dart`. Добавить в `ChallengeRepository` рядом с `listMine()` самостоятельный метод. У `_list` есть курсор и другая форма ответа.

```dart
Future<MyTasksResponse> getMyTasks() =>
    _auth.authenticatedRequest((token) async {
      final json = await _api.get(
        '/api/v1/challenges/me/tasks',
        headers: {'Authorization': 'Bearer $token'},
      );
      return MyTasksResponse.fromJson(json);
    });
```

#### Общее состояние двух экранов

Новый `my_tasks_controller.dart`. `ValueNotifier` уведомляет оба виджета при смене состояния. `sessionGeneration` защищает от ответа другого аккаунта. Номер запроса защищает от более раннего чтения того же игрока. При выходе с вкладки сбрасываем состояние. Обновление из фона проходит через тот же метод.

```dart
import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:flutter/widgets.dart';

import 'my_tasks.dart';

class MyTasksController extends ValueNotifier<AsyncSnapshot<MyTasksResponse>> {
  MyTasksController(this._read, this._sameSession)
    : super(const AsyncSnapshot.nothing());

  final Future<MyTasksResponse> Function() _read;
  final bool Function() _sameSession;
  Timer? _timer;
  int _request = 0;
  bool _disposed = false;

  Future<void> refresh() async {
    if (_disposed || !_sameSession()) return;
    final request = ++_request;
    _timer?.cancel();
    value = value.inState(ConnectionState.waiting);

    try {
      final response = await _read();
      if (!_accept(request)) return;

      // Сервер уже отсортировал группы по ближайшему сроку.
      if (response.items.isNotEmpty) {
        final deadline = response.items.first.deadlineAt;
        final delay = deadline.difference(response.serverTime);
        if (delay <= Duration.zero) {
          throw const FormatException('Invalid task deadline.');
        }
        _timer = Timer(delay, refresh);
      }
      value = AsyncSnapshot.withData(ConnectionState.done, response);
    } catch (error, stack) {
      if (_accept(request)) {
        value = AsyncSnapshot.withError(ConnectionState.done, error, stack);
      }
    }
  }

  bool _accept(int request) =>
      !_disposed && request == _request && _sameSession();

  void reset() {
    _request++;
    _timer?.cancel();
    value = const AsyncSnapshot.nothing();
  }

  @override
  void dispose() {
    _disposed = true;
    _timer?.cancel();
    super.dispose();
  }
}
```

Из-за времени доставки ответа таймер может сработать с небольшой задержкой. В 028 он нужен только для обновления. Не вычислять доступность через `DateTime.now()`. При ошибке ждать Retry. При пустом результате ждать жеста, нового входа или возврата из фона. Постоянного опроса нет.

#### Отображение списка

Новый `my_tasks_list.dart`. Один элемент прокрутки на турнир. Внутри до десяти упражнений. На повторном чтении оставляем высоту прежнего списка и блокируем выбор до ответа. Длинные названия, цели и сроки могут переноситься на следующую строку.

```dart
import 'package:flutter/material.dart';

import 'challenge_repository.dart' show challengeError;
import 'my_tasks.dart';
import 'my_tasks_controller.dart';

String taskDeadline(BuildContext context, DateTime utc) {
  final local = utc.toLocal();
  final dates = MaterialLocalizations.of(context);
  final time = dates.formatTimeOfDay(
    TimeOfDay.fromDateTime(local),
    alwaysUse24HourFormat: MediaQuery.alwaysUse24HourFormatOf(context),
  );
  return 'Due ${dates.formatMediumDate(local)} · $time';
}

class TaskReadError extends StatelessWidget {
  const TaskReadError(this.error, this.retry, {super.key});

  final Object error;
  final VoidCallback retry;

  @override
  Widget build(BuildContext context) => Column(
    mainAxisSize: MainAxisSize.min,
    children: [
      Text(challengeError(error)),
      TextButton(onPressed: retry, child: const Text('Retry')),
    ],
  );
}

class MyTasksList extends StatelessWidget {
  const MyTasksList({super.key, required this.controller, this.onOpen});

  final MyTasksController controller;
  final void Function(String taskId, DateTime deadlineAt)? onOpen;

  @override
  Widget build(BuildContext context) => ValueListenableBuilder(
    valueListenable: controller,
    builder: (context, state, _) {
      final loading = state.connectionState != ConnectionState.done;
      final groups = state.data?.items;
      if (loading && (groups == null || groups.isEmpty)) {
        return const SliverToBoxAdapter(child: LinearProgressIndicator());
      }
      if (state.hasError) {
        return SliverToBoxAdapter(
          child: TaskReadError(state.error!, controller.refresh),
        );
      }
      final items = state.requireData.items;
      if (items.isEmpty) {
        return const SliverToBoxAdapter(
          child: Text('No tasks right now. Pull down to refresh.'),
        );
      }
      return SliverList.builder(
        itemCount: items.length,
        itemBuilder: (context, index) => _group(context, items[index], loading),
      );
    },
  );

  Widget _group(BuildContext context, ChallengeTasks group, bool loading) {
    final open = onOpen;
    final due = taskDeadline(context, group.deadlineAt);
    return Card(
      key: ValueKey(group.challengeId),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          if (loading) const LinearProgressIndicator(),
          ListTile(
            title: Text(group.title),
            subtitle: Text('Day ${group.dayNumber} · $due'),
          ),
          for (final task in group.tasks)
            ListTile(
              key: ValueKey(task.taskId),
              title: Text(task.exercise),
              subtitle: Text('${task.variation} · ${task.goal}'),
              trailing: const Icon(Icons.chevron_right),
              enabled: !loading && open != null,
              onTap: loading || open == null
                  ? null
                  : () => open(task.taskId, group.deadlineAt),
            ),
        ],
      ),
    );
  }
}
```

#### Встраивание в Challenges

В [challenge_page.dart](../../apps/mobile/lib/features/challenges/challenge_page.dart) расширить `enum ChallengeSection { find, mine, tasks }`. В [challenges_screen.dart](../../apps/mobile/lib/features/challenges/challenges_screen.dart) импортировать `my_tasks_controller.dart` и `my_tasks_list.dart`. Сохранить `ValueKey((auth, auth.sessionGeneration))`. У `_ChallengesScreenState` добавить `with WidgetsBindingObserver` и объединить код ниже с текущими методами. Существующие поля, `load()`, черновики, история, баланс и публикация сохраняются.

```dart
late final MyTasksController tasks;
bool _background = false;

@override
void initState() {
  super.initState();
  final auth = ref.read(authRepositoryProvider);
  final generation = auth.sessionGeneration;
  tasks = MyTasksController(
    () => ref.read(challengeRepositoryProvider).getMyTasks(),
    () => mounted && auth.sessionGeneration == generation,
  );
  WidgetsBinding.instance.addObserver(this);
  load();
}

void selectSection(ChallengeSection next) {
  if (next == section) return;
  if (section == ChallengeSection.tasks) tasks.reset();
  setState(() => section = next);
  if (next == ChallengeSection.tasks) tasks.refresh();
}

@override
void didChangeAppLifecycleState(AppLifecycleState state) {
  if (state == AppLifecycleState.hidden || state == AppLifecycleState.paused) {
    if (!_background && section == ChallengeSection.tasks) tasks.reset();
    _background = true;
  } else if (state == AppLifecycleState.resumed && _background) {
    _background = false;
    if (section == ChallengeSection.tasks) tasks.refresh();
  }
}

@override
void dispose() {
  WidgetsBinding.instance.removeObserver(this);
  tasks.dispose();
  scroll.dispose();
  super.dispose();
}
```

Обновить метод перехода из результатов вступления. Сохранить сброс прокрутки и обновление списка турниров.

```dart
void showMyChallenges() {
  if (!mounted) return;
  if (scroll.hasClients) scroll.jumpTo(0);
  if (section == ChallengeSection.tasks) tasks.reset();
  setState(() {
    section = ChallengeSection.mine;
    refreshVersion++;
  });
}
```

Существующий `SegmentedButton` заменить следующим фрагментом. На узком экране разрешить перенос текста и проверить доступность всех трёх подписей.

```dart
SegmentedButton<ChallengeSection>(
  showSelectedIcon: false,
  segments: const [
    ButtonSegment(value: ChallengeSection.find, label: Text('Find')),
    ButtonSegment(value: ChallengeSection.mine, label: Text('My challenges')),
    ButtonSegment(value: ChallengeSection.tasks, label: Text('My Tasks')),
  ],
  selected: {section},
  onSelectionChanged: (selection) => selectSection(selection.single),
)
```

В `build` перед `return Scaffold` поместить существующий `CustomScrollView` в переменную `content`. Сохранить `controller: scroll` и первый `SliverPadding` с верхней частью экрана. Задать `physics: showingTasks ? const AlwaysScrollableScrollPhysics() : null`. Второй `SliverPadding` теперь выглядит так.

```dart
// Объявить перед созданием content.
final showingTasks = section == ChallengeSection.tasks;
```

```dart
SliverPadding(
  padding: const EdgeInsets.all(20),
  sliver: showingTasks
      ? MyTasksList(controller: tasks)
      : ChallengeList(
          key: ObjectKey(ref.watch(challengeListRevisionProvider)),
          section: section,
          refreshVersion: refreshVersion,
          publicationRevision: ref.watch(publishedChallengesRevisionProvider),
          onFind: () => selectSection(ChallengeSection.find),
          onMyChallenges: showMyChallenges,
        ),
)
```

В `Scaffold` задать `body` и заменить обработчик существующей иконки обновления в `AppBar`. Не вкладывать второй прокручиваемый список. Не вызывать GET из `build`.

```dart
body: showingTasks
    ? RefreshIndicator(onRefresh: tasks.refresh, child: content)
    : content,
```

```dart
tooltip: showingTasks ? 'Refresh tasks' : 'Refresh challenges',
onPressed: showingTasks ? tasks.refresh : () => setState(() => refreshVersion++),
```

### T005. Подробности задания

- [x] **T005. Открыть задание по taskId.** Связать список и подробности, показать инструкцию, цель, местный срок и Start task. Проверить исчезновение задания после обновления, переход в программу и оба возврата. Кнопка Start task вызывает только локальное сообщение.

#### Переход из списка

В `challenges_screen.dart` импортировать `my_task_screen.dart`. В ветке `showingTasks` заменить `MyTasksList(controller: tasks)` на код ниже. Теперь в `MyTasksList` сделать `onOpen` обязательным (`required this.onOpen`), убрать `?` у типа функции и проверки `open == null` и `open != null`. Оставить блокировку только на время обновления.

```dart
MyTasksList(
  controller: tasks,
  onOpen: (taskId, deadlineAt) {
    Navigator.push<void>(
      context,
      MaterialPageRoute<void>(
        builder: (_) => MyTaskScreen(
          controller: tasks,
          taskId: taskId,
          deadlineAt: deadlineAt,
        ),
      ),
    );
  },
)
```

Маршрут хранит идентификатор и исходный срок. Название упражнения, его положение в массиве и `exerciseId` не идентифицируют задание. Не сохранять выбранный объект отдельной копией. Возврат через `Navigator.pop` сохраняет вкладку и прокрутку. Список после обновления может стать короче.

#### Просмотр программы

В [challenge_detail_screen.dart](../../apps/mobile/lib/features/challenges/challenge_detail_screen.dart) добавить необязательный параметр конструктора `this.programOnly = false` и поле `final bool programOnly;`. Изменить условие вокруг блока `closed` / `_EntryButton`. Входы из Find и My Challenges используют прежнее значение по умолчанию. Сохранить обработку статусов и возвратов из 027. Не подставлять фиктивный `participation`.

```dart
if (!widget.programOnly && widget.participation == null)
  if (closed != null)
    Text(closed)
  else
    _EntryButton(
      detail: detail,
      onMyChallenges: widget.onMyChallenges,
    ),
```

Карточка сама вызывает `detail(id)`. В режиме просмотра на ошибке с возвратом подписать кнопку Back вместо Back to list. Если карточка сообщает о недоступности, её существующий `onUnavailable` запрашивает актуальный список после возврата. Успешный просмотр и обычный возврат не вызывают дополнительных GET заданий.

#### Экран упражнения

Новый `my_task_screen.dart`. При обновлении сначала проверить состояние чтения. Только успешный ответ позволяет объяснить исчезновение задания. Скрыть действие во время загрузки, при ошибке и отсутствии `taskId`. Если на следующем дне опять есть отжимания, старый экран сам на них не переключается.

```dart
import 'package:flutter/material.dart';

import 'challenge_detail_screen.dart';
import 'my_tasks_controller.dart';
import 'my_tasks_list.dart';

class MyTaskScreen extends StatelessWidget {
  const MyTaskScreen({
    super.key,
    required this.controller,
    required this.taskId,
    required this.deadlineAt,
  });

  final MyTasksController controller;
  final String taskId;
  final DateTime deadlineAt;

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('Exercise')),
    body: SafeArea(
      child: ValueListenableBuilder(
        valueListenable: controller,
        builder: (context, state, _) {
          if (state.connectionState != ConnectionState.done) {
            return const Center(child: CircularProgressIndicator());
          }
          if (state.hasError) {
            return ListView(
              padding: const EdgeInsets.all(20),
              children: [TaskReadError(state.error!, controller.refresh)],
            );
          }
          final response = state.requireData;
          final selected = response.findTask(taskId);
          if (selected == null) {
            final expired = !response.serverTime.isBefore(deadlineAt);
            return Center(
              child: Padding(
                padding: const EdgeInsets.all(20),
                child: Text(expired
                    ? 'This task has expired.'
                    : 'This task is no longer available.'),
              ),
            );
          }

          final (:group, :task) = selected;
          final styles = Theme.of(context).textTheme;
          final due = taskDeadline(context, group.deadlineAt);
          return ListView(
            padding: const EdgeInsets.all(20),
            children: [
              Text(group.title, style: styles.titleLarge),
              Text('Day ${group.dayNumber} · $due'),
              const SizedBox(height: 20),
              Text(task.exercise, style: styles.headlineSmall),
              Text(task.variation),
              Text('Goal: ${task.goal}', style: styles.titleLarge),
              if (task.description.isNotEmpty) Text(task.description),
              const SizedBox(height: 16),
              Text('Instructions', style: styles.titleMedium),
              Text(task.instructions),
              const SizedBox(height: 24),
              FilledButton(
                onPressed: () {
                  ScaffoldMessenger.of(context)
                    ..hideCurrentSnackBar()
                    ..showSnackBar(const SnackBar(
                      content: Text('Starting a task is not available yet.'),
                    ));
                },
                child: const Text('Start task'),
              ),
              OutlinedButton(
                onPressed: () => Navigator.push<void>(
                  context,
                  MaterialPageRoute<void>(
                    builder: (_) => ChallengeDetailScreen(
                      id: group.challengeId,
                      programOnly: true,
                      onUnavailable: controller.refresh,
                    ),
                  ),
                ),
                child: const Text('Full program'),
              ),
            ],
          );
        },
      ),
    ),
  );
}
```

**Остановиться на локальной подсказке.** Не добавлять API запуска, пустой клиент на будущее, создание сессии, попытку, камеру, разрешения, загрузку видео или изменение статуса задания.

## Проверка и выпуск

- [x] **T006. Проверить путь Бори.** Пройти [критерии готовности](spec.md#критерии-готовности) в тестах и на телефоне. Проверить различие целей 20 и 10, планку 60 секунд, смену дня и исчезновение только завершившейся дуэли. Для исключения чужих данных повторить чтение от имени Веры.
- [x] **T007. Зафиксировать результат.** Сверить контракт, записать выполненные проверки и ограничения. Изменить статус на implemented только после приёмки. Выпуск и слияние — отдельно.

### Проверки сервера и контракта

Проверки обязательны для приёмки. Один тест может покрыть несколько строк. Для каждой строки указать выполненный тест или конкретную причину пропуска. Примеры ниже предназначены для реализации 028 после 027.

#### Как получить данные Бори

Время примера — Минск (UTC+3), декабрь 2026 года. В изолированной тестовой БД использовать управляемое время. Для ручной проверки на телефоне назначить ближайшие будущие сроки и сохранить относительную последовательность событий. У игроков достаточно монет на ставки. Опубликовать обе программы как PUBLIC со ставкой 100, без переносов. Сохранить выданные `challengeId` и взять `taskId` из программы опубликованного турнира.

| Турнир | Как получить состояние через [027](../027-automatic-challenge-start/spec.md#сценарии) | День 1 | День 2 |
| --- | --- | --- | --- |
| Дуэль с Аней | Аня публикует HEAD_TO_HEAD, WHEN_FULL, 2 места. Боря занимает последнее 10 декабря в 19:05. | Планка 30 секунд | Узкий хват 20 раз |
| Вечерняя группа | Боря публикует GROUP, AT_SCHEDULE на 11 декабря 19:00, минимум 3, максимум 6. Вера и Илья вступают до 19:00. Первое решение планировщика после срока — в 19:05. | Узкий хват 10 раз, затем планка 60 секунд | Узкий хват 15 раз |

В [исходном каталоге](../../services/exercise-catalog-service/src/main/resources/db/changelog/changes/004-seed-initial-exercise-catalog.sql) узкий хват — `exerciseId=2`, `variationId=4`, `REPETITIONS / REP`, от 1 до 100. Планка на предплечьях — `6`, `12`, `DURATION / SECOND`, от 10 до 600. Шаг у обоих 1. В запрос публикации передавать `metric` и `targetValue`, единицу проверять в ответе. Позиции в каждом дне начинаются с 1. Для теста с подменой Catalog взять эти же варианты, диапазоны и инструкции. В [старом тесте карточки](../../services/challenge-service/src/test/resources/acceptance/gateway_challenge_detail.py) другие упражнения и ручной перевод турнира в ACTIVE. Его подготовку статусов не копировать.

На 11 декабря 20:00 (`17:00Z`) у Бори две группы и три задания. У Ани только дуэль, у Веры только группа. В 19:05 **12 декабря** заканчивается вся дуэль и открывается день 2 группы. В 19:05 **13 декабря** заканчивается группа. Смена дня определяется часами без изменения строк программы. Для B01, B04, B05 и вариантов с другим временем использовать независимую подготовку.

| ID | Как воспроизвести | Что проверить |
| --- | --- | --- |
| B01 | Авторизованный игрок ещё ничего не создал и никуда не вступил | 200, `items: []`, `serverTime` равен времени чтения. |
| B02 | С токеном Бори в 20:00 пройти через Gateway в Challenge | 200. Ровно две группы, дни 2 и 1, всего три задания. Общий срок `2026-12-12T16:05:00Z`. |
| B03 | Сопоставить строки узкого хвата из B02 с карточками | При одинаковых ID упражнения и варианта различаются `taskId`. У дуэли 20, у группы 10. |
| B04 | Аня опубликовала дуэль, второе место ещё свободно | В `/me` у Ани OPEN и JOINED. В `/me/tasks` дуэли нет. |
| B05 | В отдельной группе к сроку только Боря и Вера при минимуме 3. Выполнить решение 027 | В `/me` группа CANCELLED, в заданиях её нет. |
| B06 | После старта дуэли запросить её задания от имени Ани и Бори | Автор и вошедший игрок получают один и тот же опубликованный `taskId` дня дуэли. |
| B07 | Прочитать задания в 19:02, когда срок набора группы прошёл, но запуск ещё не выполнен. В 19:05 запустить и повторить GET | Сначала только дуэль. Затем у группы `opensAt` соответствует 19:05, срок завтра в 19:05. |
| B08 | Повторить успешное вступление Бори в дуэль с тем же ключом и тем же телом после старта | По 027 повтор POST возвращает исходный JOINED. В `/me` участие уже ACTIVE. В My Tasks одно задание дуэли без дубликата. |
| B09 | Прочитать 12 декабря в 10:00 и в `16:04:59.999999Z` | В группе всё ещё день 1, обе цели 10 и 60. Цели 15 пока нет. |
| B10 | На тех же данных прочитать в `2026-12-12T16:05:00Z` | Осталась одна группа, день 2, одно задание на 15 с новым `taskId`. Заданий дуэли нет. |
| B11 | Прочитать в `2026-12-13T16:05:00Z` без ручного завершения турниров | 200, `items: []`, актуальный `serverTime`. |
| B12 | Вера открывает публичную карточку активной дуэли, затем личные задания | Карточку читать можно. В заданиях Веры только группа, ID дуэли и её заданий отсутствуют. |
| B13 | Вызвать GET без токена через Gateway и отдельно через цепочку Spring Security Challenge | 401, личные данные не возвращаются. Успешный доступ с токеном доказывает B02. |
| B14 | Через Gateway с токеном Бори по одному передать `userId` Веры, `limit=20`, `cursor` с валидным UUID | На каждый запрос 400 `invalid_request`. Проверяется запрет параметров, их значения корректны. |
| B15 | Имитировать недоступность PostgreSQL на тестовом соединении Challenge, восстановить его и повторить | Сначала 503 `service_unavailable`. После восстановления обычный 200. |
| B16 | В B02 после фиксации данных очистить контекст JPA и включить подсчёт SQL только для чтения My Tasks до выдачи JSON | Один SELECT к данным Challenge для трёх заданий. Отдельно в тесте сервиса проверить один `clock.instant()` и тот же момент в запросе репозитория и ответе. |
| B17 | После публикации запомнить снимки и число обращений к Catalog. Выполнить GET для обоих турниров | По каждому `taskId` инструкция совпадает с `exercise_snapshot.instructions`, цель с `target_snapshot`. Планка имеет `DURATION / 60 / SECOND`. Новых обращений в Catalog нет. |
| B18 | Запросить карточку и My Tasks по одной программе | Сравнить **все** поля одного задания по `taskId`. Сохранить проверку прежней формы JSON карточки по её контракту. |
| B19 | В B02 сроки равны. Во втором прогоне организовать старт дуэли в 18:05 вместо 19:05. Задания группы передать в порядке позиций 2, 1 | При равенстве порядок по UUID турнира как в PostgreSQL, при разных сроках раньше дуэль. В группе порядок позиций 1, 2. |
| B20 | Дважды выполнить GET с одной учётной записью при неизменном времени и составе. На стенде с двумя экземплярами направить чтения через разные экземпляры | Одинаковые ID, цели и сроки. Сравнить до и после строки турниров, дней, заданий и участников. GET ничего не изменил. |

#### Примеры для B01, B13 и B15

В [ChallengeServiceApplicationTest](../../services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/ChallengeServiceApplicationTest.java) уже есть PostgreSQL через Testcontainers, `mvc()` с фильтрами, `bearer(UUID)`, `discoveryPage`, подменяемый `clock` и `CommitFaultDriver`. Следующие методы используют именно их. Они проверяют Challenge напрямую. Отдельно пройти Gateway для B02, B13 и B14. Не использовать тестовый JWT из `bearer` как действующую сессию Gateway.

```java
@Test
void returnsEmptyTasksForPlayerWithoutChallenges() throws Exception {
    Instant now = Instant.parse("2026-12-11T17:00:00Z");
    when(clock.instant()).thenReturn(now);

    JsonNode response = discoveryPage(UUID.randomUUID(), "/me/tasks");

    assertThat(response.get("items").isArray()).isTrue();
    assertThat(response.get("items").size()).isZero();
    assertThat(Instant.parse(response.get("serverTime").asString())).isEqualTo(now);
}

@Test
void requiresAuthenticationForMyTasks() throws Exception {
    mvc().perform(MockMvcRequestBuilders.get("/api/v1/challenges/me/tasks"))
        .andExpect(status().isUnauthorized());
}

@Test
void reportsDatabaseFailureAndReadsTasksAfterRecovery() throws Exception {
    UUID player = UUID.randomUUID();
    String token = bearer(player);
    CommitFaultDriver.fault.set(CommitFaultDriver.Fault.OFFLINE);
    try {
        mvc().perform(MockMvcRequestBuilders.get("/api/v1/challenges/me/tasks")
                .header("Authorization", token))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.error.code").value("service_unavailable"));
    } finally {
        CommitFaultDriver.fault.remove();
    }

    JsonNode response = discoveryPage(player, "/me/tasks");
    assertThat(response.get("items").size()).isZero();
}
```

#### Граница B09–B11 без изменения данных

Следующий метод вызвать из интеграционного теста после подготовки двух программ Бори и фиксации старта по 027. Передать UUID Бори, UUID дуэли и группы, а также UUID задания второго дня группы из её карточки. Время меняется только в тестовом `Clock`. Обе группы имеют одинаковый срок, поэтому в первом ответе нельзя предположить, какая из них будет первой.

```java
private void assertDayChange(UUID playerId, UUID duelId, UUID groupId, UUID dayTwoTaskId) throws Exception {
    Instant deadline = Instant.parse("2026-12-12T16:05:00Z");
    when(clock.instant()).thenReturn(deadline.minusNanos(1_000));

    JsonNode before = discoveryPage(playerId, "/me/tasks").get("items");
    assertThat(before.size()).isEqualTo(2);
    JsonNode duel = currentDay(before, duelId);
    assertThat(duel.get("dayNumber").asInt()).isEqualTo(2);
    assertThat(duel.get("tasks").size()).isEqualTo(1);
    assertThat(duel.get("tasks").get(0).get("target").get("value").asInt()).isEqualTo(20);

    JsonNode dayOne = currentDay(before, groupId);
    assertThat(dayOne.get("dayNumber").asInt()).isEqualTo(1);
    assertThat(dayOne.get("tasks").size()).isEqualTo(2);
    assertThat(dayOne.get("tasks").get(0).get("target").get("value").asInt()).isEqualTo(10);
    assertThat(dayOne.get("tasks").get(1).get("target").get("value").asInt()).isEqualTo(60);

    when(clock.instant()).thenReturn(deadline);
    JsonNode after = discoveryPage(playerId, "/me/tasks").get("items");
    assertThat(after.size()).isEqualTo(1);
    JsonNode dayTwo = currentDay(after, groupId);
    assertThat(dayTwo.get("dayNumber").asInt()).isEqualTo(2);
    assertThat(dayTwo.get("tasks").size()).isEqualTo(1);
    JsonNode task = dayTwo.get("tasks").get(0);
    assertThat(task.get("taskId").asString()).isEqualTo(dayTwoTaskId.toString());
    assertThat(task.get("target").get("value").asInt()).isEqualTo(15);

    when(clock.instant()).thenReturn(Instant.parse("2026-12-13T16:05:00Z"));
    assertThat(discoveryPage(playerId, "/me/tasks").get("items").size()).isZero();
}

private static JsonNode currentDay(JsonNode items, UUID challengeId) {
    for (int i = 0; i < items.size(); i++) {
        JsonNode group = items.get(i);
        if (challengeId.toString().equals(group.get("challengeId").asString())) {
            return group.get("currentDay");
        }
    }
    throw new AssertionError("Турнир отсутствует в My Tasks: " + challengeId);
}
```

### Проверки Flutter

Использовать [my_challenges_test.dart](../../apps/mobile/test/my_challenges_test.dart) и [DiscoveryApi](../../apps/mobile/test/challenge_discovery_test.dart). В `api.requests` попадают чтения турниров и заданий, в `api.gets` отдельно попадает каталог, в `api.posts` — отправки. Сравнивать списки вызовов до и после действия. Проверять обычную действующую сессию. [Штатный повтор после обновления токена](../../apps/mobile/lib/features/auth/auth_repository.dart) не считать вторым нажатием игрока.

Ответы брать из успешных сценариев B01–B12 и контракта T001. Сохранять выданные ID, порядок, все поля `PublishedTask` и реальные времена. Не передавать `nextCursor` в My Tasks. Управлять завершением запросов через `api.pages`, временем — через `tester.pump(Duration(...))`. До ответа пользоваться `pump`, поскольку бесконечный индикатор загрузки не даёт `pumpAndSettle` завершиться.

| ID | Как воспроизвести | Что проверить |
| --- | --- | --- |
| F01 | Дождаться ответа Find, запомнить число вызовов, выбрать My Tasks, перерисовать экран | Один новый GET `/api/v1/challenges/me/tasks`, без предварительного `/me`, карточки и каталога. Отдельно сохранить тесты пагинации прежних вкладок. |
| F02 | Вера участвует только в группе. В 19:00 решение о старте ещё не принято. Оставить пустую вкладку открытой до 19:05 | Видно сообщение об отсутствии заданий. Через 5 минут число запросов не меняется. |
| F03 | После F02 потянуть вниз даже при отсутствии строк. Вернуть ответ Веры после старта. Отдельно нажать иконку обновления | Один GET на каждое действие, одна группа с двумя строками, без дубликатов. |
| F04 | Из B02 открыть узкий хват сначала в дуэли, затем в группе, затем планку | В каждом экране правильные турнир, день, цель и инструкция. У двух одинаковых вариантов инструкция может совпадать, цели 20 и 10 различаются. У планки 60 секунд. |
| F05 | Перед выбором строки сохранить число обращений. Открыть подробности вдали от границы дня | Подробности соответствуют выбранному `taskId`, счётчики запросов не меняются. |
| F06 | На открытом задании нажать Start task | Появляется только подсказка. Экран остаётся, нет GET, POST, запроса разрешений или попытки. |
| F07 | В группе нажать Full program и раскрыть день 2 | Один GET карточки по ID группы. Видна цель 15. В программе нет вступления и Start task. Обычная карточка из My Challenges по-прежнему открывается. |
| F08 | На небольшом экране прокрутить до строки, запомнить её координату. Открыть задание, программу и дважды вернуться | Сначала то же задание, затем та же вкладка и позиция строки при неизменных данных. Проверить, что до открытия была ненулевая прокрутка. |
| F09 | В 19:04 12 декабря открыть 10 повторений группы из B09. Продвинуть время к 19:05, задержать ответ, затем вернуть B10 | Один GET на два совпавших срока. Во время чтения кнопка скрыта. Потом виден истёкший срок. После возврата только группа с целью 15, дуэли нет. Новое задание само не открывается. |
| F10 | Во время чтения сменить сессию Бори на сессию Веры через `FitnessApp`, завершить прежний запрос последним. Повторить выход с открытыми подробностями при потере сессии | Старая дуэль не появляется у Веры. Личные маршруты Бори закрыты, его таймер больше не вызывает GET. |
| F11 | Вера обновила список перед стартом, ответ A задержан. После старта снова нажала обновление, ответ B пришёл первым. Завершить A прежним пустым ответом или сетевой ошибкой | Остаются группа из B и её таймер. Нет пустого состояния и ошибки от A. |
| F12 | При проверке открытого задания в F09 вернуть ошибку сети. Нажать Retry после восстановления и вернуть B10 | Сначала ошибка и повтор без старой кнопки. После одного повтора виден истёкший срок. Ошибка сама по себе не означает истечение. |
| F13 | На телефоне открыть один ответ со сроком `2026-12-12T16:05:00Z` при системной зоне Минска и затем UTC. Заново открыть экран после смены зоны | В списке и подробностях местное время соответственно 19:05 и 16:05 в формате устройства. Тот же день и `taskId`. |

#### Пример для F01–F03

В [my_challenges_test.dart](../../apps/mobile/test/my_challenges_test.dart) поместить тест внутрь `main` рядом с текущими `testWidgets`. Существующий `start` сам доходит до My Challenges, поэтому сначала завершить это чтение. При реализации сохранить в `apps/mobile/test/fixtures/my_tasks_vera.json` тело успешного GET Веры сразу после старта группы из B07 на тестовых данных. Без токенов, HTTP-заголовков и персональных данных реальных пользователей. Проверить его по схеме T001. В нём только группа с двумя заданиями. Это новый тестовый файл для T004. Для локального `flutter test` добавить импорты `dart:convert` и `dart:io`. Если 027 изменит форму `/me`, использовать актуальную подготовку этой страницы.

```dart
testWidgets('empty My Tasks waits for a manual refresh', (tester) async {
  final file = File('test/fixtures/my_tasks_vera.json');
  final afterStart = jsonDecode(file.readAsStringSync()) as Json;
  final group = (afterStart['items'] as List).single as Json;
  await start(tester);
  await page(tester, [
    {
      ...mine(group['challengeId'] as String, group['title'] as String),
      'joined': 3,
      'maxParticipants': 6,
      'stakeAmount': 100,
      'scheduledAt': '2026-12-11T16:00:00Z',
    },
  ]);

  const path = '/api/v1/challenges/me/tasks';
  final before = api.requests.length;
  final catalogReads = api.gets.length;
  await tester.tap(find.text('My Tasks'));
  await tester.pump();
  expect(api.requests.skip(before), [path]);
  expect(api.gets.length, catalogReads);
  api.pages.last.complete({
    'serverTime': '2026-12-11T16:00:00Z',
    'items': [],
  });
  await tester.pumpAndSettle();

  expect(find.text('No tasks right now. Pull down to refresh.'), findsOneWidget);
  await tester.pump(const Duration(minutes: 5));
  expect(api.requests.skip(before), [path]);

  await tester.drag(find.byType(RefreshIndicator), const Offset(0, 400));
  await tester.pump();
  await tester.pump(const Duration(milliseconds: 300));
  expect(api.requests.skip(before), [path, path]);
  api.pages.last.complete(afterStart);
  await tester.pumpAndSettle();
  expect(api.requests.skip(before), [path, path]);
  expect(find.text(group['title'] as String), findsOneWidget);
  expect(find.textContaining('10 reps'), findsOneWidget);
  expect(find.textContaining('60 seconds'), findsOneWidget);
});
```

Для F11 повторить подготовку пустой вкладки прямо перед стартом. В качестве A и B использовать два нажатия иконки Refresh tasks по разные стороны границы старта. Завершить ответы в обратном порядке. В коде ниже `api` и `afterStart` те же, что выше. Интервал между запросами меньше сетевого тайм-аута.

```dart
await tester.tap(find.byTooltip('Refresh tasks'));
await tester.pump();
final earlier = api.pages.last;

await tester.tap(find.byTooltip('Refresh tasks'));
await tester.pump();
final later = api.pages.last;

later.complete(afterStart);
await tester.pumpAndSettle();
earlier.complete({
  'serverTime': '2026-12-11T16:04:59Z',
  'items': [],
});
await tester.pumpAndSettle();

expect(find.textContaining('10 reps'), findsOneWidget);
expect(find.textContaining('60 seconds'), findsOneWidget);
expect(find.text('No tasks right now. Pull down to refresh.'), findsNothing);
```

#### Проверки на телефоне

В F09 дополнительно свернуть приложение в 19:04 и вернуть в 19:06. После возврата идёт одно чтение без старой кнопки. Повторить с пустой выдачей. В варианте B19 со сроками 18:05 и 19:05 открыть задание группы до 18:05. После завершения дуэли группа остаётся с тем же заданием. Проверить узкий экран, крупный шрифт, длинное название и инструкцию. До всех кнопок можно прокрутить. При переходе из Challenges в другой раздел таймер прекращает работу.

## Связанные Pull Request

| Задача | Ветка | Pull Request | Статус |
| --- | --- | --- | --- |
| Документация 028 | `53-challenge-drafts-spec` | — | Спецификация активирована после завершения 027. |
