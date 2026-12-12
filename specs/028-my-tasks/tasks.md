# Задачи: Мои задания

> **Спецификация:** [028 — Мои задания](spec.md)  
> **План:** [план реализации](plan.md)  
> **Статус:** approved

## Подготовка

**Порядок работы для агента.** 028 зависит от расписания и статусов 027. Перед реализацией сверить их с фактическим кодом и схемой. Если нужной части 027 ещё нет, указать зависимость и не подменять её расчётом дня на телефоне. Работать в пределах разрешённой задачи.

1. Сначала T001 и [T002](#реализация), затем [T003, Java](#t003-код-чтения-my-tasks), [T004, вкладка](#t004-вкладка-my-tasks), [T005, подробности](#t005-подробности-задания) и [T006–T007, приёмка](#проверка-и-выпуск).
2. Брать за основу приведённые примеры. Сверить имена и типы после 027, объяснить существенные отступления. Переиспользовать текущий клиент, авторизацию, карточку и тему Flutter. Не добавлять зависимости, новые слои или миграции без конкретной необходимости.
3. Проверки [B01–B20](#проверки-сервера-и-контракта) и [F01–F13](#проверки-flutter) описывают ожидаемое поведение. Отмечать выполненное только после фактической проверки. Записать пропущенные сценарии и причины.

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

- [ ] **T004. Добавить My Tasks во Flutter.** Подключить отдельный список и одно чтение всех групп. Проверить вход, пустой экран с жестом вниз, ошибку, повтор и замену данных. Не затрагивать пагинацию остальных вкладок.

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

- [ ] **T005. Открыть задание по taskId.** Связать список и подробности, показать инструкцию, цель, местный срок и Start task. Проверить исчезновение задания после обновления, переход в программу и оба возврата. Кнопка Start task вызывает только локальное сообщение.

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

- [ ] **T006. Проверить путь Бори.** Пройти [критерии готовности](spec.md#критерии-готовности) в тестах и на телефоне. Проверить различие целей 20 и 10, планку 60 секунд, смену дня и исключение заданий только того турнира, из которого игрок выбыл.
- [ ] **T007. Зафиксировать результат.** Сверить контракт, записать выполненные проверки и ограничения. Изменить статус на implemented только после приёмки. Выпуск и слияние — отдельно.

### Проверки сервера и контракта

Проверки добавлять по мере выполнения T001–T005. В T006 сверить результаты по таблицам. Один параметризованный тест может покрывать несколько строк. Для данных Бори использовать [времена и цели из сценария](spec.md#боря-открывает-my-tasks). Статус турнира и статус участника задавать раздельно.

| ID | Условие | Ожидаемый результат |
| --- | --- | --- |
| B01 | Нет доступных заданий | 200, `items: []`, `serverTime` равен фиксированному времени. |
| B02 | Два активных участия Бори в 20:00 | Через Gateway и Spring Security проходят две группы и три задания. Дуэль — день 2, группа — день 1. |
| B03 | Одинаковые упражнение и вариант в двух турнирах | Разные `taskId`, цели 20 и 10 остаются у своих турниров. |
| B04 | Турнир OPEN | В выдаче отсутствует. |
| B05 | Турнир CANCELLED | В выдаче отсутствует. |
| B06 | Участник ELIMINATED в дуэли | Остаются оба задания группы. |
| B07 | Участник AWAITING_DECISION, открыт следующий день | Задания этого дня доступны. |
| B08 | Турнир ACTIVE, участник JOINED | Заданий этого турнира нет. |
| B09 | 12 декабря в 10:00 и за микросекунду до 19:05 по Минску | У группы ещё первый день, будущих заданий нет. |
| B10 | 12 декабря ровно в 19:05, у группы предусмотрен день 2 | Только второй день группы. Граничный момент равен `2026-12-12T16:05:00Z`. |
| B11 | Закончился последний день, нет границы или нет упражнений | Каждый вариант проверяется отдельно. Пропущен только соответствующий турнир. |
| B12 | Другой игрок участвует в публичном турнире без Бори | У Бори нет заданий этого турнира, даже если доступна карточка. |
| B13 | Нет токена или сессия недействительна | Внешний GET возвращает 401. Неавторизованный запрос не получает данные и в Challenge. |
| B14 | По одному добавить `userId`, `limit`, `cursor` | Gateway возвращает 400 `invalid_request`. Оба старых списка по-прежнему принимают свои параметры. |
| B15 | БД Challenge недоступна | 503 `service_unavailable`, без успешного пустого списка. |
| B16 | Сборка всего ответа Бори на PostgreSQL | Один вызов `Clock.instant()` в сервисе, один SQL SELECT к данным Challenge, нет дочитывания при сериализации. |
| B17 | В двух снимках разные цели | Цель из `target_snapshot`, инструкция из `exercise_snapshot`. |
| B18 | Один `taskId` в двух GET | Поля задания в карточке и My Tasks совпадают, JSON карточки совместим с прежним. |
| B19 | Порядок вставки отличается от порядка показа | Турниры по сроку, затем UUID, задания по `position`. |
| B20 | Повтор GET на двух устройствах, в том числе через разные экземпляры сервиса при одинаковом времени и данных | Состав совпадает, просмотр ничего не записывает, сроки не сдвигаются. |

### Проверки Flutter

В тестах виджетов управлять ответами и временем через подмену чтения, `Completer` и `tester.pump(Duration(...))`. Не ждать реальных суток. В числе вызовов считать запросы заданий, списков и карточки отдельно от фоновой работы приложения.

| ID | Действие | Ожидаемый результат |
| --- | --- | --- |
| F01 | Выбрать My Tasks и перерисовать экран | Один GET заданий, без списка турниров, карточек и каталога. Find и My Challenges сохраняют свои запросы и пагинацию. |
| F02 | В 19:00 успешно пришёл пустой список, в 19:05 стартует группа | Видно сообщение об отсутствии заданий. Пока игрок на экране, автоматических GET нет. |
| F03 | Потянуть вниз на пустом экране, затем отдельно нажать обновление | По одному GET на действие. Список заменяется, удалённые задания исчезают, дубликатов нет. |
| F04 | Открыть по очереди оба варианта отжиманий и планку | Правильные названия турниров, дни, цели 20 и 10 повторений, 60 секунд и соответствующие инструкции. |
| F05 | Нажать на строку задания | Подробности из того же ответа по `taskId`, без нового запроса. |
| F06 | Нажать Start task | Только локальная подсказка. Нет запроса, навигации, записи попытки или разрешения камеры. |
| F07 | Full program из задания группы | Один GET карточки группы по `challengeId`. Дни раскрываются, нет вступления и запуска. Из My Challenges карточка открывается как раньше. |
| F08 | Дважды нажать «Назад» при неизменном списке | Сначала то же задание, затем My Tasks с прежней прокруткой. |
| F09 | Оставить подробности открытыми с 19:04 до 19:05 | Один GET на ближайший срок даже при двух одинаковых сроках. На время проверки кнопки нет. Исчезнувшее задание истекло, новое не открывается само. При исчезновении до срока показана недоступность. Если сменился только другой турнир, исходное задание остаётся. |
| F10 | Сменить аккаунт с открытым заданием и незавершённым запросом | Старый маршрут закрыт. Нет старых групп, таймера и данных прежнего игрока после ответа. |
| F11 | Запустить чтения A и B. Сначала завершить B, затем A успехом либо ошибкой | Остаются данные B и только его таймер. После ухода с вкладки ответ не обновляет экран. |
| F12 | Потерять сеть на списке или при проверке открытого задания, затем нажать Retry | Видна ошибка без Start task. Один повтор восстанавливает состояние по свежему ответу. |
| F13 | Показать срок `2026-12-12T16:05:00Z` в Минске и в UTC | В обоих экранах соответственно 19:05 и 16:05 в местном формате. Один и тот же день и `taskId`. |

Отдельно на телефоне проверить возврат из фона через срок. После паузы выполняется одно чтение, старой кнопки до ответа нет. Повторить с пустой выдачей. Проверить узкий экран, увеличенный шрифт, длинное название и инструкцию. Все три вкладки доступны, цель и срок читаются, до кнопок можно прокрутить. При переходе из Challenges в другой раздел таймер прекращает работу.

## Связанные Pull Request

| Задача | Ветка | Pull Request | Статус |
| --- | --- | --- | --- |
| Документация 028 | `53-challenge-drafts-spec` | — | Спецификация согласована, реализация не начата. |
