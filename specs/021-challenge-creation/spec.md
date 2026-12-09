# Создание и публикация челленджа

> **Статус:** complete<br>
> **Номер:** 021  
> **Связанные документы:** [расписание и доступ](../../system-design/services/challenge/60-challenge-schedule-and-access.md), [модель данных](../../system-design/services/challenge/38-challenge-data-model.md), [операции со ставками](../../system-design/services/coins/34-coins-stake-and-settlement-contract.md)  
> **Заменяет / заменена:** —

## Цель

Автор публикует готовую программу через API. После подтверждения резерва ставки автор становится первым участником челленджа.

## Границы

### Входит в эту спецификацию

- Публикация через Gateway, проверка всей программы одним чтением Exercise Catalog, резерв ставки автора в Coins, проверка результата операции после потери связи.

### Не входит в эту спецификацию

- Выкладка версии на сервер и миграции серверной БД. Все проверки и приёмка 021 выполняются только в локальном окружении.
- Flutter, редактор и сохранение черновиков на телефоне относятся к будущему клиентскому этапу.
- Поиск турниров, вступление других игроков, запуск соревнования, проверка видео и выплаты относятся к последующим серверным этапам.

### Будущий API вступления игроков

В следующем этапе игрок отправляет `POST /api/v1/challenges/{challengeId}/joins` с Bearer-токеном, `Idempotency-Key` и пустым JSON-объектом. Challenge определяет игрока по токену, читает ставку из опубликованных условий и сохраняет операцию вступления. Пока Coins обрабатывает резерв, место остаётся свободным.

После подтверждения резерва Challenge блокирует строку челленджа, проверяет OPEN и число свободных мест и фиксирует участие JOINED в одной транзакции. Если Игорь и Оксана претендуют на последнее место, его получает тот, чьё участие зафиксировано первым.

| Исход | Ответ на POST |
| --- | --- |
| Участие зафиксировано | 200 с `challengeId` и `participationStatus: JOINED`. |
| Идёт резерв или возврат | 202 с `operationId`, `status: PENDING` и `statusUrl`. Повтор с исходным ключом возвращает ту же операцию. |
| Место занято | После подтверждения возврата через `ReleaseReservedCoins` с причиной JOIN_NOT_CONFIRMED и стабильным ID — 409 challenge_full. |
| Недостаточно монет | 409 insufficient_coins. |

В 021 реализуется участие автора при публикации. Маршрут вступления, его подключение к Gateway и приёмка относятся к следующей спецификации. [Проект API вступления](../../system-design/services/challenge/39-challenge-api.md) · [Восстановление операции](../../system-design/services/challenge/20-join-service-contract-draft.md)

## Пользователи и права

Для обоих HTTP-маршрутов валидацию access JWT (включая подпись и срок действия) и проверку активности сессии выполняет gateway-service. Он передаёт исходный Bearer в challenge-service. В Challenge фильтр Spring Security по образцу [CatalogAuthenticationFilter](../../services/exercise-catalog-service/src/main/java/io/github/returnaction/fitness/exercisecatalog/shared/security/CatalogAuthenticationFilter.java) извлекает UUID из `sub` и роли по правилам Catalog. Он помещает `Authentication` с этим UUID в качестве principal в новый `SecurityContext` на время запроса и очищает контекст в `finally`. Локально порт Challenge доступен напрямую. По договорённости все клиентские HTTP-запросы к API Challenge, включая ручные запросы и сквозную приёмку, отправляем на адрес Gateway. Дополнительная блокировка локального порта в 021 не требуется.

В серверной схеме единственная внешняя точка входа для клиентского API — Gateway. Сетевой периметр должен исключать внешний доступ к порту Challenge в обход Gateway. Проверка серверного окружения выходит за рамки локальной приёмки 021.

Контроллеры получают `@AuthenticationPrincipal UUID userId`. При публикации это ID автора операции, участника и владельца резервируемых монет. При чтении операции Challenge проверяет её принадлежность этому UUID; для чужого ID возвращает 404. При восстановлении публикации после завершения HTTP-запроса обработчик берёт ID автора из сохранённой операции.

| Роль | Что может делать |
| --- | --- |
| Автор | Любой пользователь с активной сессией может опубликовать публичный челлендж и проверить результат своей операции. Специальная роль для публикации не требуется. |
| Другой пользователь | Получает доступ к опубликованному челленджу согласно правилам видимости. Состояние операции доступно только автору. |

## Сценарии

### Сценарий: Вася публикует групповую тренировку

**Дано:** Вася выбрал GROUP, три места включая автора, ставку 10 монет, старт при заполнении и один день с двумя заданиями — 10 отжиманий и 20 приседаний.  
**Когда:** Вася отправляет через Gateway авторизованный POST с полной программой и ключом идемпотентности.
**Тогда:** после подтверждения резерва сервер сохраняет челлендж в OPEN, один день, два задания и участие Васи в JOINED. В кошельке зарезервированы 10 монет.

### Сценарий: семь дней обычных бёрпи

**Дано:** Вася публикует GROUP на семь дней: один подход по 10 обычных бёрпи ежедневно. В программе семь элементов days, каждый с одним заданием. Условия примера — минимум 3 и максимум 10 человек с учётом автора, AT_SCHEDULE, старт 1 декабря 2026 года в 10:00 МСК, без переносов, ставка 10 монет. До публикации в кошельке Васи доступно 100 монет.

**Когда:** Challenge сохраняет операцию O1, Coins подтверждает резерв H1, Challenge завершает публикацию C1. Буквенно-цифровые ID в примере обозначают UUID.

**Тогда:** после успешного POST в БД Challenge с этой публикацией связаны 17 строк. Все дни и задания сохраняются при публикации.

| Таблица Challenge | Записи после публикации |
| --- | --- |
| `challenge_creation_operations` | 1 строка O1: SUCCEEDED, challenge_id = C1, hold_id = H1. |
| `challenges` | 1 строка C1: OPEN, duration_days = 7, min_participants = 3, max_participants = 10, scheduled_start_at = 07:00 UTC в указанную дату, started_at = NULL. |
| `challenge_days` | 7 строк D1…D7 с challenge_id = C1 и day_number от 1 до 7. Фактические интервалы можно заполнить при старте. |
| `challenge_tasks` | 7 строк T1…T7. Каждая относится к своему дню D1…D7 и имеет position = 1, exercise_id = 3 (BURPEE), variation_id = 7 (STANDARD), target_value = 10, метрику REPETITIONS и единицу REP. |
| `challenge_participants` | 1 строка: Вася, C1, JOINED, join_sequence = 1. Следующий номер участия — 2. |

| Таблица Coins | Результат резервирования |
| --- | --- |
| `coin_stake_operations` | Сохранён результат RESERVE для O1 со ссылкой на H1. |
| `coin_wallets` | В существующем кошельке Васи доступно 90 монет, в резерве 10. |
| `coin_holds` | Активный резерв H1 на 10 монет для Васи и C1. |
| `coin_ledger_entries` | Запись CHALLENGE_STAKE_LOCK: изменение доступного баланса −10, зарезервированного +10. |
| `coin_stake_sets` | Набор ставок C1 открыт. |

На вторые сутки программа уже содержит D2 и T2. Вступление Игоря и Оксаны добавит участников к той же программе. Старт и выполнение заданий относятся к последующим этапам.

### Публичный HTTP API v1

Кошелёк пользователя создаётся при создании аккаунта. Публикация использует существующий кошелёк автора. Исход insufficient_coins означает, что доступный остаток в этом кошельке меньше ставки.

До публикации телефон может прочитать собственный кошелёк через Gateway по существующему [GET /api/v1/coins/me](../../contracts/openapi/coins-wallet-v1.yaml). Для подсказки автору сравниваются `availableBalance` и ставка. При ставке 10 и доступных 7 можно сразу показать «Не хватает 3 монет». Баланс может измениться к моменту POST. Чтение кошелька необязательно для API создания; в теле POST баланс не передаётся. Окончательную проверку выполняет Coins под блокировкой кошелька в транзакции резервирования. Реализация экрана телефона за рамками 021.

Для новой публикации Challenge обращается напрямую к Catalog с исходным Bearer текущего автора, проверенным Gateway при входящем запросе. Токен используется только во время HTTP-запроса, исключается из БД и журналов. Восстановление использует сохранённый снимок. Исходящие вызовы Coins используют mTLS.

Владелец — Challenge Service. Оба маршрута доступны через Gateway и требуют `Authorization: Bearer <access-token>`. Автор определяется по проверенному контексту. В 021 разрешена только публикация с `visibility = PUBLIC`. При PRIVATE или другом неподдерживаемом значении сервер до запроса резерва возвращает 422 validation_error с указанием поля visibility.

#### POST /api/v1/challenges

Для ручной проверки подставьте в поле scheduledAt будущее время в UTC.

Заголовки: `Content-Type: application/json` и обязательный `Idempotency-Key: 739b041c-4e72-482b-b396-d3b34e9c345a` (пример UUID одной попытки). Пример полного тела запроса:

```json
{
  "title": "7 дней бёрпи",
  "description": "Каждый день один подход по 10 обычных бёрпи.",
  "mode": "GROUP",
  "visibility": "PUBLIC",
  "stakeAmount": 10,
  "participants": {
    "min": 3,
    "max": 10
  },
  "start": {
    "mode": "AT_SCHEDULE",
    "scheduledAt": "2026-12-01T07:00:00Z",
    "extension": {
      "maxCount": 0,
      "intervalSeconds": null
    }
  },
  "days": [
    {
      "dayNumber": 1,
      "tasks": [
        {
          "position": 1,
          "exerciseId": 3,
          "variationId": 7,
          "metric": "REPETITIONS",
          "targetValue": 10
        }
      ]
    },
    {
      "dayNumber": 2,
      "tasks": [
        {
          "position": 1,
          "exerciseId": 3,
          "variationId": 7,
          "metric": "REPETITIONS",
          "targetValue": 10
        }
      ]
    },
    {
      "dayNumber": 3,
      "tasks": [
        {
          "position": 1,
          "exerciseId": 3,
          "variationId": 7,
          "metric": "REPETITIONS",
          "targetValue": 10
        }
      ]
    },
    {
      "dayNumber": 4,
      "tasks": [
        {
          "position": 1,
          "exerciseId": 3,
          "variationId": 7,
          "metric": "REPETITIONS",
          "targetValue": 10
        }
      ]
    },
    {
      "dayNumber": 5,
      "tasks": [
        {
          "position": 1,
          "exerciseId": 3,
          "variationId": 7,
          "metric": "REPETITIONS",
          "targetValue": 10
        }
      ]
    },
    {
      "dayNumber": 6,
      "tasks": [
        {
          "position": 1,
          "exerciseId": 3,
          "variationId": 7,
          "metric": "REPETITIONS",
          "targetValue": 10
        }
      ]
    },
    {
      "dayNumber": 7,
      "tasks": [
        {
          "position": 1,
          "exerciseId": 3,
          "variationId": 7,
          "metric": "REPETITIONS",
          "targetValue": 10
        }
      ]
    }
  ]
}
```

Название содержит от 1 до 100 символов и хотя бы один непробельный символ. Описание необязательно, до 200 символов. Длина измеряется в кодовых точках Unicode. Даты передаются в UTC.

Длительность равна количеству дней (1–30). Номера дней идут с 1 без пропусков. В каждом дне 1–10 заданий с уникальными позициями. Поля задания:

| Поле | Значение |
| --- | --- |
| `position` | Порядок задания в дне, целое число от 1 до 10. |
| `exerciseId`, `variationId` | ID упражнения и его варианта, целые числа от 1 до 32767. |
| `metric` | Метрика выбранного упражнения из каталога: REPETITIONS (единица REP) или DURATION (единица SECOND). |
| `targetValue` | Положительное целое int64 в пределах и с шагом выбранного варианта. |

После авторизации Challenge проверяет ключ и отпечаток запроса. Для существующей операции возвращает её состояние либо конфликт ключа до повторной проверки даты и чтения каталога. Для новой публикации:

1. Проверяет условия программы и старта. Одним прямым GET читает каталог для всех дней и сверяет упражнения, активные варианты, метрики, диапазоны и шаг целей.
2. Формирует официальные снимки упражнений и целей и фиксирует их в `challenge_creation_operations.publication_payload` вместе с ID команды резерва.
3. После коммита вызывает Coins. При финализации OPEN переносит сохранённые снимки в `challenge_tasks`. Восстановление использует те же снимки.

Если одинаковые POST одного автора с одним ключом пришли одновременно до сохранения операции, каждый обработчик может прочитать каталог. При успешной публикации оба запроса относятся к одной операции, одному челленджу и одному резерву ставки.

**201 Created.** Резерв подтверждён, программа и участие автора сохранены.

```json
{
  "challengeId": "be265a65-a7ac-4494-9327-6ee1fb71dd27",
  "status": "OPEN",
  "participationStatus": "JOINED"
}
```

**202 Accepted.** Операция сохранена и ещё обрабатывается.

```json
{
  "operationId": "08161c45-1c80-46dc-a371-3d41cd8f7977",
  "status": "PENDING",
  "statusUrl": "/api/v1/challenge-operations/08161c45-1c80-46dc-a371-3d41cd8f7977"
}
```

На этапе Flutter клиент публикации должен обработать оба варианта HTTP 401: `invalid_access_token` от Gateway при входной проверке и `unauthenticated` от Challenge, в том числе при отказе в авторизации во время чтения Catalog. В обоих случаях телефон вызывает через Gateway `POST /api/v1/auth/refresh` с текущим refresh-токеном. При успешном обновлении телефон сохраняет новую пару токенов и ровно один раз повторяет `POST /api/v1/challenges` с новым access-токеном, исходным телом и тем же `Idempotency-Key`. При неуспешном обновлении повтор публикации не выполняется. Повторный 401 завершает эту попытку без нового цикла refresh. На этапе Flutter проверить этот сценарий для каждого кода. [Контракт обновления сессии](../../contracts/openapi/identity-auth-v1.yaml)

После потери HTTP-ответа, в том числе ответа с operationId, клиент повторяет исходный POST с тем же UUID и телом. Для того же автора сервер возвращает состояние исходной попытки: 202 при обработке, сохранённый результат при завершении. Повтор с другим телом даёт 409 idempotency_key_conflict. Повторные запросы не создают дополнительных резервов и челленджей.

При сравнении заявок порядок полей JSON не учитывается. Дни сопоставляются по `dayNumber`, задания внутри каждого дня — по `position`. Например, передача дней или заданий в обратном порядке с сохранением всех значений возвращает состояние прежней операции. Если же отжиманиям и приседаниям поменяли значения `position` местами, повтор с прежним ключом возвращает 409 idempotency_key_conflict.

Например, Вася отправил программу с отжиманиями и ставкой 10 монет. Сервер сохранил операцию, но ответ потерялся. Если Вася под тем же ключом меняет ставку на 20 монет или заменяет отжимания приседаниями, POST возвращает 409 idempotency_key_conflict независимо от того, обрабатывается первая заявка или уже завершилась. Первая заявка сохраняет исходные условия, а конфликт не вызывает резервирования в Coins. Чтобы узнать состояние первой заявки, клиент повторяет исходный POST с прежним ключом. Если после этого Вася решит опубликовать другую программу, клиент отправляет отдельный POST с новым ключом.

#### GET /api/v1/challenge-operations/{operationId}

Владелец операции передаёт её UUID в пути. Для существующей собственной операции сервер отвечает 200 OK. Примеры тел в порядке PENDING, SUCCEEDED, FAILED:

```json
{
  "operationId": "08161c45-1c80-46dc-a371-3d41cd8f7977",
  "status": "PENDING"
}
```

```json
{
  "operationId": "08161c45-1c80-46dc-a371-3d41cd8f7977",
  "status": "SUCCEEDED",
  "result": {
    "challengeId": "be265a65-a7ac-4494-9327-6ee1fb71dd27",
    "status": "OPEN",
    "participationStatus": "JOINED"
  }
}
```

```json
{
  "operationId": "08161c45-1c80-46dc-a371-3d41cd8f7977",
  "status": "FAILED",
  "error": {
    "code": "insufficient_coins",
    "message": "Недостаточно монет для ставки.",
    "requestId": "fe5cd5fd-401b-4d11-8261-e04b51e04237"
  }
}
```

При необходимости вернуть резерв операция остаётся PENDING до подтверждения возврата Coins.

#### Ошибки HTTP API

В Challenge общий `ApiExceptionHandler` (`@RestControllerAdvice`) формирует ответы обоих маршрутов. `SecurityExceptionHandler` передаёт ошибки фильтров через `HandlerExceptionResolver` в тот же обработчик. Объект `error` содержит `code`, `message`, `requestId` из контекста запроса и `details` для ошибок полей. Неожиданное исключение даёт 500 `internal_error` с нейтральным сообщением. Образец — [обработчик Exercise Catalog](../../services/exercise-catalog-service/src/main/java/io/github/returnaction/fitness/exercisecatalog/shared/web/error/ApiExceptionHandler.java).

| HTTP | Код | Условие |
| --- | --- | --- |
| 400 | invalid_request | Некорректный JSON, отсутствующий или некорректный Idempotency-Key для POST, невалидный UUID в пути GET. |
| 401 | unauthenticated | Отсутствует действующая авторизация. |
| 403 | forbidden | При прямом чтении Catalog получен подтверждённый отказ в доступе. |
| 404 | operation_not_found | Чужая либо неизвестная операция. |
| 409 | insufficient_coins / idempotency_key_conflict | Окончательно подтверждён недостаток монет / исходный ключ повторён с другими данными. |
| 409 | scheduled_start_passed | Время старта наступило до финализации публикации, Coins подтвердил возврат ставки. Сообщение: «Время старта уже наступило. Ставка возвращена. Выберите новое время старта». |
| 503 | catalog_unavailable | Catalog временно недоступен. Клиент может повторить POST с прежним ключом. |
| 422 | validation_error | Нарушение правил полей или программы. В details указывается путь к конкретному полю с индексами массивов от нуля. |

Если при прямом чтении Catalog исходящий GET получил подтверждённый отказ в авторизации, POST завершается с 401 unauthenticated для ответа 401 или 403 forbidden для ответа 403. При недоступности Catalog POST возвращает 503 catalog_unavailable. Во всех трёх случаях Challenge завершает обработку до сохранения операции публикации и вызова Coins.

Пример 422 для нулевой цели первого задания седьмого дня:

```json
{
  "error": {
    "code": "validation_error",
    "message": "Недопустимая цель задания.",
    "requestId": "fe5cd5fd-401b-4d11-8261-e04b51e04237",
    "details": [
      {
        "field": "days[6].tasks[0].targetValue",
        "code": "out_of_range"
      }
    ]
  }
}
```

### Внутренний gRPC-контракт резервирования монет

Владелец — Coins, вызывающий сервис — Challenge. В T1 создать файл `contracts/proto/coins-challenge-reservations-v1.proto` следующего содержания. Поля резервирования и освобождения соответствуют [проекту операций со ставками](../../system-design/contracts/coins-stake-v1.proto).

```protobuf
syntax = "proto3";

package fitness.coins.challenge.reservations.v1;

option java_multiple_files = true;
option java_package = "io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1";
option java_outer_classname = "CoinsChallengeReservationsV1Proto";

service ChallengeCoinReservationService {
  rpc ReserveCoinsForParticipation(ReserveCoinsForParticipationRequest)
      returns (ReserveCoinsForParticipationResponse);

  rpc ReleaseReservedCoins(ReleaseReservedCoinsRequest)
      returns (ReleaseReservedCoinsResponse);
}

message ReserveCoinsForParticipationRequest {
  // Стабильный UUID операции Challenge. При публикации — ID операции создания.
  string join_operation_id = 1;
  string user_id = 2;
  string challenge_id = 3;
  int64 amount = 4;
}

message ReserveCoinsForParticipationResponse {
  string join_operation_id = 1;
  ReserveOutcome outcome = 2;
  optional string hold_id = 3;
}

enum ReserveOutcome {
  RESERVE_OUTCOME_UNSPECIFIED = 0;
  RESERVED = 1;
  INSUFFICIENT_FUNDS = 2;
  ACTIVE_HOLD_EXISTS = 3;
}

message ReleaseReservedCoinsRequest {
  string release_operation_id = 1;
  string hold_id = 2;
  string challenge_id = 3;
  ReleaseReason reason = 4;
}

message ReleaseReservedCoinsResponse {
  string release_operation_id = 1;
  string hold_id = 2;
  ReleaseOutcome outcome = 3;
}

enum ReleaseReason {
  RELEASE_REASON_UNSPECIFIED = 0;
  JOIN_NOT_CONFIRMED = 1;
  CHALLENGE_CANCELLED = 2;
}

enum ReleaseOutcome {
  RELEASE_OUTCOME_UNSPECIFIED = 0;
  RELEASED = 1;
}
```

**При публикации Васей** Challenge передаёт ID своей сохранённой операции в join_operation_id, проверенный ID автора в user_id, выделенный ID будущего турнира в challenge_id и положительную ставку в amount. Все ID — строки UUID. Coins проверяет полномочия вызывающего сервиса. В одной транзакции он фиксирует изменения кошелька, резерв, запись журнала и результат успешной команды. Только при RESERVED ответ содержит hold_id. INSUFFICIENT_FUNDS и ACTIVE_HOLD_EXISTS — сохранённые бизнес-исходы.

**При потере ответа** Challenge повторяет исходный RPC с теми же параметрами: ReserveCoinsForParticipation — с сохранённым join_operation_id, ReleaseReservedCoins — с сохранённым release_operation_id. Если команда уже зафиксирована, Coins возвращает сохранённый результат. Если первый запрос не дошёл, Coins выполняет команду при повторе. Параллельные повторы одной команды дают одно изменение баланса и одну запись в ledger. Другие параметры при том же ID команды дают gRPC ALREADY_EXISTS. До подтверждения исхода публикация остаётся PENDING.

**При окончательной невозможности публикации** Challenge сохраняет отдельный release_operation_id и передаёт подтверждённый hold_id, challenge_id и причину JOIN_NOT_CONFIRMED. Повтор освобождения использует тот же release_operation_id. Только подтверждённый RELEASED завершает возврат. CHALLENGE_CANCELLED предусмотрен контрактом для будущего сценария отмены.

**Java:** модуль `contracts/grpc-contracts` генерирует сообщения и класс `ChallengeCoinReservationServiceGrpc`. Challenge вызывает `reserveCoinsForParticipation(request)` через клиентский stub. В Coins обработчик наследует `ChallengeCoinReservationServiceGrpc.ChallengeCoinReservationServiceImplBase` и делегирует изменения кошелька транзакционному сервису Coins.

| Ответ Coins | Действие Challenge | Результат для автора |
| --- | --- | --- |
| RESERVED с идентификатором резерва | Сохранить резерв и проверить условия финализации | При успехе OPEN и участие JOINED |
| Ответ нарушает контракт RPC, например RESERVED без hold_id или ID команды в ответе отличается от отправленного | CoinReservationClient проверяет ответ до применения результата. Challenge сохраняет текущий шаг, устанавливает review_reason = invalid_coins_response, очищает next_attempt_at и передаёт операцию на ручную сверку. Автоматические повторы прекращаются | PENDING |
| INSUFFICIENT_FUNDS | Завершить попытку с FAILED; резерв, челлендж и участие отсутствуют | POST возвращает 409 insufficient_coins. После пополнения новая попытка требует нового Idempotency-Key |
| ACTIVE_HOLD_EXISTS | Coins обнаружил другой действующий резерв. Оставить PENDING_RESERVE, сохранить review_reason = active_hold_exists, очистить next_attempt_at и передать на ручную сверку без освобождения чужого резерва | PENDING |
| Тайм-аут, UNAVAILABLE или временная внутренняя ошибка | Продолжать по расписанию с тем же ID | PENDING до подтверждения |
| RELEASED для ожидаемой команды возврата | Зафиксировать возврат и исходную причину отказа публикации | FAILED с причиной отказа |
| Подтверждённая ошибка параметров, полномочий, конфликт ID или состояния резерва, включая hold_challenge_mismatch | Сохранить текущий шаг и техническую причину в review_reason, очистить next_attempt_at, сообщить о ручной сверке | PENDING до выяснения результата |

## Бизнес-правила

- Серверный жизненный цикл начинается с `OPEN`. Дальнейшие статусы — `ACTIVE`, `AWAITING_RESULTS`, `FINISHED`, а при отмене до старта — `CANCELLED`. Статус `DRAFT` в модели 021 отсутствует. Пока идёт резервирование, состояние PENDING принадлежит операции публикации.
- Для HEAD_TO_HEAD минимум и максимум равны 2. Для GROUP минимум от 2, верхний предел при наличии не меньше минимума. WHEN_FULL требует конечного максимума. AT_SCHEDULE требует будущего времени старта.
- В 021 оба режима допускают только `start.extension.maxCount = 0` и `start.extension.intervalSeconds = null`. При другом значении сервер до обращения в Coins возвращает `422 validation_error` и указывает соответствующее поле в details. Автоматический перенос уже опубликованного челленджа при недоборе участников предусмотрен [проектом расписания](../../system-design/services/challenge/60-challenge-schedule-and-access.md) для будущего этапа.
- Для AT_SCHEDULE сервер проверяет время при приёме запроса и повторно после подтверждения резерва, непосредственно перед записью OPEN, в том числе при восстановлении операции. Если серверное время уже равно scheduledAt или позже, Challenge пропускает создание челленджа и участия автора, сохраняет RELEASING с причиной `scheduled_start_passed` и возвращает ставку через ReleaseReservedCoins. До подтверждения Coins внешний статус операции — PENDING. После подтверждения POST возвращает 409, а GET операции — 200 со статусом FAILED и тем же кодом и сообщением. Автор может отправить новую публикацию с новым временем и новым Idempotency-Key.
- Программа содержит 1–30 последовательных дней и 1–10 обязательных заданий в каждом дне. Для каждого задания автор выбирает упражнение, вариант, порядок и цель. Challenge проверяет типы, диапазоны полей и допустимые значения метрики по контракту POST. Ставка — положительное целое число.
- Одна успешная попытка создаёт один челлендж, одно участие автора и один резерв. При подтверждённой невозможности завершить публикацию после резервирования операция завершается отказом только после подтверждения возврата.

## Данные и конфиденциальность

Организация Maven-модуля, пакеты публикации и ответственность классов описаны в [структуре Challenge Service](plan.md#структура-challenge-service).

В рамках 021 Challenge и Coins обращаются к своим базам PostgreSQL через Spring Data JPA и Hibernate. Каждый сервис ведёт миграции своей схемы через Liquibase и хранит changeset-файлы в собственном модуле. [Инженерные стандарты проекта, раздел 5](../../docs/engineering-standards.md#5-postgresql-jpa-и-liquibase)

Запрос публикации содержит название, описание, режим, ограничения числа участников, ставку, видимость, правила старта и переноса, дни и задания. Для восстановления операции сервер сохраняет ключ попытки и проверенные данные публикации. Тело запроса, токены и секреты доступа исключаются из журналов.

### Схема PostgreSQL для миграции Challenge

Владелец пяти таблиц — Challenge Service. Ниже приведён проект миграции T2 для прямой публикации. Все поля обязательны (`NOT NULL`), кроме явно помеченных `NULL`. UUID назначает сервер. Время — `timestamptz`. Для всех полей `created_at` и `updated_at` начальное значение — `now()`; при изменении строки сервис обновляет `updated_at`. Внешние ключи внутри этой БД используют `ON DELETE RESTRICT`. Идентификаторы из Identity, Catalog и Coins — бизнес-ссылки.

Миграции 021 создают только индексы, которые PostgreSQL автоматически формирует для ограничений PRIMARY KEY и UNIQUE. Дополнительные индексы владелец проекта добавит отдельно.

#### challenges

| Поле | Тип | Назначение и ограничения |
| --- | --- | --- |
| `id` | uuid PK | Заранее выделенный ID из операции публикации. |
| `creator_user_id` | uuid | Автор из проверенного контекста. |
| `title` | varchar(100) NOT NULL | До 100 символов, обязателен хотя бы один непробельный символ. |
| `description` | varchar(200) NULL | Необязательное описание длиной до 200 символов включительно. |
| `mode` | varchar(32) | HEAD_TO_HEAD или GROUP. |
| `status` | varchar(32) DEFAULT 'OPEN' | OPEN, ACTIVE, AWAITING_RESULTS, FINISHED, CANCELLED. Публикация создаёт OPEN. |
| `visibility` | varchar(32) DEFAULT 'PUBLIC' | CHECK (visibility = 'PUBLIC'). |
| `stake_amount` | bigint | Положительная ставка одного участника. |
| `min_participants`, `max_participants` | integer, integer NULL | Минимум ≥ 2. Заданный максимум ≥ минимума. Для дуэли обязательны оба значения 2. |
| `duration_days` | smallint | От 1 до 30 включительно. |
| `start_mode` | varchar(32) | WHEN_FULL или AT_SCHEDULE. |
| `scheduled_start_at`, `started_at` | timestamptz NULL | Назначенное и фактическое время. При публикации фактический старт NULL. |
| `extension_max_count`, `extension_count` | integer, integer DEFAULT 0 | В 021 оба значения равны 0: CHECK (extension_max_count = 0 AND extension_count = 0). |
| `extension_interval_seconds` | bigint NULL | В 021 CHECK (extension_interval_seconds IS NULL). |
| `next_join_sequence` | bigint DEFAULT 1 | Положительный следующий номер участника. Автор получает номер 1, после финализации счётчик равен 2. |
| `version` | `BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0)` | Версия строки для защиты от конкурентных изменений. Начинается с нуля. |
| `created_at`, `updated_at` | timestamptz | Создание и последнее изменение. |

Для mode, start_mode, visibility, status и состояния операции задать CHECK с перечисленными в схеме значениями. Для min_participants и конечного max_participants используется integer: в проекте нет согласованного предела 32 767 участников. Пара next_join_sequence и join_sequence имеет тип bigint, поскольку номера растут и для GROUP с max_participants = NULL. Тип stake_amount соответствует int64 в [команде резервирования Coins](../../system-design/contracts/coins-stake-v1.proto).

Для WHEN_FULL требуются конечный максимум, отсутствие назначенной даты и ноль переносов. Для AT_SCHEDULE требуется назначенная дата. Условие будущего времени проверяет сервис. При добавлении CHECK с nullable полями обязательность проверяется явно через IS NOT NULL.

#### `challenge_days` — дни программы

| Поле | Тип | Назначение и ограничения |
| --- | --- | --- |
| `id` | uuid PK | ID дня. |
| `challenge_id` | uuid FK → challenges.id | Владелец дня. |
| `day_number` | smallint | 1–30, UNIQUE (challenge_id, day_number). |
| `opens_at`, `deadline_at` | timestamptz NULL | Границы фактического дня. Если обе заданы, deadline_at > opens_at. |
| `created_at`, `updated_at` | timestamptz | Создание и последнее изменение. |

#### `challenge_tasks` — задания дня

| Поле | Тип | Назначение и ограничения |
| --- | --- | --- |
| `id` | uuid PK | ID задания. |
| `challenge_day_id` | uuid FK → challenge_days.id | День программы. |
| `position` | smallint | 1–10, UNIQUE (challenge_day_id, position). |
| `exercise_id`, `variation_id` | smallint | Положительные ID упражнения и варианта из Catalog. |
| `target_value` | bigint | Положительное целое из `targetValue`; тип соответствует int64 в [контракте программы](../../system-design/services/challenge/60-challenge-schedule-and-access.md). |
| `target_snapshot` | jsonb | Challenge записывает сверенную с POST метрику из Catalog, `value` из того же `targetValue`, что и в `target_value`, и вычисленную `unit`. Например, `DURATION`, 30, `SECOND` означают 30 секунд. |
| `exercise_snapshot` | jsonb | ID и названия упражнения и выбранного варианта на момент публикации. В поле `description` записывается `description` выбранного варианта, в поле `instructions` — его `instructions`. Последующие изменения Catalog не меняют сохранённое задание. [Модель снимка](../../system-design/services/exercise-catalog/49-task-metric-contract.md) |
| `created_at`, `updated_at` | timestamptz | Создание и последнее изменение. |

При финализации сервер проверяет полный набор: номера дней от 1 до duration_days без пропусков, в каждом дне от одного до десяти заданий.

Сервис вставляет задания в транзакции публикации. Для каждой существующей строки PostgreSQL отклоняет попытку изменения или удаления: триггер `BEFORE UPDATE OR DELETE ON challenge_tasks FOR EACH ROW` вызывает локальную функцию Challenge, которая выбрасывает исключение. Триггер допускает INSERT при публикации. Образец — [миграция Coins](../../services/coins-service/src/main/resources/db/changelog/changes/002-create-daily-reward.sql).

#### `challenge_participants` — подтверждённое участие

| Поле | Объявление колонки в PostgreSQL | Назначение и ограничения |
| --- | --- | --- |
| `id` | `UUID NOT NULL PRIMARY KEY` | ID записи участия. UUID назначает Challenge. |
| `challenge_id` | `UUID NOT NULL REFERENCES challenges(id) ON DELETE RESTRICT` | Челлендж, в котором участвует пользователь. |
| `user_id` | `UUID NOT NULL` | ID пользователя из Identity. Ограничение таблицы `UNIQUE (challenge_id, user_id)` допускает одну запись участия пользователя в каждом челлендже. |
| `status` | `VARCHAR(32) NOT NULL DEFAULT 'JOINED'` | При публикации автор получает статус `JOINED`. Допустимые значения задаёт `CHECK (status IN ('JOINED', 'ACTIVE', 'AWAITING_DECISION', 'ELIMINATED', 'WINNER', 'COMPLETED'))`. |
| `joined_at` | `TIMESTAMPTZ NOT NULL` | Серверное время подтверждения участия. Для автора его записывает Challenge при финализации публикации. |
| `join_sequence` | `BIGINT NOT NULL CHECK (join_sequence > 0)` | Порядковый номер вступления. Автор получает номер 1. Ограничение таблицы `UNIQUE (challenge_id, join_sequence)` закрепляет каждый номер за одним участником внутри челленджа. |
| `eliminated_day_id` | `UUID NULL REFERENCES challenge_days(id) ON DELETE RESTRICT` | День выбытия. При публикации значение `NULL`. При заполнении нужно проверить у выбранного дня и участника совпадение `challenge_id`. |
| `version` | `BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0)` | Версия записи участия для защиты от конкурентных изменений. Начинается с нуля. |
| `created_at` | `TIMESTAMPTZ NOT NULL DEFAULT now()` | Время создания записи. |
| `updated_at` | `TIMESTAMPTZ NOT NULL DEFAULT now()` | Время последнего изменения. При обновлении записи новое значение выставляет Challenge. |

#### Таблица challenge_creation_operations

Публикация со ставкой выполняется как сага. Challenge управляет её шагами и вызывает Coins по gRPC между локальными транзакциями. Строка в `challenge_creation_operations` хранит состояние саги. Перед запросом резерва Challenge фиксирует PENDING_RESERVE и ID команды, перед запросом возврата — RELEASING и ID команды возврата. Фоновый обработчик продолжает незавершённый шаг по сохранённому состоянию и при необходимости повторяет RPC с прежним ID. Отдельная таблица outbox для этих вызовов не требуется.

Если в объявлении нет `DEFAULT`, значение по умолчанию не задано. При вставке Challenge передаёт значения всех таких полей с `NOT NULL`. Для необязательного поля пропуск значения при вставке даёт `NULL`.

| Поле | Объявление колонки в PostgreSQL | Назначение и ограничения |
| --- | --- | --- |
| `id` | `UUID NOT NULL PRIMARY KEY` | ID операции публикации. Challenge назначает его один раз и передаёт в Coins при каждой попытке зарезервировать ставку. |
| `creator_user_id` | `UUID NOT NULL` | ID автора из проверенного контекста пользователя. |
| `idempotency_key` | `UUID NOT NULL` | Ключ из заголовка `Idempotency-Key`. Один автор может использовать ключ для одной операции. У другого автора может быть такой же ключ. |
| `request_fingerprint` | `BYTEA NOT NULL` | Защищённый отпечаток канонического запроса. По нему Challenge проверяет, совпадает ли содержимое повторного запроса с исходным. |
| `challenge_id` | `UUID NOT NULL UNIQUE` | ID будущего челленджа. Внешнего ключа на `challenges` здесь нет: при создании операции самого челленджа ещё нет. |
| `publication_payload` | `JSONB NOT NULL` | Версионированный снимок условий, дней и проверенных заданий. Challenge сохраняет его перед резервированием и использует без изменений при восстановлении. Токены и открытые пароли в снимок не попадают. |
| `state` | `VARCHAR(32) NOT NULL DEFAULT 'PENDING_RESERVE' CHECK (state IN ('PENDING_RESERVE', 'RESERVED', 'RELEASING', 'SUCCEEDED', 'FAILED'))` | Текущий шаг публикации. Первые три состояния клиент видит как `PENDING`. |
| `hold_id` | `UUID NULL UNIQUE` | ID резерва, полученный от Coins. До подтверждения резерва поле пустое. |
| `release_operation_id` | `UUID NULL UNIQUE` | ID команды возврата ставки. Challenge сохраняет его перед первым вызовом возврата и использует при повторах. |
| `next_attempt_at` | `TIMESTAMPTZ NULL` | Когда обработчик может продолжить текущий шаг. Для первой попытки Challenge указывает время, которое уже наступило. |
| `attempt_count` | `INTEGER NOT NULL DEFAULT 0 CHECK (attempt_count >= 0)` | Сколько попыток текущего шага уже начато. При переходе на следующий шаг Challenge сбрасывает счётчик в ноль. |
| `review_reason` | `VARCHAR(64) NULL` | Почему нужна ручная сверка, например `active_hold_exists` или `hold_challenge_mismatch`. Пока сверка не нужна, поле пустое. |
| `failure_code` | `VARCHAR NULL` | Причина отказа, например `scheduled_start_passed`. При возврате ставки Challenge сохраняет исходную причину, даже если затем потребуется ручная сверка. |
| `created_at` | `TIMESTAMPTZ NOT NULL DEFAULT now()` | Время создания операции. |
| `updated_at` | `TIMESTAMPTZ NOT NULL DEFAULT now()` | Время последнего изменения операции. При обновлении строки новое значение выставляет Challenge. |

Ограничения таблицы, которые проверяют несколько полей:

| Ограничение PostgreSQL | Что оно проверяет |
| --- | --- |
| `UNIQUE (creator_user_id, idempotency_key)` | Два POST с одним ключом от одного автора не могут создать две операции. |
| `CHECK (state NOT IN ('RESERVED', 'RELEASING', 'SUCCEEDED') OR hold_id IS NOT NULL)` | Для подтверждённого резерва, его возврата и успешной публикации нужен ID резерва. Отказ из-за нехватки монет возможен без резерва. |
| `CHECK (state <> 'RELEASING' OR release_operation_id IS NOT NULL)` | Перед началом возврата уже должен быть записан ID команды возврата. |
| `CHECK (state NOT IN ('RELEASING', 'FAILED') OR failure_code IS NOT NULL)` | Для возврата ставки и для завершения с отказом нужна причина. |
| `CHECK ((next_attempt_at IS NOT NULL) = (state IN ('PENDING_RESERVE', 'RESERVED', 'RELEASING') AND review_reason IS NULL))` | Незавершённой операции нужна дата следующей попытки. При ручной сверке и после завершения дата должна быть пустой. |

Первую попытку Challenge выполняет сразу. Каждые 5 секунд обработчик `@Scheduled` выбирает операции в PENDING_RESERVE, RESERVED или RELEASING с пустым `review_reason` и наступившим `next_attempt_at`. Перед попыткой обработчики атомарно проверяют состояние, увеличивают счётчик и сохраняют срок следующей попытки. После первой попытки пауза до повтора составляет 5 секунд, далее 15, 30 и затем 60 секунд между попытками. Сетевой вызов выполняется после коммита. При перезапуске сохраняются счётчик, срок и ID команды. При сохранении результата обработчик повторно проверяет состояние операции под блокировкой. После 5 минут ожидания от `created_at` фиксируется предупреждение с ID операции; при временной ошибке восстановление продолжается.

Если Coins при возврате отвечает `FAILED_PRECONDITION / hold_challenge_mismatch`, Challenge в одной транзакции оставляет шаг RELEASING, сохраняет `review_reason` и очищает `next_attempt_at`. Обработчик сообщает о необходимости ручной сверки по ID операции, челленджа и резерва. Планировщик и повтор клиентского POST не отправляют новую команду для такой записи. Клиент видит PENDING до выяснения результата; переход в FAILED с сообщением о возврате допускается только после подтверждённого освобождения монет.

В транзакции под блокировкой строки операции сервер выбирает финализацию или возврат. В первом случае он фиксирует SUCCEEDED вместе с челленджем, программой и участием автора. Повтор успешного POST восстанавливает ответ из сохранённого challenge_id и результата публикации OPEN.

В 021 записи в `challenge_creation_operations` и `coin_stake_operations`, включая ключи и результаты завершённых операций, хранятся без автоматического удаления. При повторе того же запроса с тем же ключом после завершения операции сервис возвращает сохранённый результат независимо от давности запроса.

Пять таблиц покрывают создание с PUBLIC. Приватный доступ и его схема хранения вынесены за границы 021. Таблицы кошелька и ставок принадлежат Coins; состав зависимостей указан в [плане](plan.md).

### Миграция Coins в T3: резерв ставки автора

#### `coin_holds` — резерв участника

В собственной БД Coins создать `coin_holds` по [модели данных владельца](../../system-design/services/coins/36-coins-data-model.md#coin_holds). Одна строка хранит сумму, зарезервированную из кошелька конкретного пользователя для конкретного челленджа. Все поля обязательны.

| Поле | Объявление колонки в PostgreSQL | Назначение и ограничения |
| --- | --- | --- |
| `id` | `UUID NOT NULL PRIMARY KEY` | Coins назначает ID при создании резерва и возвращает его в Challenge как `hold_id`. |
| `user_id` | `UUID NOT NULL REFERENCES coin_wallets(user_id) ON DELETE RESTRICT` | Владелец кошелька, из которого зарезервированы монеты. Пока существует запись резерва, кошелёк удалить нельзя. |
| `challenge_id` | `UUID NOT NULL` | ID челленджа, для которого зарезервирована ставка. Челлендж хранится в БД Challenge, поэтому внешнего ключа на него здесь нет. |
| `join_operation_id` | `UUID NOT NULL UNIQUE` | ID команды резервирования. При публикации это `challenge_creation_operations.id`. На одну команду приходится не более одного резерва, в том числе после возврата монет. |
| `amount` | `BIGINT NOT NULL CHECK (amount > 0)` | Сколько монет зарезервировано из кошелька, например 10. |
| `status` | `VARCHAR(16) NOT NULL CHECK (status IN ('ACTIVE', 'RELEASED', 'SETTLED'))` | При создании Coins записывает `ACTIVE`, при возврате меняет статус на `RELEASED`. Статус `SETTLED` предусмотрен для будущего расчёта турнира. |
| `created_at` | `TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP` | Когда создан резерв. При вставке PostgreSQL заполняет поле текущим временем. |
| `updated_at` | `TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP` | Когда резерв меняли в последний раз. При вставке время задаёт PostgreSQL, при изменении статуса его обновляет Coins. |

Значение по умолчанию задано только для `created_at` и `updated_at`, как в таблице `coin_wallets`. Остальные шесть полей Coins передаёт при вставке.

При резервировании Coins в одной локальной транзакции блокирует строку кошелька, проверяет доступный баланс, создаёт ACTIVE, переводит amount из available_balance в locked_balance, добавляет CHALLENGE_STAKE_LOCK в существующий ledger и фиксирует результат команды. Повтор с прежними ID и параметрами возвращает тот же hold_id. При недостатке средств сохраняется исход команды без создания резерва и движения монет.

Для 021 отдельный частичный индекс из проекта модели не создаётся. Все пути создания и освобождения резерва в Coins сериализуются по строке кошелька пользователя. После получения блокировки команда с новым ID проверяет наличие ACTIVE у пары (challenge_id, user_id); при конфликте возвращает ACTIVE_HOLD_EXISTS. При возврате Coins проверяет принадлежность hold_id указанному челленджу и состояние резерва, переводит только этот резерв в RELEASED, обновляет баланс, добавляет CHALLENGE_STAKE_RELEASE и сохраняет результат возврата в одной транзакции. Для повтора используется сохранённый release_operation_id команды.

#### `coin_stake_operations` — результат команды резервирования или возврата

В T3 создать в БД Coins таблицу идемпотентности gRPC-команд по [модели данных Coins](../../system-design/services/coins/36-coins-data-model.md). Одна строка отвечает на вопрос, какой окончательный результат Coins уже вернул или готов вернуть для конкретной команды. Все поля обязательны.

| Поле | Объявление колонки в PostgreSQL | Назначение и ограничения |
| --- | --- | --- |
| `kind` | `VARCHAR(32) NOT NULL CHECK (kind IN ('RESERVE', 'RELEASE'))` | Вид команды: резервирование или возврат ставки. Первая колонка составного первичного ключа `(kind, id)`. |
| `id` | `UUID NOT NULL` | ID команды из запроса. Для резерва это `join_operation_id`, для возврата — `release_operation_id`. Вторая колонка того же первичного ключа. |
| `challenge_id` | `UUID NOT NULL` | Челлендж, для которого выполнена команда. Таблица челленджей находится в другой БД. |
| `request_hash` | `BYTEA NOT NULL CHECK (octet_length(request_hash) = 32)` | Отпечаток параметров команды. Для RESERVE учитываются `user_id`, `challenge_id` и `amount`, для RELEASE — `hold_id`, `challenge_id` и `reason`. |
| `result` | `JSONB NOT NULL` | Ответ Coins при повторе команды, включая бизнес-отказ. В ответе RESERVE поле `hold_id` заполнено только при результате RESERVED. |
| `created_at` | `TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP` | Когда Coins сохранил результат. |

После объявления последней колонки внутри `CREATE TABLE` через запятую указывается ограничение таблицы `PRIMARY KEY (kind, id)`. Один вид команды и один UUID вместе определяют единственную запись. Значение по умолчанию есть только у `created_at`.

При успехе Coins фиксирует результат команды, изменение резерва и кошелька, а также запись ledger в одной транзакции. При INSUFFICIENT_FUNDS или ACTIVE_HOLD_EXISTS фиксируется только результат команды. Временная ошибка с откатом транзакции оставляет команду доступной для повтора. Повтор с тем же ключом (kind, id) и отпечатком возвращает сохранённый ответ, включая прежний отказ после пополнения кошелька. Иной отпечаток при том же ключе даёт gRPC ALREADY_EXISTS. Правила действуют также для параллельных вызовов; дополнительных индексов в миграции 021 не требуется.

Например, успешная публикация Васи создаёт строку (RESERVE, O1) с исходом RESERVED и hold_id H1. При возврате ставки добавляется вторая строка (RELEASE, R1) с исходом RELEASED для H1. Обе команды проходят по gRPC; в Kafka inbox они не записываются.

#### `coin_stake_sets` — приём ставок по турниру

В миграции Coins для T3 создать одну строку состояния на турнир при первом успешном резервировании. Например, при публикации турнира C1 появляются резерв Васи H1 в `coin_holds` и строка C1 со значением OPEN в `coin_stake_sets`. Сумма и владелец H1 хранятся в резерве. Строка C1 нужна Coins, чтобы команды разных игроков и будущее закрытие набора могли заблокировать одну и ту же запись турнира. Блокировка кошелька Васи сама по себе не координирует операцию с кошельком Игоря.

| Поле | Объявление колонки в PostgreSQL | Назначение и ограничения |
| --- | --- | --- |
| `challenge_id` | `UUID NOT NULL PRIMARY KEY` | ID челленджа. На один челлендж приходится одна строка состояния приёма ставок. |
| `state` | `VARCHAR(32) NOT NULL CHECK (state IN ('OPEN', 'SEALED', 'CANCEL_DRAINING', 'SETTLED', 'CANCELLED'))` | Состояние набора. При первом успешном резерве Coins явно записывает `OPEN`. |
| `cancellation_id` | `UUID NULL` | ID операции отмены. При первой ставке поле пустое. |
| `set_version` | `BIGINT NULL` | Версия зафиксированного набора ставок. При первой ставке поле пустое. |
| `digest` | `BYTEA NULL CHECK (octet_length(digest) = 32)` | Контрольная сумма зафиксированного набора. При первой ставке поле пустое. Заполненное значение занимает 32 байта. |
| `created_at` | `TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP` | Когда Coins создал строку при первом успешном резерве. |
| `updated_at` | `TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP` | Когда состояние набора меняли в последний раз. При обновлении строки время выставляет Coins. |

Значение по умолчанию задано только для `created_at` и `updated_at`. Для необязательных полей при вставке без значения PostgreSQL сохраняет `NULL`.

| Ограничение таблицы в PostgreSQL | Что оно проверяет |
| --- | --- |
| `CHECK ((set_version IS NULL) = (digest IS NULL))` | Версия и контрольная сумма либо обе заполнены, либо обе пусты. Это правило действует и при отмене: набор могли успеть зафиксировать до отмены. |
| `CHECK (state <> 'OPEN' OR set_version IS NULL)` | Пока приём ставок открыт, версия и контрольная сумма пусты. |
| `CHECK (state NOT IN ('SEALED', 'SETTLED') OR set_version IS NOT NULL)` | У зафиксированного или рассчитанного набора есть версия и контрольная сумма. |
| `CHECK (state NOT IN ('CANCEL_DRAINING', 'CANCELLED') OR cancellation_id IS NOT NULL)` | Во время отмены и после её завершения обязателен ID операции отмены. |

Для новой команды Coins проверяет состояние набора под блокировкой. Первую строку OPEN и успешный резерв фиксирует одна транзакция. При конкуренции за создание строки используется уникальность challenge_id; существующее состояние сохраняется. Окончательный отказ при первой ставке из-за нехватки средств сохраняет только результат команды. Повтор уже обработанной команды возвращает сохранённый результат, даже если состояние набора с тех пор изменилось.

Пример для будущего этапа: если набор C1 уже SEALED, поступившая с опозданием новая команда резервирования для Игоря отклоняется до изменения его баланса. В 021 входят таблица, создание OPEN и проверка состояния при резервировании; операции закрытия набора, отмены турнира и распределения банка относятся к следующим этапам. [Модель Coins](../../system-design/services/coins/36-coins-data-model.md) · [Контракт ставок](../../system-design/services/coins/34-coins-stake-and-settlement-contract.md)

## Критерии готовности

- [x] Для дуэли и группы валидная публикация возвращает ID и OPEN, условия и программа совпадают с отправленными, автор зарегистрирован участником.
- [x] При ошибке проверки или недостатке монет API возвращает причину отказа. Опубликованный челлендж отсутствует.
- [x] При потере ответа Coins или HTTP-ответа, повторе запроса и перезапуске Challenge сохраняется один окончательный результат без второго резерва.
- [x] Контракты, миграции и сквозной путь проверены по [плану проверки](verification.md).

## Решения по итогам реализации

Результаты локальной приёмки приведены в [отчёте о проверке](verification.md). Вызовы Catalog при новой публикации выполняются напрямую из Challenge. Решения по доступу и компенсации зафиксированы в [журнале согласования](questions.md).

Изменение балансов сохранено в методах `creditAvailable` и `tryReserve` сущности кошелька. Методы проверяют сумму, используют `Math.addExact` при увеличении баланса и сохраняют состояние при недостатке средств. Сервис Coins отвечает за блокировки, идемпотентность и атомарную запись результата, резерва и проводки. [Сущность кошелька](../../services/coins-service/src/main/java/io/github/returnaction/fitness/coins/wallet/entity/WalletEntity.java)
