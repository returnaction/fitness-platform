# Контракты между сервисами

Здесь находятся машинно-читаемые и версионируемые контракты системы:

- `openapi/` — внешний REST API, которым пользуются Flutter и другие клиенты;
- `proto/` — внутренние gRPC API между сервисами;
- `grpc-contracts/` — Maven-модуль, генерирующий из `proto/` Java message и
  gRPC service stubs;
- в будущем здесь появятся схемы событий Kafka.

Контрактом владеет сервис, который принимает запрос или публикует событие.
Изменение контракта требует обновить связанную спецификацию, тесты и правила
совместимости. Контракт не содержит секреты, настоящие адреса окружений или
данные пользователей.

<a id="gateway-operations" name="gateway-operations"></a>

### Клиентские операции через Gateway

При добавлении, изменении или удалении клиентской HTTP-операции в одном изменении
сверяем контракт сервиса-владельца и [OpenAPI Gateway](openapi/gateway-v1.yaml).
Проверяем каждую пару «HTTP-метод + путь» и её `operationId` после раскрытия
`$ref`, включая методы на общем пути и пути с параметрами. Для параметризованных
путей используем именованный `components/pathItems` владельца, на который
ссылаются оба описания. Внутренние межсервисные операции публикуются через
Gateway только при наличии отдельного клиентского контракта.

Согласованные контракты 029 — [Video Proof HTTP v1](openapi/video-proof-v1.yaml),
[Challenge Task Access gRPC v1](proto/challenge-task-access-v1.proto),
[примеры подписей](examples/video-proof-v1/). В T006.2 подключены 14 маршрутов Gateway
и Spring Security в Video Proof. Оба RPC 029 добавлены в `grpc-contracts` версии `0.1.2`.

### Проверка видео (032)

[Спецификация](../specs/032-video-review/spec.md#api-и-контракты) и T002 фиксируют интерфейсы.
[T003](../specs/032-video-review/tasks.md#реализация) подключает передачу из Video Proof в Challenge и проверку допуска. Анализ, доставка в Moderation и HTTP-маршруты остаются в T004–T005.

- [Gateway](openapi/gateway-v1.yaml) ссылается на три операции [Moderation](openapi/moderation-v1.yaml)
  и [просмотр MP4](openapi/video-proof-v1.yaml). Примеры встроены в OpenAPI.
- [DeliverBatch](proto/video-review-events-v1.proto) передаёт пять типов событий.
  [Примеры Protobuf](examples/video-review-v1/grpc/README.md) включают частичное подтверждение и повтор.
- [CheckPlaybackAccess](proto/moderation-playback-access-v1.proto) и
  [CountPushUps](proto/video-proof-analysis-v1.proto) используют одну проверку
  [CheckReviewAdmission](proto/challenge-review-admission-v1.proto) в Challenge.

Версию `grpc-contracts` 0.1.4 используют Gateway, Identity, Accounts, Coins,
Challenge и Video Proof. Добавлены отдельные пакеты v1 без изменения сообщений 029.

### Другие интерфейсы

Текущие контракты:

- [Challenge REST API v1](openapi/challenge-v1.yaml) — публикация PUBLIC (021), список доступных челленджей, подробная карточка и вступление (024), чтение результата своей операции и личный список текущих челленджей (026), задания текущего дня (028).

- [Coins own-wallet and daily-reward REST API v1](openapi/coins-wallet-v1.yaml) — баланс Spec 017 и ежедневная награда; runtime реализован, сквозная проверка через Gateway в работе;

- [Accounts own-profile REST API v1](openapi/accounts-profile-v1.yaml) — согласованный GET/PUT своего профиля Spec 014; runtime ещё не реализован;
- [Gateway REST API v1](openapi/gateway-v1.yaml) — ссылки на контракты владельцев;

- [Identity REST API v1](openapi/identity-auth-v1.yaml) — регистрация, вход и обновление сессии;
- [Accounts Public Profiles gRPC v1](proto/accounts-public-profiles-v1.proto) — Challenge читает публичные профили участников, все различные ID состава за один вызов.
- [Accounts Creation gRPC v1](proto/accounts-profile-creation-v1.proto);
- [Coins Creation gRPC v1](proto/coins-wallet-creation-v1.proto).
- [Coins Challenge Reservations gRPC v1](proto/coins-challenge-reservations-v1.proto) — Challenge вызывает Coins для резервирования и возврата ставки при публикации (021) и вступлении (024).

Для `CreateProfileIfAbsent` и `CreateWalletIfAbsent` поля запроса одинаковые. Пример значений
полей protobuf (JSON показан только для наглядности; вызов выполняется по gRPC):

```json
{
  "requestId": "da6add51-47f8-4603-a9ce-17e440a8da64",
  "registrationOperationId": "674970d1-c87d-49c7-938b-cc0d3b044afb",
  "userId": "4652f81b-2b27-4e99-8c21-4336c716fc09"
}
```

Успешный ответ содержит тот же `user_id` и статус
`CREATION_STATUS_READY`. Повтор использует те же `user_id` и
`registration_operation_id` и не изменяет существующий профиль или кошелёк.
Доступ разрешён Identity через mTLS. Правила повторов и классификация сбоев
зафиксированы в [плане регистрации](../specs/001-user-registration/plan.md).

`grpc-contracts` не запускает сетевой сервер и не содержит бизнес-логики. Это
общий JAR с единственными сгенерированными Java-классами контракта.
Identity, Accounts и Coins подключают его как Maven dependency; вручную
копировать generated-код или `.proto` в сервисы нельзя.

# Контракты между сервисами (gRPC)

## ГЛАВНОЕ ПРАВИЛО (Кто что делает)

1. **Разработчик (Ты)** -> пишет файлы `.proto` в папке `proto/` (это обычный текст, контракт).
2. **Модуль `grpc-contracts`** -> НЕ пишет контракты. Он ЧИТАЕТ `.proto` файлы и ГЕНЕРИРУЕТ из них Java-классы (DTO и Stubs).
3. **Микросервисы (`services/`)** -> НЕ пишут контракты и НЕ генерируют код. Они просто подключают готовый `.jar` от `grpc-contracts` и используют готовые Java-методы.

---

## Как это работает по шагам

### Шаг 1: Пишем контракт
Мы создаем файл в `contracts/proto/accounts-profile-creation-v1.proto`.
Внутри пишем:
- Какие есть методы (например, `CreateProfileIfAbsent`).
- Какие поля в запросе и ответе.

### Шаг 2: Запускаем генерацию
Когда запускается сборка (`mvnw package`), Maven заходит в модуль `grpc-contracts`.
Там в `pom.xml` настроен плагин `protobuf-maven-plugin`.
Этот плагин:
- Берет файл `.proto`.
- Генерирует из него Java-файлы (например, `CreateProfileIfAbsentRequest.java`).
- Упаковывает их в `.jar` файл.

### Шаг 3: Используем в сервисах
Сервис `identity-service` в своем `pom.xml` пишет:
```xml
<dependency>
    <groupId>io.github.returnaction.fitness</groupId>
    <artifactId>fitness-grpc-contracts</artifactId>
    <version>0.1.3</version>
</dependency>

```

## Версии gRPC-контрактов

У `grpc-contracts` своя независимая версия. Сервис всегда указывает точную
версию контрактов, которые он использует; `${project.version}` и `latest` для
этой зависимости использовать нельзя.

Если изменили `.proto`:

1. Повысить версию `contracts/grpc-contracts/pom.xml`.
2. Указать эту версию во всех сервисах с зависимостью `fitness-grpc-contracts`.
   В репозитории собирается одна версия общего JAR. Сборка с `-am` должна
   находить её в текущем проекте даже при пустом локальном кеше Maven.
3. Повысить версию каждого сервиса, у которого изменился состав JAR.
   Обновить команды в [инструкции запуска](../LOCAL-SETUP.md).
4. Проверить, что Dockerfile каждого потребителя до запуска Maven копирует
   `contracts/grpc-contracts` и `contracts/proto` из корня проекта.

Сервисам без этой зависимости менять версию из-за обновления контракта не нужно.

<a id="openapi-validation" name="openapi-validation"></a>

## Проверка OpenAPI

Инструменты закреплены в `openapi/requirements-validation.txt`.
Установить их в отдельное Python-окружение и проверить контракты из корня репозитория:

```powershell
python -m pip install -r contracts/openapi/requirements-validation.txt
python -m openapi_spec_validator contracts/openapi/accounts-profile-v1.yaml
python -m openapi_spec_validator contracts/openapi/challenge-v1.yaml
python -m openapi_spec_validator contracts/openapi/coins-wallet-v1.yaml
python -m openapi_spec_validator contracts/openapi/exercise-catalog-v1.yaml
python -m openapi_spec_validator contracts/openapi/moderation-v1.yaml
python -m openapi_spec_validator contracts/openapi/video-proof-v1.yaml
python contracts/openapi/verify_video_proof.py
python contracts/openapi/verify_video_review.py
python -m openapi_spec_validator contracts/openapi/gateway-v1.yaml
python -m openapi_spec_validator contracts/openapi/identity-auth-v1.yaml
```

Это проверка описаний и ссылок, а не реализация HTTP-маршрутов или проверка БД.
