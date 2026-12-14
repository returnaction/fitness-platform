# T008.1 · Выдача регистрационного значения

14 декабря 2026 года · Critical · `53-challenge-drafts-spec` от `c7dfc92`.
Серверная T007 принята по `c13d4b0`. [T008](tasks.md) остаётся открытой.

## Контракт и код

[`createDeviceRegistrationChallenge`](../../contracts/openapi/video-proof-v1.yaml) принимает
`POST /api/v1/video-proof/devices/registration-challenges` без тела с Bearer и UUID в
`Idempotency-Key`. Игрок определяется по SecurityContext. Gateway проверяет JWT и сессию.
Ответ содержит только registrationChallengeId, challenge (32 байта в Base64URL без дополнения)
и expiresAt. Для ответа задан `Cache-Control: no-store`. [Коды ошибок и повторы](spec.md#выдача-регистрационного-значения).

В [device](../../services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/device)
контракт реализуют CaptureDeviceController и RegistrationChallengeResponse.
RegistrationChallengeService возвращает RegistrationChallengeResult, ошибки
RegistrationChallengeConsumedException, RegistrationChallengeExpiredException и
RegistrationRateLimitExceededException обрабатывает общий ApiExceptionHandler.
RegistrationChallengeGenerator переиспользует SecureRandom.
DeviceRegistrationProperties задаёт сроки, лимит и размер партии.

## Транзакция и SQL

В READ COMMITTED репозиторий DeviceRegistrationChallengeRepository выполняет
`select 1 from pg_advisory_xact_lock(?)` по XOR половин UUID игрока. Совпадение
64-битных ключей разных игроков только сериализует запросы, выборка использует полный UUID.
После блокировки игрока сервис читает Clock для квоты и новой выдачи с точностью до микросекунды.
Для повтора сначала проверяется погашение, затем срок по времени после получения строки.
Один SELECT возвращает RegistrationChallengeRow. Подзапрос по игроку и ключу берёт
`FOR SHARE`, к агрегату квоты присоединяется через LEFT JOIN. Учитываются последние
N выдач с `created_at > now - 1 час`, включая использованные и истёкшие.
Самая ранняя из них определяет освобождение места даже после снижения лимита.
Retry-After округляется вверх, минимум секунда.
При новой выдаче Hibernate создаёт UUID для DeviceRegistrationChallengeEntity
и выполняет INSERT при фиксации. Ответ контроллер формирует после commit.

| HTTP | Advisory lock | SELECT повтора и квоты | INSERT | Всего |
| --- | ---: | ---: | ---: | ---: |
| 201 | 1 | 1 | 1 | 3 |
| 200 | 1 | 1 | 0 | 2 |
| 409 | 1 | 1 | 0 | 2 |
| 410 | 1 | 1 | 0 | 2 |
| 429 | 1 | 1 | 0 | 2 |

Измерено через Hibernate StatementInspector без параметров, команд управления транзакцией
и проверки сессии Gateway. Схема Liquibase 001 и индексы не менялись.

## Проверки

- [Тесты выдачи](../../services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/device/DeviceRegistrationIntegrationTest.java)
  используют PostgreSQL 17 и управляемый Clock. В pg_locks проверено ожидание второго
  соединения, чтение времени после блокировки, независимость другого игрока,
  откат после INSERT, повтор после commit и приоритет погашения при конкурирующем UPDATE.
  За микросекунду до срока повтор успешен, при равенстве получен отказ.
  При ожидании `FOR SHARE` до границы срока повтор отклонён без повторной генерации и INSERT.
  На 11-м новом ключе квота исчерпана, действующий повтор доступен.
  Проверены граница часа, округление, изменение TTL и снижение лимита.
- RegistrationChallengeCleanupJob запускается сразу, затем по умолчанию через час
  после завершения прохода. В партии до 100 строк.
  У каждой партии своя транзакция с `FOR UPDATE SKIP LOCKED`.
  [Проверены](../../services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/device/scheduler/RegistrationChallengeCleanupIntegrationTest.java)
  два планировщика в одной JVM, пропуск занятой строки, граница 24 часов после expires_at,
  удаление обоих видов строк, сохранность устройств и новая выдача после очистки.
- На Tomcat проверены 400, 401, формат ошибок, requestId, подмена X-User-Id,
  Retry-After и повтор после имитации 503 при открытии транзакции.
  Потеря ответа моделируется отбрасыванием результата после commit. Погашение подготовлено SQL.
  В пути выдачи нет клиентов S3, Redis или Kafka. Вызовы Challenge проверены через Mockito.

## Повторная проверка после ревью T008.1

После исправлений к `0f060f4` прошёл Maven verify для gRPC Contracts (5), Gateway (85)
и Video Proof (101). Все 191 тест прошли без пропусков. SpotBugs не нашёл дефектов.
В тестовой копии подключение Testcontainers заменено на изолированные базы PostgreSQL 17.5
из-за отсутствия Docker. Отдельно проверены запуск очистки при старте приложения
и выбор нужной задачи при наличии второго планировщика. Сквозной стенд из нескольких
JVM в этом прогоне повторно не запускался.

## Исходная сборка и стенд

На Temurin 25.0.5 прошёл `.\mvnw.cmd -pl services/gateway-service,services/video-proof-service -am verify`.
gRPC Contracts — 5 тестов, Gateway — 85, Video Proof — 99. Пропусков и падений нет.
SpotBugs во всех трёх модулях показал 0 дефектов и 0 ошибок. Прошли verify_video_proof.py,
валидация OpenAPI Video Proof, Gateway и Identity, 13 векторов TVP1, verify-challenge-grpc-bootstrap.py
во временном каталоге, проверка ссылок Markdown и `git diff --check`.

[Стенд](../../services/video-proof-service/src/test/resources/acceptance/registration_challenge.py)
запускается из корня командой
`python -X utf8 services/video-proof-service/src/test/resources/acceptance/registration_challenge.py`.
Нужны собранные JAR Gateway, Identity, Accounts, Coins и Video Proof, Docker и OpenSSL.
В первом запуске общий журнал двух JVM дал неверный счётчик SQL. После разделения
журналов на итоговых JAR все пять измерений через Gateway совпали с таблицей.
Проверены сессия Identity, сохранённый игрок и ключ, запрет query, три поля ответа,
no-store и Retry-After. До подготовки погашения остальные шесть таблиц были пустыми.
Прямые параллельные POST в две JVM с общей временной БД дали 201 и 200 для одного ключа
с одной строкой, 201 и 429 для разных ключей на последнем месте. После гонки ровно 10 выдач.
Проверка журналов стенда на тестовый токен, ключ повтора, ID и значение первого ответа прошла.

## Независимое ревью

Архитектор проверил границы до реализации. Три разработчика разделили HTTP,
выдачу и конфигурацию с очисткой. Ревьюеры независимо проверили 28 файлов до отчёта.
По замечанию code_reviewer имена зависимостей приведены к стандарту проекта.
По замечаниям test_engineer добавлены сравнение повтора с зафиксированной строкой
и проверка передачи планировщиком срока 3 часа и партии 2.
По замечанию security_reviewer стенд очищает переопределения Spring и JVM до запуска
сервисов. Проверено на синтетических переменных. Повторное ревью тестов и изоляции прошло.

Реальный POST devices, сертификаты Android, запись, загрузка и телефон относятся к следующим
задачам. Сетевая изоляция вне локальной модели и deployment не проверялись.
