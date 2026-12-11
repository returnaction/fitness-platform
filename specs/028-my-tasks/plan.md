# План реализации: Мои задания

> **Спецификация:** [028 — Мои задания](spec.md)  
> **Статус:** approved  
> **Связанные документы system-design:** [расписание](../../system-design/services/challenge/60-challenge-schedule-and-access.md), [модель Challenge](../../system-design/services/challenge/38-challenge-data-model.md), [граница видеозаписи](../../system-design/interactions/41-challenge-video-authorization.md)

## Краткое решение

После появления расписания из 027 добавить личное чтение всех текущих заданий и третью вкладку раздела Challenges. Выбрать участника и день на сервере. Использовать сохранённые снимки заданий. Flutter показывает подробности из того же ответа.

В [разделе Challenges](../../apps/mobile/lib/features/challenges/challenges_screen.dart) явно выбрать содержимое по вкладке. Для Find и My Challenges сохранить существующий [ChallengeList](../../apps/mobile/lib/features/challenges/challenge_list.dart). Для My Tasks использовать собственную модель ответа и отдельный список заданий. Не передавать третью вкладку в развилку `listMine()` / `listAvailable()`. Успешный GET заменяет группы и задания целиком, без накопления страниц.

## Затрагиваемые границы

| Область | Изменение | Владелец |
| --- | --- | --- |
| Challenge | Читает участия, активные турниры, дни и задания | Challenge |
| Gateway | Маршрут GET с проверкой сессии и разрешённых параметров | Gateway |
| Flutter | Вкладка, группировка, инструкция и навигация | Мобильное приложение |
| 027 | Поставляет рассчитанные сроки дней и состояния участников | [Старт](../027-automatic-challenge-start/spec.md) |

## Данные и миграции

| Таблица Challenge | Использование в чтении |
| --- | --- |
| [challenges](../../services/challenge-service/src/main/resources/db/changelog/changes/001-create-challenges.sql) | Название и ACTIVE |
| [challenge_days](../../services/challenge-service/src/main/resources/db/changelog/changes/002-create-challenge-days.sql) | Порядок, начало и срок каждого дня |
| [challenge_tasks](../../services/challenge-service/src/main/resources/db/changelog/changes/003-create-challenge-tasks.sql) | ID задания, порядок, снимки инструкции и цели |
| [challenge_participants](../../services/challenge-service/src/main/resources/db/changelog/changes/004-challenge-participants.sql) | Отбор по игроку, турниру и статусу участия |

Миграций и записей в БД нет. Получить единый согласованный снимок и время БД. Начать выборку с участий вызывающего, группировать по UUID, исключить отдельный запрос за каждым турниром или заданием. Полный состав не загружать.

## Контракты и взаимодействия

| Направление | Тип | Изменение | Совместимость |
| --- | --- | --- | --- |
| Flutter → Gateway → Challenge | HTTP GET | [Новая операция, поля и ошибки](spec.md#api-и-контракты) | Дополнение v1. Прежние клиенты используют прежние операции. |
| Flutter → Gateway → Challenge при открытии всей программы | HTTP GET | Действующая карточка по challengeId | Без изменений. |

При реализации расширить [Challenge OpenAPI](../../contracts/openapi/challenge-v1.yaml), [Gateway OpenAPI](../../contracts/openapi/gateway-v1.yaml) и [каталог маршрутов](../../services/gateway-service/src/main/java/io/github/returnaction/fitness/gateway/routing/GatewayRouteCatalog.java). В каталоге зарегистрировать `GET /api/v1/challenges/me/tasks` с `UpstreamId.CHALLENGE` и `AUTHENTICATED`, добавить путь в `x-gateway-policy.protected-paths`. В [SecurityConfiguration Challenge](../../services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/shared/security/SecurityConfiguration.java) добавить точный GET с `.authenticated()` до `anyRequest().denyAll()`. Существующие исключения Gateway для параметров двух постраничных списков не распространять на My Tasks. Для выдачи заданий не нужны обращения к Accounts, Catalog, Coins или Video Proof, новые gRPC и события.

## Надёжность и безопасность

Проверять токен и сессию штатным путём. Для выборки использовать UUID авторизованного пользователя. Игнорировать старые ответы при смене аккаунта. При недоступной БД возвращать ошибку, а не успешный пустой массив. Для диагностики использовать request ID, стандартные статусы и длительность GET. Не писать в логи токены и полные ответы, не использовать ID игроков как метки метрик.

## Проверка

Сервисные тесты проверяют выбор открытого интервала и допустимые состояния. Интеграционный тест с PostgreSQL проверяет состав ответа на двух игроков и двух турнирах. Через Gateway проверить маршрутизацию, авторизацию, пустой ответ и ошибки. Во Flutter проверить смену вкладки, одинаковые названия с разными целями, кнопку, возврат, устаревшие данные и обновление. Сверить путь игрока вручную с [макетом](my-tasks.html).

## Риски и решения

| Риск | Что проверить |
| --- | --- |
| Игрок участвует во многих турнирах | До выпуска измерить размер ответа и время запроса. Запрещено молча обрезать данные по лимиту личного списка. Если понадобится разбиение на страницы, согласовать изменение контракта. |
| Прошёл срок между чтением и открытием задания | Обновлять выдачу и проверять наличие выбранного taskId. Дальнейшая операция запуска должна заново проверить право в своей спецификации. |
| Пользователь сравнивает макет и приложение | Макет демонстрирует новые состояния на вымышленных данных. Сохранить стиль Flutter, вход в полную карточку и существующую навигацию. |
