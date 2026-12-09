# Задачи: доступные публичные челленджи и вступление

> **Спецификация:** [024 — Доступные публичные челленджи и вступление](spec.md)  
> **План:** [План реализации](plan.md)  
> **Статус:** implemented (2026-12-09). T001–T006 приняты. Карточка T007 реализована. Невыполненные пункты и границы проверки перечислены в [протоколе](verification.md#итог-024).

Анна открывает публичный челлендж до вступления. Одним GET через Gateway она получает описание, ставку, расписание, упражнения каждого дня и полный состав. Для группы из 200 человек приёмка должна подтвердить две вещи: Анна видит все 200 публичных никнеймов и одну отметку «Организатор», а Accounts получил все 200 ожидаемых `userId` ровно одним gRPC-вызовом. [Сохранённый макет](../025-mobile-challenge-discovery-and-join/challenge-join-mobile.html)

## Подготовка

- [x] T001. Проверить записанные контракты Challenge и Gateway, включая методы, пути, ссылки, схемы и примеры. Подтвердить совместимость с публикацией 021 и зафиксировать отпечатки проверенных файлов. [Результаты](verification.md)

```takt-handoff
{
  "status": "completed",
  "depends_on": [],
  "contracts": [
    {"path":"contracts/openapi/challenge-v1.yaml","operation":"listJoinableChallenges","sha256":"2d57a22a6deffe1bc85a547980e40d5c21ba03b7c099fa989699e4c6bbf7469a"},
    {"path":"contracts/openapi/challenge-v1.yaml","operation":"joinChallenge","sha256":"2d57a22a6deffe1bc85a547980e40d5c21ba03b7c099fa989699e4c6bbf7469a"},
    {"path":"contracts/openapi/challenge-v1.yaml","operation":"getChallengeCreationOperation","sha256":"2d57a22a6deffe1bc85a547980e40d5c21ba03b7c099fa989699e4c6bbf7469a"},
    {"path":"contracts/openapi/challenge-v1.yaml","operation":"createChallenge","sha256":"2d57a22a6deffe1bc85a547980e40d5c21ba03b7c099fa989699e4c6bbf7469a"}
  ]
}
```

## Реализация

- [x] T002. Подготовить миграцию `challenge_join_operations` в базе Challenge. На данных публикации 021 проверить уникальность ключа игрока, ограничение на одну незавершённую попытку, чтение операции по ID и сохранность участия автора. [Модель таблицы](spec.md#таблица-challenge_join_operations)

```takt-handoff
{
  "status": "completed",
  "depends_on": ["T001"],
  "maven_module": "services/challenge-service",
  "review_paths": [
    "services/challenge-service/src/main/resources/db/changelog/db.changelog-master.yaml",
    "services/challenge-service/src/main/resources/db/changelog/changes/006-create-challenge-join-operations.sql",
    "services/challenge-service/src/main/resources/db/changelog/changes/006-create-challenge-join-operations.yaml",
    "services/challenge-service/src/test/resources/migration/publication-before-join.sql",
    "services/challenge-service/src/test/resources/migration/verify-join-operations.sql",
    "services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/ChallengeJoinMigrationTest.java",
    "services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/ChallengeServiceApplicationTest.java"
  ],
  "contracts": [],
  "no_api_reason": "Задача меняет внутреннюю схему Challenge и проверяет миграцию на изолированной базе."
}
```

- [x] T003. Реализовать защищённый `GET /api/v1/challenges` через Gateway. До пагинации учесть публичность, статус `OPEN`, участие игрока, вместимость и срок старта. Проверить пустую страницу, продолжение по курсору, полную группу, группу без верхнего предела и исчезновение группы из выдачи ровно в срок.

```takt-handoff
{
  "status": "completed",
  "depends_on": ["T001", "T002"],
  "maven_module": ".",
  "commit_paths": ["services/challenge-service/src/", "services/gateway-service/src/"],
  "contracts": [
    {"path":"contracts/openapi/challenge-v1.yaml","operation":"listJoinableChallenges","sha256":"2d57a22a6deffe1bc85a547980e40d5c21ba03b7c099fa989699e4c6bbf7469a"},
    {"path":"contracts/proto/identity-session-v1.proto","operation":"CheckSession","sha256":"84f410707891b5fc829ecf30bb0926f49d50040e18de63541b6069bff29af92a"}
  ]
}
```

- [x] T004. Реализовать `POST /api/v1/challenges/{challengeId}/joins`, чтение своей операции и восстановление после сбоя. После резерва проверить место и срок под блокировкой. При успехе сохранить участие и результат одной транзакцией. При утрате места или пропуске срока завершить отказ после подтверждённого возврата ставки. Проверить повторы ключа, конфликт ключей, одновременные попытки и потерю ответов.

```takt-handoff
{
  "status": "completed",
  "depends_on": ["T001", "T002"],
  "maven_module": ".",
  "commit_paths": ["services/challenge-service/src/", "services/gateway-service/src/"],
  "contracts": [
    {"path":"contracts/openapi/challenge-v1.yaml","operation":"joinChallenge","sha256":"8b2ce8badef9b774abf90021b48416a1b6d68056d977405994a86a49f1620977"},
    {"path":"contracts/openapi/challenge-v1.yaml","operation":"getChallengeCreationOperation","sha256":"8b2ce8badef9b774abf90021b48416a1b6d68056d977405994a86a49f1620977"},
    {"path":"contracts/proto/identity-session-v1.proto","operation":"CheckSession","sha256":"84f410707891b5fc829ecf30bb0926f49d50040e18de63541b6069bff29af92a"},
    {"path":"contracts/proto/coins-challenge-reservations-v1.proto","operation":"ReserveCoinsForParticipation","sha256":"165e249d0725ea9067141d7a2e3d474f0d9bb9f92ab4d58ca43e14937fb22a0d"},
    {"path":"contracts/proto/coins-challenge-reservations-v1.proto","operation":"ReleaseReservedCoins","sha256":"165e249d0725ea9067141d7a2e3d474f0d9bb9f92ab4d58ca43e14937fb22a0d"}
  ]
}
```

- [ ] T007. Карточка `GET /api/v1/challenges/{challengeId}` и пакетное чтение профилей в Accounts реализованы. Группа из 200 участников проверена через Gateway. Полный набор критериев выполнен частично. [Отметки по критериям](spec.md#критерии-готовности) · [Итог проверки](verification.md#итог-024)

```takt-handoff
{
  "status": "pending",
  "depends_on": [
    "T006"
  ],
  "maven_module": ".",
  "contracts": [
    {
      "path": "contracts/openapi/challenge-v1.yaml",
      "operation": "getChallengeDetail",
      "sha256": "a2ff70a6940d79be408f6d28284f97cd5599aba70ea60df301dfc5af2bae7e13"
    },
    {
      "path": "contracts/openapi/gateway-v1.yaml",
      "operation": "getChallengeDetail",
      "sha256": "a38cf4922fd51cb5e6a818c2c349990e9ab2879f37983575eba8b5f1edf8d9fe",
      "route": "/api/v1/challenges/{challengeId}",
      "method": "get"
    },
    {
      "path": "contracts/proto/accounts-public-profiles-v1.proto",
      "operation": "ResolvePublicProfileIds",
      "sha256": "cc401d5cf60f1aafdd384747c9df6350378e5e78a8811d086fdb3902af522a43"
    },
    {
      "path": "contracts/proto/identity-session-v1.proto",
      "operation": "CheckSession",
      "sha256": "84f410707891b5fc829ecf30bb0926f49d50040e18de63541b6069bff29af92a"
    }
  ],
  "commit_paths": [
    "services/challenge-service/src/",
    "services/challenge-service/pom.xml",
    "services/challenge-service/README.md",
    "services/challenge-service/.env.example",
    "services/accounts-service/src/",
    "services/accounts-service/pom.xml",
    "services/accounts-service/README.md",
    "services/accounts-service/.env.example",
    "services/gateway-service/src/",
    "services/gateway-service/pom.xml",
    "services/gateway-service/README.md",
    "services/gateway-service/.env.example"
  ]
}
```

### Условия передачи T007

Для разработки согласованы `getChallengeDetail` в Challenge OpenAPI 1.2.0 и Gateway OpenAPI 1.4.0, новый gRPC-контракт Accounts v1 и изменение [индекса контрактов](../../contracts/README.md). Владелец согласовал доступ к полной карточке после перехода в ACTIVE. [Открытые вопросы](spec.md#открытые-вопросы)

Обе OpenAPI проверены openapi-spec-validator 0.7.2. Maven verify модуля grpc-contracts прошёл, включая генерацию protobuf, 3 теста и SpotBugs. Результаты сквозной проверки карточки и границы приёмки записаны в [протоколе T007](verification.md#t007--локальная-проверка-карточки).

### Критерии приёмки T007

Таблица ниже содержит исходные критерии. Выполненные проверки отмечены в [чек-листе спецификации](spec.md#критерии-готовности). Логирование вызова Accounts и технический сигнал при `NOT_FOUND` отложены по решению владельца.

| Проверка | Условие завершения |
|---|---|
| **Один GET и один RPC на 200 участников** | Подготовлены организатор и 199 других участников с различимыми публичными профилями. Игрок вне состава делает один GET через Gateway. На стороне Accounts зафиксирован ровно один `ResolvePublicProfileIds`. Поле `user_ids` совпадает со всем ожидаемым упорядоченным списком из 200 уникальных UUID, включая автора. |
| Полный состав | В ответе `200` значение `joined` равно 200 и длине `participants`. Сверены публичный UUID и никнейм **каждого** участника, порядок `join_sequence` и единственная отметка `isCreator: true` у автора. |
| Программа по макету | Один ответ содержит описание, ставку, условие и время старта, все дни по `dayNumber` и все упражнения по `position`. Проверены последний день и последнее задание, названия, варианты, инструкции, цели, единицы измерения и `null` для неназначенного времени. |
| Полнота вызова Accounts | Для групп из 200 и 201 участника проверить ровно один RPC со всеми различными ID и один полный HTTP-ответ. Пустой список, дубликат и неверный UUID дают `INVALID_ARGUMENT`. |
| Карточка после старта | Сохранить ссылку, перевести публичный челлендж в ACTIVE и открыть её: GET возвращает 200, статус ACTIVE, программу и полный состав. В списке доступных ID отсутствует. Новый POST вступления отклонён без появления участия или резерва. Заполненный OPEN доступен для чтения с фактическим числом участников. |
| Доступ | Gateway проверяет Bearer и активную сессию. При недействительной сессии возвращается `401`, при недоступности Identity — `503 identity_unavailable`. Для неизвестного и приватного челленджа проверен одинаковый `404 challenge_not_found` без обращения к Accounts. Проверены закрытие набора и сервисное право Challenge `accounts.profile.resolve` при mTLS. |
| Сбой Accounts и отсутствие профиля | Недоступность, таймаут, один `NOT_FOUND`, неполный или неверный ответ, дают `503 profile_unavailable` для всей карточки. Внутри GET повтор RPC отсутствует. При `NOT_FOUND` сохранено место участника и зарегистрирован технический сигнал без персональных данных. После восстановления следующий GET возвращает полную карточку. |
| Конкурентное вступление и повтор GET | Challenge получает состав и `joined` из одного снимка своей БД и завершает транзакцию до RPC. При вступлении другого игрока во время чтения состав и счётчик согласованы в каждом ответе. Повторный GET не создаёт участия, попытки, резерва или проводки. |
| Границы данных | Клиент получает о каждом участнике только `publicProfileId`, `nickname`, `isCreator`. Проверено отсутствие внутренних `userId` в HTTP-ответе, списков UUID, никнеймов и токенов в диагностике. На пути чтения отсутствуют вызовы Coins и Exercise Catalog. |
| Локальная приёмка | Выполнены проверки контрактов, `.\mvnw.cmd verify` и GET через Gateway с реальными Challenge и Accounts. В протоколе зафиксированы обезличенные результаты, число RPC, число переданных ID и результат сверки с ожидаемыми ID. [Матрица проверок](plan.md#проверка) |

## Проверка и выпуск

- [x] T005. Выполнить локальную приёмку T001–T004 через Gateway. Проверить исходы гонки за последнее место, доступный и зарезервированный балансы, границу срока под блокировкой, поздний ответ, восстановление после потери ответов, доступ к чужой операции и совместимость с публикацией 021. [Протокол приёмки](verification.md)

```takt-handoff
{
  "status": "completed",
  "depends_on": ["T003", "T004"],
  "maven_module": ".",
  "commit_paths": ["services/challenge-service/src/", "services/gateway-service/src/"],
  "contracts": [
    {"path":"contracts/openapi/challenge-v1.yaml","operation":"createChallenge","sha256":"8b2ce8badef9b774abf90021b48416a1b6d68056d977405994a86a49f1620977"},
    {"path":"contracts/openapi/challenge-v1.yaml","operation":"listJoinableChallenges","sha256":"8b2ce8badef9b774abf90021b48416a1b6d68056d977405994a86a49f1620977"},
    {"path":"contracts/openapi/challenge-v1.yaml","operation":"joinChallenge","sha256":"8b2ce8badef9b774abf90021b48416a1b6d68056d977405994a86a49f1620977"},
    {"path":"contracts/openapi/challenge-v1.yaml","operation":"getChallengeCreationOperation","sha256":"8b2ce8badef9b774abf90021b48416a1b6d68056d977405994a86a49f1620977"},
    {"path":"contracts/proto/identity-session-v1.proto","operation":"CheckSession","sha256":"84f410707891b5fc829ecf30bb0926f49d50040e18de63541b6069bff29af92a"},
    {"path":"contracts/proto/coins-challenge-reservations-v1.proto","operation":"ReserveCoinsForParticipation","sha256":"165e249d0725ea9067141d7a2e3d474f0d9bb9f92ab4d58ca43e14937fb22a0d"},
    {"path":"contracts/proto/coins-challenge-reservations-v1.proto","operation":"ReleaseReservedCoins","sha256":"165e249d0725ea9067141d7a2e3d474f0d9bb9f92ab4d58ca43e14937fb22a0d"}
  ]
}
```

- [x] T006. Сопоставить критерии T001–T005 с фактическими результатами, указать проверки совместимости и ограничения, передать отчёт владельцу. Владелец принял T001–T006 2026-12-02. [Результаты](verification.md)

```takt-handoff
{
  "status": "completed",
  "depends_on": ["T005"],
  "contracts": [],
  "no_api_reason": "Задача сопоставляет результаты локальной приёмки с критериями спецификации.",
  "report_only": true
}
```

2026-12-09 владелец перевёл спецификацию в `implemented`. Невыполненные пункты T007 сохранены в [итоговом протоколе](verification.md#итог-024). Flutter относится к отдельному этапу.

## Связанные Pull Request

| Задача | Ветка | Pull Request | Статус |
|---|---|---|---|
| 024 — доступные публичные челленджи и вступление | `53-challenge-drafts-spec` | Ссылка не предоставлена | `implemented`. T001–T006 приняты, T007 реализована с открытыми пунктами приёмки. |
