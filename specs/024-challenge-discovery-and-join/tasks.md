# Задачи: доступные публичные челленджи и вступление

> **Спецификация:** [024 — Доступные публичные челленджи и вступление](spec.md)  
> **План:** [План реализации](plan.md)  
> **Статус:** draft (расширение T007; T001–T006 реализованы и приняты 2026-12-02)

Анна отправила запрос до 18:00 и получила ответ после закрытия набора. Приёмка должна показать, когда Challenge проверил место под блокировкой и что произошло со ставкой.

Совместимость контрактов Challenge и Gateway для 024 проверена в T001. [Результаты и SHA-256](verification.md). T002 прошла повторное ревью после исправления тестов. T003–T006 завершены. Владелец принял результат 2026-12-02.

## Подготовка

- [x] T001. Проверить записанные контракты Challenge и Gateway: ссылки, методы и пути, совместимость примеров со схемами и прежние ответы публикации 021. Зафиксировать результаты и SHA-256 проверенных контрактов.
```takt-handoff
{
  "status": "completed",
  "depends_on": [],
  "contracts": [
    {"path": "contracts/openapi/challenge-v1.yaml", "operation": "listJoinableChallenges", "sha256": "2d57a22a6deffe1bc85a547980e40d5c21ba03b7c099fa989699e4c6bbf7469a"},
    {"path": "contracts/openapi/challenge-v1.yaml", "operation": "joinChallenge", "sha256": "2d57a22a6deffe1bc85a547980e40d5c21ba03b7c099fa989699e4c6bbf7469a"},
    {"path": "contracts/openapi/challenge-v1.yaml", "operation": "getChallengeCreationOperation", "sha256": "2d57a22a6deffe1bc85a547980e40d5c21ba03b7c099fa989699e4c6bbf7469a"},
    {"path": "contracts/openapi/challenge-v1.yaml", "operation": "createChallenge", "sha256": "2d57a22a6deffe1bc85a547980e40d5c21ba03b7c099fa989699e4c6bbf7469a"}
  ]
}
```

## Реализация

- [x] T002. Подготовить changeset Liquibase для таблицы [`challenge_join_operations`](../../system-design/services/challenge/38-challenge-data-model.md#таблицы-challenge) в базе Challenge с учётом требований 024 к хранению попыток вступления, идентификаторов резерва и возврата, окончательного исхода. На базе с данными 021 проверить уникальность ключа игрока, ограничение в одну незавершённую попытку на пару «игрок — челлендж», однозначное чтение операции по ID и сохранность участия автора.
```takt-handoff
{
  "status": "completed",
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
  "depends_on": ["T001"],
  "contracts": [],
  "no_api_reason": "Задача меняет внутреннюю схему Challenge и проверяет миграцию на изолированной базе."
}
```

- [x] T003. Реализовать защищённый `GET /api/v1/challenges` через Gateway. До пагинации выбрать публичные группы со статусом `OPEN`, свободным местом и без участия текущего игрока. Учесть автора и места, по которым решение ещё обрабатывается. Для `AT_SCHEDULE` применять строгое условие `now < scheduledAt`. Проверить продолжение по курсору, пустую страницу, полную группу, группу без верхнего предела и исчезновение группы из выдачи ровно в срок.
```takt-handoff
{
  "status": "completed",
  "depends_on": [
    "T001",
    "T002"
  ],
  "contracts": [
    {
      "path": "contracts/openapi/challenge-v1.yaml",
      "operation": "listJoinableChallenges",
      "sha256": "2d57a22a6deffe1bc85a547980e40d5c21ba03b7c099fa989699e4c6bbf7469a"
    },
    {
      "path": "contracts/proto/identity-session-v1.proto",
      "operation": "CheckSession",
      "sha256": "84f410707891b5fc829ecf30bb0926f49d50040e18de63541b6069bff29af92a"
    }
  ],
  "maven_module": ".",
  "commit_paths": ["services/challenge-service/src/", "services/gateway-service/src/"]
}
```

- [x] T004. Реализовать `POST /api/v1/challenges/{challengeId}/joins` через Gateway, чтение своей операции и восстановление после сбоя. Проверить условия вступления и сохранить попытку перед резервированием в Coins. После резерва получить блокировку и проверить место и текущее время. При успешной проверке одной транзакцией сохранить участника и успех операции. При пропуске срока или утрате места вернуть резерв этой попытки и завершить отказ после `RELEASED`. Проверить повтор исходного ключа, конфликт ключей, одновременные попытки и потерю каждого ответа.
```takt-handoff
{
  "status": "completed",
  "depends_on": [
    "T001",
    "T002"
  ],
  "contracts": [
    {
      "path": "contracts/openapi/challenge-v1.yaml",
      "operation": "joinChallenge",
      "sha256": "8b2ce8badef9b774abf90021b48416a1b6d68056d977405994a86a49f1620977"
    },
    {
      "path": "contracts/openapi/challenge-v1.yaml",
      "operation": "getChallengeCreationOperation",
      "sha256": "8b2ce8badef9b774abf90021b48416a1b6d68056d977405994a86a49f1620977"
    },
    {
      "path": "contracts/proto/identity-session-v1.proto",
      "operation": "CheckSession",
      "sha256": "84f410707891b5fc829ecf30bb0926f49d50040e18de63541b6069bff29af92a"
    },
    {
      "path": "contracts/proto/coins-challenge-reservations-v1.proto",
      "operation": "ReserveCoinsForParticipation",
      "sha256": "165e249d0725ea9067141d7a2e3d474f0d9bb9f92ab4d58ca43e14937fb22a0d"
    },
    {
      "path": "contracts/proto/coins-challenge-reservations-v1.proto",
      "operation": "ReleaseReservedCoins",
      "sha256": "165e249d0725ea9067141d7a2e3d474f0d9bb9f92ab4d58ca43e14937fb22a0d"
    }
  ],
  "maven_module": ".",
  "commit_paths": ["services/challenge-service/src/", "services/gateway-service/src/"]
}
```

## Проверка и выпуск

- [x] T005. Выполнить `.\mvnw.cmd verify` и локальную приёмку через Gateway по матрице плана. В гонке за последнее место при исходных 30 монетах и ставке 10 проверить одного нового участника, 20 доступных и 10 зарезервированных монет у победителя, 30 доступных и нулевой резерв попытки у проигравшего. Воспроизвести наступление срока при ожидании блокировки и успешную запись после срока при проверке до срока, поздний HTTP-ответ, потерю межсервисных ответов и перезапуск. Проверить доступ к чужой операции и регрессию публикации 021. Сохранить команды, фактические ответы, число вызовов, время проверки под блокировкой, состав, балансы и проводки.
```takt-handoff
{
  "status": "completed",
  "depends_on": [
    "T003",
    "T004"
  ],
  "contracts": [
    {
      "path": "contracts/openapi/challenge-v1.yaml",
      "operation": "createChallenge",
      "sha256": "8b2ce8badef9b774abf90021b48416a1b6d68056d977405994a86a49f1620977"
    },
    {
      "path": "contracts/openapi/challenge-v1.yaml",
      "operation": "listJoinableChallenges",
      "sha256": "8b2ce8badef9b774abf90021b48416a1b6d68056d977405994a86a49f1620977"
    },
    {
      "path": "contracts/openapi/challenge-v1.yaml",
      "operation": "joinChallenge",
      "sha256": "8b2ce8badef9b774abf90021b48416a1b6d68056d977405994a86a49f1620977"
    },
    {
      "path": "contracts/openapi/challenge-v1.yaml",
      "operation": "getChallengeCreationOperation",
      "sha256": "8b2ce8badef9b774abf90021b48416a1b6d68056d977405994a86a49f1620977"
    },
    {
      "path": "contracts/proto/identity-session-v1.proto",
      "operation": "CheckSession",
      "sha256": "84f410707891b5fc829ecf30bb0926f49d50040e18de63541b6069bff29af92a"
    },
    {
      "path": "contracts/proto/coins-challenge-reservations-v1.proto",
      "operation": "ReserveCoinsForParticipation",
      "sha256": "165e249d0725ea9067141d7a2e3d474f0d9bb9f92ab4d58ca43e14937fb22a0d"
    },
    {
      "path": "contracts/proto/coins-challenge-reservations-v1.proto",
      "operation": "ReleaseReservedCoins",
      "sha256": "165e249d0725ea9067141d7a2e3d474f0d9bb9f92ab4d58ca43e14937fb22a0d"
    }
  ],
  "maven_module": ".",
  "commit_paths": ["services/challenge-service/src/", "services/gateway-service/src/"]
}
```

- [x] T006. Сопоставить каждый критерий готовности `spec.md` с фактическим результатом локальной проверки. Отдельно указать результат проверки совместимости, пропущенные сценарии и их последствия. Передать отчёт владельцу для приёмки.
```takt-handoff
{
  "status": "completed",
  "depends_on": [
    "T005"
  ],
  "contracts": [],
  "no_api_reason": "Задача сопоставляет результаты локальной приёмки с критериями спецификации.",
  "report_only": true
}
```

## Расширение после приёмки T001–T006

- [ ] T007. Добавить в Gateway и Challenge `GET /api/v1/challenges/{challengeId}` для подробной карточки перед вступлением. Зафиксировать контракт и реализовать один ответ с описанием, ставкой, расписанием, всеми упражнениями по дням и полным списком вступивших с публичными именами и отметкой организатора. Проверить через Gateway до вступления на группе из 25 участников без дополнительных клиентских запросов. [Требования к ответу](spec.md#api-и-контракты--расширение-t007) · [Макет](challenge-join-mobile.html). Реализация Flutter следует после приёмки T007.

```takt-handoff
{
  "status": "draft",
  "depends_on": ["T006"],
  "contracts": []
}
```

## Связанные Pull Request

| Задача | Ветка | Pull Request | Статус |
|---|---|---|---|
| 024 — доступные публичные челленджи и вступление | `53-challenge-drafts-spec` | Ссылка не предоставлена | T001–T006 приняты; T007 в проектировании |
