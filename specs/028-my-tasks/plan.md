# План реализации: Мои задания

> **Спецификация:** [028 — Мои задания](spec.md)  
> **Статус:** implemented\
> **Связанные документы system-design:** [расписание](../../system-design/services/challenge/60-challenge-schedule-and-access.md), [модель Challenge](../../system-design/services/challenge/38-challenge-data-model.md), [граница видеозаписи](../../system-design/interactions/41-challenge-video-authorization.md)

## Краткое решение

На основе расписания из 027 добавить личное чтение всех текущих заданий и третью вкладку раздела Challenges. Выбрать участника и день на сервере. Использовать сохранённые снимки заданий. Flutter показывает подробности из того же ответа.

### Flutter и навигация

В [разделе Challenges](../../apps/mobile/lib/features/challenges/challenges_screen.dart) оставить существующую прокрутку и выбор вкладки. [ChallengeList](../../apps/mobile/lib/features/challenges/challenge_list.dart) обслуживает только Find и My Challenges с их пагинацией. Для My Tasks добавить отдельный список в ту же прокрутку. [Код T004](tasks.md#t004-вкладка-my-tasks) и [код T005](tasks.md#t005-подробности-задания) приведены по файлам.

| Компонент | Ответственность |
| --- | --- |
| `ChallengeRepository.getMyTasks()` | Штатный авторизованный GET через Gateway. Без предварительного чтения My Challenges или карточек. |
| `MyTasksResponse` | Разобрать группы и задания в исходном порядке. Формат цели общий с карточкой. |
| `MyTasksController` | Одно состояние на вкладку текущей сессии. Успех целиком заменяет выдачу. Учитывать только последний запрос той же сессии. |
| `MyTasksList` и `MyTaskScreen` | Читают один контроллер. Подробности находят задание по `taskId` после каждого обновления. Ранее известный срок нужен для сообщения об исчезнувшем задании. |
| `ChallengeDetailScreen` | По Full program загрузить карточку по `challengeId` в режиме просмотра. Сохранить прежнее поведение входов из Find и My Challenges, включая изменения 027. |

**Обновление.** При входе на вкладку, жесте вниз, нажатии обновления, повторе после ошибки и возвращении из фона вызывать один метод. Один раз ставить таймер на ближайший `deadlineAt` относительно `serverTime`. Это повод перечитать данные. Только сервер выбирает открытый день. Пустая выдача не ставит таймер, доступен жест вниз даже без строк. Без push и периодического опроса.

При переходе к подробностям или программе вкладка остаётся в стеке. Таймер продолжает работать. При уходе с вкладки, смене сессии и уничтожении экрана отменять таймер и отбрасывать поздние ответы. При уходе в фон приостановить обновление. Использовать имеющийся сброс навигации при выходе из аккаунта. Личную выдачу не хранить на диске.

**Граница 028.** Обработчик Start task показывает только локальное сообщение «Начать выполнение пока нельзя». Без клиента запуска, нового маршрута, камеры и записи попытки.

### Путь запроса в challenge-service

В примере Бори один вызов проходит от вкладки My Tasks через Gateway до контроллера и репозитория. При обратном проходе Spring сериализует один `MyTasksResponse` в JSON. Вкладка получает две группы и три задания. На экране упражнения Flutter использует уже полученную инструкцию.

Все пути Java в таблице указаны от `services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/`.

| Файл | Действие при реализации 028 |
| --- | --- |
| `discovery/controller/ChallengeDiscoveryController.java` | Добавить обработчик `/me/tasks`. Получить UUID игрока через `@AuthenticationPrincipal` и передать его в `MyTasksService.getMyTasks(playerId)`. |
| `discovery/service/MyTasksService.java` | Внедрить [существующий бин Clock](../../services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/ChallengeServiceApplication.java). В `getMyTasks` один раз получить `now = clock.instant()`, прочитать задания, вызвать `groupByChallenge` и вернуть `MyTasksResponse(now, challenges)`. |
| `discovery/repository/MyTasksRepository.java` | Один метод `findCurrentTasks(playerId, now)` возвращает `List<MyTaskRow>`. JPQL выбирает поля с псевдонимами для геттеров интерфейса, без выражения `select new`. |
| `discovery/repository/projection/MyTaskRow.java` | Шесть полей одной строки запроса — `challengeId`, `challengeTitle`, `dayNumber`, `opensAt`, `deadlineAt`, `task`. Поле `task` содержит `ChallengeTaskEntity`. Внешнее имя названия турнира в JSON — `title`. |
| `discovery/service/PublishedTaskReader.java` и `discovery/dto/PublishedTask.java` | Общий `PublishedTaskReader.read(task)` восстанавливает задание по двум JSON-снимкам. Его используют `MyTasksService` и `ChallengeQueryService` для карточки. Поля публичного ответа сохраняются. |
| `discovery/dto/MyTasksResponse.java` | Вернуть `serverTime` и группы `items`. Вложенные типы — `ChallengeTasks` и `CurrentDay`. [Поля ответа](spec.md#api-и-контракты). |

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
2. Соединить дни и задания через `join challenge.days programDay` и `join programDay.tasks task`. Отобрать задания по сохранённому интервалу `programDay.opensAt <= :now and :now < programDay.deadlineAt`. Одна строка соответствует одному заданию. Порядок выборки — срок, UUID турнира, позиция задания.
   PostgreSQL хранит границы с точностью до микросекунды. Репозиторий отбрасывает субмикросекундный остаток перед привязкой JDBC. Это сохраняет сравнение с исходным Instant, включая момент за 100 нс до срока. В ответе остаётся полная точность часов.
3. `groupByChallenge` собирает строки по UUID турнира в `LinkedHashMap`, сохраняя порядок из запроса. `toChallengeTasks` берёт общие поля дня из первой строки группы и преобразует все её задания через `PublishedTaskReader`. При пустой выборке возвращается `items: []`.

**Граница ответственности.** При старте 027 записывает последовательные интервалы. Конец каждого дня совпадает с началом следующего. Это условие проверяется при записи расписания и в приёмке 027. В 028 достаточно проверки принадлежности текущего момента интервалу в JPQL. При нарушении условия об одном открытом дне группировка по `challengeId` может объединить задания разных дней.

**Чтение снимков.** Публикация сохраняет [оба JSON](../../services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/publication/service/PublicationTransactionService.java). Для совместимости с [карточкой](../../services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/discovery/service/ChallengeQueryService.java) Jackson читает сведения об упражнении из `exercise_snapshot`, а итоговую цель целиком из `target_snapshot`. Обе копии цели при публикации получены из одного `TaskSnapshot`. Проверяем соответствие опубликованной программе отдельно для каждого `taskId`.

## Контракты и взаимодействия

| Направление | Тип | Изменение | Совместимость |
| --- | --- | --- | --- |
| Flutter → Gateway → Challenge | HTTP GET | [Новая операция, поля и ошибки](spec.md#api-и-контракты) | Дополнение v1. Прежние клиенты используют прежние операции. |
| Flutter → Gateway → Challenge при открытии всей программы | HTTP GET | Действующая карточка по challengeId | Без изменений. |

В `challenge-v1.yaml` вынести существующую схему элемента `days[].tasks[]` карточки в `components/schemas/PublishedTask`. Оба ответа ссылаются на неё через `$ref`. Ограничение `minItems: 1` задаётся у массива заданий My Tasks. Схема `Task` для запроса публикации остаётся отдельной.

При реализации расширить [Challenge OpenAPI](../../contracts/openapi/challenge-v1.yaml), [Gateway OpenAPI](../../contracts/openapi/gateway-v1.yaml) и [каталог маршрутов](../../services/gateway-service/src/main/java/io/github/returnaction/fitness/gateway/routing/GatewayRouteCatalog.java). В каталоге зарегистрировать `GET /api/v1/challenges/me/tasks` с `UpstreamId.CHALLENGE` и `AUTHENTICATED`, добавить путь в `x-gateway-policy.protected-paths`. В [SecurityConfiguration Challenge](../../services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/shared/security/SecurityConfiguration.java) добавить точный GET с `.authenticated()` до `anyRequest().denyAll()`. Существующие исключения Gateway для параметров двух постраничных списков не распространять на My Tasks. Для выдачи заданий не нужны обращения к Accounts, Catalog, Coins или Video Proof, новые gRPC и события.

## Надёжность и безопасность

Проверять токен и сессию штатным путём. Для выборки использовать UUID авторизованного пользователя. Игнорировать старые ответы при смене аккаунта. При недоступной БД возвращать ошибку, а не успешный пустой массив. Для диагностики использовать request ID, стандартные статусы и длительность GET. Не писать в логи токены и полные ответы, не использовать ID игроков как метки метрик.

## Проверка

В [серверных проверках](tasks.md#проверки-сервера-и-контракта) использовать PostgreSQL через Testcontainers, штатную публикацию и переходы 027. Проверить границы управляемым `Clock`, включая задержку старта, реальные цели и инструкции, число запросов и доступ через Gateway. Отказ чтения воспроизвести на тестовом соединении с БД. Сверить общую схему задания с прежней карточкой.

Для [проверок Flutter](tasks.md#проверки-flutter) воспроизвести события экрана и порядок доставки допустимых ответов. На телефоне пройти путь игрока по [макету](my-tasks.html). Данные и тестовые примеры описаны в задачах. Если переход 027 ещё недоступен, явно указать, какие проверки остаются заблокированы.

## Риски и решения

| Риск | Что проверить |
| --- | --- |
| Запросы около срока попали на разные поды | Каждый GET использует часы своего узла. При рассинхронизации разные поды могут сменить день в разные моменты. При эксплуатации учитывать синхронизацию часов узлов. |
| Игрок участвует во многих турнирах | До выпуска измерить размер ответа и время запроса. Запрещено молча обрезать данные по лимиту личного списка. Если понадобится разбиение на страницы, согласовать изменение контракта. |
| Прошёл срок между чтением и открытием задания | Обновлять выдачу и проверять наличие выбранного taskId. Дальнейшая операция запуска должна заново проверить право в своей спецификации. |
| Пользователь сравнивает макет и приложение | Макет демонстрирует новые состояния на вымышленных данных. Сохранить стиль Flutter, вход в полную карточку и существующую навигацию. |
