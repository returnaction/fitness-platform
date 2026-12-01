# Задачи: доступные публичные челленджи и вступление

> **Спецификация:** [024 — Доступные публичные челленджи и вступление](spec.md)  
> **План:** [План реализации](plan.md)  
> **Статус:** draft

Анна отправила запрос до 18:00 и получила ответ после закрытия набора. Приёмка должна показать, когда Challenge проверил место под блокировкой и что произошло со ставкой.

Все задачи открыты. **Проверка совместимости уже записанных Challenge OpenAPI 1.1.0, Gateway OpenAPI 1.3.0 и индекса контрактов остаётся открытой.** `pending` означает, что задача ожидает передачи, а `sha256: null` — что отпечаток проверенного контракта ещё не зафиксирован. [Правила передачи задачи по ID](../023-takt-orchestration/plan.md#передача-задачи-по-id)

## Подготовка

- [ ] T001. Проверить записанные контракты Challenge и Gateway: ссылки, методы и пути, совместимость примеров со схемами и прежние ответы публикации 021. Зафиксировать результаты и SHA-256 проверенных контрактов.
```takt-handoff
{
  "status": "pending",
  "depends_on": [],
  "contracts": [
    {"path": "contracts/openapi/challenge-v1.yaml", "operation": "listJoinableChallenges", "sha256": null},
    {"path": "contracts/openapi/challenge-v1.yaml", "operation": "joinChallenge", "sha256": null},
    {"path": "contracts/openapi/challenge-v1.yaml", "operation": "getChallengeCreationOperation", "sha256": null},
    {"path": "contracts/openapi/challenge-v1.yaml", "operation": "createChallenge", "sha256": null}
  ]
}
```

## Реализация

- [ ] T002. Подготовить changeset Liquibase для таблицы [`challenge_join_operations`](../../system-design/services/challenge/38-challenge-data-model.md#таблицы-challenge) в базе Challenge с учётом требований 024 к хранению попыток вступления, идентификаторов резерва и возврата, окончательного исхода. На базе с данными 021 проверить уникальность ключа игрока, ограничение в одну незавершённую попытку на пару «игрок — челлендж», однозначное чтение операции по ID и сохранность участия автора.
```takt-handoff
{
  "status": "pending",
  "depends_on": ["T001"],
  "contracts": [],
  "no_api_reason": "Задача меняет внутреннюю схему Challenge и проверяет миграцию на изолированной базе."
}
```

- [ ] T003. Реализовать защищённый `GET /api/v1/challenges` через Gateway. До пагинации выбрать публичные группы со статусом `OPEN`, свободным местом и без участия текущего игрока. Учесть автора и места, по которым решение ещё обрабатывается. Для `AT_SCHEDULE` применять строгое условие `now < scheduledAt`. Проверить продолжение по курсору, пустую страницу, полную группу, группу без верхнего предела и исчезновение группы из выдачи ровно в срок.
```takt-handoff
{
  "status": "pending",
  "depends_on": ["T001", "T002"],
  "contracts": [
    {"path": "contracts/openapi/challenge-v1.yaml", "operation": "listJoinableChallenges", "sha256": null},
    {"path": "contracts/proto/identity-session-v1.proto", "operation": "CheckSession", "sha256": null}
  ]
}
```

- [ ] T004. Реализовать `POST /api/v1/challenges/{challengeId}/joins` через Gateway, чтение своей операции и восстановление после сбоя. Проверить условия вступления и сохранить попытку перед резервированием в Coins. После резерва получить блокировку и проверить место и текущее время. При успешной проверке одной транзакцией сохранить участника и успех операции. При пропуске срока или утрате места вернуть резерв этой попытки и завершить отказ после `RELEASED`. Проверить повтор исходного ключа, конфликт ключей, одновременные попытки и потерю каждого ответа.
```takt-handoff
{
  "status": "pending",
  "depends_on": ["T001", "T002"],
  "contracts": [
    {"path": "contracts/openapi/challenge-v1.yaml", "operation": "joinChallenge", "sha256": null},
    {"path": "contracts/openapi/challenge-v1.yaml", "operation": "getChallengeCreationOperation", "sha256": null},
    {"path": "contracts/proto/identity-session-v1.proto", "operation": "CheckSession", "sha256": null},
    {"path": "contracts/proto/coins-challenge-reservations-v1.proto", "operation": "ReserveCoinsForParticipation", "sha256": null},
    {"path": "contracts/proto/coins-challenge-reservations-v1.proto", "operation": "ReleaseReservedCoins", "sha256": null}
  ]
}
```

## Проверка и выпуск

- [ ] T005. Выполнить `.\mvnw.cmd verify` и локальную приёмку через Gateway по матрице плана. В гонке за последнее место при исходных 30 монетах и ставке 10 проверить одного нового участника, 20 доступных и 10 зарезервированных монет у победителя, 30 доступных и нулевой резерв попытки у проигравшего. Воспроизвести наступление срока при ожидании блокировки и успешную запись после срока при проверке до срока, поздний HTTP-ответ, потерю межсервисных ответов и перезапуск. Проверить доступ к чужой операции и регрессию публикации 021. Сохранить команды, фактические ответы, число вызовов, время проверки под блокировкой, состав, балансы и проводки.
```takt-handoff
{
  "status": "pending",
  "depends_on": ["T003", "T004"],
  "contracts": [
    {"path": "contracts/openapi/challenge-v1.yaml", "operation": "createChallenge", "sha256": null},
    {"path": "contracts/openapi/challenge-v1.yaml", "operation": "listJoinableChallenges", "sha256": null},
    {"path": "contracts/openapi/challenge-v1.yaml", "operation": "joinChallenge", "sha256": null},
    {"path": "contracts/openapi/challenge-v1.yaml", "operation": "getChallengeCreationOperation", "sha256": null},
    {"path": "contracts/proto/identity-session-v1.proto", "operation": "CheckSession", "sha256": null},
    {"path": "contracts/proto/coins-challenge-reservations-v1.proto", "operation": "ReserveCoinsForParticipation", "sha256": null},
    {"path": "contracts/proto/coins-challenge-reservations-v1.proto", "operation": "ReleaseReservedCoins", "sha256": null}
  ]
}
```

- [ ] T006. Сопоставить каждый критерий готовности `spec.md` с фактическим результатом локальной проверки. Отдельно указать результат проверки совместимости, пропущенные сценарии и их последствия. Передать отчёт владельцу для приёмки.
```takt-handoff
{
  "status": "pending",
  "depends_on": ["T005"],
  "contracts": [],
  "no_api_reason": "Задача сопоставляет результаты локальной приёмки с критериями спецификации."
}
```

## Связанные Pull Request

| Задача | Ветка | Pull Request | Статус |
|---|---|---|---|
| 024 — доступные публичные челленджи и вступление | `53-challenge-drafts-spec` | Ссылка не предоставлена | Черновики на приёмке владельца |
