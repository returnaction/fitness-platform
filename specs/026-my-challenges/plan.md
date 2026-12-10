# План реализации: мои челленджи

> **Спецификация:** [026](spec.md)
>
> **Статус:** implemented
>
> **Связанные документы system-design:** [Challenge API](../../system-design/services/challenge/39-challenge-api.md), [модель Challenge](../../system-design/services/challenge/38-challenge-data-model.md).

## Краткое решение

Добавить в Challenge одно персональное чтение и открыть его через Gateway. На вкладке Challenges добавить My challenges рядом с Find. Для обоих разделов использовать один экран карточки и существующий запрос по UUID.

## Затрагиваемые границы

| Область | Изменение | Владелец |
| --- | --- | --- |
| Challenge | Выборка и HTTP-ответ по подтверждённому участию вызывающего | Challenge Service |
| Gateway | Точный авторизованный GET /api/v1/challenges/me и проверка query-параметров | Gateway |
| Flutter | Переключатель, личная выдача с пагинацией и открытие карточки в режиме участника | apps/mobile |

## Данные и миграции

В одной операции чтения выбрать [challenges](../../services/challenge-service/src/main/resources/db/changelog/changes/001-create-challenges.sql) с подходящей записью текущего игрока в [challenge_participants](../../services/challenge-service/src/main/resources/db/changelog/changes/004-challenge-participants.sql). Обе таблицы принадлежат Challenge. Проверку участия отделить от подсчёта полного состава. Иначе при фильтрации по пользователю заполненная дуэль может получить joined = 1. isCreator вычисляется по creator_user_id.

Применить фильтры перед пагинацией. Выбрать limit + 1 в порядке ID с исключительной нижней границей. Для списка достаточно локального чтения. Схема БД и жизненный цикл записей сохраняются.

Из собственной строки challenge_participants вернуть participationStatus. Запись ELIMINATED участвует в выборке и подсчёте состава. Условие по статусу самого челленджа исключает FINISHED для всех игроков.

## Контракты и взаимодействия

| Вызов Flutter через Gateway | Изменение | Совместимость |
| --- | --- | --- |
| GET /api/v1/challenges/me | Новый маршрут. Поля, авторизация, примеры и ответы приведены в [контракте 026](spec.md#api-и-контракты). | Добавление в OpenAPI Challenge и Gateway. |
| GET /api/v1/challenges/{challengeId} | Карточка участника использует действующую операцию. | Формат полного ответа сохраняется для обоих разделов. |

В [каталоге Gateway](../../services/gateway-service/src/main/java/io/github/returnaction/fitness/gateway/routing/GatewayRouteCatalog.java) зарегистрировать точный GET /api/v1/challenges/me с доступом `AUTHENTICATED` перед маршрутом карточки по UUID. В [RouteValidationFilter](../../services/gateway-service/src/main/java/io/github/returnaction/fitness/gateway/routing/RouteValidationFilter.java) распространить проверку одиночных параметров limit и cursor на оба списка. Литерал me ведёт в личный список, UUID — в карточку.

## Надёжность и безопасность

В Challenge действующее [правило authenticated()](../../services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/shared/security/SecurityConfiguration.java) для GET /api/v1/challenges/me указано перед правилом карточки по UUID. [ChallengeAuthenticationFilter](../../services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/shared/security/ChallengeAuthenticationFilter.java) уже обрабатывает этот путь. Контроллер использует готовый principal. Проверить маршрут с действительной сессией и без токена через штатную цепочку фильтров.

- Применять существующую проверку сессии для каждого GET. При смене аккаунта очистить данные экрана и игнорировать поздние ответы предыдущей сессии.
- Использовать состояние пагинации отдельно для каждого раздела. При обновлении исключить запоздавшие результаты предыдущей загрузки. Временный сбой допускает повтор того же GET.
- В [существующую карточку](../../apps/mobile/lib/features/challenges/challenge_detail_screen.dart) передать participationStatus из строки личного списка. При ELIMINATED показать You were eliminated, для продолжающего играть участника — You participate. Программу и состав читать обычным GET по UUID. Если группа перешла в недоступное состояние между чтениями, выполнить сценарий возврата из спецификации.

## Проверка

- На PostgreSQL проверить фильтры по игроку и статусам, автора, полный состав, истёкший срок набора, две страницы и пустой ответ.
- На Gateway проверить /me рядом с путём UUID, авторизацию, повторные параметры и передачу курсора. Для Flutter проверить открытие списка и карточки, ошибки с повтором, состояние при возврате и смену аккаунта.
- Через работающий Gateway автор создаёт дуэль, второй игрок вступает. Оба видят дуэль в My challenges, третий её там не видит. После входа на чистой установке участник открывает ту же карточку. Зафиксировать результаты в задачах.

## Риски и решения

| Риск | Решение |
| --- | --- |
| Повторное использование фильтра поиска скроет полную дуэль | Отдельная серверная выборка для личного списка. |
| Телефон покажет участнику действие Join либо скроет создание при пустой выдаче | Проверить обе точки входа в карточку, доступность действий редактора и восстановление операций 025. |
