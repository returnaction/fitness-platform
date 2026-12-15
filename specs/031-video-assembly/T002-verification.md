# 031 · T002 · Постановка подтверждённой передачи в очередь

**Задача.** [T002](tasks.md#реализация) · [C1](spec.md#критерии-готовности).
Ветка `53-challenge-drafts-spec`, исходный SHA `ff355376f616d5a2640aeea7db39bae010ff677f`.
До работы дерево чистое, [T001](T001-verification.md) закрыта.
15 декабря 2026 года T002 выполнена. Все четыре пункта проверены.
[Независимое ревью](#независимое-ревью-и-исправление-инструкции) подтвердило готовность T002. Исправлена инструкция первого запуска.

**Изменения.** Video Proof сохраняет одну задачу вместе с подтверждением полного комплекта.
После commit диспетчер публикует только ID. PostgreSQL хранит срок повторной отправки,
поэтому отказ RabbitMQ или потеря сообщения не расходуют запуск сборки.
При старте восстанавливаются пропущенные задачи для старых передач.

**Проверки.** [Итоговый verify](#проверки-по-критериям) — PASS, 425 тестов Video Proof и
5 тестов gRPC-контрактов без ошибок и пропусков. SpotBugs после исправления не нашёл
замечаний. [Замер повтора](#дополнительный-замер) и [проверка регистрации](#регрессия-029) прошли.
Windows 11 x64, Docker Desktop Linux Engine 27.3.1, Eclipse Temurin 25.0.5,
Maven Wrapper 3.9.11, Spring Boot и Spring AMQP 4.1.2. Одноразовые PostgreSQL 17
и RabbitMQ 4.2.5 Alpine через Testcontainers 2.0.5. Данные синтетические.
Пользовательские БД, MinIO, запись Samsung и телефон не использовались.

**Ревью.** Critical. Архитектор проверил границу T002/T003. Три java_developer отвечали
за миграцию, создание задач и захват с проверкой сроков. Основной агент реализовал
настройки, расписания и RabbitMQ, провёл интеграцию и проверки. Flutter не затронут.
Независимые code_reviewer, test_engineer и security_reviewer проверили одну редакцию.
Блокирующих замечаний не было. По двум замечаниям P3 добавили проверку отсутствия
транзакции и видимости резерва в момент вызова реального publisher, а в отдельном
Python-стенде регистрации задали обоим новым расписаниям интервал 1 час после
стартового прохода. Это исключает их SQL из замера HTTP в общем журнале JVM.
В приложении и тестах очереди остались 5 и 30 секунд.

При первом `verify` прошли 424 теста Video Proof и 5 контрактных тестов.
SpotBugs 4.10.5.0 выявил `NP_PARAMETER_MUST_BE_NONNULL_BUT_MARKED_AS_NULLABLE` в
[ProcessingListener](../../services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/processing/messaging/ProcessingListener.java).
Проверили сигнатуру Spring AMQP 4.1.2 через `javap -v`. Если канал отсутствует,
ручное подтверждение невозможно. Теперь потребитель останавливается до обращения
к БД, это проверяет `doesNotClaimWithoutAnAcknowledgementChannel`.

**Git.** Для разрешённых commit и push в `53-challenge-drafts-spec` отобраны изменения
Video Proof, инструкция по схеме, этот отчёт и ссылка из tasks.md. Локальные `.env`,
временный замер и журналы в коммит не входят.

## Независимое ревью и исправление инструкции

Проверена [реализация T002](https://github.com/returnaction/fitness-platform/commit/d287350480a891455aa5684800612e4051472e48).
Исходный SHA исправления `d287350480a891455aa5684800612e4051472e48`. Режим Fast, без делегирования.

- **Итог ревью.** T002 принята. Подтверждение и создание задачи атомарны. Повтор и гонка клиента с фоном сохраняют одну задачу. Блокирующих дефектов в границах C1 не выявлено.
- **Исправление.** [Общая инструкция](../../LOCAL-SETUP.md#сборка-и-камера) пропускала настройку очереди. С пустым `VIDEO_PROOF_PROCESSING_WORK_DIR` сервис не запускается. Добавлены шаги первого и ежедневного запуска, уточнён [перенос настроек](../../local/video-processing/README.md#первый-запуск) в Video Proof. На существующем стенде все три значения совпали. Код и локальные настройки владельца сохранены.
- **Ограничение до T003.** Пока потребитель выключен, один ID может повторно попадать в очередь через 60 секунд. При 100 ожидающих сообщениях брокер отклоняет новые. Задачи остаются в БД, число попыток не растёт. [Интервал повтора](plan.md#доставка-задач) сохранён. При подключении обработчика в T003 проверить, что накопленные дубли не приводят к повторной сборке.

| Этап | Результат |
| --- | --- |
| Независимое ревью до исправления | 71/71. Настройки и обработка сообщений — 22. На отдельном PostgreSQL 17 — 49 проверок схемы, старта, загрузки и захвата задач, включая откат. Шесть тестов RabbitMQ проверены по коду и отчётам Maven. Повторный запуск с брокером недоступен из-за прав на канал Docker Desktop. |
| После исправления | В изолированной копии на Windows с PowerShell 7.7 проверены создание `.env` функцией `Update-LocalEnv`, команды первого запуска из README, папки `in` и `out` и совпадение 3/3 значений. Повтор сохранил оба файла. `docker compose -f local/video-processing/compose.yaml config --quiet` прошёл без запуска контейнеров. |
| Повтор тестов после исправления | 22/22 без пропусков. `ProcessingPropertiesTest` — 6, `ProcessingListenerTest` — 16. Maven 3.9.11 в режиме `-o` с [фильтром классов](#проверки-по-критериям), JDK 25, Mockito как Java-агент. В копии использованы ранее сгенерированные исходники gRPC из-за ограничения запуска protoc. Прикладной код и проверки тестов не менялись. |

## Границы и решения

- [Миграция 002](../../services/video-proof-service/src/main/resources/db/changelog/changes/002-video-processing.sql)
  добавляет [две таблицы](spec.md#video_processing_jobs) без изменения 001 и дополнительных индексов.
  На каждой передаче уникальны задача и принятый результат. В T002 таблица результатов
  остаётся пустой при штатной работе.
- [Общая транзакция 029](../../services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/upload/service/PartConfirmationTransactions.java)
  сохраняет части, `UPLOADED`, `COMPLETED` и `PENDING`. Использованы существующие
  блокировки и транзакционные методы Spring. Пропущенная вставка приводит к откату.
  Чтение состояния не создаёт задачу. [Заполнение при старте](../../services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/processing/service/ProcessingJobCreation.java)
  пропускает передачи с задачей или результатом. UUID генерирует сервис, повторную
  вставку исключает `ON CONFLICT (submission_id) DO NOTHING`.
- [Подбор](../../services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/processing/repository/ProcessingJobRepository.java)
  начинается с самого раннего срока и пропускает занятые строки. Каждая отправка резервируется
  отдельной транзакцией. Повтор разрешён через 60 секунд по часам PostgreSQL.
  [Диспетчер](../../services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/processing/scheduler/ProcessingScheduler.java)
  останавливает проход после первого отказа. Для локального стенда выбраны до 10 публикаций
  за проход, ожидание подтверждения до 5 секунд и до 100 ожидающих сообщений в очереди.
  Брокер отклоняет новые при заполнении. Общий health 029 не зависит от брокера.
- [Потребитель](../../services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/processing/messaging/ProcessingListener.java)
  берёт одно сообщение. Захват сверяет срок после блокировки, меняет номер попытки только
  при запуске. Для `RECONCILING` остаётся номер 5. Обработчик вне транзакции захвата
  возвращается после фиксации результата или следующего шага. При сбое канал закрывается
  без ACK. Проверки с ошибкой БД показали немедленный перезапуск потребителя, поэтому
  перед закрытием добавлена пауза в одну секунду вне транзакции.
- [Настройки](../../services/video-proof-service/README.md#очередь-сборки) добавлены в YAML,
  шаблон, тестовые окружения и локальный игнорируемый `.env`. Проверены порядок имён,
  сохранение старых значений и совпадение логина, пароля и каталога с Compose.
  Отдельные пути ключей T003 заданы без создания файлов и без расширения прав 029.
  Для публикации в RabbitMQ добавлен четвёртый поток планировщика, чтобы у задач БД
  оставался поток при ожидании трёх сетевых операций.

## Проверки по критериям

Команды из корня проекта в PowerShell. Перед каждым прогоном Testcontainers
в том же разрешённом локальном окружении выполняли `docker info`.
Для отдельных классов вместо `verify` использовали
`"-Dtest=ИменаКлассов" "-Dsurefire.failIfNoSpecifiedTests=false" test`.

```powershell
docker info --format '{{.ServerVersion}}'
.\mvnw.cmd -B -ntp -pl services/video-proof-service -am verify
```

| Критерий | Статус и обезличенное свидетельство |
| --- | --- |
| Миграция 001 → 002 | PASS. [VideoProofSchemaTest](../../services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/VideoProofSchemaTest.java) и [VideoProofServiceApplicationTest](../../services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/VideoProofServiceApplicationTest.java). Чистая БД, отдельная схема с UPLOADED и двумя частями 029, повтор без изменения истории и таблиц. Сверены столбцы, русские комментарии, 9 PK и 13 UNIQUE во всей прикладной схеме, оба FK RESTRICT, [положительные и отрицательные проверки](../../services/video-proof-service/src/test/resources/migration/verify-video-proof.sql). |
| Создание и повтор | PASS. [UploadUrlIntegrationTest](../../services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/upload/UploadUrlIntegrationTest.java), 33 сценария. HTTP и фон конкурируют за последнюю часть. Сохраняется одна задача с тем же ID при повторе. Подавление обновления попытки или вставки задачи даёт 503, сохраняются пять частей, UPLOADING и UPLOAD_STARTED. Повтор успешен. Проверены второй старт контекста, повтор заполнения и пропуск результата, UPLOADING, VERIFYING и FAILED. |
| Расписания и сроки | PASS. [ProcessingQueueIntegrationTest](../../services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/processing/messaging/ProcessingQueueIntegrationTest.java) проверяет имена методов Spring, первый запуск без задержки и fixed delay 5 и 30 секунд. В тесте расписание зарегистрировано, методы вызваны вручную. [ProcessingJobTransactionsTest](../../services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/processing/service/ProcessingJobTransactionsTest.java) проверяет SKIP LOCKED, ожидание блокировки, 15 минут владения, подбор только истёкших RUNNING, отсутствие шестого запуска. [ProcessingPropertiesTest](../../services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/processing/configuration/ProcessingPropertiesTest.java) отклоняет шесть неверных настроек. |
| Очередь и повтор | PASS. [ProcessingQueueIntegrationTest](../../services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/processing/messaging/ProcessingQueueIntegrationTest.java), настоящий брокер с [правами T001](../../local/video-processing/advanced.config). Подтверждение и возврат при удалении очереди, отказ при 101-м сообщении с сохранением первого, остановка и запуск брокера, потеря и повторная публикация. При заблокированном тестовом обработчике одна доставка без ACK и одна ожидающая, после фиксации RETRY_WAIT оба счётчика обнулились, обработчик вызван один раз. При откате первого захвата повторная доставка произошла без новой публикации. [ProcessingListenerTest](../../services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/processing/messaging/ProcessingListenerTest.java) проверяет формат v1, границу 1 КиБ, отказ без возврата для неизвестного ID и отсутствие ACK при сбое БД. |

### Дополнительный замер

PASS. Для замера на этом ПК временно добавили `ProcessingQueueIntegrationTest#verifiesRealRedispatchBoundary`.
Выполнили той же командой `test` с фильтром этого метода. В отличие от быстрой проверки
`republishesLostMessageOnlyWhenDue`, после получения и удаления первой доставки
не переносили срок вручную. Раз в секунду вызывали диспетчер и читали очередь.
Повтор получен через **60 699 мс** после удаления первой доставки. В БД проверены
интервал не менее 60 секунд, состояние PENDING и ноль запусков. Временный метод
удалён до итогового прогона, чтобы не добавлять минуту к каждой сборке.

### Регрессия 029

PASS. `python -B -X utf8 services/video-proof-service/src/test/resources/acceptance/registration_challenge.py`
на Python 3.14.10. Gateway, Identity, Accounts, Coins, две JVM Video Proof, отдельный
PostgreSQL 17 и временные сертификаты. Запущены готовые JAR стенда и JAR Video Proof
из первого прогона до исправления проверки канала. На этом стенде обработчик выключен.
HTTP 201 потребовал 3 SQL, 200, 429, 410 и 409 — по 2 SQL.
Гонки двух JVM дали 200/201 и 201/429. Использованы тестовые ключи, без Android.

### Что остаётся

N/A для T002. На штатном стенде без [обработчика T003](../../services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/processing/service/ProcessingWorker.java)
потребитель остановлен. Фактические сборка, хранение MP4, подтверждение остановки
медиапроцессов и изменение состояния после просрочки остаются открыты в T003.
Сквозная приёмка C1–C4 с устройством относится к T004.
