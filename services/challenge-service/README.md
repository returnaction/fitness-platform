# Challenge Service

Challenge публикует публичные челленджи, показывает доступные игроку группы и их карточки, принимает заявки на вступление. После публикации автор занимает первое место в составе. Challenge хранит программу, участников и состояние попыток в PostgreSQL. Accounts отвечает за публичные профили, Coins — за резерв и возврат ставки.

## Локальный запуск

Из корня репозитория подготовьте файлы окружения и сертификаты по [инструкции локального запуска](../../LOCAL-SETUP.md). В локальной PostgreSQL сервису нужны база `fitness_challenge` и роль `fitness_challenge_app`. При старте Liquibase применяет changelog, а Hibernate сверяет схему. [Подготовка PostgreSQL](../../docs/database-setup.md#challenge-service)

В `services/challenge-service/.env` задайте параметры БД и Catalog, а также host, port, certificate, private-key, trust-certificate и deadline для трёх gRPC-клиентов (`CHALLENGE_ACCOUNTS_GRPC_*`, `CHALLENGE_COINS_GRPC_*` и `CHALLENGE_MODERATION_GRPC_*`). Клиенты загружают сертификаты при запуске. Для чтения профилей используется общий порт Accounts. Значение `CHALLENGE_ACCOUNTS_GRPC_PORT=9091` совпадает с `ACCOUNTS_GRPC_PORT` в локальных примерах. Для Gateway задайте `CHALLENGE_HTTP_BASE_URL=http://127.0.0.1:8083`. [Переменные Challenge](.env.example) · [Переменные Gateway](../gateway-service/.env.example)

Команды сборки и запуска выполняются из корня проекта в PowerShell.

```powershell
.\mvnw.cmd -pl services/challenge-service -am -DskipTests package
java -jar services/challenge-service/target/challenge-service-0.1.3.jar --spring.profiles.active=local
```

Проверьте состояние процесса командой `Invoke-RestMethod http://127.0.0.1:8083/actuator/health`. Для публикации запустите также Accounts, Coins, Identity, Exercise Catalog и Gateway. Каталог должен содержать выбранные варианты, а в кошельке автора должно хватать доступных монет. [Порядок запуска сервисов](../../LOCAL-SETUP.md)

## Проверка доступа к заданию

При обновлении окружения запустите `.\scripts\initialize-local-env.ps1` из корня проекта.
Для входящего gRPC [настройки CHALLENGE_GRPC_*](.env.example) задают адрес `127.0.0.1`,
порт `9093`, серверный сертификат `secrets/challenge-server.crt`, ключ
`secrets/challenge-server-pkcs8.key` и доверенный CA `secrets/ca.crt`.
Эти файлы нужны при старте. Исходящие клиенты продолжают использовать `challenge-client`.

[CheckTaskAccess](../../contracts/proto/challenge-task-access-v1.proto) доступен по mTLS
только Video Proof с URI SAN `spiffe://fitness.local/video-proof-service`.
По UUID игрока и задания Challenge одним запросом читает участие и расписание.
Отсутствующее и чужое задание дают одинаковый `NOT_FOUND`. Успешный ответ содержит
время решения и один из трёх [исходов](../../specs/029-task-camera/plan.md#чтение-для-подготовки).
Только при `ALLOWED` возвращаются турнир и срок. Допуск не резервируется.

На том же порту тому же клиенту доступен [BeginProofUpload](../../specs/029-task-camera/spec.md#контракт-beginproofupload).
При первом запуске новой версии Liquibase применит [008](src/main/resources/db/changelog/changes/008-create-challenge-proof-authorizations.sql).
Дополнительных переменных и сертификатов нет. Для проверки без изменения локальной БД
из корня запустите `.\mvnw.cmd -pl services/challenge-service -am "-Dtest=MutualTlsIntegrationTest" "-Dsurefire.failIfNoSpecifiedTests=false" test` с работающим Docker.

Video Proof передаёт `operation_id`, `submission_id`, `task_id` и `user_id`.
Challenge проверяет участие и дедлайн, сохраняет одно разрешение на задание участника
и возвращает `AUTHORIZED` после commit. Срок передачи равен дедлайну задания плюс час.
Если ответ потерян, нужно повторить все четыре ID. Даже после истечения срока
повтор вернёт исходное разрешение с прежним сроком и условиями публикации.
При отсутствии задания или участия ответом будет gRPC OK с `TASK_NOT_FOUND`.
[Остальные исходы](../../specs/029-task-camera/spec.md#результаты-и-восстановление-beginproofupload)
также не содержат разрешения. Вызов из рабочего процесса Video Proof относится к T013.

## Передача видео на проверку

В [032 T003](../../specs/032-video-review/tasks.md#реализация) при старте создаются состояния заданий всей программы. Разрешение на загрузку переводит задание в `UNDER_REVIEW`. Фоновая проверка по `CHALLENGE_TASK_DEADLINE_CRON` закрывает пропущенные задания и фиксирует выбытие. До её запуска пропуск предыдущего дня уже блокирует выдачу новых заданий. Поздняя сверка частей сама по себе не означает поражения.

На порту 9093 [DeliverBatch](../../contracts/proto/video-review-events-v1.proto) принимает факты загрузки от Video Proof и решения от Moderation. Challenge сверяет тип данных с идентичностью отправителя по mTLS до обработки пачки. Каждое событие подтверждается после фиксации Inbox. При конфликте запись с префиксом `quarantine:` содержит причину и отпечаток. Исходное событие ищите в Outbox отправителя по ID. При сбое или отсутствии разрешения отправитель повторяет доставку.

В LOCAL один экземпляр Challenge последовательно отправляет допуски и отзывы из `challenge_outbox` в Moderation на `localhost:9095`. На ожидание ответа отводится `CHALLENGE_MODERATION_GRPC_DEADLINE_SECONDS=1080`, включая анализ. При `RETRY` или потере ответа продолжается доставка следующих событий. После прохода отдельный планировщик ждёт `CHALLENGE_REVIEW_DELIVERY_FIXED_DELAY=5s` и повторяет неподтверждённые события с прежним ID. Для проверки задержек смотрите `created_at` строк с `published_at IS NULL`.

Challenge сверяет допуск под блокировкой участия и фиксирует решение вместе с состояниями задания и игрока. Повтор и отозванный допуск не меняют результат. Только отказ за технику даёт 24 часа от момента решения. Окончательный провал другого задания того же дня прекращает это право. Срок проверяется также по `CHALLENGE_TASK_DEADLINE_CRON`. [Правила решения и границы апелляций](../../specs/032-video-review/spec.md#решения-модератора-и-апелляция).

[CheckReviewAdmission](../../contracts/proto/challenge-review-admission-v1.proto) доступен Video Proof и Moderation с URI SAN `spiffe://fitness.local/moderation-service`. Неизвестный допуск даёт `UNAVAILABLE`, устаревшая версия — `INACTIVE`. Если другое задание просрочено и исход его загрузки ещё не виден, до уточнения состояния возвращается `UNAVAILABLE`. Право подтверждает только `ACTIVE` с запрошенной версией.

## API для приложения

Все запросы отправляются через локальный Gateway на `http://127.0.0.1:8088` с Bearer-токеном действующей сессии. [Gateway OpenAPI](../../contracts/openapi/gateway-v1.yaml) · [Схемы и примеры Challenge](../../contracts/openapi/challenge-v1.yaml)

| Запрос | Результат |
| --- | --- |
| `POST /api/v1/challenges` с UUID в `Idempotency-Key` | `201` с `challengeId`, `OPEN` и `JOINED` после публикации. Пока результат выясняется, `202` с `operationId` и `statusUrl`. |
| `GET /api/v1/challenges` | Страница `items` с открытым набором и свободными местами. Группы, в которых игрок уже участвует, исключаются. По умолчанию `limit=20`, диапазон 20–100. Для следующей страницы передайте `nextCursor` в параметре `cursor`. |
| `GET /api/v1/challenges/me` | Челленджи игрока с открытым набором, идущие и отменённые из-за недобора. Допустимый `limit` — 20–100, по умолчанию 20. Следующая страница читается по `nextCursor`. |
| `GET /api/v1/challenges/{challengeId}` | Карточку публичного турнира в `OPEN` или `ACTIVE` может читать любой вошедший игрок. При отмене из-за недобора карточку видят только участники, включая автора. В ответе программа по дням и участники в порядке вступления с полями `publicProfileId`, `nickname`, `isCreator`. |
| `POST /api/v1/challenges/{challengeId}/joins` с UUID в `Idempotency-Key` | Тело необязательно. Игрок определяется по сессии, ставка берётся из челленджа. `200` подтверждает участие, `202` возвращает `operationId` и `statusUrl`. При отказе приложение читает `error.code`. |
| `GET /api/v1/challenge-operations/{operationId}` | Владелец получает `200` со статусом своей публикации или вступления: `PENDING`, `SUCCEEDED` с результатом либо `FAILED` с причиной. Для неизвестной или чужой операции — `404`. |

При потере ответа на публикацию повторите POST с исходным ключом и программой. После наступления даты старта такой повтор также возвращает сохранённый результат. Для него Challenge не обращается в Catalog. Изменение условий под тем же ключом даёт `409 idempotency_key_conflict`. После окончательного отказа для новой попытки нужен новый ключ. Полный пример программы, ограничения полей и ответы приведены в [OpenAPI Challenge](../../contracts/openapi/challenge-v1.yaml).

## Снимки, резерв и восстановление

Код распределён по сценариям:

- Список и карточка начинаются в [ChallengeDiscoveryController](src/main/java/io/github/returnaction/fitness/challenge/discovery/controller/ChallengeDiscoveryController.java). [ChallengeQueryService](src/main/java/io/github/returnaction/fitness/challenge/discovery/service/ChallengeQueryService.java) читает БД, а [ChallengeDetailService](src/main/java/io/github/returnaction/fitness/challenge/discovery/service/ChallengeDetailService.java) запрашивает профили для карточки.
- Оба POST принимает [ChallengeController](src/main/java/io/github/returnaction/fitness/challenge/publication/controller/ChallengeController.java). Вступление и продолжение попытки после сбоя находятся в [ChallengeJoinService](src/main/java/io/github/returnaction/fitness/challenge/join/service/ChallengeJoinService.java). За GET состояния операции отвечает [ChallengeOperationController](src/main/java/io/github/returnaction/fitness/challenge/publication/controller/ChallengeOperationController.java).
- Сущности и репозитории программы, участников и операций собраны в [program](src/main/java/io/github/returnaction/fitness/challenge/program).

### Публикация

Публиковать можно только открытые для всех турниры (`PUBLIC`). Валидатор отклоняет `PRIVATE`, а ограничение в базе допускает только `PUBLIC`. Перед включением приватных турниров нужно определить правила доступа к спискам, карточке, заданиям и вступлению.

Для новой операции Challenge читает Exercise Catalog одним прямым GET с токеном автора. В `challenge_creation_operations` сохраняются условия, дни, цели, текст выбранных вариантов и постоянные ID операции и челленджа. После коммита Challenge вызывает Coins по gRPC с клиентским mTLS-сертификатом Challenge. Coins меняет баланс, hold и журнал в своей БД. [Контракт Coins](../../contracts/proto/coins-challenge-reservations-v1.proto)

После подтверждения резерва Challenge под блокировкой операции проверяет время и фиксирует всю программу одной транзакцией. Снимки в `challenge_tasks` остаются неизменными. Если к финализации время старта уже наступило, Challenge сначала сохраняет `RELEASING` и ID возврата. Клиент получает окончательный отказ `scheduled_start_passed` после подтверждения Coins. [Схема Challenge и переходы операции](../../specs/021-challenge-creation/spec.md)

Обработчик публикации каждые пять секунд выбирает готовые операции. После временного сбоя интервалы повторов составляют 5, 15, 30 и далее 60 секунд. После перезапуска обработчик использует сохранённую программу и ID команд. Ожидание более пяти минут отражается в журнале с ID операции. При окончательном техническом конфликте `review_reason` содержит причину для ручной сверки, `next_attempt_at` пусто, внешний статус остаётся `PENDING`.

### Вступление

Challenge находит попытку по игроку и ключу или сохраняет новую в `challenge_join_operations`. Повтор POST для того же челленджа возвращает текущее состояние этой попытки. Для новой попытки Challenge запрашивает резерв в Coins вне транзакции своей БД. После подтверждения он повторно проверяет место и срок под блокировкой. Если вступление возможно, участие и результат фиксируются вместе. Если место заняли или срок наступил, Challenge сохраняет команду возврата и завершает отказ после ответа Coins.

Планировщик выбирает ID попытки и её текущий шаг. Перед продолжением сервис сверяет шаг под блокировкой. После потери ответа он использует прежний ID денежной команды. Расписание повторов для вступления и публикации задаёт переменная `CHALLENGE_RESUME_PENDING_OPERATIONS_CRON`. В `.env.example` указан интервал в пять секунд. Для клиента незавершённая попытка остаётся в `PENDING`. [Повторы и ошибки вступления](../../specs/024-challenge-discovery-and-join/spec.md)

### Старт при заполнении

При последнем подтверждённом вступлении в дуэль или группу с условием `WHEN_FULL` Challenge одним коммитом сохраняет место, переводит турнир и участников в `ACTIVE` и назначает каждому дню программы 24 часа от его открытия. Первый день начинается в фактическое время старта. У победителя гонки POST и повтор с тем же ключом возвращают `200 / JOINED`. Если соперник уже получил резерв, он получит `challenge_full` после возврата ставки. Новая попытка постороннего после старта сразу получает `recruitment_closed`. Для самого старта обращения в Coins нет.

### Проверка турниров по расписанию

`CHALLENGE_START_CRON` задаёт расписание проверки турниров. В примере окружения проверка запускается каждые пять секунд. Одна пода получает блокировку ShedLock на общей БД и выбирает до 20 открытых турниров `AT_SCHEDULE`, у которых наступило время старта. За десять секунд она успевает проверить часть или всю порцию. Следующий проход продолжается с последнего проверенного ID и по достижении конца возвращается к началу. Если пода остановится, через 30 секунд после захвата блокировку сможет взять другая.

`ChallengeStartService.startOrCancelChallenge` обрабатывает каждый турнир в отдельной транзакции. Если строка занята дольше секунды, планировщик переходит к следующей. Под блокировкой сервис проверяет статус, срок и число подтверждённых участников. Если участников хватает, первый день открывается в фактическое время старта. При недоборе сервис одним коммитом отменяет турнир и назначает каждому участнику, включая автора, возврат со своим UUID и статусом `PENDING`.

### Возврат ставок после отмены

`RefundClaimService.takeRefundsForProcessing()` один раз читает часы сервера Challenge, вычисляет срок повтора и передаёт оба момента в SQL. Запрос выбирает готовые возвраты `PENDING` по сроку и ID участника. PostgreSQL пропускает строки, которые уже забирает другая пода. Тем же запросом Challenge отодвигает срок повтора, обновляет время и увеличивает версию строки. В этом же SQL-запросе Challenge получает `hold_id` из успешной публикации автора или подтверждённого вступления игрока. Метод возвращает ID строки участия, турнира, команды возврата, резерва и новую версию. К этому моменту транзакция уже завершена.

`CHALLENGE_REFUND_BATCH_SIZE` задаёт максимальное число возвратов в порции. Переменная обязательна. В `.env.example` указано 5 строк. Срок повтора считается для последовательной обработки всей порции. На каждую строку отводится дедлайн вызова Coins плюс 2 секунды на остальную работу. При дедлайне 3 секунды и порции из 5 строк повтор доступен через 25 секунд. Если обработчик остановился до RPC, другая пода после этого срока получит тот же UUID с новой версией. Сам захват не вызывает Coins и не использует ShedLock.

На каждой поде `ChallengeRefundScheduler` обрабатывает порцию по расписанию `CHALLENGE_REFUND_CRON`. Чтобы проверять возвраты каждые 30 секунд, укажите в окружении Challenge `CHALLENGE_REFUND_CRON=*/30 * * * * *` и перезапустите сервис. За пределами транзакции Challenge просит Coins вернуть ставку с причиной `CHALLENGE_CANCELLED`. После подтверждения сохраняет `REFUNDED`, если версия строки всё ещё совпадает с версией этой попытки.

Только ответ `RELEASED` с исходными ID команды и резерва переводит ставку в `REFUNDED`. При ошибке Coins, потере ответа или несовпадении ID ставка остаётся в `PENDING`. Challenge пишет в лог ID команды и причину и повторяет ту же команду в назначенный срок. Если Coins уже вернул деньги, при повторе он отдаёт сохранённое подтверждение.

После сборки сервисов через Maven Wrapper сценарий можно проверить из корня проекта командой `python -X utf8 services/challenge-service/src/test/resources/acceptance/cancelled_challenge_refunds.py`. Проверка запускает сервисы с временными БД, задерживает ответы Coins и перезапускает Challenge.

### Чтение карточки

После отмены за недобор оба GET возвращают участнику `insufficientParticipantsAtStart=true` и состояние его ставки в `myRefundStatus`. До подтверждения от Coins это `PENDING`, после подтверждения — `REFUNDED`. Для начавшегося турнира «Мои» показывают статус `ACTIVE`, а карточка содержит фактическое начало первого дня в `opensAt` и срок каждого дня в `deadlineAt`.

Challenge читает программу и ID участников в транзакции `REPEATABLE_READ`. После её завершения он одним вызовом `ResolvePublicProfileIds` получает профили всего состава из Accounts. Отметку создателя Challenge вычисляет по данным своего снимка. Недоступность Accounts или отсутствующий профиль дают `503 profile_unavailable` для всей карточки. Чтение списка обращается только к БД Challenge. [Контракт Accounts](../../contracts/proto/accounts-public-profiles-v1.proto)

## Локальная приёмка

Для полной проверки подготовьте локальные файлы окружения и комплект mTLS по [руководству запуска](../../LOCAL-SETUP.md). Из корня репозитория выполните команды в PowerShell.

```powershell
.\mvnw.cmd verify '-Dfitness.localGrpcClientSmoke=true' '-Dfitness.localStepCaSmoke=true'
python scripts/verify-challenge-grpc-bootstrap.py
python scripts/verify-challenge-publication-e2e.py
```

Параметры Maven включают проверки gRPC-клиентов с локальными сертификатами. Первый Python-сценарий проверяет выпуск и ротацию CA во временном каталоге. Второй запускает собранные JAR, проводит запросы через Gateway и сверяет записи в тестовых БД Challenge и Coins. Для проверки потери связи при финализации он подключает тестовый JDBC-драйвер из `services/challenge-service/target/test-classes`. Для сквозного прогона нужны Docker, Python и OpenSSL. [Результаты и покрытие](../../specs/021-challenge-creation/verification.md)

Сквозной `GatewayChallengeDetailAcceptanceTest` сверяет программу, порядок участников, отметку создателя, число RPC и ответы при отказах Accounts. Для отдельного запуска сначала соберите JAR соседних сервисов командой из раздела 4.3 [локальной инструкции](../../LOCAL-SETUP.md). Тест использует временную БД и пропускается, если отсутствуют нужные JAR.

```powershell
.\mvnw.cmd -pl services/challenge-service -am '-Dtest=GatewayChallengeDetailAcceptanceTest' '-Dsurefire.failIfNoSpecifiedTests=false' test
```

[Результаты проверки списка, вступления и карточки](../../specs/024-challenge-discovery-and-join/verification.md) · [Открытая часть приёмки карточки](../../specs/024-challenge-discovery-and-join/tasks.md#критерии-приёмки-t007)
