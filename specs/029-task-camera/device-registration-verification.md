# T008.3. Регистрация устройства Android

14 декабря 2026 года. Ветка `53-challenge-drafts-spec`, исходный HEAD `6e7751034db99d26404a81100a3f37e874c8c9b6`.
Владелец принял [T008.2](attestation-verification.md) по `bb9d38b11058e5a000f99da92f99f68b6f43d7c8`.
Сохранены изменения контроллера из 6e77510. [Требования](spec.md#сохранение-регистрации-устройства) и [OpenAPI](../../contracts/openapi/video-proof-v1.yaml) не менялись.

## Что увидит Боря

Телефон Бори отправляет на `POST /api/v1/video-proof/devices` идентификатор выдачи, цепочку сертификатов и подпись. Gateway проверяет JWT и сессию. Video Proof получает UUID из Spring Security. Один телефон получает 201 и три поля — deviceId, ACTIVE и registeredAt. Другой телефон с другим ключом можно зарегистрировать отдельно. Попытка задания и право на запись не создаются.

Если первый ответ потерялся, телефон повторяет запрос без отдельного Idempotency-Key. При подтверждении того же ключа приходит 200 с исходными тремя полями. Оба ответа имеют `Cache-Control: no-store`. Для уже погашенного значения expiresAt не мешает восстановлению. После удаления строки будет 404, потребуется новая выдача и новая пара ключей.

## Порядок работы и границы

1. Jackson ограничивает типы JSON, полную запись UUID и неизвестные поля. Bean Validation проверяет обязательность, длину списка 1–10 и непустые элементы. Отдельный предел размера тела отсутствует по [контракту](spec.md#rest-api-video-proof).
2. После привязки и валидации запроса локальный лимитер учитывает и повторы. `ConcurrentHashMap.compute` последовательно изменяет окно игрока. С первой попытки отсчитываются 60 секунд, срок не сдвигается. При исчерпании возвращается 429 с Retry-After, округлённым вверх. Устаревшие окна удаляются каждую минуту. Перезапуск сбрасывает счётчики этой JVM. Настройка `VIDEO_PROOF_DEVICE_REGISTRATION_MAX_REGISTRATIONS_PER_MINUTE` в шаблоне равна 10. Часовая квота T008.1 не меняется.
3. Первый SELECT ограничен владельцем. Отсутствие и чужая запись дают одинаковый 404. Непогашенное значение при now >= expiresAt даёт 410. Декодирование выполняется по одному разу на поле. Обратное кодирование выявляет дополнение и ненулевые остаточные биты, допускаемые JDK.
4. Для новой регистрации T008.2 проверяет DER, путь, свойства Android, исходный challenge, подпись и при необходимости отзыв. У вызывающего сервиса нет транзакции. Проверка Google не держит транзакцию PostgreSQL. Отказ подписи или аттестации даёт 422, недоступность отзыва — 503 без перехода в LOCAL.
5. Spring-прокси открывает транзакцию сохранения. SELECT FOR UPDATE сопоставляет владельца и исходные байты. Если очистка уже удалила строку, будет 404. Занятую строку очистка пропускает через SKIP LOCKED. Время берётся после ожидания, с точностью PostgreSQL. INSERT и погашение фиксируются вместе. Hibernate записывает только два изменяемых поля при flush. До завершения commit контроллер не получает результат. Ошибка UPDATE откатывает INSERT.
6. Если два запроса прошли аттестацию, второй после ожидания увидит погашение. Для той же регистрации возвращается 200, другой отпечаток даёт 409 registration_challenge_consumed. При разных выдачах конфликт конкретного UNIQUE возвращает ноль вставленных строк и 409 device_key_already_registered. Остальные сбои БД не маскируются этим кодом. Старая цепочка не проходит с новым challenge. Для проверки UNIQUE синтетический центр подписал новый сертификат того же ключа с другим challenge. Возможность такого выпуска на реальном телефоне не предполагается.
7. Обычный повтор читает регистрацию по ссылке из challenge и владельцу. Проверяются формат цепочки, совпадение SPKI листа с сохранённым, подпись и отпечаток. Полная аттестация и список отзыва не запрашиваются. REVOKED и LOCAL в STRICT дают отдельные 409. Устройство не изменяется.

Исключены повторный разбор типизированного UUID, повторная Bean Validation в сервисе, проверка длины собственного SHA-256, повторное вычисление отпечатка после verifier, отдельный запрос уникальности, повторная загрузка после INSERT и принудительный flush. FK гарантирует ссылку на устройство, но не гарантирует владельца, поэтому он входит в оба предиката чтения.

## Разделение ответственности после ревью d301647

[RegistrationChallengeService](../../services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/device/service/RegistrationChallengeService.java) выдаёт одноразовое значение и проверяет часовую квоту игрока. [DeviceRegistrationService](../../services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/device/service/DeviceRegistrationService.java) принимает ответ Android и проверяет ключ до открытия транзакции. [DeviceRegistrationTransactions](../../services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/device/service/DeviceRegistrationTransactions.java) сохраняет устройство и погашает значение в одной транзакции.

[DeviceRegistrationReplay](../../services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/device/service/DeviceRegistrationReplay.java) обрабатывает два случая.

- Если клиент потерял ответ, сервер проверяет подпись по ключу сохранённого устройства.
- Если другой запрос успел завершить регистрацию до получения блокировки, сервер использует уже проверенный ключ. Внутри транзакции повторной проверки сертификатов нет.

В обоих случаях сервер сверяет владельца, отпечаток ключа, статус устройства и режим аттестации. Успешный повтор возвращает исходные deviceId и registeredAt.

## SQL и измерения

Форма запросов приведена без алиасов Hibernate, параметры именованы. Первые четыре команды относятся к новой регистрации. Обычный повтор выполняет первую и пятую.

```sql
select challenge, expires_at, device_id
from device_registration_challenges
where id = :id and user_id = :userId;

select * from device_registration_challenges
where id = :id and user_id = :userId and challenge = :challenge
for update;

insert into trusted_capture_devices
    (id, user_id, public_key, key_fingerprint, status, attestation_mode, created_at)
values (:id, :userId, :publicKey, :fingerprint, 'ACTIVE', :mode, :createdAt)
on conflict on constraint trusted_capture_devices_fingerprint_uk do nothing;

update device_registration_challenges
set consumed_at = :now, device_id = :deviceId
where id = :id;

select id, public_key, key_fingerprint, status, attestation_mode, created_at
from trusted_capture_devices
where id = :deviceId and user_id = :userId;
```

[CaptureDeviceIntegrationTest](../../services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/device/security/CaptureDeviceIntegrationTest.java) очищает StatementInspector перед HTTP-вызовом и проверяет последовательность команд. Считаются команды Hibernate в Video Proof без Gateway, JDBC фикстур и управления транзакцией. INSERT при конфликте выполнен, затронуто ноль строк.

| Сценарий | SELECT | INSERT | UPDATE | Всего |
|---|---:|---:|---:|---:|
| 201, новая регистрация | 2 | 1 | 1 | 4 |
| 200, повтор после истечения | 2 | 0 | 0 | 2 |
| 409, другой ключ, REVOKED или несовместимый режим | 2 | 0 | 0 | 2 |
| 409, конфликт UNIQUE отпечатка | 2 | 1 | 0 | 3 |
| 404, чужая или удалённая выдача | 1 | 0 | 0 | 1 |
| 410, истечение, включая равенство | 1 | 0 | 0 | 1 |
| 422, неверная подпись при создании или ошибка аттестации | 1 | 0 | 0 | 1 |
| 422, неверная подпись при повторе | 2 | 0 | 0 | 2 |
| 503, отказ получения списка отзыва | 1 | 0 | 0 | 1 |
| 429, минутная квота | 0 | 0 | 0 | 0 |

Отдельно [тест транзакций](../../services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/device/DeviceRegistrationTransactionsIntegrationTest.java) считает команды обеих транзакций после предварительных чтений. При гонке за одну выдачу с тем же ключом получены 3 SELECT, 1 INSERT, 1 UPDATE суммарно. При двух выдачах и одном отпечатке получены 2 SELECT, 2 INSERT, 1 UPDATE. Это измерения участка сохранения, не двух полных HTTP-вызовов.

## Реализация и проверяемые файлы

Пути Java указаны относительно `io.github.returnaction.fitness.videoproof`. Для тестов используется соответствующий каталог src/test.

| Файл или тип | Изменение и назначение |
|---|---|
| device/controller/CaptureDeviceController | Добавлен обработчик к существующему маршруту. |
| device/dto/RegisterDeviceRequest | Поля запроса и декодирование Base64URL. |
| device/dto/ChallengeIdDeserializer, BinaryTextDeserializer | Принимают полную строковую запись UUID и строки без автоматического приведения чисел или boolean. |
| device/dto/RegisterDeviceResponse | Новый record ограничивает успешный ответ тремя полями. |
| device/service/DeviceRegistrationService | Регистрация без внешней транзакции. |
| device/service/RegistrationChallengeService | Выдача и повторное получение challenge по T008.1. |
| device/service/DeviceRegistrationTransactions | Новый Spring bean задаёт границу commit после криптографии. |
| device/service/DeviceRegistrationResult | Данные ответа и признак создания. |
| device/service/DeviceRegistrationReplay | Общие правила подтверждения повтора. |
| device/exception/RegistrationRateLimitExceededException | Округление Retry-After вверх для обеих квот. |
| device/service/DeviceRegistrationRateLimiter | Новый компонент хранит независимые окна JVM, вложенный Window содержит срок и число попыток. |
| device/configuration/DeviceRegistrationProperties | Положительный лимит проверок в минуту. |
| device/security/AndroidKeyAttestationVerifier | Общий разбор DER, подтверждение уже зарегистрированного ключа. |
| device/entity/DeviceRegistrationChallengeEntity | Изменяемые поля погашения и метод consume. |
| device/entity/TrustedCaptureDeviceEntity | Новая JPA-модель для Spring Data и проверки соответствия существующим колонкам. |
| device/entity/CaptureDeviceStatus | Новый enum двух состояний таблицы. |
| device/repository/DeviceRegistrationChallengeRepository | Чтение и блокировка исходного значения владельца. |
| device/repository/TrustedCaptureDeviceRepository | Новый репозиторий для выборки по владельцу и целевого INSERT. |
| device/repository/projection/RegistrationAttempt | Новая проекция трёх полей первого SELECT. |
| device/repository/projection/RegisteredDevice | Новая проекция данных повтора без загрузки управляемой сущности. |
| device/exception/RegistrationChallengeNotFoundException | Единый новый отказ для недоступной выдачи, независимо от причины. |
| device/exception/DeviceRegistrationConflictException | Один новый тип для конфликтов ключа, статуса и режима. |
| shared/web/error/ApiExceptionHandler | Сопоставление причин с HTTP и ErrorResponse, сохранение requestId. |
| device/DeviceRegistrationTransactionsIntegrationTest | Новый тест PostgreSQL, ожидание блокировки, конфликт, очистка и откат. Вложенный ConcurrentRegistration удерживает первую транзакцию через Spring. |
| device/security/CaptureDeviceIntegrationTest | Новый тест полного пути Tomcat → PostgreSQL, с локальным HTTP источником статусов. |
| device/security/SyntheticAndroidKeys | Общая новая фикстура вынесена из AndroidKeyAttestationVerifierTest, исключает дублирование генерации PKI. |
| device/dto/RegisterDeviceRequestTest | Новый тест Base64URL и неизменяемости списка. |
| device/service/DeviceRegistrationRateLimiterTest | Новый тест границ времени и гонки за последнее место. |
| device/DeviceRegistrationIntegrationTest | Открыт доступ к существующему StatementInspector для теста из подпакета. |
| device/security/AndroidKeyAttestationVerifierTest | Добавлены проверки повтора, включая испорченный сертификат после листа. |
| device/configuration/DeviceRegistrationPropertiesTest | Проверка нулевого лимита. |
| device/scheduler/RegistrationChallengeCleanupIntegrationTest | Проверка расписаний обоих методов по имени и интервалу. |
| shared/security/VideoProofSecurityIntegrationTest | Проверяется реальный обработчик devices вместо Probe, авторизация и JSON. |
| src/main/resources/application.yaml, src/test/resources/test-environment.properties | Привязка настройки и строгая обработка полей, тестовое значение лимита. |
| .env.example, deployment/env/video-proof.env.example | Минутная квота. Локальный .env синхронизирован и исключён из Git. |
| src/test/resources/acceptance/registration_challenge.py | Настройка двух изолированных JVM и запуск обеих проверок. |
| src/test/resources/acceptance/device_registration.py | Новый генератор тестовых ответов и проверки регистрации на стенде. |
| services/video-proof-service/README.md, AGENTS.md, specs/029-task-camera/tasks.md, данный отчёт | Запуск, границы задачи, приёмка и результаты. |

## Независимое ревью

Critical. Архитектор проверил границы до реализации. Три java_developer отвечали за HTTP, сохранение, сервис с лимитером и проверкой повтора. Главный агент согласовал интерфейсы, выполнил интеграцию, общие тесты, стенд и исправления. Три ревьюера одновременно проверяли дерево от 6e77510 с 35 новыми и изменёнными файлами до исправлений, хеш списка git status --porcelain -uall — `38dfb8950ee58c79c5c9198dcaf8b9591f5b4001`.

| Роль, место до исправления и замечание | Подтверждено | Что исправлено |
|---|---|---|
| code_reviewer, TrustedCaptureDeviceRepository:15, чтение управляемой сущности при повторе | Да | Закрытая проекция RegisteredDevice, проверка столбцов SELECT. Число SQL не меняется. |
| test_engineer, CaptureDeviceIntegrationTest:84, Liquibase мог получить отдельный URL из окружения | Да, риск изоляции теста | Явно подставлены URL, имя и пароль контейнера также для Liquibase. В исходном запуске переопределений не было. |
| test_engineer, CaptureDeviceIntegrationTest:258, REVOKED совмещён с несовместимым режимом | Да | Проверяется REVOKED при совместимом STRICT. |
| test_engineer, DeviceRegistrationRateLimiterTest:93, одинаковые значения в настройках могли скрыть ошибку привязки | Да | На стенде установлен лимит 5, проверены шестой отказ и успех на другом экземпляре. |
| test_engineer, DeviceRegistrationTransactionsIntegrationTest:202, второй deviceId мог быть null | Да | Проверены оба идентификатора и обе связи с владельцами. |
| security_reviewer, CaptureDeviceIntegrationTest:321, тест 404 пропускал лишний deviceId | Да, пробел теста | Весь ответ чужому игроку проверяется на отсутствие известного ID. |
| security_reviewer, device_registration.py:139, журналирование успешного ответа не выявлялось | Да, пробел теста | Поиск deviceId во всех журналах стенда. Фактических утечек ревью не выявило. |

Также при первом запуске пять тестов ожидания не увидели блокировку. Awaitility опрашивал pg_backend_pid с другого соединения. Исправлено через pollInSameThread, сохранена проверка pg_blocking_pids. Первое полное verify выявило EI_EXPOSE_REP на аксессоре списка. Копирование оформлено как в CreateChallengeRequest, добавлен тест на изменение исходного списка и списка через аксессор. Исключения SpotBugs не добавлялись.

## Группы проверок

| Группа | Проверено |
|---|---|
| A01–A15 | 201, 200, no-store, три поля, запрос без сессии, попытка подмены, неполный JSON, неизвестные поля, UUID, размер и типы элементов, Base64URL, формат ошибок и requestId. |
| B01–B10 | В БД сравнены владелец, ACTIVE, SPKI, SHA-256, режим, время и погашение. Проверены два телефона, отсутствие строк в пяти остальных таблицах и возможность получить все 10 выдач. |
| C01–C12 | 404, 410 на границе и после, 422, локальный источник отзыва с 503, четыре причины конфликта и состояние БД после отказов. |
| D01–D10 | Первый ответ отброшен после commit. Результат повтора сопоставлен с БД после истечения challenge и сертификата. Проверены удаление, чужой владелец, другой ключ, неверная подпись и отсутствие записи при повторе. |
| E01–E09 | Две JVM с общей БД. Отдельно в Testcontainers подтверждено ожидание PostgreSQL, включая гонку с T008.1, истечение, очистку, UNIQUE и параллельность игроков. Триггер прерывает UPDATE после INSERT, обе записи проверены до успешной повторной регистрации. |
| F01–F10 | 10 попыток с повторами, одиннадцатый отказ без SQL и verifier, независимые окна, 60 секунд, округление вверх, конкуренция за последнее место, настройка 5 вместо 10. |
| G01–G10 | Отсутствие транзакции на входе в verifier и перед HTTP отзыва, StatementInspector, проверка логов и toString, регрессии T008.1–2, Gateway, контексты local/dev/production и профиль test. Повторный запуск пяти классов в случайном порядке методов с seed 83029 прошёл, 66 тестов. |

## Стенд и границы результата

После сборки JAR Identity, Accounts, Coins, Gateway и Video Proof из корня запускается
`python -B -X utf8 services/video-proof-service/src/test/resources/acceptance/registration_challenge.py`.
Используются Docker, OpenSSL и установленный Python cryptography 50.0.0. Это дополнительное требование сценария стенда. Зависимости Maven не менялись.

Пройдена регистрация тестового игрока в Identity через настоящий Gateway. Запрос выдачи, синтетическая цепочка, 201, сверка обеих таблиц, повтор с 200, совпадение deviceId и registeredAt, одна регистрация. Прямые одновременные запросы в две JVM с общей временной PostgreSQL дали 201/200 для одинакового запроса и 201/409 для разных ключей. На каждом шаге проверены число устройств и погашение. Шестой запрос на первой JVM получил 429, на второй повтор прошёл с 200. В пяти остальных таблицах нет строк. Тестовые значения не обнаружены в собранных журналах.

Синтетический корень стенда использован только с изолированным local, LOCAL и отключённым отзывом. Для Java-теста строгой проверки использованы тестовое доверие, реальные алгоритмы и отдельный HTTP-сервер статусов. Google, физический Android, аппаратная защита ключа, серверная сетевая изоляция и развёртывание не проверялись. Обрыв имитировался отбрасыванием ответа после commit. Для dev и production проверены настройки доверия, полный запуск инфраструктуры этих окружений не проводился. Версия выпуска, Dockerfile, Compose и схема БД не менялись.

## Сборка и объём исходного коммита d301647

- `.\mvnw.cmd -pl services/gateway-service,services/video-proof-service -am verify` — BUILD SUCCESS за 2 мин 19 с. Temurin 25.0.5, Spring Boot 4.1.2. gRPC Contracts 5, Gateway 87, Video Proof 243, всего 335 без ошибок и пропусков. SpotBugs 4.10.5.0 во всех трёх модулях показал 0 дефектов и 0 ошибок.
- `python -X utf8 contracts/openapi/verify_video_proof.py` — 14 операций. `python -X utf8 contracts/examples/video-proof-v1/verify.py` — 13 векторов Kotlin и Java.
- Добавлено 12 основных и 5 тестовых Java-файлов, изменено 7 основных и 5 тестовых. В четырёх новых классах тестов и двух существующих добавлено 26 тестовых методов. В подсчёт файлов входят record, enum и интерфейсы. Вложенные типы отдельно не считаются.
- Владелец принял T008.3 с исправлениями по `6f163782f288fe3e29d3b387a9ca4abc5cfdca68` включительно. T006, T008, T013 и 029 открыты.

## Повторная проверка после разделения сервисов

14 декабря 2026 года. В отдельной рабочей копии прошли 335 тестов. Из них 243 проверяют Video Proof, 87 проверяют Gateway и 5 проверяют gRPC Contracts. SpotBugs не сообщил об ошибках. Проверка OpenAPI подтвердила 14 операций. Все 13 примеров подписей Kotlin и Java совпали. Новая регистрация по-прежнему выполняет четыре SQL-команды, повтор после потери ответа выполняет две. Проверены конфликт ключей, ожидание блокировки, истечение срока, откат и повтор с тем же результатом.

Для этой проверки использовали локальную PostgreSQL 17.5 на отдельном порту с отдельной базой на каждый класс интеграционных тестов. Docker был недоступен. Временная копия тестов получала параметры подключения вместо запуска Testcontainers. В репозитории сохранён запуск через Testcontainers. При сборке использовались ранее сгенерированные исходники gRPC, так как в окружении не запускался protoc. Проверка двух отдельных JVM с Gateway и физического Android в этот прогон не входила.
