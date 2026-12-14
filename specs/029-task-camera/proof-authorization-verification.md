# T007.2 · Выдача разрешения на загрузку в Challenge

14 декабря 2026 года · Critical · `53-challenge-drafts-spec`. До изменений рабочее дерево было чистым, HEAD `e6385d0012f2a3f3c2f8e4c595a2f629d22139c0`. [T007.1](task-access-verification.md) принята по `c9b7928`. Прежний запрет второго RPC из этого отчёта относился к этапу T007.1.

## Что смотреть в IntelliJ IDEA

В Local Changes включите показ новых файлов. Начните с `beginProofUpload` в обработчике, затем перейдите к транзакции и двум запросам. Все пути Java ниже указаны от `io.github.returnaction.fitness.challenge` в [основном коде](../../services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge) и [тестах](../../services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge).

| Новый класс или интерфейс | Ответственность |
| --- | --- |
| `proof/service/ProofAuthorizationService.java` | Запускает выдачу и при конфликте UNIQUE один раз запрашивает результат после отката |
| `proof/service/ProofAuthorizationTransactions.java` | В отдельных методах с `@Transactional` выдаёт разрешение или восстанавливает решение |
| `proof/dto/ProofAuthorizationResult.java` | Передаёт исход и данные выданного разрешения обработчику gRPC |
| `proof/repository/ChallengeProofAuthorizationRepository.java` | Блокирует контекст игрока, ищет все совпадения и сохраняет запись |
| `proof/repository/projection/ProofTaskContext.java` | Расширяет TaskAccessRow идентификаторами участия и задания, номером дня и двумя JSON |
| `proof/entity/ChallengeProofAuthorizationEntity.java` | Представляет восемь полей и вычисляет срок передачи от дедлайна дня |
| `proof/mapper/ProofAuthorizationMapper.java` | Собирает разрешение v1 из записи и опубликованных условий без запроса к Catalog |

Изменены `access/grpc/ChallengeTaskAccessGrpcService.java`, `access/service/ChallengeTaskAccessService.java`, `shared/grpc/SecureGrpcServer.java` и `shared/grpc/ServiceAuthorizationInterceptor.java`. Оба RPC используют общий порядок проверки дня. Обработчик разбирает строки UUID один раз и сохраняет исходное написание operation_id в ответе. Ошибка разбора даёт INVALID_ARGUMENT до транзакции. При внутренней ошибке клиент получает INTERNAL без подробностей.

Добавлены [SQL 008](../../services/challenge-service/src/main/resources/db/changelog/changes/008-create-challenge-proof-authorizations.sql) и [changeset](../../services/challenge-service/src/main/resources/db/changelog/changes/008-create-challenge-proof-authorizations.yaml), изменён [master](../../services/challenge-service/src/main/resources/db/changelog/db.changelog-master.yaml). [Описание таблицы](spec.md#challenge_proof_authorizations) остаётся в спецификации. Все поля обязательны. Из пяти UUID первичный ключ — id, уникальны operation_id, submission_id и пара (participant_id, task_id). Два FK ведут к участию и заданию в Challenge. Два CHECK задают строгий порядок трёх TIMESTAMPTZ — upload_started_at < task_deadline_at < upload_deadline_at. Четыре индекса обеспечивают PK и UNIQUE. Снимки в таблицу не копируются.

Новые тесты — `access/grpc/BeginProofUploadGrpcTest.java`, `ProofAuthorizationIntegrationTest.java`, `ProofAuthorizationMigrationTest.java` и [фикстура](../../services/challenge-service/src/test/resources/migration/proof-task.sql). Обновлены `ChallengeServiceApplicationTest.java`, `access/grpc/ChallengeTaskAccessGrpcServiceTest.java` и `shared/grpc/MutualTlsIntegrationTest.java`. Документация — [AGENTS.md](../../AGENTS.md), [порты](../../services/README.md), [README Challenge](../../services/challenge-service/README.md), [spec](spec.md), [plan](plan.md), [tasks](tasks.md) и этот отчёт.

## Пример вызова

Синтетический пример в ProtoJSON для [контракта v1](../../contracts/proto/challenge-task-access-v1.proto). При повторе в 19:06 или после 20:05 возвращается тот же результат. Истекший срок не продлевается.

```json
{
  "operationId": "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
  "submissionId": "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
  "taskId": "22222222-2222-4222-8222-222222222222",
  "userId": "11111111-1111-4111-8111-111111111111"
}
```

```json
{
  "operationId": "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
  "outcome": "AUTHORIZED",
  "authorization": {
    "authorizationId": "cccccccc-cccc-4ccc-8ccc-cccccccccccc",
    "submissionId": "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
    "challengeId": "33333333-3333-4333-8333-333333333333",
    "participantId": "dddddddd-dddd-4ddd-8ddd-dddddddddddd",
    "taskId": "22222222-2222-4222-8222-222222222222",
    "uploadStartedAt": "2026-12-14T19:04:59.950Z",
    "taskDeadlineAt": "2026-12-14T19:05:00Z",
    "uploadDeadlineAt": "2026-12-14T20:05:00Z",
    "taskSnapshotVersion": 1,
    "taskSnapshot": {
      "dayNumber": 1, "exerciseId": 1, "variationId": 2,
      "exerciseName": "Push-ups", "variationName": "Standard",
      "description": "Standard push-ups.", "instructions": "Keep your body straight.",
      "target": {"metric": "REPETITIONS", "value": "10", "unit": "REP"}
    }
  }
}
```

## Транзакция и SQL

Оба экземпляра работают с одной PostgreSQL 17 в Testcontainers. В тесте это два контекста Spring Boot в одной JVM с отдельными пулами. Для подсчёта используется существующий `CommitFaultDriver`. Он записывает JDBC prepareStatement для текущего вызова. Команды управления транзакцией и проверочные запросы теста исключены.

| Сценарий | Последовательность прикладных команд |
| --- | --- |
| Новое разрешение | SELECT, SELECT, INSERT |
| Точный повтор, занятое задание, конфликт ID или истёкший срок | SELECT, SELECT |
| Нет задания или участия игрока в этом турнире | SELECT |
| Проигравший при гонке за operation_id или submission_id | SELECT, SELECT, неудачный INSERT, после отката SELECT, SELECT |

В READ COMMITTED первая выборка связывает задачу с участием игрока через день и турнир. `FOR SHARE OF c, d` защищает статус и расписание, `FOR UPDATE OF p` упорядочивает команды одного участника. После ожидания отдельный запрос видит зафиксированные разрешения. Полное совпадение обоих ключей, участия и задания восстанавливает запись. При совпадении только пары участник и задание результат UPLOAD_ALREADY_STARTED. Несколько строк или иное использование идентификатора дают OPERATION_ID_CONFLICT. В обоих случаях данные разрешения отсутствуют.

Только при отсутствии совпадений Challenge один раз читает Clock, отбрасывает доли микросекунды и проверяет день, срок и статусы. Hibernate назначает UUID новой сущности при persist. Маппер читает TaskSnapshot и отдельный TaskSnapshot.Target до commit. При ошибке чтения ответ с разрешением не уходит. После успешного завершения транзакции обработчик собирает ответ и один раз заполняет `operation_id` исходной строкой запроса. Ошибку 23505 распознаём по имени одного из трёх UNIQUE. Единственное повторное чтение в новой транзакции не выполняет INSERT.

Тесты держат блокировку до появления ожидающих транзакций в PostgreSQL. При решении в 19:04:59.950 часы переводятся на 19:05:00.010 до освобождения INSERT. Это управляемое время Challenge, фактическое время commit по часам СУБД не измеряется. Если первая проверка состоялась уже после ожидания в 19:05, новое разрешение не выдаётся. Для проверки потери ответа драйвер выполняет настоящий commit и имитирует обрыв до подтверждения. Другой экземпляр по тем же ID восстанавливает сохранённый UUID и срок. Отдельная ошибка CHECK при INSERT оставляет таблицу пустой.

## Участники и ревью

- Архитектор до реализации проверил порядок блокировок, конфликтов и фиксации. Обнаружил расхождение в плане с единым protobuf service. Исправили план, оба метода принимает существующий обработчик.
- Три Java-разработчика разделили сервер и модульные тесты, интеграцию двух экземпляров, проверки mTLS и миграции. Сборку и сопоставление результатов выполнял главный агент.
- Ревью кода не выявило функциональных дефектов. В `ChallengeTaskAccessGrpcService.java:60` оставили подстановку исходной строки operation_id. Сервис возвращает полный неизменяемый ответ с каноническим UUID, а при передаче через gRPC сохраняется и исходный регистр. Удаление подстановки меняло бы ответ. Модульные тесты проверяют верхний регистр при успехе и отказе.
- Инженер по тестированию обнаружил два пробела в `ProofAuthorizationIntegrationTest.java:189–208` исходного набора ревью. Несуществующее задание не проверяло защиту от повторного использования обоих ID для другого реального задания игрока. При двух совпадениях прежний пример допускал ошибочный выбор одной строки. Добавлены второе задание, проверка обеих строк без зависимости от порядка и приоритет конфликта над UPLOAD_ALREADY_STARTED. Повторное ревью подтвердило исправления.
- Ревью безопасности подтвердило ограничение двумя RPC и URI SAN Video Proof, проверку участия и отсутствие чужих данных в ответе при конфликте. На стороне будущего finish проверка источника user_id остаётся в T013.

## Проверки

На Temurin 25.0.5 предварительно собраны JAR для существующего приёмочного стенда. Команда package выполнила 617 успешных тестов из 620, ошибок и падений нет. Пропущены три опциональных теста соседних модулей — ProfileCreationClientLocalTest и WalletCreationClientLocalTest в Identity, LocalStepCaSmokeTest в Accounts. Эти показатели не складываются с verify.

```powershell
.\mvnw.cmd -B -ntp -pl services/gateway-service,services/identity-service,services/accounts-service,services/coins-service,services/exercise-catalog-service -am package
.\mvnw.cmd -B -ntp -pl services/challenge-service,services/video-proof-service -am "-Dfitness.localGrpcClientSmoke=true" verify
python -X utf8 scripts/verify-challenge-grpc-bootstrap.py
.\scripts\verify-markdown-links.ps1
git diff --check
```

Первый verify выявил, что в `ChallengeServiceApplicationTest.java:698` после добавления FK очистка тестовых данных не могла выполнить TRUNCATE перед 47 сценариями. В явный список добавлена новая таблица. В `BeginProofUploadGrpcTest.java:227` строгий Mockito обнаружил лишнюю настройку номера дня при нечитаемой цели. Инженер по тестированию подтвердил причину. Настройку перенесли в сценарии, которые читают снимок полностью. В первом прогоне Challenge было 48 ошибок подготовки и завершения тестов из 263. Один повторный запуск с ошибочным аргументом Maven завершился до тестов. После исправления команды выполнен полный verify без отключения проверок.

| Итоговый verify | Успешно | Пропущено | Падения | Ошибки | Дефекты SpotBugs |
| --- | ---: | ---: | ---: | ---: | ---: |
| grpc-contracts 0.1.2 | 5 | 0 | 0 | 0 | 0 |
| Challenge 0.1.2 | 263 | 0 | 0 | 0 | 0 |
| Video Proof 0.1.1 | 78 | 0 | 0 | 0 | 0 |
| Всего | 346 | 0 | 0 | 0 | 0 |

BUILD SUCCESS за 4 мин 30 с. В числе проверок Challenge прошли 23 модульных случая BeginProofUpload, 14 интеграционных случаев выдачи, 1 обновление схемы, 5 сценариев mTLS, 20 тестов обработчика CheckTaskAccess, 10 тестов ChallengeStartService (027), 24 MyTasksIntegrationTest (028) и приёмочный тест карточки через Gateway. В Video Proof прошли в том числе 26 тестов ChallengeAccessClient. Отдельная проверка подготовки сертификатов прошла в одноразовом каталоге.

[MutualTlsIntegrationTest](../../services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/shared/grpc/MutualTlsIntegrationTest.java) использует клиент из grpc-contracts, временный CA и настоящий сервер Challenge. С сертификатом Video Proof получены ALLOWED, AUTHORIZED и идентичный повтор. В БД проверен UUID сразу после ответа и на повторе. Другой доверенный сервис получает PERMISSION_DENIED. Без сертификата, с недоверенным сертификатом и при неверном имени сервера оба RPC отклонены транспортом. Записей при отказах нет. На пути клиент → mTLS → обработчик → сервис → репозиторий → PostgreSQL подмен нет. Внешние клиенты Accounts, Coins и Catalog заменены и не вызывались.

Тесты Spring создают схему с нуля с Hibernate validate. Отдельно Liquibase применяет 001–007, добавляет программу, применяет 008, проверяет типы, обязательность, ограничения, индексы и девять русских комментариев. После повторного запуска сохраняются строка разрешения и единственное применение 008. Для повтора с изменённым Catalog тест меняет ответ подменённого клиента и проверяет отсутствие вызовов. Реальный каталог не изменялся.

Для регрессии T007.1 отдельно запущены оба собранных JAR с локальными сертификатами, временными портами и двумя разными БД в одноразовом PostgreSQL 17. Запрос GET подготовки напрямую в Video Proof с тестовым JWT проходит через настоящий CheckTaskAccess по mTLS. Результат для участника — HTTP 200 PREVIEW, для постороннего — HTTP 404. После обоих GET разрешений в Challenge нет. Gateway и проверка подлинности JWT в этом прогоне не участвовали. Процессы и контейнер остановлены.

## Локальный запуск и границы

Для воспроизведения проверок нужны Docker Desktop, Temurin 25.0.5 и подготовленные локальные сертификаты для опциональных тестов клиента Coins. Команды приведены выше. [Инструкция Challenge](../../services/challenge-service/README.md#локальный-запуск) описывает запуск приложения. Настройки и сертификаты от T007.1 подходят. HTTP остаётся на 8083, gRPC на 127.0.0.1:9093. **Запуск обычного local-профиля с вашей БД применит 008 автоматически.** Для ревью без миграции достаточно тестов с Testcontainers.

В пользовательской БД миграций не было. Конфигурация, .env, сертификаты, HTTP Security и контракт 0.1.2 не менялись. Вызов из рабочего процесса Video Proof, восстановление SEALED, передача файлов, мобильный клиент, нагрузка и развёртывание не проверялись. Новая попытка при старте записи относится к T010.

Проверены 2342 локальные ссылки в 258 Markdown-файлах. `git diff --check` прошёл, в новых файлах завершающих пробелов нет.

**Приёмка.** Серверные критерии T007 проверены. T007.2 ожидает ревью владельца. T006 и T013 открыты. Работа остановлена до следующего разрешения.
