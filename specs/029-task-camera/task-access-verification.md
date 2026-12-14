# T007.1 · Проверка права на выполнение задания

14 декабря 2026 года, ветка `53-challenge-drafts-spec`.
Проверяем только [CheckTaskAccess](../../contracts/proto/challenge-task-access-v1.proto).
T006 и T007 остаются открытыми. Схема БД, Protobuf, код Video Proof и HTTP Security не менялись.

## Повторная проверка после ревью 82f8666

Внутренний DTO Challenge теперь называется `TaskAccessResult`. Имя `TaskAccessDecision`
осталось у перечисления Protobuf. Входные идентификаторы обрабатывает `UUID.fromString`.
Тест проверяет, что обе сокращённые записи доходят до репозитория как соответствующие UUID.
Для пустых и нераспознаваемых строк проверен `INVALID_ARGUMENT` без чтения БД.

| Проверка | Успешно |
| --- | ---: |
| gRPC Contracts | 5 |
| Gateway | 85 |
| Challenge · обработчик и сервис допуска | 20 |
| Challenge · mTLS | 5 |
| Video Proof · клиент, подготовка и Security | 52 |
| Challenge · MyTasksIntegrationTest | 24 |
| **Всего** | **191** |

Выборочный Maven verify прошёл без пропусков, SpotBugs не нашёл замечаний.
Из 191 теста 167 выполнены в verify. Ещё 24 выполнены отдельно с временной
PostgreSQL 17.5. Docker был недоступен, поэтому в тестовой копии заменили
подключение через Testcontainers и применили тот же `my-tasks-clock.sql`.

Дополнительно на временном стенде mTLS с подменённым прикладным сервисом проверили
сокращённые UUID, ошибку формата и сбой чтения. При сбое клиент получил `INTERNAL`
без описания. В журнале обработчика сохранились типы исключения и причины без
текста исключений и идентификаторов. Этот эксперимент в таблицу не включён.

## Первоначальная проверка

Первый прогон Critical начат на `245d1be` до рефакторинга сервисов.
Ниже приведены его результаты, включая сквозной GET и исходные 394 теста.
Полный прогон и запуск двух приложений после правок не повторялись.

### Правила и результаты

| Проверка | Наблюдение |
| --- | --- |
| [Обработчик gRPC и сервис](../../services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/access/grpc/ChallengeTaskAccessGrpcServiceTest.java) | Проверены все статусы турнира и участия, неполное расписание, приоритет срока, недопустимые и пустые UUID в каждом поле, отсутствие данных и ошибка репозитория. При успешном RPC всегда есть server_time. Только ALLOWED содержит challenge_id и deadline_at. |
| [PostgreSQL и выдача 028](../../services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/MyTasksIntegrationTest.java) | Публикация, вступление, старт и отмена проходят через код Challenge. Проверены открытие дня и момент за 1 нс до него, срок и отклонения на 1 нс в обе стороны. Чужое и отсутствующее задание дают пустой результат. На каждое измеряемое чтение приходится один подготовленный SELECT по четырём таблицам без снимков и блокировки строк. |
| [mTLS](../../services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/shared/grpc/MutualTlsIntegrationTest.java) | Реальный сервер и временный CA. Video Proof получает ALLOWED от тестовой реализации прикладного сервиса. Другой доверенный сервис и вызов BeginProofUpload получают PERMISSION_DENIED. Отсутствующий сертификат, чужой CA и неверное серверное имя приводят к отказу транспорта. |

Участие в разных статусах проверяется на подготовленных данных. Для статусов,
у которых пока нет команды перехода, используется существующая SQL-фикстура 028.
Она подтверждает правила чтения. Переходы игрока на проверку и выбытие не реализовывались.

### Два настоящих сервиса

В отдельном временном каталоге запущены JAR Challenge 0.1.2 и Video Proof 0.1.1
с профилем local, настройками тестов, временными сертификатами и отключёнными
планировщиками Challenge. Локальный кластер PostgreSQL 17.5 создан через initdb
на отдельном порту. В нём две базы `challenge_test` и `video_test`, Liquibase
применил существующие миграции. Пользовательские базы не использовались.

Данные стенда подготовлены SQL. В активной дуэли есть автор, вступивший игрок
и три последовательных дня по 24 часа. Первый завершён, второй открыт, третий
ещё не начался. Попыток нет. GET отправлен в HTTP-порт Video Proof с тестовым
контекстом игрока. Проверка подписи JWT и сессии Gateway в этот прогон не входит.
Реальный ChallengeAccessClient подключался к Challenge по mTLS на localhost:9093.

| GET /api/v1/video-proof/tasks/{taskId}/preparation | Результат |
| --- | --- |
| Автор, второй день | 200 PREVIEW |
| Вступивший игрок, второй день | 200 PREVIEW, тот же taskId, время сервера, будущий срок, лимит 600 с, без attemptId |
| Посторонний игрок, то же задание | 404 task_not_found |
| Третий день | 409 task_unavailable |
| Первый день | 409 task_deadline_passed |
| После остановки Challenge | 503 service_unavailable |

После прогрева сброшена статистика pg_stat_statements только в одноразовом
кластере. Отдельная сессия на две секунды удерживала ACCESS EXCLUSIVE
на challenge_tasks. Пока GET вступившего игрока ожидал ответ, один запрос
Challenge к challenge_tasks ждал блокировки. В том же снимке pg_stat_activity
у Video Proof два соединения и ноль открытых транзакций по xact_start.
После снятия блокировки запрос завершился с PREVIEW. В каждой тестовой базе
зафиксирован один SELECT по предметным таблицам и ноль INSERT, UPDATE, DELETE.
После всех запросов video_capture_attempts содержит ноль строк.

EXPLAIN ANALYZE для [эквивалентного SQL](plan.md#чтение-для-подготовки)
на малом наборе показал четыре Index Scan и одну строку результата.
Это наблюдение не прогнозирует производительность под нагрузкой.
Процессы остановлены, временные файлы и кластер удалены.

### Конфигурация и ревью

В [шаблон](../../services/challenge-service/.env.example) и локальный файл добавлены
`CHALLENGE_GRPC_ADDRESS`, `CHALLENGE_GRPC_PORT`, `CHALLENGE_GRPC_CERTIFICATE`,
`CHALLENGE_GRPC_PRIVATE_KEY`, `CHALLENGE_GRPC_TRUST_CERTIFICATE`.
Локальный профиль уже задаёт loopback для HTTP. Для входящего gRPC используется
отдельный блок challenge.grpc. Скрипт выпустил только challenge-server.crt
и challenge-server-pkcs8.key. Содержимое прежних 18 файлов, включая CA и
challenge-client, и восьми других .env сверено по хешам. Старое содержимое
.env Challenge сохранено. Проверка OpenSSL подтвердила имя localhost.

Архитектор подтвердил границы чтения и необходимость права на конкретный RPC.
Два Java-разработчика реализовали доступ и транспорт независимо. Три роли
проверяли один снимок из 27 файлов до исправлений.

- Ревью кода выявило отсутствие обязательных настроек в стендах публикации
  и карточки. Добавлены тестовые пути и порты, включая отдельный gRPC-порт
  второго экземпляра в проверках 027 и 028.
- Инженер по тестированию выявил пропущенный доступ вступившего игрока
  и риск потери статусов из-за фильтра JPQL. Добавлены проверки через PostgreSQL
  для Веры и всех шести статусов участия в дуэли.
- Ревью безопасности не выявило дефектов. Локальные серверные сертификаты имеют
  общий CA и SAN localhost и 127.0.0.1. Проверка имени подтверждает локальный хост.
  Вывод о защите VPS из этого теста делать нельзя.

### Сборка и регрессии

Первый запуск verify завершил проверки Gateway, затем остановился в
GatewayChallengeDetailAcceptanceTest при старте Identity. Точная причина
завершения того процесса не установлена. После пересборки JAR зависимых
сервисов и исправления конфигурации стендов приёмка карточки прошла.

```powershell
.\mvnw.cmd -pl services/challenge-service,services/video-proof-service,services/gateway-service -am verify
.\mvnw.cmd -pl services/identity-service,services/accounts-service,services/coins-service,services/exercise-catalog-service -am -DskipTests package
.\mvnw.cmd -pl services/challenge-service,services/video-proof-service -am verify
.\mvnw.cmd -pl services/challenge-service -am "-Dfitness.localGrpcClientSmoke=true" "-Dtest=CoinReservationClientTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
python scripts/verify-challenge-grpc-bootstrap.py
python -X utf8 services/challenge-service/src/test/resources/acceptance/gateway_my_tasks.py
python -X utf8 services/challenge-service/src/test/resources/acceptance/cancelled_challenge_refunds.py
```

| Модуль | Успешные тесты без повторного счёта | Замечания SpotBugs |
| --- | ---: | ---: |
| gRPC Contracts | 5 | 0 |
| Gateway | 87 | 0 |
| Challenge | 224 | 0 |
| Video Proof | 78 | 0 |
| Всего | 394 | 0 |

В verify Challenge пропущены две условные проверки исходящего клиента Coins.
Отдельный прогон с локальными сертификатами прошёл для всех пяти тестов
CoinReservationClientTest. Итог сверён по отчётам Surefire, пропусков не осталось.
В Challenge добавлены 21 модульный сценарий, 5 проверок mTLS и 2 теста PostgreSQL.
Ещё шесть существующих сценариев 028 расширены проверкой допуска.

Отдельно прошли новая установка, добавление отсутствующей пары, сохранение
локальных значений и повторная инициализация. Стенд 028 подтвердил B01–B20
через Gateway с двумя экземплярами Challenge. На стенде 027 прошли проверки
возвратов, потери ответа Coins, позднего старта и сохранения сроков и резервов
после перезапуска Challenge. Временный CA использовался
только на тестовых стендах. Ротация реального комплекта не выполнялась.

## Самопроверка в IntelliJ IDEA

1. Обновить Maven-проект и проверить JDK 25.0.5. Запустить ChallengeTaskAccessGrpcServiceTest,
   MutualTlsIntegrationTest и MyTasksIntegrationTest. Последнему нужен Docker Desktop.
2. В MyTasksIntegrationTest открыть checksPublishedTaskForItsParticipantAcrossDayBoundary.
   Сравнить taskId в выдаче 028 и решении для вступившего игрока, посмотреть
   список sql в checkAccess после вызова сервиса.
3. В MutualTlsIntegrationTest проверить запрет второго метода с тем же сертификатом.
   Для локального запуска обоих сервисов использовать корень проекта как рабочий
   каталог и отдельные тестовые базы. При старте применяется Liquibase.

Проверки не охватывают выдачу разрешения на загрузку, создание попытки,
регистрацию устройства, Android, Flutter, S3, deployment или нагрузку.
