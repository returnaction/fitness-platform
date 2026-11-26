# План реализации: создание и публикация челленджа

> **Спецификация:** [Создание челленджа](spec.md)  
> **Статус:** approved  
> **Связанные документы system-design:** [модель Challenge](../../system-design/services/challenge/38-challenge-data-model.md), [расписание](../../system-design/services/challenge/60-challenge-schedule-and-access.md), [контракт Coins](../../system-design/services/coins/34-coins-stake-and-settlement-contract.md)

## Краткое решение

Challenge принимает через Gateway полную программу турнира. До первого вызова резервирования сервис сохраняет восстановимую операцию с выделенным ID будущего челленджа и проверенной программой.

### Руководства проекта для 021

- При изменениях Java-сервисов применять общие правила структуры кода, валидации, транзакций, обработки ошибок и тестирования. [Инженерные стандарты](../../docs/engineering-standards.md)
- В T1.1–T5 оформлять параметры PostgreSQL и gRPC по правилам окружения: шаблон `.env.example` содержит примеры, локальный профиль читает `.env`, автоматические тесты используют собственные настройки и временные ключи. [Настройки окружения сервисов](../../docs/environment-configuration.md)
- Оформлять [.env.example Challenge](../../services/challenge-service/.env.example) в едином формате [Accounts](../../services/accounts-service/.env.example) и [Coins](../../services/coins-service/.env.example). В начале — три комментария: имя сервиса, инструкция скопировать шаблон в `.env`, предупреждение о секретах в Git. Далее по порядку идут блоки PostgreSQL, HTTP и gRPC. У каждого блока русский заголовок между двумя строками `# ============================================================`; между блоками пустая строка. Переменные записываются по одной в формате `ИМЯ=значение`. Для Challenge заголовок gRPC указывает исходящее направление Challenge → Coins (mTLS).
- При локальной проверке через Gateway использовать access token от Identity. Руководство по ключам применяется к настройке подписи ES256 в Identity. Gateway валидирует токен, Challenge извлекает claims, а для вызова Coins использует отдельный клиентский сертификат mTLS. [Локальные ключи подписи JWT](../../docs/local-jwt-keys.md)

## Структура Challenge Service

Для 021 используем существующий Maven-модуль `services/challenge-service`. Публикация, чтение состояния и восстановление операции входят в один функциональный пакет `publication`. Целевая структура внутри `src/main/java/io/github/returnaction/fitness/challenge`:

```text
ChallengeServiceApplication.java
publication/
  controller/   ChallengePublicationController, ChallengeOperationController
  dto/          HTTP-запросы и ответы
  service/      ChallengePublicationService, PublicationTransactionService, ChallengeProgramValidator
  entity/       ChallengeCreationOperationEntity, ChallengeEntity, ChallengeDayEntity,
                ChallengeTaskEntity, ChallengeParticipantEntity
  repository/   Spring Data JPA-репозитории Challenge
  catalog/      ExerciseCatalogClient
  grpc/         CoinReservationClient
  worker/       PublicationRecoveryWorker
shared/
  security/         конфигурация Spring Security, фильтр и обработчик отказов
  web/requestid/    RequestIdFilter, RequestIdResolver
  web/error/        ApiExceptionHandler и формат HTTP-ошибки
```

Контроллеры передают запросы на публикацию и чтение операции в сервисный слой. `ChallengePublicationService` проверяет ключ попытки и координирует проверку программы, чтение Catalog и вызовы Coins. `PublicationTransactionService` выполняет локальные транзакции через JPA-репозитории. Он фиксирует операцию со снимками до вызова Coins и при успешной финализации атомарно записывает челлендж, программу, участие автора и статус SUCCEEDED. Оба сетевых клиента вызываются за пределами транзакций БД.

`PublicationRecoveryWorker` по расписанию находит операции, готовые к следующей попытке, и передаёт их в `ChallengePublicationService`. HTTP-запрос и фоновое восстановление используют одну логику продолжения сохранённой операции, включая резерв, финализацию и возврат.

Профили приложения и Liquibase changelog размещаются в `src/main/resources`, миграции Challenge — в `db/changelog/` внутри этого каталога. Тесты находятся в `src/test/java`, их конфигурация — в `src/test/resources`. Сущности и миграции кошельков, резервов и проводок принадлежат модулю Coins.

## Затрагиваемые границы

| Область | Изменение | Владелец данных / контракта |
| --- | --- | --- |
| Gateway и Challenge | Авторизация, создание, доступ к состоянию операции | Gateway маршрутизирует, Challenge владеет турниром и операцией |
| Exercise Catalog | Предоставляет телефону список для выбора и Challenge официальные данные для снимков всей программы за один запрос | Exercise Catalog |
| Coins | Идемпотентный резерв, идемпотентное освобождение | Coins владеет кошельком, резервом и журналом |

## Данные и миграции

В 021 запланированы восемь новых таблиц. В T2 Liquibase создаёт пять таблиц в БД Challenge, в T3 — три таблицы в БД Coins.

| Владелец | Таблица | Роль в публикации |
| --- | --- | --- |
| Challenge | `challenge_creation_operations` | До запроса резерва сохраняет попытку публикации. По ней сервер восстанавливает результат после тайм-аута или перезапуска. |
| Challenge | `challenges` | Одна запись на опубликованный челлендж: автор, режим, число участников, длительность, ставка, условия старта и статус OPEN. |
| Challenge | `challenge_days` | Одна запись на день программы со ссылкой на челлендж. |
| Challenge | `challenge_tasks` | Одна запись на задание со ссылкой на день, порядком, упражнением, вариантом и целью. |
| Challenge | `challenge_participants` | При публикации автор занимает первое место в составе участников. |
| Coins | `coin_holds` | Хранит резерв ставки конкретного участника, его сумму, челлендж и состояние. |
| Coins | `coin_stake_operations` | Сохраняет результат команды резерва или возврата. При повторе Coins возвращает этот результат. |
| Coins | `coin_stake_sets` | Хранит состояние приёма ставок по челленджу. Первый успешный резерв создаёт строку OPEN. |

При резерве и возврате Coins также обновляет баланс в существующей таблице `coin_wallets` и добавляет проводку в существующую `coin_ledger_entries`. Поля, ключи и ограничения трёх новых таблиц приведены в [схеме Coins для T3](spec.md#миграция-coins-в-t3-резерв-ставки-автора).

Challenge использует собственную PostgreSQL вне Docker в локальной среде и Liquibase. В одной локальной транзакции финализации создаются строки в `challenges` (OPEN, автор и полные условия), `challenge_days`, `challenge_tasks` (порядок, варианты, цели и их снимки), `challenge_participants` (автор, JOINED) и фиксируется успех операции. Поля, типы, ключи и ограничения пяти таблиц определены в [схеме 021](spec.md#схема-postgresql-для-миграции-challenge). Серверные записи черновиков и маршруты для них в контракт 021 не входят.

## Контракты и взаимодействия

Тела запросов и ответов, валидация и повторы определены в [публичном HTTP API v1](spec.md#публичный-http-api-v1).

| Направление | Тип | Изменение | Версионирование / совместимость |
| --- | --- | --- | --- |
| HTTP-клиент → Gateway → Challenge | REST | POST /api/v1/challenges с Idempotency-Key, условиями и массивом дней с заданиями. 201 с ID и OPEN либо 202 с operationId и statusUrl. | v1 |
| HTTP-клиент → Gateway → Challenge | REST | GET /api/v1/challenge-operations/{id} для владельца. PENDING, SUCCEEDED с ID челленджа или FAILED с причиной. | v1 |
| Challenge → Gateway → Exercise Catalog | HTTP GET с Bearer текущего автора | Один ответ используется для проверки всех заданий и сохранения снимков до вызова Coins. | [Контракт](../../contracts/openapi/exercise-catalog-v1.yaml) |
| Challenge → Coins | gRPC с mTLS | Резерв и возврат с сохранёнными ID команд. | Protobuf v1, контракт принадлежит Coins. |

В T1 создать `contracts/proto/coins-challenge-reservations-v1.proto` по [описанию сервиса и сообщений](spec.md#внутренний-grpc-контракт-резервирования-монет). В T3 подключить сгенерированные классы к Challenge и Coins.

Для 021 применяется прямое создание по POST. Разделы System Design о серверном DRAFT и публикации по ID черновика требуют согласования с этим контрактом в задаче T1.

## Надёжность и безопасность

Challenge выполняет сетевые вызовы между локальными транзакциями. Состояние операции, стабильные ID команд и снимки программы позволяют продолжить публикацию после перезапуска. Порядок повторов и переход на ручную сверку определены в [спецификации](spec.md#таблица-challenge_creation_operations).

## Проверка

Интеграционные тесты Challenge и Coins проверяют локальные транзакции и восстановление после сбоев. Сквозная проверка использует HTTP-запросы через Gateway. [Сценарии проверки](verification.md)

## Риски и решения

| Риск | Решение |
| --- | --- |
| Повтор после тайм-аута может создать вторую ставку | Один ID команды на всю попытку и идемпотентный повтор вызова Coins. |
| Неподдерживаемая видимость может попасть в операцию публикации | Ограничить visibility значением PUBLIC в OpenAPI, валидаторе и схеме БД. |
