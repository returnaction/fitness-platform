# Challenge

Через Gateway доступны публикация, поиск, текущие участия игрока, просмотр карточки и вступление. Challenge хранит программу, состав и попытки денежных операций. Получение профилей выполняется через Accounts, резерв и возврат ставки — через Coins. [Мои челленджи (026)](../../../specs/026-my-challenges/spec.md) · [Запуск и API сервиса](../../../services/challenge-service/README.md) · [Модель данных](38-challenge-data-model.md)

Для разработки клиента используйте [Gateway OpenAPI](../../../contracts/openapi/gateway-v1.yaml). Приёмка списка и вступления завершена в T001–T006. Сквозная проверка карточки T007 выполнена локально, диагностика вызова Accounts отложена. [Проверки 024](../../../specs/024-challenge-discovery-and-join/verification.md) · [Оставшаяся работа](../../../specs/024-challenge-discovery-and-join/tasks.md#критерии-приёмки-t007)

Документы и схемы в этой папке:

- [Вступление в challenge и резервирование ставки (draw.io)](08-future-challenge-join.drawio)
- [Состояния challenge и участника (draw.io)](10-challenge-states.drawio)
- [Вступление: черновик взаимодействия Challenge и Coins](20-join-service-contract-draft.md)
- [Отмена challenge и возврат ставок: учебный черновик](21-challenge-cancellation-draft.md)
- [Challenge: проект модели данных](38-challenge-data-model.md)
- [Challenge: проект HTTP API](39-challenge-api.md)
- [Challenge: расписание, публикация и приватный доступ — проект v1](60-challenge-schedule-and-access.md)
- [Challenge: запуск, переносы и сроки — проект обработчика v1](61-challenge-lifecycle-scheduler.md)

Общие межсервисные контракты находятся в [разделе взаимодействий](../../interactions/README.md), а статус — в [карте готовности](../../overview/37-service-contracts-worklist.md).

[К началу System Design](../../README.md).
