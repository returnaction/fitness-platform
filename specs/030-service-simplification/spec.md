# Упрощение микросервисов без изменения поведения приложения

> **Статус:** in-progress\
> **Номер:** 030\
> **Связанные документы:** [план](plan.md) · [задачи](tasks.md) · [архитектура](../../system-design/README.md) · [правила проверок](../../docs/engineering-standards.md#guard-rationale)\
> **Заменяет / заменена:** —

**Активна только в ветке `53-challenge-drafts-spec-simplification`.** Согласованы безопасные упрощения и измерения SQL. По семи спорным пунктам сохраняем текущее поведение. [029](../029-task-camera/spec.md) продолжается в исходной ветке. Слияние требует отдельной приёмки.

## Цель

Сохранить для игрока корректные регистрацию, профиль, баланс, участие в турнирах и доступ к заданиям. Упростить обработку этих операций там, где уже полученные данные позволяют избежать повторной проверки, преобразования или обращения в БД.

## Границы

### Входит в эту спецификацию

Полный разбор 43 случаев по состоянию ветки `53-challenge-drafts-spec` на [e6385d0](https://github.com/returnaction/fitness-platform/commit/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0). На этот коммит закреплены ссылки на фрагменты кода. Охвачены 405 основных Java-файлов, связанные тесты, маршруты Flutter, общие библиотеки, семь OpenAPI, шесть файлов protobuf, спецификации, архитектура и миграции Liquibase. Это статическая ревизия. Приложение и тесты для неё не запускались. Оценки сокращения запросов получены из кода.

| Сервис и переход к разбору | Java-файлы | Случаи | 🟢 Упростить | 🟡 Обсудить | 🔴 Сохранить | ⚪ Проверить |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| [gateway-service](#gateway-service) | 48 | 5 | 4 | 0 | 1 | 0 |
| [identity-service](#identity-service) | 105 | 11 | 8 | 1 | 1 | 1 |
| [accounts-service](#accounts-service) | 36 | 4 | 1 | 0 | 3 | 0 |
| [coins-service](#coins-service) | 64 | 8 | 2 | 3 | 2 | 1 |
| [challenge-service](#challenge-service) | 100 | 10 | 5 | 2 | 3 | 0 |
| [video-proof-service](#video-proof-service) | 21 | 2 | 1 | 0 | 1 | 0 |
| [exercise-catalog-service](#exercise-catalog-service) | 23 | 2 | 0 | 1 | 1 | 0 |
| [moderation-service](#moderation-service) | 4 | 0 | 0 | 0 | 0 | 0 |
| [notifications-service](#notifications-service) | 4 | 0 | 0 | 0 | 0 | 0 |
| [Межсервисные правила](#межсервисные-правила) | — | 1 | 0 | 0 | 1 | 0 |
| **Итого** | **405** | **43** | **21** | **7** | **13** | **2** |

Самый заметный эффект ожидается в CH1 и I7. На каждый новый турнир и каждую выдачу сессии после регистрации можно сэкономить по одному обращению к БД. Ещё одно чтение в I8 относится к закрытому административному сценарию. В CH4 при 200 участниках можно убрать до 200 повторных преобразований UUID за запрос. В V1 остаются два преобразования времени вместо четырёх. У небольших упрощений приоритет ниже, если они усложняют чтение кода.

### Не входит в эту спецификацию

- Изменение публичных контрактов, финансовых правил, политик доступа, схемы БД, развёртывания и настроек сервера без отдельного согласования.
- Изменение генерации ID каталога, общего формата ошибок с `details`, приватных турниров, добавление универсального валидатора UUID, библиотек и обёрток.
- Реализация камеры, модерации, уведомлений, Kafka и RabbitMQ. В проверенном срезе нет рабочих обработчиков доставки событий этих сервисов. Архитектурные описания будущих потоков не доказывают их работу.
- Изменения, появившиеся после исходной ревизии. В частности, [5915a4b](https://github.com/returnaction/fitness-platform/commit/5915a4bbb48b0f7db3e107f98052081873d25864) добавил в Challenge `BeginProofUpload` и таблицу `challenge_proof_authorizations` по [029 T007.2](../029-task-camera/proof-authorization-verification.md). Их нельзя включать в число проверенных 43 случаев задним числом. До реализации повторно сверить все затронутые пути с актуальной веткой.

## Пользователи и права

| Участник | Доступ и ограничения |
| --- | --- |
| Гость | Регистрация и вход с проверкой внешнего ввода. Не получает чужую сессию по повторному ключу. |
| Игрок | Действия со своим профилем, кошельком, турнирами и заданиями в рамках прежних прав. Владелец определяется сервером. |
| Gateway | Проверяет JWT, активность сессии и разрешённый маршрут. Сохраняет прежние коды ошибок и дедлайны. |
| Внутренние сервисы | Обращаются друг к другу в рамках разрешений конкретного RPC. Сохраняются взаимная проверка сертификатов и проверка вызывающего сервиса. |
| Фоновые обработчики | Захватывают доступные операции, сверяют статус и владельца, возвращают результат повтора. Административный HTTP-доступ Identity остаётся закрытым. |

## Сценарии

### Сценарий: публикация турнира и повтор после потери ответа

**Дано.** Боря выбрал отжимания, цель 20 повторений и ставку 100 монет.

**Когда** Flutter отправляет программу через Gateway, Challenge проверяет её по каталогу, сохраняет заявку и вызывает Coins. Если ответ потерян, приложение повторяет запрос с тем же ключом.

**Тогда** при успешной вставке Challenge уже знает ID. При совпадении ключа он проверяет сохранённый отпечаток программы. Повтор возвращает результат исходной операции, одинаковая команда не резервирует ставку второй раз. После перезапуска обработчик может продолжить работу из БД.

### Сценарий повторной регистрации

Боря повторяет запрос, пока Identity создаёт профиль в Accounts и кошелёк в Coins. Операция и пользователь сохраняют свои ID. Попытка получает новый диагностический ID. Выдача сессии возможна только после готовности обеих сторон и сверки актуального пароля и состояния пользователя.

### Сценарий подготовки задания

Для своей активной попытки игрок получает соответствующее продолжение из Video Proof. При отсутствии блокирующей попытки Video Proof запрашивает доступ у Challenge. Разрешение с корректным сроком даёт предварительный просмотр. Чужое задание, завершившийся срок и технический сбой по-прежнему дают разные результаты.

### Ошибки и граничные случаи

| Условие | Ожидаемое поведение |
| --- | --- |
| Токен истёк ровно сейчас либо сессия отозвана | Отказ в доступе, даже если подпись корректна |
| Некорректные параметры страницы или лишний параметр внешнего запроса | Gateway возвращает 400 |
| Два устройства редактируют профиль | Изменение со старой версией даёт конфликт, отсутствие профиля обрабатывается отдельно |
| Гонка за последнее место | Повторная сверка состава под блокировкой, возврат ставки проигравшего |
| Два запроса награды с одним ключом | Одинаковый сохранённый ответ, одно зачисление |
| Время дня ещё не назначено | Доступ к заданию закрыт, без ошибки преобразования времени |
| Неполный ответ RPC или неизвестное решение | Не выдавать доступ и не подтверждать финансовую операцию по такому ответу |

## Бизнес-правила

Для каждого случая прослеживаем источник, влияние пользователя, тип, уже выполненные проверки, транспорт, БД и обратный путь. Повтор после сбоя, фоновый вызов, прямой запрос и ожидание блокировки проверяются отдельно. Внешний ввод сохраняет валидацию на границе. Между транзакциями состояние может измениться.

**Как читать выводы**

- 🟢 В проверенных цепочках результат для пользователя сохраняется. Публичные контракты и схемы остаются прежними. Изменения внутренних сигнатур и тестов указаны по месту. Примеры показывают заменяемые фрагменты, остальной код сохраняется.
- 🟡 Приведён вариант для обсуждения. До явного решения действует текущий код. Семь вопросов собраны в конце.
- 🔴 Текущий фрагмент и есть рекомендуемая реализация. Оставить поведение, контракт и регрессионные проверки.
- ⚪ Доказательств недостаточно. Сохранить текущий код до измерений. Примеры альтернатив не являются указанием внедрять их.

### gateway-service

#### G1 🟢 Срок JWT и дата выдачи

[AccessTokenClaimsValidator.java · 34–40](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/gateway-service/src/main/java/io/github/returnaction/fitness/gateway/security/jwt/AccessTokenClaimsValidator.java#L34-L40)

```java
Instant now = clock.instant();
if (issuedAt.isAfter(now)) {
    return invalidToken();
}
if (!expiresAt.isAfter(issuedAt) || !expiresAt.isAfter(now)) {
    return invalidToken();
}
```

Identity подписывает `iat` и `exp`. Flutter передаёт JWT, Gateway проверяет подпись и обязательные поля, Spring представляет время как `Instant`. Даже для произвольных дат при одном чтении часов из `issuedAt <= now` и `expiresAt > now` следует `expiresAt > issuedAt`. Если токен выдан в 12:00, сейчас 12:05 и он действителен до 12:15, дополнительное сравнение с 12:00 ничего не меняет. При нарушении порядка хотя бы одна из двух оставшихся проверок уже отклоняет токен.

```java
Instant now = clock.instant();
if (issuedAt.isAfter(now) || !expiresAt.isAfter(now)) {
    return invalidToken();
}
```

Сохранить предел в 900 секунд, обязательность обеих дат и отказ при `exp == now`. Сверить [JwtValidationTest.java · 217–236](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/gateway-service/src/test/java/io/github/returnaction/fitness/gateway/JwtValidationTest.java#L217-L236) и пример в [012 · 1085–1105](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/specs/012-gateway-refactor/spec.md#L1085-L1105).

#### G2 🟢 Пустой requestId внутри Gateway

[RequestIdResolver.java · 11–19](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/gateway-service/src/main/java/io/github/returnaction/fitness/gateway/request/RequestIdResolver.java#L11-L19)

```java
public static String getOrCreate(HttpServletRequest request) {
    Object existing = request.getAttribute(RequestIdFilter.REQUEST_ID_ATTRIBUTE);
    if (existing instanceof String requestId && !requestId.isBlank()) {
        return requestId;
    }
    String requestId = UUID.randomUUID().toString();
    request.setAttribute(RequestIdFilter.REQUEST_ID_ATTRIBUTE, requestId);
    return requestId;
}
```

[RequestIdFilter.java · 21–50](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/gateway-service/src/main/java/io/github/returnaction/fitness/gateway/request/RequestIdFilter.java#L21-L50) вызывает этот метод на обычной, асинхронной и ошибочной обработке. HTTP-заголовок клиента не записывает servlet-атрибут. Единственный писатель атрибута в Gateway сохраняет непустую строку из `UUID.randomUUID()`. Существующий ID затем используют ошибки, проксирование и CheckSession. Отсутствие атрибута при первом входе возможно.

```java
if (existing instanceof String requestId) {
    return requestId;
}
```

Оставить генерацию при отсутствии значения. Проверить `RequestContextTest`, включая повторную обработку ошибки. На другие сервисы правило не переносить. Они читают реальный HTTP-заголовок, который может отсутствовать, в том числе при прямом вызове каталога из Challenge.

#### G3 🟢 Поиск причины таймаута в обработчике ошибок

[GatewayErrorController.java · 25–32](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/gateway-service/src/main/java/io/github/returnaction/fitness/gateway/error/GatewayErrorController.java#L25-L32)

```java
Object failure = request.getAttribute(RequestDispatcher.ERROR_EXCEPTION);
boolean timeout = false;
for (Throwable current = failure instanceof Throwable throwable
        ? throwable
        : null; current != null; current = current.getCause()) {
    timeout |= current instanceof SocketTimeoutException;
}
int status = timeout ? 504 : 500;
```

При запросе списка турниров HTTP-клиент Gateway может получить вложенный `SocketTimeoutException`. Контейнер передаёт исключение в `/error`. [TransportFailure.java · 18–24](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/gateway-service/src/main/java/io/github/returnaction/fitness/gateway/error/TransportFailure.java#L18-L24) уже обходит ту же цепочку причин до первого совпадения. Повторяется код обхода в двух местах проекта.

```java
Object failure = request.getAttribute(RequestDispatcher.ERROR_EXCEPTION);
boolean timeout = failure instanceof Throwable throwable
    && TransportFailure.causedBy(throwable, SocketTimeoutException.class);
```

Проверить вложенный таймаут с 504, обычную ошибку и отсутствие исключения с 500. Сохранить `stopReadingRequest()`, идентификатор запроса и заголовки. Остальные стадии обработки дедлайна не затрагивать.

#### G4 🟢 Два чтения адреса при построении маршрутов

[GatewayRouteValidator.java · 12–23](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/gateway-service/src/main/java/io/github/returnaction/fitness/gateway/routing/GatewayRouteValidator.java#L12-L23)

```java
public static void validate(List<GatewayRoute> routes, UpstreamProperties upstreams) {
    if (routes.isEmpty()) {
        throw new IllegalStateException("Route catalog must not be empty");
    }
    var operations = new HashSet<String>();
    for (var route : routes) {
        if (!operations.add(route.method().name() + " " + route.path())) {
            throw new IllegalStateException("Duplicate route operation");
        }
        upstreams.baseUrl(route.upstream());
    }
}
```

Spring создаёт [UpstreamProperties.java · 14–33](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/gateway-service/src/main/java/io/github/returnaction/fitness/gateway/configuration/properties/UpstreamProperties.java#L14-L33) из конфигурации и сохраняет неизменяемую карту. Валидатор читает адрес и отбрасывает результат. Затем [GatewayRoutesConfiguration.java · 22–35](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/gateway-service/src/main/java/io/github/returnaction/fitness/gateway/routing/GatewayRoutesConfiguration.java#L22-L35) сразу строит все маршруты и повторно получает тот же адрес. Отсутствующий адрес по-прежнему приводит к ошибке запуска.

```java
public static void validate(List<GatewayRoute> routes) {
    if (routes.isEmpty()) {
        throw new IllegalStateException("Route catalog must not be empty");
    }
    var operations = new HashSet<String>();
    for (var route : routes) {
        if (!operations.add(route.method().name() + " " + route.path())) {
            throw new IllegalStateException("Duplicate route operation");
        }
    }
}
```

Вызывать `GatewayRouteValidator.validate(routes)`. Сохранить `.before(uri(upstreams.baseUrl(definition.upstream()).toString()))`. В [RouteValidationTest.java · 180–204](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/gateway-service/src/test/java/io/github/returnaction/fitness/gateway/RouteValidationTest.java#L180-L204) проверять отсутствие адреса при построении маршрутов. Если конфигурация содержит несколько ошибок, может измениться порядок диагностики. Это упрощение только при старте.

#### G5 🔴 Внешний курсор и размер страницы

[RouteValidationFilter.java · 92–102](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/gateway-service/src/main/java/io/github/returnaction/fitness/gateway/routing/RouteValidationFilter.java#L92-L102)

```java
private static boolean validPageValue(String name, String value) {
    try {
        if (name.equals("limit")) {
            int limit = Integer.parseInt(value);
            return limit >= 20 && limit <= 100;
        }
        return name.equals("cursor") && UUID.fromString(value).toString().equalsIgnoreCase(value);
    } catch (IllegalArgumentException ex) {
        return false;
    }
}
```

Flutter получает курсор из ответа Challenge, но клиент может изменить следующий URL. Для `GET /api/v1/challenges?cursor=1-1-1-1-1` Java распознаёт сокращённый UUID. Gateway требует полную форму, проверяет перечень и кратность параметров ещё до дальнейшей обработки. В [ChallengeDiscoveryController.java · 41–45](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/discovery/controller/ChallengeDiscoveryController.java#L41-L45) Spring заново преобразует HTTP-строку в UUID, а `@Min(20) @Max(100)` ограничивают размер страницы. Прямой вызов минует Gateway.

Сохранить обе границы. [ChallengeServiceApplicationTest.java · 385–393](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/ChallengeServiceApplicationTest.java#L385-L393) подтверждает различие для сокращённого курсора и прямых запросов. Проверить также [недопустимые параметры · 514–519](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/ChallengeServiceApplicationTest.java#L514-L519). Снятие фильтра изменит внешний API.

### identity-service

#### I1 🟢 Повторная проверка пароля на null

[RegistrationSessionService.java · 24–35](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/registration/service/RegistrationSessionService.java#L24-L35)

```java
@Transactional
public IssuedSession create(UUID operationId, String password) {
    var row = repository.lockRegistration(operationId);
    if (password == null || !passwordEncoder.matches(password, row.passwordHash())) {
        throw new RegistrationConflictException("idempotency_key_conflict");
    }
    if (!"ACTIVE".equals(row.userStatus()) || !"COMPLETED".equals(row.operationStatus())) {
        throw new RegistrationNotReadyException();
    }
    repository.revokeRegistrationSessions(operationId);
    return issueSession(row.userId(), operationId);
}
```

Flutter → Gateway → RegistrationController → [RegistrationFacade.java · 42–52](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/registration/service/RegistrationFacade.java#L42-L52) → [RegistrationService.java · 41–47](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/registration/service/RegistrationService.java#L41-L47) → [CredentialsValidator.java · 47–55](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/shared/validation/CredentialsValidator.java#L47-L55). Внешний пароль может отсутствовать, тогда валидация прерывает регистрацию. После ожидания Accounts и Coins фасад берёт пароль из того же неизменяемого запроса. [SessionTokenService.java · 22–25](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/session/service/SessionTokenService.java#L22-L25) передаёт его в `create`. Другого рабочего источника у этого метода нет. Вход по паролю использует отдельный `createLogin`.

```java
if (!passwordEncoder.matches(password, row.passwordHash())) {
    throw new RegistrationConflictException("idempotency_key_conflict");
}
```

Сохранить проверку хеша под блокировкой и статусов ACTIVE и COMPLETED. За время ожидания хеш и статус в БД могут измениться. Проверить регистрацию без пароля, повтор с другим паролем и выдачу сессии после завершения.

#### I2 🟢 Проверка параметров захвата фоновой операции

[RegistrationLeaseRepository.java · 30–34](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/registration/repository/RegistrationLeaseRepository.java#L30-L34)

```java
private List<RegistrationLease> claimStage(UUID owner, int limit, int leaseSeconds, boolean walletStage) {
    if (owner == null || limit < 1 || leaseSeconds < 1) {
        throw new IllegalArgumentException("Invalid lease configuration");
    }
    var rows = entityManager.createNativeQuery("""
```

[RegistrationScheduler.java · 15–45](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/registration/worker/RegistrationScheduler.java#L15-L45) присваивает `profileOwner` и `walletOwner` результат `UUID.randomUUID()` в полях `final`. Оба плановых вызова передают литерал `1`. Конструктор отвергает `leaseSeconds < 16`. Запрос игрока не управляет ни одним из трёх значений. Тестовые вызовы репозитория с другими положительными лимитами остаются допустимыми.

В `claimStage` удалить только начальный блок `if`. Первой операцией станет существующий запрос, начало которого приведено ниже.

[RegistrationLeaseRepository.java · 34–43](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/registration/repository/RegistrationLeaseRepository.java#L34-L43)

```java
var rows = entityManager.createNativeQuery("""
        WITH candidates AS (
            SELECT id FROM registration_operations
            WHERE status = 'PENDING' AND recovery_blocked_at IS NULL
              AND ((:walletStage = FALSE AND NOT profile_ready)
                   OR (:walletStage = TRUE AND profile_ready AND NOT wallet_ready))
              AND next_retry_at <= clock_timestamp()
              AND (lease_until IS NULL OR lease_until <= clock_timestamp())
            ORDER BY next_retry_at, id FOR UPDATE SKIP LOCKED LIMIT :limit
        )
```

Сохранить проверку конфигурации в конструкторе, `SKIP LOCKED`, проверку владельца, версии и срока при записи результата. В `RegistrationSchedulerTest` проверить оба обработчика, в интеграционном тесте — перехват истёкшей аренды.

#### I3 🟢 Проверка транзакции перед сетевым вызовом

[ProfileCreationProcessor.java · 21–38](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/registration/worker/ProfileCreationProcessor.java#L21-L38)

```java
public void process(RegistrationLease lease) {
    if (TransactionSynchronizationManager.isActualTransactionActive()) {
        throw new IllegalStateException("Network creation must not run inside a transaction");
    }
    try {
        client.createProfileIfAbsent(UUID.randomUUID(), lease.operationId(), lease.userId());
        leases.markProfileReady(lease);
    } catch (StatusRuntimeException exception) {
        Status.Code code = exception.getStatus().getCode();
        boolean retry = switch (code) {
            case UNAVAILABLE, DEADLINE_EXCEEDED, RESOURCE_EXHAUSTED, ABORTED, INTERNAL -> true;
            default -> false;
        };
        leases.recordFailure(lease, retry, "ACCOUNTS_" + code.name());
    } catch (IllegalStateException exception) {
        leases.recordFailure(lease, false, "ACCOUNTS_INVALID_RESPONSE");
    }
}
```

Тот же блок есть в [WalletCreationProcessor.java · 21–28](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/registration/worker/WalletCreationProcessor.java#L21-L28). Планировщик передаёт задания в отдельный [пул потоков · 30–49](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/registration/worker/RegistrationTaskRunner.java#L30-L49). В [processOne · 72–79](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/registration/worker/RegistrationTaskRunner.java#L72-L79) вызов `claim.get()` проходит через транзакционный Spring-компонент и возвращается после завершения захвата в PostgreSQL. Следующий вызов `process.accept(leases.getFirst())` не обёрнут во внешнюю транзакцию. Результат RPC сохраняется отдельным вызовом репозитория. Это справедливо и для повторной попытки.

Удалить из обоих `process` только блок `isActualTransactionActive()`. Ветку профиля начинать так, в ветке кошелька оставить её собственную обработку результата.

```java
public void process(RegistrationLease lease) {
    try {
        client.createProfileIfAbsent(UUID.randomUUID(), lease.operationId(), lease.userId());
        leases.markProfileReady(lease);
    } catch (StatusRuntimeException exception) {
        Status.Code code = exception.getStatus().getCode();
        boolean retry = switch (code) {
            case UNAVAILABLE, DEADLINE_EXCEEDED, RESOURCE_EXHAUSTED, ABORTED, INTERNAL -> true;
            default -> false;
        };
        leases.recordFailure(lease, retry, "ACCOUNTS_" + code.name());
    } catch (IllegalStateException exception) {
        leases.recordFailure(lease, false, "ACCOUNTS_INVALID_RESPONSE");
    }
}
```

Прямой Java-вызов внутри чужой транзакции потерял бы защиту. Перед изменением повторно проверить все вызовы. Сохранить запрет сетевых операций внутри транзакции и [интеграционную проверку · 150–163](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/test/java/io/github/returnaction/fitness/identity/registration/RegistrationServiceIntegrationTest.java#L150-L163) для профиля и кошелька, в том числе при повторе.

#### I4 🟢 Строка userId в двух клиентах регистрации

[ProfileCreationClient.java · 41–53](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/registration/grpc/ProfileCreationClient.java#L41-L53)

```java
public void createProfileIfAbsent(UUID requestId, UUID operationId, UUID userId) {
    var response = ProfileCreationServiceGrpc.newBlockingStub(channel)
        .withDeadlineAfter(3, TimeUnit.SECONDS)
        .createProfileIfAbsent(CreateProfileIfAbsentRequest.newBuilder()
            .setRequestId(requestId.toString())
            .setRegistrationOperationId(operationId.toString())
            .setUserId(userId.toString())
            .build());
    if (!response.getUserId().equals(userId.toString())
        || response.getStatus() != CreationStatus.CREATION_STATUS_READY) {
        throw new IllegalStateException("Invalid Accounts creation response");
    }
}
```

Аналогично в [WalletCreationClient.java · 41–51](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/registration/grpc/WalletCreationClient.java#L41-L51). Identity создаёт UUID пользователя, сохраняет его в PostgreSQL, обработчик получает UUID из захваченной операции. Для каждой попытки отправляет строку по gRPC и ожидает тот же ID и READY в ответе. Второй вызов `toString()` внутри одной попытки даёт тот же результат.

```java
String expectedUserId = userId.toString();
var response = ProfileCreationServiceGrpc.newBlockingStub(channel)
    .withDeadlineAfter(3, TimeUnit.SECONDS)
    .createProfileIfAbsent(CreateProfileIfAbsentRequest.newBuilder()
        .setRequestId(requestId.toString())
        .setRegistrationOperationId(operationId.toString())
        .setUserId(expectedUserId)
        .build());
if (!expectedUserId.equals(response.getUserId())
        || response.getStatus() != CreationStatus.CREATION_STATUS_READY) {
    throw new IllegalStateException("Invalid Accounts creation response");
}
```

В клиенте Coins применить ту же локальную переменную, сохранив вызов кошелька и собственное сообщение. Проверить чужой ID, отсутствие READY, повтор после потери ответа. Операция и пользователь сохраняют ID, идентификатор вызова меняется.

#### I5 🟢 Отсутствующий хеш refresh-токена

[RefreshTokenState.java · 11–18](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/session/model/RefreshTokenState.java#L11-L18)

```java
public RefreshTokenState {
    hash = hash == null ? null : hash.clone();
}

@Override
public byte[] hash() {
    return hash == null ? null : hash.clone();
}
```

Identity создаёт токен, хеширует секрет и сохраняет его. [RefreshTokenRepository.java · 47–55](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/session/repository/RefreshTokenRepository.java#L47-L55) выбирает `secret_hash` без внешнего соединения и под блокировкой. [Схема refresh_tokens · 121–131](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/resources/db/changelog/changes/001-initial-identity-schema.sql#L121-L131) задаёт `BYTEA NOT NULL` и длину 32 байта. Отсутствующая строка обрабатывается до создания объекта. Других мест создания состояния в основной реализации нет.

```java
public RefreshTokenState {
    hash = hash.clone();
}

@Override
public byte[] hash() {
    return hash.clone();
}
```

Массив изменяемый. Обе защитные копии нужны. Сохранить сравнение хеша, отказ при отсутствии записи, истечении или повторном использовании токена. Проверить, что изменение исходного и возвращённого массива не меняет внутренний хеш.

#### I6 🟢 Список ролей при подписании JWT

[AccessTokenSigner.java · 43–48](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/security/jwt/AccessTokenSigner.java#L43-L48)

```java
public String sign(UUID userId, UUID sessionId, Instant sessionExpiresAt, List<RoleCode> roles) {
    Objects.requireNonNull(userId);
    Objects.requireNonNull(sessionId);
    if (roles == null || roles.isEmpty() || roles.stream().anyMatch(Objects::isNull)) {
        throw new IllegalStateException("Access token requires assigned roles");
    }
```

Регистрация и вход через [SessionTokenService.java · 27–37](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/session/service/SessionTokenService.java#L27-L37), обновление через [RefreshTokenService.java · 60–72](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/session/service/RefreshTokenService.java#L60-L72) запрашивают актуальные роли. [UserRoleRepository.java · 13–18](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/registration/repository/UserRoleRepository.java#L13-L18) возвращает коллекцию Spring Data, при отсутствии строк она пуста. Внутреннее соединение с `roles` выбирает `code`. [Ограничения ролей · 33–47](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/resources/db/changelog/changes/001-initial-identity-schema.sql#L33-L47) запрещают NULL и неизвестные коды. Отсутствие назначений возможно.

```java
if (roles.isEmpty()) {
    throw new IllegalStateException("Access token requires assigned roles");
}
```

Сохранить повторное получение актуальных ролей, обработку пустого списка и проверку внешнего JWT на Gateway. Проверить отсутствие назначений, выдачу и обновление токена после изменения ролей.

#### I7 🟢 Отдельный SELECT перед блокировкой пользователя

[RegistrationSessionRepository.java · 16–40](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/registration/repository/RegistrationSessionRepository.java#L16-L40)

```java
public RegistrationCredentials lockRegistration(UUID operationId) {
    var userIds = entityManager.createNativeQuery("SELECT user_id FROM registration_operations WHERE id=:id")
            .setParameter("id", operationId)
            .getResultList();
    if (userIds.isEmpty())
        throw new IllegalArgumentException("Registration is unavailable");
    // Единый порядок: пользователь, затем операция регистрации.
    var users = entityManager.createNativeQuery("SELECT id FROM users WHERE id=:id FOR UPDATE")
            .setParameter("id", userIds.getFirst())
            .getResultList();
    if (users.isEmpty())
        throw new IllegalArgumentException("Registration is unavailable");
    var rows = entityManager.createNativeQuery("""
            SELECT u.id, u.status AS user_status, o.status AS operation_status, c.password_hash
            FROM registration_operations o
            JOIN users u ON u.id = o.user_id
            JOIN user_credentials c ON c.user_id = u.id
            WHERE o.id = :operationId
            FOR UPDATE OF o
            """).setParameter("operationId", operationId).getResultList();
    if (rows.isEmpty())
        throw new IllegalArgumentException("Registration is unavailable");
    Object[] row = (Object[]) rows.getFirst();
    return new RegistrationCredentials((UUID) row[0], (String) row[1], (String) row[2], (String) row[3]);
}
```

После завершения регистрации Identity выдаёт сессию. Первое чтение извлекает только `user_id`, второе блокирует пользователя, третье блокирует заявку и получает статусы с хешем. [registration_operations.user_id · 55–60](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/resources/db/changelog/changes/001-initial-identity-schema.sql#L55-L60) имеет тип UUID, обязателен, уникален и ссылается на `users.id`. Другого владельца операция в текущих путях не получает.

Объединить первые два чтения. Отсутствие результата по-прежнему означает недоступную регистрацию.

```java
var users = entityManager.createNativeQuery("""
    SELECT u.id
    FROM users u
    JOIN registration_operations o ON o.user_id = u.id
    WHERE o.id = :operationId
    FOR UPDATE OF u
    """)
    .setParameter("operationId", operationId)
    .getResultList();
if (users.isEmpty()) {
    throw new IllegalArgumentException("Registration is unavailable");
}
```

Третий запрос с `FOR UPDATE OF o` оставить отдельным. Порядок блокировок остаётся «пользователь → заявка». Ожидается два чтения вместо трёх в этом методе. Проверить SQL, одновременную выдачу сессий, смену пароля, незавершённую регистрацию и повтор запроса.

#### I8 🟢 Повторное чтение после восстановления заявки

[RegistrationRecoveryService.java · 34–44](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/registration/service/RegistrationRecoveryService.java#L34-L44)

```java
RegistrationRecoveryState state = repository.find(operationId, true);
if (state.version() != expectedVersion)
    throw new RecoveryConflictException("version_conflict");
if (!"PENDING".equals(state.status()) || state.recoveryBlockedAt() == null) {
    throw new RecoveryConflictException("operation_not_blocked");
}
int updated = repository.resume(operationId);
if (updated != 1)
    throw new RecoveryConflictException("operation_busy");
repository.writeAudit(operationId, actorUserId, reason, state.lastErrorCode());
return repository.find(operationId, false);
```

Административный маршрут закрыт. В прямом вызове сервиса одна транзакция блокирует заявку, проверяет версию и причину остановки, обновляет аренду, пишет аудит и повторно читает строку. [RegistrationRecoveryRepository.java · 17–47](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/registration/repository/RegistrationRecoveryRepository.java#L17-L47) уже содержит все нужные столбцы и преобразование результата. Аудит пишет в другую таблицу.

Предлагается использовать PostgreSQL `RETURNING` в существующем методе.

```sql
UPDATE registration_operations
SET recovery_blocked_at = NULL, last_error_code = NULL,
    next_retry_at = clock_timestamp(), lease_owner = NULL, lease_until = NULL,
    lease_version = lease_version + 1, version = version + 1,
    updated_at = clock_timestamp()
WHERE id = :id AND (lease_until IS NULL OR lease_until <= clock_timestamp())
RETURNING id, status, version, recovery_blocked_at, last_error_code
```

Репозиторий возвращает `Optional<RegistrationRecoveryState>` из набора строк вместо счётчика `executeUpdate()`. Переиспользовать текущий маппинг.

```java
RegistrationRecoveryState updated = repository.resume(operationId)
    .orElseThrow(() -> new RecoveryConflictException("operation_busy"));
repository.writeAudit(operationId, actorUserId, reason, state.lastErrorCode());
return updated;
```

Проверить новую версию, прежний код ошибки в аудите, занятую операцию и откат при ошибке аудита. Ожидается на один SELECT меньше только в этой процедуре. Обычная регистрация её не вызывает.

#### I9 🟡 Каноническая запись UUID в CheckSession

[SessionVerificationGrpcService.java · 25–35](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/session/grpc/SessionVerificationGrpcService.java#L25-L35)

```java
public void checkSession(CheckSessionRequest request, StreamObserver<CheckSessionResponse> observer) {
    UUID user;
    UUID session;
    try {
        canonicalUuid(request.getRequestId());
        user = canonicalUuid(request.getUserId());
        session = canonicalUuid(request.getSessionId());
    } catch (IllegalArgumentException exception) {
        observer.onError(Status.INVALID_ARGUMENT.withDescription("Invalid UUID").asRuntimeException());
        return;
    }
```

[SessionVerificationGrpcService.java · 53–58](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/session/grpc/SessionVerificationGrpcService.java#L53-L58)

```java
private UUID canonicalUuid(String value) {
    UUID uuid = UUID.fromString(value);
    if (!uuid.toString().equals(value))
        throw new IllegalArgumentException("Invalid UUID");
    return uuid;
}
```

Identity записывает `sub` и `sid` через `UUID.toString()`. Flutter передаёт токен. [Gateway · 25–31](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/gateway-service/src/main/java/io/github/returnaction/fitness/gateway/security/jwt/AccessTokenClaimsValidator.java#L25-L31) проверяет подпись в составе цепочки JWT и каноническую форму полей. Он сам создаёт requestId. [SessionVerificationFilter.java · 39–49](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/gateway-service/src/main/java/io/github/returnaction/fitness/gateway/security/session/SessionVerificationFilter.java#L39-L49) передаёт строки в [GrpcSessionVerificationClient.java · 42–52](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/gateway-service/src/main/java/io/github/returnaction/fitness/gateway/security/session/GrpcSessionVerificationClient.java#L42-L52). [SessionCallerAuthorization.java · 24–44](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/session/grpc/SessionCallerAuthorization.java#L24-L44) проверяет сертификат и разрешённого вызывающего. В рабочем пути нестандартная запись не возникает.

[CheckSession · 11–25](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/contracts/proto/identity-session-v1.proto#L11-L25) задаёт строковые поля, [архитектурное описание · 15–24](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/system-design/interactions/59-identity-accounts-internal-api.md#L15-L24) задаёт формат UUID в нижнем регистре. Решить отдельно, должен ли получатель отклонять любую другую запись. Возможный вариант приведён по образцу CH10.

```java
try {
    UUID.fromString(request.getRequestId());
    user = UUID.fromString(request.getUserId());
    session = UUID.fromString(request.getSessionId());
} catch (IllegalArgumentException exception) {
    observer.onError(Status.INVALID_ARGUMENT.withDescription("Invalid UUID").asRuntimeException());
    return;
}
```

Такой вариант расширяет форматы прямого RPC. Отдельно решить, требуется ли разбирать диагностический requestId, результат которого отбрасывается. До решения сохраняется строгая проверка. Если договорённость меняется, синхронизировать документацию и тесты `SessionVerificationGrpcServiceTest` для пустой, сокращённой и прописной записи. Сохранить [проверку принадлежности сессии · 19–28](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/session/repository/SessionVerificationRepository.java#L19-L28), ACTIVE, срока и отзыва. Выход пользователя возможен после выдачи JWT.

#### I10 🔴 Валидация восстановления регистрации в сервисе

[RegistrationRecoveryService.java · 27–45](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/registration/service/RegistrationRecoveryService.java#L27-L45)

```java
@Transactional
public RegistrationRecoveryState resume(UUID operationId, UUID actorUserId, long expectedVersion, String reason) {
    Objects.requireNonNull(actorUserId, "actorUserId");
    if (expectedVersion < 1 || reason == null || reason.isBlank()
            || reason.codePointCount(0, reason.length()) > 500) {
        throw new IllegalArgumentException("Invalid recovery request");
    }
    RegistrationRecoveryState state = repository.find(operationId, true);
    if (state.version() != expectedVersion)
        throw new RecoveryConflictException("version_conflict");
    if (!"PENDING".equals(state.status()) || state.recoveryBlockedAt() == null) {
        throw new RecoveryConflictException("operation_not_blocked");
    }
    int updated = repository.resume(operationId);
    if (updated != 1)
        throw new RecoveryConflictException("operation_busy");
    repository.writeAudit(operationId, actorUserId, reason, state.lastErrorCode());
    return repository.find(operationId, false);
}
```

В [RegistrationRecoveryController.java · 32–36](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/registration/controller/RegistrationRecoveryController.java#L32-L36) есть `@Valid`, но административный HTTP-путь закрывают [правила доступа · 48–51](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/security/config/SecurityConfiguration.java#L48-L51) и [HttpOperationFilter.java · 33–48](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/security/HttpOperationFilter.java#L33-L48). Прямой вызов обходит MVC. [Тест прямого вызова · 493–495](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/test/java/io/github/returnaction/fitness/identity/registration/RegistrationServiceIntegrationTest.java#L493-L495) передаёт строку из пробела и ожидает `IllegalArgumentException`. Действующая гарантия метода включает проверку автора, версии и причины. Сохранить её до отдельного решения по административному API.

#### I11 ⚪ Возможное предварительное чтение перед вставкой новых сущностей

[RegistrationCreationService.java · 48–58](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/registration/service/RegistrationCreationService.java#L48-L58)

```java
RoleEntity userRole = roleRepository.findByCode(RoleCode.USER)
        .orElseThrow(() -> new IllegalStateException("Required USER role is missing"));
UUID userId = UUID.randomUUID();
UserEntity user = new UserEntity(userId, input.emailCanonical(), UserStatus.PENDING);
userRepository.save(user);
userCredentialRepository.save(new UserCredentialEntity(userId, passwordEncoder.encode(input.password())));
userRoleRepository.save(new UserRoleEntity(new UserRoleId(userId, userRole.getId())));

RegistrationOperationEntity operation = new RegistrationOperationEntity(UUID.randomUUID(), digest, userId);
operationRepository.save(operation);
return new RegistrationStartResult(operation.getId(), userId, input.emailCanonical());
```

Identity заранее генерирует ID пользователя и операции, создаёт учётные данные и назначение роли с уже установленными ключами. Spring Data выбирает `persist` или `merge` по признаку новой записи. Ненулевой ID при отсутствии подходящей версии или специального определения новизны может привести к `merge` и дополнительному SELECT. Из одного вызова `save()` количество SQL не следует.

Сначала снять SQL регистрации в тестовой PostgreSQL и отличить чтение роли, повторного ключа и почты от поиска только что сгенерированных PK. Если чтение подтверждено, для гарантированно новой записи проверить вариант `entityManager.persist(user);` в слое сохранения. Сравнить повтор и конфликт вставки при завершении транзакции. До измерений ничего не заменять.

### accounts-service

#### A1 🟢 Повторное преобразование userId в ответе Identity

[ProfileCreationGrpcService.java · 48–71](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/accounts-service/src/main/java/io/github/returnaction/fitness/accounts/profile/grpc/ProfileCreationGrpcService.java#L48-L71)

```java
    sendReady(observer, userId);
}

private UUID userIdFrom(CreateProfileIfAbsentRequest request) {
    parseCanonicalUuid(request.getRequestId());
    parseCanonicalUuid(request.getRegistrationOperationId());
    return parseCanonicalUuid(request.getUserId());
}

private UUID parseCanonicalUuid(String value) {
    UUID uuid = UUID.fromString(value);
    if (!uuid.toString().equals(value)) {
        throw new IllegalArgumentException("Noncanonical UUID");
    }
    return uuid;
}

private void sendReady(StreamObserver<CreateProfileIfAbsentResponse> observer, UUID userId) {
    observer.onNext(CreateProfileIfAbsentResponse.newBuilder()
            .setUserId(userId.toString())
            .setStatus(CreationStatus.CREATION_STATUS_READY)
            .build());
    observer.onCompleted();
}
```

Identity передаёт строку UUID, Accounts проверяет полное совпадение с `UUID.toString()`, передаёт UUID в создание профиля и после успеха заново форматирует его для READY. В неизменяемом запросе уже лежит доказанно идентичная строка. Вызов после успешного создания можно заменить на `sendReady(observer, request.getUserId());`.

```java
private void sendReady(StreamObserver<CreateProfileIfAbsentResponse> observer, String userId) {
    observer.onNext(CreateProfileIfAbsentResponse.newBuilder()
        .setUserId(userId)
        .setStatus(CreationStatus.CREATION_STATUS_READY)
        .build());
    observer.onCompleted();
}
```

Проверить возврат ровно того же ID и отсутствие READY при ошибке БД. Вывод зависит от A2. Если формат входа расширится, снова проверить, в какой форме Identity получает ID.

#### A2 🔴 Строгий формат UUID в двух RPC Accounts

[PublicProfileGrpcService.java · 30–46](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/accounts-service/src/main/java/io/github/returnaction/fitness/accounts/profile/grpc/PublicProfileGrpcService.java#L30-L46)

```java
Set<UUID> ids = new LinkedHashSet<>();
try {
    canonicalId(request.getRequestId());
    for (String value : request.getUserIdsList()) {
        if (!ids.add(canonicalId(value))) {
            observer.onError(Status.INVALID_ARGUMENT.withDescription("DUPLICATE_USER_ID").asRuntimeException());
            return;
        }
    }
} catch (IllegalArgumentException invalid) {
    observer.onError(Status.INVALID_ARGUMENT.withDescription("INVALID_UUID").asRuntimeException());
    return;
}
if (ids.isEmpty()) {
    observer.onError(Status.INVALID_ARGUMENT.withDescription("EMPTY_USER_IDS").asRuntimeException());
    return;
}
```

При регистрации [ProfileCreationGrpcService.java · 51–62](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/accounts-service/src/main/java/io/github/returnaction/fitness/accounts/profile/grpc/ProfileCreationGrpcService.java#L51-L62) проверяет три UUID из Identity. При открытии карточки турнира Challenge берёт состав из PostgreSQL с [уникальностью участника · 16–19](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/resources/db/changelog/changes/004-challenge-participants.sql#L16-L19), передаёт UUID в Accounts одной командой и ожидает результат для каждого в исходном порядке. Штатные отправители формируют полную запись в нижнем регистре.

[Создание профиля · 9–16](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/contracts/proto/accounts-profile-creation-v1.proto#L9-L16) и [010 · 38–46](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/specs/010-accounts-service-rewrite/spec.md#L38-L46) требуют отклонения неканонического UUID. [Публичные профили · 16–25](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/contracts/proto/accounts-public-profiles-v1.proto#L16-L25) и [024 · 104–111](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/specs/024-challenge-discovery-and-join/spec.md#L104-L111) дополнительно требуют непустой список без дубликатов. Вызов с сертификатом разрешённого сервиса всё ещё может содержать ошибочное поле. Сохранить `INVALID_ARGUMENT`, проверку канонической записи и причин ошибок. Обычный `UUID.fromString()` расширил бы контракт. Проверить пустой список, короткий UUID, дубликат, отсутствие профиля и порядок выдачи.

#### A3 🔴 Проверка существования профиля при конфликте вставки

[ProfileCreationService.java · 22–34](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/accounts-service/src/main/java/io/github/returnaction/fitness/accounts/profile/service/ProfileCreationService.java#L22-L34)

```java
@Transactional
public void createIfAbsent(UUID userId) {
    for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
        UUID publicProfileId = nextPublicProfileId(userId);
        String nickname = nicknameGenerator.generate();

        if (profileRepository.insertIfAbsent(userId, publicProfileId, nickname) == 1
                || profileRepository.existsById(userId)) {
            return;
        }
    }
    throw new ProfileCreationExhaustedException();
}
```

Фоновый вызов Identity может прийти повторно. Accounts генерирует публичный ID и ник, затем [INSERT · 27–35](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/accounts-service/src/main/java/io/github/returnaction/fitness/accounts/profile/repository/ProfileRepository.java#L27-L35) использует `ON CONFLICT DO NOTHING` без указания конкретного ключа. [Схема профиля · 2–21](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/accounts-service/src/main/resources/db/changelog/changes/001-create-user-profiles.sql#L2-L21) ограничивает `user_id`, `public_profile_id` и `lower(nickname)`.

Если у Бори сгенерирован ник Ани, вставка вернёт 0. Нужно узнать, существует ли именно профиль Бори. Если его нет, повторяется генерация. Если профиль уже был создан до потери ответа, вернуть успех. Благодаря `||` при успешной вставке дополнительного SELECT нет. Сохранить тесты повтора, коллизии и исчерпания попыток.

#### A4 🔴 Проверка существования профиля при конфликте версии

[ProfileUpdateService.java · 37–46](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/accounts-service/src/main/java/io/github/returnaction/fitness/accounts/profile/service/ProfileUpdateService.java#L37-L46)

```java
    if (result.isEmpty()) {
        if (!profileRepository.existsById(userId)) {
            throw new ProfileUnavailableException();
        }

        throw new ProfileVersionConflictException();
    }

    return ProfileResponse.from(result.get());
}
```

Flutter отправляет PUT через Gateway. Accounts получает ID из контекста и ожидаемую версию из запроса. [UPDATE … RETURNING · 37–59](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/accounts-service/src/main/java/io/github/returnaction/fitness/accounts/profile/repository/ProfileRepository.java#L37-L59) обновляет только совпавшие `user_id` и `version`. Если Боря редактирует профиль на двух устройствах, второе может отправить старую версию. Строка также может отсутствовать, межбазовой ссылки из Identity нет. Дополнительный запрос нужен только при пустом результате. Проверить 409 для конфликта версии и 503 для недоступного профиля. При успехе сохраняется преобразование проекции в ответ.

### coins-service

#### C1 🟢 Повторное преобразование userId в ответе о кошельке

[WalletCreationGrpcService.java · 29–49](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/wallet/grpc/WalletCreationGrpcService.java#L29-L49)

```java
    UUID userId;
    try {
        GrpcUuid.parse(request.getRequestId());
        GrpcUuid.parse(request.getRegistrationOperationId());
        userId = GrpcUuid.parse(request.getUserId());
    } catch (IllegalArgumentException exception) {
        observer.onError(Status.INVALID_ARGUMENT.withDescription("Invalid UUID").asRuntimeException());
        return;
    }
    try {
        walletCreationService.createWalletIfAbsent(userId);
    } catch (RuntimeException exception) {
        observer.onError(Status.INTERNAL.withDescription("Wallet creation failed").asRuntimeException());
        return;
    }
    observer.onNext(CreateWalletIfAbsentResponse.newBuilder()
        .setUserId(userId.toString())
        .setStatus(CreationStatus.CREATION_STATUS_READY)
        .build());
    observer.onCompleted();
}
```

Identity отправляет ID операции и пользователя при первом вызове и повторе создания кошелька. [GrpcUuid.java · 13–20](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/shared/grpc/GrpcUuid.java#L13-L20) уже сравнивает результат форматирования с исходной строкой. После успешного сохранения кошелька вернуть ту же строку.

```java
observer.onNext(CreateWalletIfAbsentResponse.newBuilder()
    .setUserId(request.getUserId())
    .setStatus(CreationStatus.CREATION_STATUS_READY)
    .build());
```

Сохранить `onCompleted()` и обработку ошибки. Проверить совпадение ответа с запросом, повтор и отсутствие READY при сбое. Если C4 разрешит неканонический ввод для этого RPC, повторно согласовать формат ответа.

#### C2 🟢 Недостижимая причина unknown в обработчике CoinsUnavailableException

[ApiExceptionHandler.java · 102–112](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/shared/web/error/ApiExceptionHandler.java#L102-L112)

```java
@ExceptionHandler(CoinsUnavailableException.class)
ResponseEntity<ApiErrorResponse> handleCoinsUnavailable(CoinsUnavailableException exception,
                                                        HttpServletRequest request) {

    Throwable cause = exception.getCause();
    String reason = cause == null ? "unknown" : cause.getClass().getSimpleName();

    log.warn("Coins service temporarily unavailable, request_id={}, reason={}", requestId(request), reason);

    return unavailableResponse(request);
}
```

[CoinsUnavailableException.java · 4–9](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/wallet/exception/CoinsUnavailableException.java#L4-L9) имеет единственный конструктор с `super(cause)`. В проверенном коде все восемь вызовов передают перехваченное исключение в сервисах кошелька, статуса, начисления и транзакции награды. Примеры — [WalletQueryService.java · 29–38](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/wallet/service/WalletQueryService.java#L29-L38) и [DailyRewardClaimTransactionService.java · 88–97](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/dailyreward/service/DailyRewardClaimTransactionService.java#L88-L97). Переменная из `catch` всегда ссылается на объект. Сам тип конструктора технически допускает явный null, таких рабочих вызовов нет.

```java
String reason = exception.getCause().getClass().getSimpleName();
```

Если обязательность причины нужно выразить прямо в конструкторе, возможен `super(Objects.requireNonNull(cause));`. В текущих путях это необязательно. Проверить 503 и отсутствие внутренних сведений в ответе. Общий обработчик исключений и [profile_missing в Accounts · 123–126](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/accounts-service/src/main/java/io/github/returnaction/fitness/accounts/shared/web/ApiExceptionHandler.java#L123-L126) оставить. Там причина действительно может отсутствовать.

#### C3 🟡 Положительная сумма в WalletEntity

[WalletEntity.java · 61–76](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/wallet/entity/WalletEntity.java#L61-L76)

```java
public boolean tryReserve(long amount, Instant now) {
    if (amount <= 0) throw new IllegalArgumentException("amount must be positive");
    if (availableBalance < amount) return false;

    long newLockedBalance;
    try {
        newLockedBalance = Math.addExact(lockedBalance, amount);
    } catch (ArithmeticException exception) {
        throw new WalletInvariantViolationException();
    }

    availableBalance -= amount;
    lockedBalance = newLockedBalance;
    updatedAt = now;
    return true;
}
```

[creditAvailable · 44–53](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/wallet/entity/WalletEntity.java#L44-L53) содержит ту же проверку. Есть два разных пути.

1. Программа турнира или ставка при вступлении → Challenge → первичный или повторный RPC → [проверка amount > 0 · 46–62](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/stake/grpc/ChallengeCoinReservationGrpcService.java#L46-L62) → [StakeReservationService.java · 129–133](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/stake/service/StakeReservationService.java#L129-L133) → `tryReserve`. Примитив `long` передаётся без изменения.
2. Возврат → [блокировка резерва · 69–78](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/stake/service/StakeReleaseService.java#L69-L78) → `releaseReserved(hold.getAmount(), now)` → `creditAvailable`. В [coin_holds · 3–9](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/coins-service/src/main/resources/db/changelog/changes/003-create-coin-holds.sql#L3-L9) сумма имеет тип `BIGINT NOT NULL CHECK (amount > 0)`. Ежедневная награда использует отдельный UPDATE.

На этих путях неположительная сумма исключена. Вариант после согласования — убрать два блока `amount <= 0`, сделать `creditAvailable` приватным. Остальные операции оставить, включая проверку остатка.

```java
if (availableBalance < amount) return false;
```

```java
if (lockedBalance < amount) {
    throw new WalletInvariantViolationException();
}
creditAvailable(amount, now);
lockedBalance -= amount;
```

Прямой Java-вызов с отрицательной суммой потеряет защиту финансовой сущности. До решения оставить оба блока. В любом случае сохранить `Math.addExact`, проверку остатка, защиту от повторного возврата и отклонение неположительной суммы на RPC. Проверить граничные значения и конкурентное резервирование.

#### C4 🟡 Каноническая запись UUID для кошелька и финансовых команд

[GrpcUuid.java · 13–21](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/shared/grpc/GrpcUuid.java#L13-L21)

```java
public static UUID parse(String value) {
    UUID uuid = UUID.fromString(value);

    if (!uuid.toString().equals(value)) {
        throw new IllegalArgumentException("Noncanonical UUID");
    }

    return uuid;
}
```

Identity создаёт кошелёк, Challenge резервирует и освобождает ставки. Отправители берут ID из UUID в памяти или БД и вызывают `toString()`, в том числе при восстановлении. [Архитектура регистрации · 127–133](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/system-design/services/identity/30-identity-registration.md#L127-L133) требует нижний регистр. [Контракт ставок · 9–30](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/contracts/proto/coins-challenge-reservations-v1.proto#L9-L30) определяет UUID в строковом виде. [Тест резерва · 63–71](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/coins-service/src/test/java/io/github/returnaction/fitness/coins/stake/grpc/ChallengeCoinReservationGrpcServiceTest.java#L63-L71) отклоняет верхний регистр, [тест кошелька · 45–61](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/coins-service/src/test/java/io/github/returnaction/fitness/coins/wallet/grpc/WalletCreationGrpcServiceTest.java#L45-L61) — в том числе краткую запись.

Если для резервирования будет согласован приём всех распознаваемых Java UUID, возможен разбор в существующем блоке обработки ошибки.

```java
UUID operationId = UUID.fromString(request.getJoinOperationId());
UUID userId = UUID.fromString(request.getUserId());
UUID challengeId = UUID.fromString(request.getChallengeId());
```

Для возврата отдельно согласовать ID команды, резерва и турнира. Нельзя менять общий метод сразу для всех RPC по решению об одном из них. Проверить старый и новый формат, `INVALID_ARGUMENT` при ошибке разбора, повтор и соответствие ответа. Влияние на C1 и документацию согласовать заранее.

#### C5 🟡 Запрет query-параметров в Gateway и Coins

[CoinsWebConfiguration.java · 32–38](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/shared/web/configuration/CoinsWebConfiguration.java#L32-L38)

```java
registry.addInterceptor(new NoQueryParametersInterceptor())
    .order(1)
    .addPathPatterns(
        "/api/v1/coins/me",
        "/api/v1/coins/daily-reward/status",
        "/api/v1/coins/daily-reward/claims"
    );
```

[Gateway · 68–71](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/gateway-service/src/main/java/io/github/returnaction/fitness/gateway/routing/RouteValidationFilter.java#L68-L71) уже отклоняет параметры на трёх маршрутах Coins. Через публичный вход `GET /api/v1/coins/me?test=123` завершается ответом 400 до Coins. Прямой локальный запрос достигает перехватчика. Разделение ответственности для Video Proof и Challenge описано в [инженерных стандартах · 183–195](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/docs/engineering-standards.md#L183-L195).

Если запрет оставить только на Gateway, в MVC Coins сохранить отдельную настройку кеширования.

[CoinsWebConfiguration.java · 21–27](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/shared/web/configuration/CoinsWebConfiguration.java#L21-L27)

```java
registry.addInterceptor(new NoStoreResponseInterceptor())
    .order(0)
    .addPathPatterns(
        "/api/v1/coins/me",
        "/api/v1/coins/daily-reward/status",
        "/api/v1/coins/daily-reward/claims"
    );
```

Согласовать изменение прямого HTTP-поведения и проверить [кошелёк · 130–136](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/coins-service/src/test/java/io/github/returnaction/fitness/coins/wallet/WalletHttpSecurityTest.java#L130-L136), [статус · 168–174](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/coins-service/src/test/java/io/github/returnaction/fitness/coins/dailyreward/DailyRewardStatusHttpTest.java#L168-L174) и [получение награды · 198–204](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/coins-service/src/test/java/io/github/returnaction/fitness/coins/dailyreward/DailyRewardClaimHttpTest.java#L198-L204). Внешний ответ 400 и `no-store` должны сохраниться. До решения ничего не удалять.

#### C6 🔴 Чтение результата награды до и после блокировки

[DailyRewardClaimTransactionService.java · 58–66](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/dailyreward/service/DailyRewardClaimTransactionService.java#L58-L66)

```java
WalletEntity wallet = lockWallet(userId);

// Пока мы ждали, другой запрос мог уже сохранить результат с этим ключом.
Optional<DailyRewardRequestEntity> existingRequest = dailyRewardRequestRepository
    .findByUserIdAndIdempotencyKey(userId, idempotencyKey);
if (existingRequest.isPresent()) {
    // Возвращаем сохранённый ответ: повторно начислять монеты не нужно.
    return existingRequest.get().getResponseSnapshot();
}
```

Flutter повторяет запрос после потери ответа. [DailyRewardClaimService.java · 42–65](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/dailyreward/service/DailyRewardClaimService.java#L42-L65) сначала ищет результат по игроку и ключу без блокировки. Два одновременных запроса могут оба ничего не найти.

| Момент | Первый запрос | Второй запрос |
| --- | --- | --- |
| До блокировки | Результата ещё нет | Результата ещё нет |
| Во время начисления | Блокирует кошелёк, пишет награду и результат | Ждёт кошелёк |
| После фиксации | Возвращает GRANTED | Читает сохранённый результат и возвращает тот же GRANTED |

Без второй проверки можно ошибочно вернуть отказ до следующего периода. [UNIQUE по пользователю и ключу · 157–162](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/coins-service/src/main/resources/db/changelog/changes/002-create-daily-reward.sql#L157-L162) предотвращает дубликат строки, но не формирует ответ повтора. Сохранить первое быстрое чтение, повтор под блокировкой и проверку количества обновлённых строк.

[DailyRewardClaimTransactionService.java · 118–121](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/dailyreward/service/DailyRewardClaimTransactionService.java#L118-L121)

```java
int updatedRows = walletRepository.incrementAvailableBalance(userId, rewardAmount, currentTime);
if (updatedRows != 1) {
    throw new WalletInvariantViolationException();
}
```

Проверить один кредит, одну запись операции и одинаковые ответы при конкуренции. Возвращаемый тип UPDATE остаётся `int`.

#### C7 🔴 Повторное чтение команды резерва и возврата

[StakeReleaseService.java · 56–74](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/stake/service/StakeReleaseService.java#L56-L74)

```java
byte[] requestHash = stakeOperationService.requestHash(holdId + ":" + challengeId + ":" + reason.name());
Optional<JsonNode> previous = stakeOperationService.findResult(operationId, requestHash);
if (previous.isPresent()) {
    return readReleaseResult(previous.get());
}

WalletEntity wallet = lockWalletForHold(holdId);
// Параллельный возврат мог завершиться, пока мы ждали блокировку кошелька.
previous = stakeOperationService.findResult(operationId, requestHash);
if (previous.isPresent()) {
    return readReleaseResult(previous.get());
}

CoinHoldEntity hold = lockHoldForChallenge(holdId, challengeId);
Instant now = clock.instant();
if (!hold.markReleased(now)) {
    throw new StakeHoldNotReleasableException();
}
wallet.releaseReserved(hold.getAmount(), now);
```

[При резервировании · 78–107](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/stake/service/StakeReservationService.java#L78-L107) аналогичные проверки окружают получение и блокировку набора ставок и кошелька. Challenge мог не дождаться ответа Coins. Фоновая команда с прежним ID не видит результат незавершённой транзакции. После блокировки он уже доступен, даже если набор ставок успел закрыться. Вернуть сохранённый результат можно только после совпадения параметров команды.

Сохранить сверку хеша, проверку состояния набора, порядок блокировок кошелька и резерва, принадлежность турниру, повторный поиск и обработку сохранённого результата. Проверить две команды одновременно, потерю ответа, повтор после закрытия и тот же ID с изменёнными параметрами. Баланс меняется один раз.

#### C8 ⚪ Предварительные SELECT при начислении и резервировании

[DailyRewardClaimTransactionService.java · 123–132](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/dailyreward/service/DailyRewardClaimTransactionService.java#L123-L132)

```java
UUID claimId = UUID.randomUUID();
UUID ledgerEntryId = UUID.randomUUID();

// Записываем в ledger, кому и сколько начислили. ID получения связывает запись с подарком.
ledgerEntryRepository.save(new LedgerEntryEntity(
    ledgerEntryId, userId, claimId, 0, LedgerEntryType.DAILY_REWARD_CREDIT, rewardAmount, 0,
    null, null, currentTime));
// Запоминаем время получения: от него будут отсчитываться следующие 24 часа.
dailyRewardClaimRepository.save(
    new DailyRewardClaimEntity(claimId, userId, currentTime, rewardAmount, ledgerEntryId));
```

Аналогичные записи есть при [сохранении ответа · 148–157](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/dailyreward/service/DailyRewardClaimTransactionService.java#L148-L157) и [создании резерва · 180–185](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/stake/service/StakeReservationService.java#L180-L185). ID операции журнала, награды, запроса или резерва задан до `save()`. Как в I11, возможен путь через `merge`. По коду нельзя подсчитать фактические обращения Hibernate.

Сопоставить SQL для награды, ставки, возврата и повторов. Только если лишнее чтение по новому PK доказано, сравнить с `entityManager.persist(ledgerEntry);` и `entityManager.persist(claim);` для новых объектов. Не изменять существующие обновления, блокировки и проверки ключа. До измерений код сохраняется.

### challenge-service

#### CH1 🟢 Повторное чтение только что созданной заявки

[PublicationTransactionService.java · 57–66](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/publication/service/PublicationTransactionService.java#L57-L66)

```java
@Transactional
public Registration savePublicationRequest(UUID author, UUID idempotencyKey, byte[] fingerprint,
                                           PublicationPayload payload) {
    int inserted = operations.insertPending(UUID.randomUUID(), author, idempotencyKey, fingerprint,
        UUID.randomUUID(), mapper.writeValueAsString(payload));
    ChallengeCreationOperationEntity operation =
        operations.findByCreatorAndKey(author, idempotencyKey).orElseThrow();
    PublicationRequestFingerprint.requireMatch(operation.getRequestFingerprint(), fingerprint);
    return new Registration(operation, inserted == 1);
}
```

[ChallengePublicationService.java · 82–91](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/publication/service/ChallengePublicationService.java#L82-L91)

```java
    PublicationPayload payload = preparation.validateProgramAndCollectSnapshots(request, token);
    PublicationTransactionService.Registration registration =
        transactions.savePublicationRequest(author, idempotencyKey, fingerprint, payload);
    if (!registration.createdByThisRequest()) {
        // Параллельный POST первым сохранил заявку и начал публикацию.
        return publicationResult(registration.operation());
    }

    return publishNewChallenge(registration.operation().getId());
}
```

Боря отправляет программу. [Первичный поиск · 72–82](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/publication/service/ChallengePublicationService.java#L72-L82) позволяет обслужить повтор до загрузки каталога. Для новой операции Challenge получает каталог, формирует снимки и отпечаток, сам создаёт два разных ID для заявки и турнира. [INSERT · 38–44](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/program/repository/ChallengeCreationOperationRepository.java#L38-L44) использует `ON CONFLICT (creator_user_id, idempotency_key) DO NOTHING`. При результате 1 записаны именно наши ID и отпечаток. Вызвавшему сервису для нового запроса нужен только ID операции.

Для этого можно изменить уже существующий внутренний результат.

```java
public record Registration(
    UUID operationId,
    Optional<ChallengeCreationOperationEntity> existing
) {}
```

Вставка и разбор конфликта остаются в одном транзакционном методе.

```java
UUID operationId = UUID.randomUUID();
int inserted = operations.insertPending(
    operationId, author, idempotencyKey, fingerprint,
    UUID.randomUUID(), mapper.writeValueAsString(payload));

if (inserted == 1) {
    return new Registration(operationId, Optional.empty());
}

ChallengeCreationOperationEntity existing =
    operations.findByCreatorAndKey(author, idempotencyKey).orElseThrow();
PublicationRequestFingerprint.requireMatch(existing.getRequestFingerprint(), fingerprint);
return new Registration(existing.getId(), Optional.of(existing));
```

Вызывающий сервис различает повтор и создание по наличию сохранённой операции.

```java
var registration = transactions.savePublicationRequest(
    author, idempotencyKey, fingerprint, payload);
if (registration.existing().isPresent()) {
    return publicationResult(registration.existing().get());
}
return publishNewChallenge(registration.operationId());
```

Если два клиента заняли один ключ одновременно, проигравший читает победившую запись, сверяет программу и возвращает её результат или конфликт. [Повторное чтение под блокировкой · 79–90](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/publication/service/PublicationTransactionService.java#L79-L90) для попытки резервирования остаётся. Сохранить обработку потери ответа и восстановление. Ожидается экономия одного SELECT и сравнения при новой вставке. Адаптировать [тест гонки · 159–181](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/ChallengeServiceApplicationTest.java#L159-L181) и [подготовку данных тестов · 200–203](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/ChallengeServiceApplicationTest.java#L200-L203), которая сейчас использует `operation()`.

#### CH2 🟢 Двойное создание неизменяемого внешнего списка

[PublicationPayload.java · 16–21](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/publication/service/PublicationPayload.java#L16-L21)

```java
public PublicationPayload {
    snapshots = List.copyOf(snapshots.stream().map(List::copyOf).toList());
    if (schemaVersion != 1) {
        throw new IllegalArgumentException("Unsupported publication payload version");
    }
}
```

[Подготовка публикации · 41–47](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/publication/service/PublicationPreparationService.java#L41-L47) создаёт изменяемые списки по дням. Внутренний `List.copyOf` защищает каждый день и не может вернуть null. Внешний `Stream.toList()` уже неизменяемый. Поэтому повторное копирование не добавляет даже проверки элементов на null. Путь чтения сохранённого JSON использует тот же конструктор.

```java
snapshots = snapshots.stream().map(List::copyOf).toList();
```

Сохранить проверку версии. Проверить неизменяемость обоих уровней, изменение исходных списков и чтение после перезапуска. В [сыром запросе · 39–40](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/publication/dto/CreateChallengeRequest.java#L39-L40) элементы до валидации ещё могут быть null. Туда это правило механически не переносить.

#### CH3 🟢 Сравнение метрики с уже проверенным значением

[TaskSnapshotFactory.java · 96–106](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/publication/snapshot/TaskSnapshotFactory.java#L96-L106)

```java
private String resolveUnit(ExerciseCatalogResponse.Exercise exercise, String requestedMetric) {
    if (exercise.metric() == null || !exercise.metric().equals(requestedMetric)) {
        throw new InvalidTaskField("metric", "invalid_value");
    }

    return switch (exercise.metric()) {
        case "REPETITIONS" -> "REP";
        case "DURATION" -> "SECOND";
        default -> throw new InvalidTaskField("metric", "invalid_value");
    };
}
```

[Контроллер · 48–53](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/publication/controller/ChallengeController.java#L48-L53) принимает `@Valid` программу с вложенной валидацией дней и заданий. В [CreateChallengeRequest.java · 91–97](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/publication/dto/CreateChallengeRequest.java#L91-L97) поле `metric` обязательно и ограничено REPETITIONS и DURATION. [PublicationPreparationService.java · 54–68](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/publication/service/PublicationPreparationService.java#L54-L68) передаёт ту же строку в фабрику. Значение из каталога приходит через HTTP и может отсутствовать. Перестановка операндов сохраняет отклонение отсутствующего значения каталога.

```java
if (!requestedMetric.equals(exercise.metric())) {
    throw new InvalidTaskField("metric", "invalid_value");
}
```

Сохранить ветку неподдерживаемой метрики, проверку диапазона, положительного шага и текста снимка. [Тесты · 73–86](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/publication/snapshot/TaskSnapshotFactoryTest.java#L73-L86) вызывают фабрику напрямую с отсутствующей метрикой каталога и WEIGHT. Повторно проверить, что нет нового вызова с `requestedMetric == null`.

#### CH4 🟢 Повторное форматирование ID всех участников

[AccountsProfileClient.java · 73–83](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/discovery/client/AccountsProfileClient.java#L73-L83)

```java
ResolvePublicProfileIdsRequest request = ResolvePublicProfileIdsRequest.newBuilder()
    .setRequestId(requestId)
    .addAllUserIds(memberIds.stream().map(UUID::toString).toList())
    .build();

try {
    ResolvePublicProfileIdsResponse response = stub.withDeadline(deadline).resolvePublicProfileIds(request);
    return toProfiles(memberIds, response.getItemsList());
} catch (StatusRuntimeException | IllegalArgumentException failure) {
    throw new DetailUnavailableException("profile_unavailable");
}
```

[AccountsProfileClient.java · 95–107](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/discovery/client/AccountsProfileClient.java#L95-L107)

```java
for (int index = 0; index < items.size(); index++) {
    UUID userId = memberIds.get(index);
    PublicProfileResult item = items.get(index);

    if (!userId.toString().equals(item.getUserId()) ||
        item.getStatus() != PublicProfileResult.Status.FOUND ||
        item.getNickname().isBlank() ||
        !item.hasPublicProfileId()) {
        throw new DetailUnavailableException("profile_unavailable");
    }
    UUID publicProfileId = UUID.fromString(item.getPublicProfileId());
    profiles.add(new ParticipantProfile(userId, publicProfileId, item.getNickname()));
}
```

Flutter открывает карточку. Challenge после проверки доступа получает состав из БД, отправляет все ID в Accounts, получает по одному публичному профилю на позицию и сверяет порядок. Для 200 участников строка каждого ID создаётся дважды. Исходная строка уже сохранена в неизменяемом запросе.

```java
var builder = ResolvePublicProfileIdsRequest.newBuilder().setRequestId(requestId);
for (UUID memberId : memberIds) {
    builder.addUserIds(memberId.toString());
}
var request = builder.build();
var response = stub.withDeadline(deadline).resolvePublicProfileIds(request);
return toProfiles(memberIds, request, response.getItemsList());
```

В `toProfiles` добавить аргумент `ResolvePublicProfileIdsRequest request`. Использовать сохранённую строку для сравнения, а исходный UUID для `ParticipantProfile`.

```java
if (!request.getUserIds(index).equals(item.getUserId())
        || item.getStatus() != PublicProfileResult.Status.FOUND
        || item.getNickname().isBlank()
        || !item.hasPublicProfileId()) {
    throw new DetailUnavailableException("profile_unavailable");
}
```

Сохранить проверку размера и `UUID.fromString(item.getPublicProfileId())`. Публичный ID приходит впервые. Проверить 1 и 200 участников, перестановку элементов, неполный ответ, отсутствующий профиль и определение автора. Ожидается один RPC, без промежуточного списка строк и повторного форматирования.

#### CH5 🟢 Повторное форматирование ID резерва и возврата

[CoinReservationClient.java · 88–97](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/publication/client/coins/CoinReservationClient.java#L88-L97)

```java
ReserveCoinsForParticipationRequest request = ReserveCoinsForParticipationRequest.newBuilder()
    .setJoinOperationId(joinOperationId.toString())
    .setUserId(userId.toString())
    .setChallengeId(challengeId.toString())
    .setAmount(amount)
    .build();

ReserveCoinsForParticipationResponse result =
    stub.withDeadlineAfter(deadlineSeconds, TimeUnit.SECONDS).reserveCoinsForParticipation(request);
return validateReserve(joinOperationId, result);
```

[validateReserve · 103–112](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/publication/client/coins/CoinReservationClient.java#L103-L112) повторяет `joinOperationId.toString()`. При [возврате · 128–150](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/publication/client/coins/CoinReservationClient.java#L128-L150) то же происходит для ID команды и резерва. Идентификаторы операций публикации и вступления приходят из Challenge, ID резерва впервые создаёт Coins. При восстановлении значения читаются из PostgreSQL. В каждой попытке отправленные строки уже есть в protobuf-запросе.

В двух соответствующих методах передавать существующие строки.

```java
return validateReserve(request.getJoinOperationId(), result);
```

```java
return validateRelease(request.getReleaseOperationId(), request.getHoldId(), result);
```

Внутренние методы принимают ожидаемые ID как `String`. Сохранить сравнение без учёта регистра, допустимые исходы операции и правила наличия `holdId`.

```java
if (!validOutcome || !joinOperationId.equalsIgnoreCase(result.getJoinOperationId())) {
    throw new InvalidCoinsResponseException();
}
```

Для возврата сравнить обе строки с ответом и обязательно проверить RELEASED. Адаптировать [CoinReservationClientTest.java · 40–65](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/publication/client/coins/CoinReservationClientTest.java#L40-L65). Проверить чужой ID и неполный ответ при исходной и повторной команде.

#### CH6 🟡 Несколько представлений цели упражнения

[PublicationTransactionService.java · 177–185](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/publication/service/PublicationTransactionService.java#L177-L185)

```java
private ChallengeTaskEntity buildTask(short position, TaskSnapshot snapshot, Instant now) {
    return new ChallengeTaskEntity(position,
        snapshot.exerciseId(),
        snapshot.variationId(),
        snapshot.target().value(),
        mapper.writeValueAsString(snapshot.target()),
        mapper.writeValueAsString(snapshot),
        now);
}
```

[TaskSnapshot.java · 6–17](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/program/snapshot/TaskSnapshot.java#L6-L17) уже содержит `Target target`. Для отжиманий на 20 повторений в БД попадают число `20` в `target_value`, объект `{"metric":"REPETITIONS","value":20,"unit":"REP"}` в `target_snapshot` и та же цель внутри `exercise_snapshot.target`. При открытии карточки вложенная цель уже разобрана, но затем используется отдельно разобранный объект.

[PublishedTaskReader.java · 18–33](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/discovery/service/PublishedTaskReader.java#L18-L33)

```java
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
```

Если бы источником служил вложенный объект, можно было бы написать:

```java
TaskSnapshot exercise = objectMapper.readValue(task.getExerciseSnapshot(), TaskSnapshot.class);
TaskSnapshot.Target target = exercise.target();
```

Сейчас [028 · 116–127](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/specs/028-my-tasks/spec.md#L116-L127) задаёт источником `target_snapshot`. [Схема заданий · 3–21](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/resources/db/changelog/changes/003-create-challenge-tasks.sql#L3-L21) не доказывает равенство JSON и защищает опубликованные задания от изменений. Поэтому предпочтительное направление для обсуждения — оставить отдельную цель и исключить её дубликат только при формировании JSON упражнения. После согласования запись может выглядеть так.

```java
ObjectNode exercise = mapper.valueToTree(snapshot);
exercise.remove("target");
String exerciseJson = mapper.writeValueAsString(exercise);
```

Не удалять поле из общей модели, которая участвует в сохранении программы для восстановления. Сначала сопоставить исторические строки, чтение старых и новых снимков, восстановление незавершённых заявок, карточку и My Tasks. Не вносить миграцию и не менять источник чтения до решения.

#### CH7 🟡 Загрузка всей заявки для выбора шага восстановления

[PublicationRecoveryWorker.java · 34–43](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/publication/worker/PublicationRecoveryWorker.java#L34-L43)

```java
@Scheduled(cron = "${challenge.resume-pending-operations.cron}")
public void recover() {
    for (UUID id : operations.dueOperations()) {
        try {
            publication.resumePublication(id);
        } catch (RuntimeException ex) {
            log.warn("Publication recovery failed: operation={}, type={}", id, ex.getClass().getSimpleName());
        }
    }
}
```

[ChallengePublicationService.java · 135–143](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/publication/service/ChallengePublicationService.java#L135-L143)

```java
public void resumePublication(UUID id) {
    switch (loadOperation(id).getState()) {
        case PENDING_RESERVE -> reserveAuthorStake(id);
        case RESERVED -> finalizeReservedPublication(id);
        case RELEASING -> releaseAuthorStake(id);
        case SUCCEEDED, FAILED -> {
        }
    }
}
```

[Планировщик · 64–69](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/program/repository/ChallengeCreationOperationRepository.java#L64-L69) выбирает до 100 ID, затем `loadOperation` загружает полную сущность с JSON ради состояния. Следующий шаг повторно проверяет запись под блокировкой. Можно сразу выбрать состояние вместе с ID.

```sql
SELECT id, state
FROM challenge_creation_operations
WHERE next_attempt_at <= now()
ORDER BY next_attempt_at, id
LIMIT 100
```

```java
public void resumePublication(UUID id, ChallengeCreationOperationState state) {
    switch (state) {
        case PENDING_RESERVE -> reserveAuthorStake(id);
        case RESERVED -> finalizeReservedPublication(id);
        case RELEASING -> releaseAuthorStake(id);
        case SUCCEEDED, FAILED -> { }
    }
}
```

Если вариант согласован, результат запроса оформить отдельной проекцией по примеру [JoinOperationToResumeProjection](../../services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/program/repository/projection/JoinOperationToResumeProjection.java). Не вкладывать объявление в репозиторий. Статус может устареть во время обработки списка. Сохранить [проверку под блокировкой · 79–90](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/publication/service/PublicationTransactionService.java#L79-L90), проверить, не задержится ли новый шаг до следующего запуска, включая две копии обработчика и ручную сверку.

Потенциально устраняется до 100 загрузок за проход. Дополнительный фильтр статусов в выборке не требуется. [Ограничение БД · 23–30](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/resources/db/changelog/changes/005-create-challenge-creation-operations.sql#L23-L30) устанавливает, что время повтора заполнено только для трёх указанных рабочих состояний без причины ручной сверки, и наоборот.

#### CH8 🔴 Повторная проверка вступления и последнего места

[JoinTransactions.java · 36–61](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/join/service/JoinTransactions.java#L36-L61)

```java
@Transactional
public JoinAttemptResult register(UUID player, UUID challengeId, UUID key) {
    Optional<ChallengeJoinOperationEntity> existing = joinOperationRepo.findByUserIdAndIdempotencyKey(player, key);
    if (existing.isPresent()) {
        return replay(existing.get(), challengeId);
    }

    Optional<ChallengeEntity> lockedGroup = challengeRepo.lockById(challengeId);
    // Пока ждали блокировку, другой запрос мог зарегистрировать этот ключ.
    existing = joinOperationRepo.findByUserIdAndIdempotencyKey(player, key);
    if (existing.isPresent()) {
        return replay(existing.get(), challengeId);
    }

    ChallengeEntity group = lockedGroup
        .orElseThrow(() -> new JoinRejectedException("challenge_not_found"));
    if (joinOperationRepo.hasPending(player, challengeId)) {
        throw new JoinRejectedException("join_in_progress");
    }
    String reason = rejection(group, player, clock.instant(), "recruitment_closed");
    if (reason != null) {
        throw new JoinRejectedException(reason);
    }

    return insertOrReplayAttempt(player, group, key);
}
```

При повторном запросе Flutter первое чтение позволяет быстро вернуть сохранённый результат. Пока второй запрос ждёт блокировку, первый может зафиксировать новую заявку. Повторный поиск защищает от ошибочного `join_in_progress`. Между проверкой состава и подтверждением выполняется внешний вызов Coins. Пока резервировалась ставка Бори, последнее место могла занять Аня.

[После резерва · 143–175](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/join/service/JoinTransactions.java#L143-L175) сохранить блокировку операции и турнира, повторную проверку участника, статуса, времени и места. Проверить конкурентное вступление с одним ключом, двух игроков на последнее место, старт WHEN_FULL и возврат ставки проигравшего без повторного списания.

#### CH9 🔴 Повторная проверка старта турнира

[ChallengeStartService.java · 36–53](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/start/service/ChallengeStartService.java#L36-L53)

```java
@Transactional(isolation = Isolation.READ_COMMITTED, propagation = Propagation.REQUIRES_NEW, timeout = 3)
public void startOrCancelChallenge(UUID challengeId) {
    ChallengeEntity challenge = challengeRepo.lockForScheduledStart(challengeId).orElseThrow();
    if (challenge.getStatus() != ChallengeStatus.OPEN) {
        return;
    }
    Instant now = clock.instant();
    if (now.isBefore(challenge.getScheduledStartAt())) {
        return;
    }
    long joined = participants.countJoinedParticipants(challengeId);
    if (joined >= challenge.getMinParticipants()) {
        startChallenge(challenge, now);
        return;
    }
    challenge.cancelForInsufficientParticipants(now);
    participants.scheduleParticipantRefunds(challengeId, now);
}
```

Фоновый выбор ID и запуск конкретного турнира выполняются в разных транзакциях. Обработчик открывает `REQUIRES_NEW`, получает блокировку и заново читает время. Другой обработчик уже мог завершить переход, а время отбора и часы приложения могут различаться. Решение о запуске или отмене влияет на деньги игроков. Сохранить проверки OPEN, назначенного времени, подтверждённого состава и постановку возвратов. Проверить границу старта, повторный запуск и недостаток игроков согласно [027](../027-automatic-challenge-start/spec.md).

#### CH10 🔴 CheckTaskAccess уже разбирает каждый UUID один раз

[ChallengeTaskAccessGrpcService.java · 32–40](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/access/grpc/ChallengeTaskAccessGrpcService.java#L32-L40)

```java
UUID userId;
UUID taskId;
try {
    userId = UUID.fromString(request.getUserId());
    taskId = UUID.fromString(request.getTaskId());
} catch (IllegalArgumentException exception) {
    responseObserver.onError(Status.INVALID_ARGUMENT.asRuntimeException());
    return;
}
```

[Video Proof · 28–34](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/preparation/controller/TaskPreparationController.java#L28-L34) получает `@AuthenticationPrincipal UUID userId` и `@PathVariable UUID taskId`. [Клиент · 65–75](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/preparation/client/ChallengeAccessClient.java#L65-L75) сериализует их по одному разу. Challenge выполняет обязательное обратное преобразование. Сравнение с повторным `toString()` уже убрано. [029 · 410–421](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/specs/029-task-camera/spec.md#L410-L421) и [тест сокращённой записи · 115–123](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/access/grpc/ChallengeTaskAccessGrpcServiceTest.java#L115-L123) это закрепляют. Пустое или неразбираемое поле даёт INVALID_ARGUMENT до чтения БД.

[ChallengeTaskAccessService.java · 34–51](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/access/service/ChallengeTaskAccessService.java#L34-L51)

```java
private TaskAccessResult decide(TaskAccessRow task, Instant now) {
    Instant opensAt = task.getOpensAt();
    Instant deadlineAt = task.getDeadlineAt();
    if (opensAt == null || deadlineAt == null || now.isBefore(opensAt)) {
        return new TaskAccessResult(Outcome.UNAVAILABLE, now, null, null);
    }
    if (!now.isBefore(deadlineAt)) {
        return new TaskAccessResult(Outcome.DEADLINE_PASSED, now, null, null);
    }

    ChallengeParticipantStatus status = task.getParticipantStatus();
    boolean eligible = status == ChallengeParticipantStatus.ACTIVE
        || status == ChallengeParticipantStatus.AWAITING_DECISION;
    if (task.getChallengeStatus() != ChallengeStatus.ACTIVE || !eligible) {
        return new TaskAccessResult(Outcome.UNAVAILABLE, now, null, null);
    }
    return new TaskAccessResult(Outcome.ALLOWED, now, deadlineAt, task.getChallengeId());
}
```

[Выборка · 15–28](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/access/repository/ChallengeTaskAccessRepository.java#L15-L28) ищет участие и задание, не отсекает заранее все турниры до старта. [Даты дня · 3–12](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/resources/db/changelog/changes/002-create-challenge-days.sql#L3-L12) допускают NULL. Условие `deadline_at > opens_at` не заменяет NOT NULL. Сохранить проверку срока, ACTIVE и допустимости статуса участника, отказ для чужого задания. Не возвращать прежнюю проверку формата. Это пример уже выполненного упрощения, повторная задача на него не нужна.

### video-proof-service

#### V1 🟢 Двойное преобразование Timestamp в Instant

[ChallengeAccessClient.java · 99–120](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/preparation/client/ChallengeAccessClient.java#L99-L120)

```java
private static CheckTaskAccessResponse validateResponse(CheckTaskAccessResponse response) {
    if (!response.hasServerTime()) {
        throw new ChallengeUnavailableException();
    }

    Instant serverTime = toInstant(response.getServerTime());
    switch (response.getDecision()) {
        case ALLOWED -> {
            if (!response.hasChallengeId() || !response.hasDeadlineAt()
                    || !toInstant(response.getDeadlineAt()).isAfter(serverTime)) {
                throw new ChallengeUnavailableException();
            }
        }
        case UNAVAILABLE, DEADLINE_PASSED -> {
            if (response.hasDeadlineAt() || response.hasChallengeId()) {
                throw new ChallengeUnavailableException();
            }
        }
        default -> throw new ChallengeUnavailableException();
    }
    return response;
}
```

[TaskPreparationService.java · 57–73](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/preparation/service/TaskPreparationService.java#L57-L73)

```java
CheckTaskAccessResponse access = challengeAccessClient.checkTaskAccess(userId, taskId, deadlineMillis);
return switch (access.getDecision()) {
    case ALLOWED -> new TaskPreparationResponse(
        taskId,
        NextAction.PREVIEW,
        instant(access.getServerTime()),
        instant(access.getDeadlineAt()),
        maxDurationSeconds,
        null,
        null
    );
    case UNAVAILABLE -> throw new TaskPreparationConflictException(
        "task_unavailable", "Task is unavailable.");
    case DEADLINE_PASSED -> throw new TaskPreparationConflictException(
        "task_deadline_passed", "Task deadline has passed.");
    case TASK_ACCESS_DECISION_UNSPECIFIED, UNRECOGNIZED -> throw new ChallengeUnavailableException();
};
```

Для новой попытки Challenge берёт серверное время и срок из часов и БД, сериализует их в protobuf. Клиент проверяет оба времени через [toInstant · 123–128](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/preparation/client/ChallengeAccessClient.java#L123-L128), возвращает исходный ответ. [Сервис · 123–125](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/preparation/service/TaskPreparationService.java#L123-L125) ещё раз создаёт два Instant для PREVIEW. Существующая локальная попытка обрабатывается отдельно.

Вариант без дополнительного DTO оставляет проверку в клиенте и переносит создание Instant только в формирование HTTP-ответа. В используемой библиотеке `Timestamps.compare` проверяет допустимость обоих аргументов.

```java
private static CheckTaskAccessResponse validateResponse(CheckTaskAccessResponse response) {
    if (!response.hasServerTime()) {
        throw new ChallengeUnavailableException();
    }
    switch (response.getDecision()) {
        case ALLOWED -> {
            if (!response.hasChallengeId() || !response.hasDeadlineAt()) {
                throw new ChallengeUnavailableException();
            }
            try {
                if (Timestamps.compare(response.getDeadlineAt(), response.getServerTime()) <= 0) {
                    throw new ChallengeUnavailableException();
                }
            } catch (IllegalArgumentException exception) {
                throw new ChallengeUnavailableException(exception);
            }
        }
        case UNAVAILABLE, DEADLINE_PASSED -> {
            if (!Timestamps.isValid(response.getServerTime())
                    || response.hasDeadlineAt() || response.hasChallengeId()) {
                throw new ChallengeUnavailableException();
            }
        }
        default -> throw new ChallengeUnavailableException();
    }
    return response;
}
```

Удалить ставший ненужным клиентский `toInstant`. На ALLOWED останется два явных преобразования вместо четырёх. Проверка стала длиннее, поэтому приоритет ниже, чем у устранения запросов к БД. [Проверить · 145–210](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/preparation/client/ChallengeAccessClientIntegrationTest.java#L145-L210) минимальное и максимальное время, неверные наносекунды, равные даты, отсутствие полей, неизвестное решение, различие бизнес-отказа и ошибки RPC. Для `challenge_id` проверяется присутствие, без дополнительного парсинга неиспользуемого значения.

#### V2 🔴 Связь отправки с пользователем и заданием

[TaskPreparationRepository.java · 26–33](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/preparation/repository/TaskPreparationRepository.java#L26-L33)

```java
 from video_capture_attempts a
 left join video_submissions s on s.capture_attempt_id = a.id
                              and s.user_id = a.user_id
                              and s.task_id = a.task_id
where a.user_id = :userId and a.task_id = :taskId
  and (s.id is not null or a.sealed_at is not null or a.state in ('AUTHORIZED', 'CAPTURING'))
order by (s.id is not null) desc, (a.sealed_at is not null) desc, a.created_at desc, a.id desc
limit 1
```

[Подготовка · 51–57](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/preparation/service/TaskPreparationService.java#L51-L57) сначала ищет попытку по игроку и заданию. [Ограничения video_submissions · 259–267](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/video-proof-service/src/main/resources/db/changelog/changes/001-create-video-proof.sql#L259-L267) гарантируют существование попытки, уникальность ссылки и уникальность пары пользователя с заданием в отправках. Внешний ключ по одному ID не доказывает совпадение обеих пар между таблицами. Полный процесс записи ещё не входил в проверенный срез. Сохранить оба условия соединения и приоритет локального состояния. Проверить несовпадение владельца или задания, продолжение действующей загрузки после срока задания и отсутствие лишнего CheckTaskAccess при наличии попытки.

### exercise-catalog-service

#### E1 🟡 Повторный запрет параметров URL каталога

[CatalogWebConfiguration.java · 11–16](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/exercise-catalog-service/src/main/java/io/github/returnaction/fitness/exercisecatalog/shared/web/configuration/CatalogWebConfiguration.java#L11-L16)

```java
@Override
public void addInterceptors(InterceptorRegistry registry) {
    registry.addInterceptor(new NoQueryParametersInterceptor())
        .order(0)
        .addPathPatterns("/api/v1/exercise-catalog");
}
```

Внешний путь Flutter → Gateway → каталог отклоняет параметры на Gateway. Второй путь Challenge → [RestClient · 40–53](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/publication/client/catalog/ExerciseCatalogClient.java#L40-L53) → каталог минует Gateway. Там URI задан константой, Bearer передаётся отдельно, пользователь не может добавить query через программу. Прямой локальный доступ с `?limit=1` остаётся возможным.

Если запрет оставить только на Gateway, удалить регистрацию `registry.addInterceptor(new NoQueryParametersInterceptor())` вместе с относящимися к ней путями. Убрать `CatalogWebConfiguration`, если обязанностей больше нет. Заменяющий Java-код не требуется. До этого согласовать изменение прямого ответа 400 и [теста · 112–117](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/exercise-catalog-service/src/test/java/io/github/returnaction/fitness/exercisecatalog/ExerciseCatalogServiceApplicationTest.java#L112-L117). Проверить публичный отказ, запрос Challenge без параметров и отсутствие изменений кеширования и авторизации.

#### E2 🔴 Отсутствие активной вариации STANDARD

[ExerciseCatalogService.java · 64–79](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/exercise-catalog-service/src/main/java/io/github/returnaction/fitness/exercisecatalog/catalog/service/ExerciseCatalogService.java#L64-L79)

```java
Map<Short, List<Exercise>> exercisesByCategory = new HashMap<>();
for (CatalogExerciseEntity exercise : exercises) {
    List<CatalogVariationEntity> variations = variationsByExercise.getOrDefault(exercise.getId(), List.of());
    Optional<Short> defaultVariationId = variations.stream()
        .filter(variation -> "STANDARD".equals(variation.getCode()))
        .map(CatalogVariationEntity::getId)
        .findFirst();
    if (defaultVariationId.isEmpty()) {
        continue;
    }

    List<Variation> options = variations.stream().map(exerciseCatalogMapper::toVariation).toList();
    Exercise response = exerciseCatalogMapper.toExercise(exercise, defaultVariationId.get(), options);
    exercisesByCategory.computeIfAbsent(exercise.getCategory().getId(), id -> new ArrayList<>())
        .add(response);
}
```

Каталог читает активные категории, упражнения и варианты в одном согласованном снимке. [UNIQUE (exercise_id, code) · 2–17](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/exercise-catalog-service/src/main/resources/db/changelog/changes/003-create-catalog-variations.sql#L2-L17) запрещает две одинаковые вариации у упражнения, но не гарантирует активную STANDARD. Например, стандартные отжимания отключены, а отжимания с колен активны. [007 · 116–121](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/specs/007-exercise-catalog-readonly-mvp/spec.md#L116-L121) требует пропустить такое упражнение. Сохранить выбор вариации по коду и проверку отсутствия. Проверить также порядок и пустую категорию.

### moderation-service

[Правила доступа · 11–17](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/moderation-service/src/main/java/io/github/returnaction/fitness/moderation/security/config/SecurityConfiguration.java#L11-L17) разрешают только технические маршруты мониторинга и закрывают остальные. В срезе четыре класса — приложение, конфигурация безопасности, RequestIdFilter и RequestIdResolver. Прямые обращения мониторинга могут не содержать корректный заголовок, поэтому его разбор оправдан. Рабочей цепочки модерации видеодоказательств пока нет. Подтверждённых замечаний нет.

### notifications-service

[Правила доступа · 11–17](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/notifications-service/src/main/java/io/github/returnaction/fitness/notifications/security/config/SecurityConfiguration.java#L11-L17) также ограничены мониторингом. В составе приложения четыре аналогичных класса. Доставка уведомлений, повторная обработка сообщений и бизнес-хранилище в проверенном коде отсутствуют. Прямой вызов мониторинга сохраняет необходимость обработки заголовка. Подтверждённых замечаний нет.

### Межсервисные правила

#### X1 🔴 Повторное извлечение пользователя из JWT

[ChallengeAuthenticationFilter.java · 103–119](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/shared/security/ChallengeAuthenticationFilter.java#L103-L119)

```java
String token = authorization.substring(7);
JWTClaimsSet claims = SignedJWT.parse(token).getJWTClaimsSet();

String subject = claims.getSubject();
if (subject == null) {
    throw new BadCredentialsException("Invalid authentication context.");
}

UUID userId = UUID.fromString(subject);

if (!userId.toString().equalsIgnoreCase(subject)) {
    throw new BadCredentialsException("Invalid authentication context.");
}

List<GrantedAuthority> authorities = readAuthorities(claims);

return new UsernamePasswordAuthenticationToken(userId, null, authorities);
```

| Получатель | Где извлекается пользователь |
| --- | --- |
| Accounts | [ProfileAuthenticationFilter.java · 104–115](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/accounts-service/src/main/java/io/github/returnaction/fitness/accounts/shared/security/ProfileAuthenticationFilter.java#L104-L115) |
| Challenge | [ChallengeAuthenticationFilter.java · 103–119](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/shared/security/ChallengeAuthenticationFilter.java#L103-L119) |
| Coins | [CoinsAuthenticationFilter.java · 105–119](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/shared/security/CoinsAuthenticationFilter.java#L105-L119) |
| Exercise Catalog | [CatalogAuthenticationFilter.java · 82–96](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/exercise-catalog-service/src/main/java/io/github/returnaction/fitness/exercisecatalog/shared/security/CatalogAuthenticationFilter.java#L82-L96) |
| Video Proof | [VideoProofAuthenticationFilter.java · 84–96](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/shared/security/VideoProofAuthenticationFilter.java#L84-L96) |
| Identity при выходе со всех устройств | [LogoutAllAuthenticationFilter.java · 75–82](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/identity-service/src/main/java/io/github/returnaction/fitness/identity/security/jwt/LogoutAllAuthenticationFilter.java#L75-L82) |

```mermaid
flowchart TD
    A[Flutter] -->|Access JWT| B[Gateway проверяет подпись, поля и срок]
    B -->|CheckSession| C[Identity]
    C --> D[Сессия и пользователь в PostgreSQL]
    D -->|Статус| E[Gateway разрешает или отклоняет запрос]
    E -->|Исходный JWT при допуске| F[Бизнес-сервис извлекает пользователя и роли]
    F --> G[Локальный SecurityContext]
    G --> H[Контроллер]
```

На защищённых маршрутах Gateway проверяет JWT и обращается за состоянием сессии. Контекст Spring Security живёт в памяти конкретного приложения. Через HTTP передаётся токен, поэтому получатель формирует собственный контекст. Разбор JWT в бизнес-сервисе сам по себе не подтверждает подпись. Гарантия внешнего доступа только через Gateway зависит от сетевой изоляции, работа сервера в ревизии не проверялась.

Повторная сверка текста `sub` после Gateway выглядит лишней на штатном пути. Однако прямые локальные обращения, вызов каталога из Challenge и тесты [Accounts · 85–100](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/accounts-service/src/test/java/io/github/returnaction/fitness/accounts/shared/security/ProfileAuthenticationFilterTest.java#L85-L100), [Coins · 110–125](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/coins-service/src/test/java/io/github/returnaction/fitness/coins/shared/security/CoinsAuthenticationFilterTest.java#L110-L125), [Video Proof · 185–195](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/shared/security/VideoProofSecurityIntegrationTest.java#L185-L195) закрепляют отказ при сокращённом `sub`. Учесть различия `equals` и `equalsIgnoreCase` между получателями. Сохранить извлечение UUID, правила формата, ролей и очистку контекста. Менять только после отдельного решения по границе доверия и проверок доступа.

### Повторяющиеся причины избыточности

| Что повторяется | Как оценивать |
| --- | --- |
| Проверка null на каждом уровне | Найти всех вызывающих, тип значения, ограничения SELECT и источник объекта. Примеры I1, I5, I6, CH3. |
| Форматирование UUID ради сравнения | Использовать уже отправленную строку, сохраняя проверку ответа. Примеры I4, A1, C1, CH4, CH5. |
| Повторное чтение собственной записи | Проверить, нужен ли новый факт из БД. Собственный ID уже доступен, вычисленные поля можно получить через RETURNING. Примеры CH1, I7, I8. |
| Одинаковая проверка после ожидания | Уточнить, меняется ли состояние во время ожидания. После блокировки или сети состав, баланс и дедлайн могут быть другими. Примеры C6, C7, CH8, CH9. |
| Лишнее требование в спецификации | Автор спецификации вводит строгий формат, реализация добавляет проверку, тест закрепляет отказ. Сначала согласовать необходимость требования и только потом менять контракт, код и тесты вместе. Примеры A2, I9, C4, CH10. |

[Предлагаемые дополнения в правила проекта](plan.md#предложения-для-документов-проекта) сохранены как часть черновика.

## API и контракты

Зелёные пункты не вводят новых операций и сохраняют версии, поля, ошибки, заголовки, права и правила повторов действующих API. Жёлтые варианты оставлены как материалы ревизии. Решено сохранить действующие правила. Общая [структура контрактов](../../contracts/README.md) и генерация транспортных классов gRPC не добавляют универсальной бизнес-валидации.

| Клиентские операции через [Gateway v1](../../contracts/openapi/gateway-v1.yaml) | Контракт владельца | Проверенный клиент или точка входа |
| --- | --- | --- |
| POST /api/v1/auth/register, login, refresh, logout, logout-all под тем же префиксом | [Identity](../../contracts/openapi/identity-auth-v1.yaml) | [Flutter Auth · 52–126](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/apps/mobile/lib/features/auth/auth_repository.dart#L52-L126) |
| GET и PUT /api/v1/accounts/me | [Accounts](../../contracts/openapi/accounts-profile-v1.yaml) | [Flutter Profile · 18–25](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/apps/mobile/lib/features/profile/profile_repository.dart#L18-L25) |
| GET /api/v1/coins/me, GET /api/v1/coins/daily-reward/status, POST /api/v1/coins/daily-reward/claims | [Coins](../../contracts/openapi/coins-wallet-v1.yaml) | [Кошелёк · 26–30](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/apps/mobile/lib/features/home/wallet_repository.dart#L26-L30), [награда · 15–39](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/apps/mobile/lib/features/coins/daily_reward_repository.dart#L15-L39) |
| GET /api/v1/exercise-catalog | [Exercise Catalog](../../contracts/openapi/exercise-catalog-v1.yaml) | [Flutter · 70–80](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/apps/mobile/lib/features/challenges/challenge_repository.dart#L70-L80), дополнительно прямой HTTP из Challenge |
| GET и POST /api/v1/challenges, GET /api/v1/challenges/me, /me/tasks и /{challengeId} под тем же префиксом, POST /api/v1/challenges/{challengeId}/joins, GET /api/v1/challenge-operations/{operationId} | [Challenge](../../contracts/openapi/challenge-v1.yaml) | [Flutter Challenges · 30–119](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/apps/mobile/lib/features/challenges/challenge_repository.dart#L30-L119), [вступление · 110–117](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/apps/mobile/lib/features/challenges/join_repository.dart#L110-L117) |
| GET /api/v1/video-proof/tasks/{taskId}/preparation | [Video Proof](../../contracts/openapi/video-proof-v1.yaml) | [Контроллер · 28–34](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/preparation/controller/TaskPreparationController.java#L28-L34). В срезе нет клиентского вызова камеры из Flutter. |

В [каталоге Gateway · 23–69](https://github.com/returnaction/fitness-platform/blob/e6385d0012f2a3f3c2f8e4c595a2f629d22139c0/services/gateway-service/src/main/java/io/github/returnaction/fitness/gateway/routing/GatewayRouteCatalog.java#L23-L69) регистрация маршрута будущего этапа 029 сама по себе не означает наличия обработчика. Для внутренних операций сохраняются авторизация вызывающего сервиса и защищённый транспорт.

| Отправитель → владелец, RPC v1 | Источник ID и правило приёма в проверенном срезе | Вывод |
| --- | --- | --- |
| Identity → Accounts, [CreateProfileIfAbsent](../../contracts/proto/accounts-profile-creation-v1.proto) | UUID регистрации из БД, строгая запись, ответ с тем же ID и READY | A1, A2, I4 |
| Identity → Coins, [CreateWalletIfAbsent](../../contracts/proto/coins-wallet-creation-v1.proto) | Те же источники, нижний регистр закреплён в проекте регистрации | C1, C4, I4 |
| Gateway → Identity, [CheckSession](../../contracts/proto/identity-session-v1.proto) | Проверенный JWT и ID запроса из Gateway, сверка с БД | I9 |
| Challenge → Accounts, [ResolvePublicProfileIds](../../contracts/proto/accounts-public-profiles-v1.proto) | Уникальный состав из БД, непустой список, порядок и статус каждого результата | A2, CH4 |
| Challenge → Coins, [ReserveCoinsForParticipation и ReleaseReservedCoins](../../contracts/proto/coins-challenge-reservations-v1.proto) | ID команд, турнира, пользователя и резерва. При повторе сохраняются ID и параметры | C3, C4, C7, CH5 |
| Video Proof → Challenge, [CheckTaskAccess](../../contracts/proto/challenge-task-access-v1.proto) | UUID из контекста и пути, один разбор каждой строки. Проверка решения и срока | CH10, V1 |

## Данные и конфиденциальность

Новых таблиц, колонок и миграций в согласуемой части нет. [Карта существующих таблиц](plan.md#данные-и-миграции) указывает владельцев, характер чтения и записи. CH6 требует отдельного решения до изменения формата хранимых снимков.

Игрок вводит регистрационные данные, профиль, программу и параметры действия. Ответ раскрывает только разрешённые данные профиля, баланса, турнира или задания. Не писать в логи пароли, хеши, токены, ключи идемпотентности, персональные данные, содержимое видео и приватные ключи. Для измерения SQL достаточно вида команды и числа выполнений без значений параметров. Сроки хранения, удаление и согласия остаются прежними.

## Критерии готовности

- [x] Перед началом реализации все 43 случая сверены с актуальной веткой. Для изменившихся путей записан новый вывод.
- [x] Для каждого принятого упрощения показаны исходная гарантия, результат проверки и отсутствие регрессии на штатном и повторном вызове.
- [x] Подтверждены количество запросов для CH1, I7, I8 и сохранение порядка блокировок. По I11 и C8 есть измерение либо явная запись, что гипотеза не проверена и изменение не выполнялось.
- [x] Все 13 защитных решений сохранены. Проверены доступ, дедлайны, гонки, возврат монет, ошибки и отсутствие повторного начисления.
- [x] Для всех семи вопросов принято решение либо явно зафиксирован перенос с сохранением прежнего поведения. Контракты и тесты изменены только по согласованному решению.
- [ ] Результаты проверок и пропуски отражены в [задачах](tasks.md). Отдельно согласована судьба рекомендаций для инженерной документации.

## Открытые вопросы

На этапе реализации по всем семи вопросам решили сохранить текущее поведение. [Решения и последствия](verification.md#решения-по-семи-спорным-пунктам). Ниже сохранён исходный перечень для возможного пересмотра.

| Код | Исходный вопрос |
| --- | --- |
| I9 | Какой формат принимает CheckSession и требуется ли разбирать неиспользуемый requestId? |
| C3 | Должна ли сущность кошелька гарантировать положительность суммы при любом прямом вызове? |
| C4 | Какие формы UUID допустимы отдельно для создания кошелька, резерва и возврата? |
| C5 | Сохранять ли отказ при прямом вызове Coins с параметрами URL? |
| E1 | Сохранять ли тот же отказ для каталога с учётом прямого HTTP из Challenge? |
| CH6 | Где хранить единственную полную цель и как читать уже сохранённые снимки и заявки? |
| CH7 | Допустимо ли выбирать шаг по ранее полученному состоянию, если под блокировкой оно уже изменилось? |
