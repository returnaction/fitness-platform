# План реализации: Мои задания

> **Спецификация:** [028 — Мои задания](spec.md)  
> **Статус:** approved  
> **Связанные документы system-design:** [расписание](../../system-design/services/challenge/60-challenge-schedule-and-access.md), [модель Challenge](../../system-design/services/challenge/38-challenge-data-model.md), [граница видеозаписи](../../system-design/interactions/41-challenge-video-authorization.md)

## Краткое решение

После появления расписания из 027 добавить личное чтение всех текущих заданий и третью вкладку раздела Challenges. Выбрать участника и день на сервере. Использовать сохранённые снимки заданий. Flutter показывает подробности из того же ответа.

В [разделе Challenges](../../apps/mobile/lib/features/challenges/challenges_screen.dart) явно выбрать содержимое по вкладке. Для Find и My Challenges сохранить существующий [ChallengeList](../../apps/mobile/lib/features/challenges/challenge_list.dart). Для My Tasks использовать собственную модель ответа и отдельный список заданий. Не передавать третью вкладку в развилку `listMine()` / `listAvailable()`. Успешный GET заменяет группы и задания целиком, без накопления страниц. Жест «потянуть вниз» вызывает тот же GET и на пустой вкладке. Для Flutter подойдёт `RefreshIndicator` над прокручиваемым содержимым с `AlwaysScrollableScrollPhysics`, включая пустое состояние. Пока игрок остаётся на пустом экране, новый старт сам по себе не запускает чтение. Push и периодического опроса для этого нет. Обновление у известного срока показанного задания и при возврате из фона сохраняется.

В 028 обработчик `Start task` только показывает локальную подсказку «Начать выполнение пока нельзя». Клиент запуска, маршрут сервера, камера и запись попытки в этот этап не входят.

### Путь запроса в challenge-service

В примере Бори один вызов проходит от вкладки My Tasks через Gateway до контроллера и репозитория. При обратном проходе Spring сериализует один `MyTasksResponse` в JSON. Вкладка получает две группы и три задания. На экране упражнения Flutter использует уже полученную инструкцию.

Все пути Java в таблице указаны от `services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/`.

| Файл | Действие при реализации 028 |
| --- | --- |
| `discovery/controller/ChallengeDiscoveryController.java` | Добавить обработчик `/me/tasks`. Получить UUID игрока через `@AuthenticationPrincipal` и передать его в `MyTasksService.getMyTasks(playerId)`. |
| `discovery/service/MyTasksService.java` | Внедрить [существующий бин Clock](../../services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/ChallengeServiceApplication.java). Один раз получить `serverTime = clock.instant()`, вызвать репозиторий и сгруппировать строки по `challengeId`. Выбор открытого дня, проверка границ и сборка групп остаются в методах сервиса. Отдельный класс `ChallengeSchedule` не вводится. |
| `discovery/repository/MyTasksRepository.java` | Один метод `findMyTasks(playerId, serverTime)` возвращает `List<MyTaskRow>`. JPQL выбирает поля с псевдонимами для геттеров интерфейса, без выражения `select new`. |
| `discovery/repository/projection/MyTaskRow.java` | Интерфейс-проекция для результата запроса. Поля группы — `challengeId`, `title`, `startedAt`, `durationDays`. Поля дня — `dayId`, `dayNumber`, `opensAt`, `deadlineAt`. Поле `task` содержит выбранную `ChallengeTaskEntity` или `null`. Проекция остаётся внутри сервиса. |
| `discovery/mapper/PublishedTaskMapper.java` и `discovery/dto/PublishedTask.java` | Преобразовать снимки упражнения и цели в один формат опубликованного задания. Существующие `discovery/service/ChallengeQueryService.java` и `discovery/dto/ChallengeDetail.java` используют тот же формат без изменения JSON публичной карточки. |
| `discovery/dto/MyTasksResponse.java` | Вернуть `serverTime` и группы `items`. Вложенные типы — `ChallengeTasks`, `CurrentDay`, `ScheduleStatus`. [Поля ответа](spec.md#api-и-контракты). |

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

Миграций и записей в БД нет. Для всего ответа нужен один SELECT в `@Transactional(readOnly = true)` со штатным уровнем изоляции PostgreSQL `READ COMMITTED`. Один оператор видит согласованное состояние участвующих строк. Явный `REPEATABLE_READ`, метод `databaseTime()` и отдельное SQL-чтение часов для этого GET не нужны.

1. Начать с участия вызывающего игрока. Оставить турниры `ACTIVE` с участием `ACTIVE` или `AWAITING_DECISION`. Полный состав не загружать.
2. Присоединить дни через `left join c.days d`. Присоединить упражнения через `left join d.tasks t on d.opensAt <= :serverTime and d.deadlineAt > :serverTime`. Условие в `ON` сохраняет группу без дат и открытый день без упражнений. Для будущих дней читаются даты, тексты заданий не загружаются. Возвращать упражнения в порядке `position`. Сборка DTO не должна вызывать дополнительные SELECT.
3. В сервисе сверить сохранённые границы открытого дня с `startedAt` и номером дня по 027. Открытый день без упражнений даёт `AVAILABLE` и пустой массив. Отсутствие нужных границ или пересечение двух открытых дней даёт `UNAVAILABLE` только у этого турнира. Корректно истёкший последний день исключает группу. Для каждой группы использовать тот же `serverTime`, что и в запросе.

## Контракты и взаимодействия

| Направление | Тип | Изменение | Совместимость |
| --- | --- | --- | --- |
| Flutter → Gateway → Challenge | HTTP GET | [Новая операция, поля и ошибки](spec.md#api-и-контракты) | Дополнение v1. Прежние клиенты используют прежние операции. |
| Flutter → Gateway → Challenge при открытии всей программы | HTTP GET | Действующая карточка по challengeId | Без изменений. |

При реализации расширить [Challenge OpenAPI](../../contracts/openapi/challenge-v1.yaml), [Gateway OpenAPI](../../contracts/openapi/gateway-v1.yaml) и [каталог маршрутов](../../services/gateway-service/src/main/java/io/github/returnaction/fitness/gateway/routing/GatewayRouteCatalog.java). В каталоге зарегистрировать `GET /api/v1/challenges/me/tasks` с `UpstreamId.CHALLENGE` и `AUTHENTICATED`, добавить путь в `x-gateway-policy.protected-paths`. В [SecurityConfiguration Challenge](../../services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/shared/security/SecurityConfiguration.java) добавить точный GET с `.authenticated()` до `anyRequest().denyAll()`. Существующие исключения Gateway для параметров двух постраничных списков не распространять на My Tasks. Для выдачи заданий не нужны обращения к Accounts, Catalog, Coins или Video Proof, новые gRPC и события.

## Надёжность и безопасность

Проверять токен и сессию штатным путём. Для выборки использовать UUID авторизованного пользователя. Игнорировать старые ответы при смене аккаунта. При недоступной БД возвращать ошибку, а не успешный пустой массив. Для диагностики использовать request ID, стандартные статусы и длительность GET. Не писать в логи токены и полные ответы, не использовать ID игроков как метки метрик.

## Проверка

С `Clock.fixed(...)` проверить выдачу непосредственно перед 19:05 и ровно в 19:05, включая значение `serverTime` в пустом ответе. На PostgreSQL проверить число SQL SELECT при сборке всего ответа и строки `left join` без задания. Интеграционный тест с PostgreSQL проверяет состав ответа на двух игроков и двух турнирах. Через Gateway проверить маршрутизацию, авторизацию, пустой ответ и ошибки. Во Flutter проверить смену вкладки, одинаковые названия с разными целями, кнопку, возврат, устаревшие данные и обновление. Сверить путь игрока вручную с [макетом](my-tasks.html).

## Риски и решения

| Риск | Что проверить |
| --- | --- |
| Запросы около срока попали на разные поды | Каждый GET использует часы своего узла. При рассинхронизации разные поды могут сменить день в разные моменты. При эксплуатации учитывать синхронизацию часов узлов. |
| Игрок участвует во многих турнирах | До выпуска измерить размер ответа и время запроса. Запрещено молча обрезать данные по лимиту личного списка. Если понадобится разбиение на страницы, согласовать изменение контракта. |
| Прошёл срок между чтением и открытием задания | Обновлять выдачу и проверять наличие выбранного taskId. Дальнейшая операция запуска должна заново проверить право в своей спецификации. |
| Пользователь сравнивает макет и приложение | Макет демонстрирует новые состояния на вымышленных данных. Сохранить стиль Flutter, вход в полную карточку и существующую навигацию. |
