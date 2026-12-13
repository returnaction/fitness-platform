# T006.1 · Проверка базы Video Proof

13 декабря 2026 года. Исходная версия `426783d`, ветка `53-challenge-drafts-spec`.
[Модель 029](spec.md#модель-данных-video-proof) · [Миграция](../../services/video-proof-service/src/main/resources/db/changelog/changes/001-create-video-proof.sql) · [Запуск](../../services/video-proof-service/README.md)

## Проверки PostgreSQL при первой миграции

- На Windows создан отдельный временный кластер PostgreSQL 17.5 на loopback со свободным портом, база `fitness_video_proof_test` и роль приложения без прав суперпользователя. До запуска таблиц в public не было. Дважды запущен `video-proof-service-0.1.1.jar` с профилем local и временным файлом окружения. Оба раза Actuator вернул HTTP 200 и UP. Временный кластер остановлен. Пользовательские базы не использовались.
- При подготовке стенда пришлось изменить перенаправление вывода pg_ctl на Windows после тайм-аута. Первая проверка по маске JAR выбрала прежний SNAPSHOT без миграций. Прогоны зачтены только для явно выбранного JAR 0.1.1 с проверкой каталога после каждого запуска.
- В обоих запусках в databasechangelog оставалась одна запись. На семи таблицах приложения проверены 86 столбцов, 7 PK, 11 обычных UNIQUE, 6 FK, 37 CHECK и 19 индексов. Последние включают 18 индексов ограничений и частичный UNIQUE активной попытки. Служебные таблицы Liquibase в эти числа не входят.
- [VideoProofSchemaTest](../../services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/VideoProofSchemaTest.java) на PostgreSQL 17 Testcontainers сверяет типы, длины, допустимость NULL, русские описания, индексы, историю Liquibase, OID таблиц и сохранённую запись при повторе. В четырёх гонках двух независимых соединений проверены конфликты за активную попытку и за ключ старта игрока. Второй участник действительно ждёт первого по pg_blocking_pids. После commit он получает 23505, после rollback его запись проходит. Проверены ключи единственного победителя.
- [VideoProofServiceApplicationTest](../../services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/VideoProofServiceApplicationTest.java) запускает Spring Boot с другой чистой тестовой PostgreSQL, проверяет health, метрики, закрытые маршруты и [SQL-сценарии](../../services/video-proof-service/src/test/resources/migration/verify-video-proof.sql) с откатом. Проверены SQLSTATE 23502, 23503, 23505, 23514, комбинации полей при фиксации, сбоях и повторных проверках. Это снимки строк, они не проверяют переходы бизнес-логики.

## Повторная проверка после исправления причин сбоя

[Миграция 002](../../services/video-proof-service/src/main/resources/db/changelog/changes/002-attempt-failure-phase.sql) уточняет ограничение причин сбоя с учётом времени фиксации записи. На схеме 001 новый тест воспроизвёл ошибку с `CAMERA_START_FAILED` после фиксации. На схеме 002 PostgreSQL отклонила все 12 причин, относящихся только к съёмке, и приняла их до фиксации. Проверка `TASK_DEADLINE_PASSED` прошла на обоих этапах.

На отдельной PostgreSQL 17.5 проверены чистый запуск и обновление с 001 с четырьмя сохранёнными попытками. После повторного запуска в каждой базе остались две записи Liquibase, по одной на миграцию. Данные попыток сохранились. Если в старой базе уже есть противоречивые строки, проверка 002 останавливает миграцию без изменения данных. Такие строки нужно разобрать отдельно.

JAR собран с `-DskipTests`. SQL-сценарии выполнены напрямую на тестовой PostgreSQL. Docker и Testcontainers при этой дополнительной проверке не использовались.

## Ревью Critical

Исправлены проверка пробельной версии объекта и изоляция тестового подключения Liquibase. До исправления при SPRING_LIQUIBASE_URL с недоступным портом 1 на loopback запуск теста падал с отказом подключения. После привязки параметров Liquibase к Testcontainers весь verify Video Proof прошёл и с этой переменной. Дополнительно проверены два устройства одного игрока и превышение длины каждого хеша на один байт. Повторное ревью изоляции замечаний не выявило.

## Сборка и регрессии

Temurin 25.0.5, Maven Wrapper 3.9.11. Все три выборки завершились BUILD SUCCESS, SpotBugs не обнаружил дефектов. Запуски Video Proof до и после исправлений не суммируются.

| Выборка Maven verify | Прошли | Пропущены |
| --- | ---: | ---: |
| `-pl services/video-proof-service -am` | 8 | 0 |
| `-pl "!services/challenge-service,!services/video-proof-service"` | 586 | 3 |
| Challenge с `-am`, только 14 классов без миграций | 72 | 2 |

Пропущены условные проверки локальных step-ca и gRPC-клиентов Identity, Accounts и Challenge. Полный verify всех модулей без фильтров не запускался, так как он применяет миграции Challenge. Для воспроизведения выборки Challenge из корня проекта в PowerShell выполните команду

```powershell
.\mvnw.cmd -pl services/challenge-service -am "-Dtest=JoinDeadlineTest,JoinVisibilityTest,MyTasksServiceTest,ChallengePageResponseTest,ChallengeProgramValidationTest,PublicationErrorResponseTest,ApiExceptionHandlerTest,TaskSnapshotFactoryTest,CoinReservationClientTest,ChallengePublicationReplayTest,PublicationRequestFingerprintTest,PublicationReleaseTest,ChallengeHttpSecurityTest,ExerciseCatalogClientTest" "-Dsurefire.failIfNoSpecifiedTests=false" verify
```

Контракты, пользовательские БД и схема Challenge не изменялись. Обработка команд, сериализация старта с завершением попытки, проверка владельца, неизменность данных при переходах и сверка полного набора частей остаются за пределами T006.1.
