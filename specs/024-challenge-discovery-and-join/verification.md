# Проверка 024

Для локальной базы, создаваемой с нуля, цепочка миграций Challenge заканчивается на `006`. Упоминания `007` и `008` ниже относятся к прежним проверкам исправления накопленных данных. Сейчас `ChallengeJoinMigrationTest` проверяет переход со схемы публикации на схему вступления, сохранность данных публикации и ограничения попыток.

## T001. Совместимость контрактов

Проверены файлы ветки `53-challenge-drafts-spec` после коммита `45d115a`. Версии инструментов взяты из [requirements-validation.txt](../../contracts/openapi/requirements-validation.txt).

```powershell
python -m openapi_spec_validator contracts/openapi/challenge-v1.yaml
python -m openapi_spec_validator contracts/openapi/gateway-v1.yaml
```

Обе команды вернули OK. Индекс контрактов ссылается на оба файла. После разрешения ссылок четыре операции из [таблицы маршрутов](plan.md) совпали у Gateway и Challenge, включая методы, пути, operationId и схемы. Все три пути перечислены в protected-paths Gateway. Ошибка проверки сессии 503 identity_unavailable описана в общей политике Gateway.

JSON Schema Draft 2020-12 с проверкой форматов: прошли 28 проверок текущих примеров, 16 проверок примеров ответов публикации 021 и отдельная проверка SUCCEEDED с результатом вступления. Сравнение с коммитом 021 `ac7efe2` подтвердило сохранение HTTP-статусов и схем ответов прежних операций. Для успешного чтения операции добавлен второй допустимый тип результата. Старый результат публикации и новый результат вступления различаются обязательным полем status публикации, которое схема вступления запрещает.

SHA-256 вычислен по правилам TAKT (UTF-8 без BOM, переводы строк LF).

| Файл | SHA-256 |
|---|---|
| [contracts/openapi/challenge-v1.yaml](../../contracts/openapi/challenge-v1.yaml) | `2d57a22a6deffe1bc85a547980e40d5c21ba03b7c099fa989699e4c6bbf7469a` |
| [contracts/openapi/gateway-v1.yaml](../../contracts/openapi/gateway-v1.yaml) | `ecef6ee28f85d702ed124689522ad082608aa76755a47715bc3c3cba70b6eeca` |
| [contracts/README.md](../../contracts/README.md) | `a170b0fd130f23ecdc7a2e905134d088d59fc8e3bdab1169257fb103165ac8bf` |

Проверка выполнена на уровне контрактов. Сборка и сквозная проверка работающих сервисов относятся к T005.

## T002. Проверка с Docker на хосте

2 декабря 2026 года команда `.\mvnw.cmd -pl services/challenge-service -am verify` завершилась с BUILD SUCCESS. Docker Engine 27.3.1 доступен на хосте. В песочнице обращение к именованному каналу Docker Desktop вернуло Access is denied.

Challenge: 98 тестов учтено, 96 прошли, ошибок и падений нет, 2 условные проверки mTLS пропущены. ChallengeJoinMigrationTest выполнил 1 тест, ChallengeServiceApplicationTest — 32, без пропусков. Модуль gRPC-контрактов выполнил ещё 3 теста. [Локальный журнал сборки](../../services/challenge-service/target/t002-host-verify.log). Автоматический запуск TAKT остановился до ревью.

### Автоматический прогон TAKT и ревью T002

TAKT выполнил `host_tests` в запуске `20261201-213331-maven-module-services-challeng`. Maven завершился с кодом 0. В Challenge прошли 96 тестов из 98, 2 условных теста mTLS пропущены. ChallengeJoinMigrationTest и все 32 теста ChallengeServiceApplicationTest выполнились. Шаг review получил BUILD SUCCESS, результаты классов и патч семи файлов из review_paths. [Локальный вывод Maven](../../.takt/runs/host-verify-40542ae635fd40cda4316150623df2fa.log) · [Журнал TAKT](../../.takt/runs/20261201-213331-maven-module-services-challeng/logs/20261202-003331-ot685i.jsonl)

Ревьюер нашёл пробел: тест повторяет ключ игрока в том же челлендже, но должен также проверить повтор для другого челленджа. Иначе ошибочная уникальность по тройке (игрок, челлендж, ключ) может пройти тест. Итог ревью — blocked: вложенный Codex не смог самостоятельно прочитать рабочее дерево и сверить спецификацию. T002 открыта.

### T002 — повторное ревью завершено

TAKT выполнил host_tests → review (FIX_TEST) → test → host_tests → review (APPROVED). Тестировщик проверил уникальность ключа одного игрока между двумя челленджами и успешное вступление с новым ключом. Повторный Maven verify завершился успешно. В Challenge выполнено 96 тестов, 2 условных теста пропущены. Ревьюер сверил изменения в рабочем дереве с патчем повторной сборки. [Журнал TAKT](../../.takt/runs/20261201-213926-task-id-t002-task-t002-changes/logs/20261202-003926-zcjy0m.jsonl) · [Повторная сборка](../../.takt/runs/host-verify-bace29913b9b4ad380dc9becacb046e9.log).

## T003 — принято ревьюером

[Протокол TAKT](../../.takt/runs/20261201-220037-task-id-t003-task-t003-get-api/logs/20261202-010037-dwm3gw.jsonl)

### test

**Тесты T003 готовы для `host_tests`.** Команда из корня репозитория — `.\mvnw.cmd verify`.

- `ChallengeServiceApplicationTest` проверяет отбор до пагинации, учёт автора и участников `AWAITING_DECISION`, полную и безлимитную группы. Сценарий с курсором проверяет изменение состава выдачи между страницами и пустой ответ ровно в `scheduledAt`.
- Этот же класс проверяет `limit` по умолчанию и на допустимых границах, а также `400 invalid_request` для некорректных параметров.
- `JwtValidationTest` проверяет передачу `limit` и `cursor` через Gateway тестовому HTTP-серверу Challenge. При неактивной сессии ожидается `401`, при недоступности Identity — `503 identity_unavailable`. В обоих случаях запрос не должен дойти до Challenge.
- `RouteValidationTest` и `ChallengeHttpSecurityTest` обновлены для разрешённого GET и сохранения запрета на неподдерживаемые методы.

`git diff --check` прошёл. Maven и Docker-тесты в этой фазе не запускались. Результаты и число выполненных тестов подтвердит хостовый прогон.

### test

**Тесты T003 готовы к повторному `host_tests`.** В [ChallengePageResponseTest.java](C:/Projects/java/myappproject/services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/discovery/dto/ChallengePageResponseTest.java) добавлены две регрессионные проверки:

- `retainsOrderedItemsWhenTheSourceListChanges` проверяет `EI_EXPOSE_REP2` — после изменения исходного списка страница сохраняет прежние карточки и их порядок.
- `itemsCannotBeRemovedThroughTheAccessor` проверяет `EI_EXPOSE_REP` — попытка удалить карточку через `items()` вызывает `UnsupportedOperationException`.

После исправления конструктора SpotBugs для Challenge сообщил **0 находок и 0 ошибок**. `git diff --check` прошёл. Новые тесты ожидают хостового запуска `.\mvnw.cmd verify` из корня репозитория.

### review

**APPROVED — T003.** Защищённый `GET /api/v1/challenges` на ветке `53-challenge-drafts-spec` соответствует контракту. Проверены изменённые и новые файлы. Контрольные суммы спецификации, плана, задач и обоих контрактов совпали с заданием. Замечание предыдущего ревью закрыто в T002. Изменений Liquibase в T003 нет.

- **Доступ через Gateway.** Тесты подтвердили передачу Bearer и параметров страницы. При неактивной сессии Gateway возвращает `401`, при недоступности Identity — `503`. В обоих случаях Challenge не получает запрос. [JwtValidationTest.java](/C:/Projects/java/myappproject/services/gateway-service/src/test/java/io/github/returnaction/fitness/gateway/JwtValidationTest.java:373)
- **Отбор и пагинация.** Контроллер получает UUID из проверенного контекста и передаёт параметры страницы сервису. Репозиторий одним запросом отбирает `PUBLIC` и `OPEN`, исключает участие текущего игрока, проверяет вместимость и срок до ограничения выдачи. Сервис читает `limit + 1` строку и при наличии продолжения возвращает UUID последней выданной карточки. [ChallengeRepository.java](../../services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/program/repository/ChallengeRepository.java#L41) · [ChallengeQueryService.java](../../services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/discovery/service/ChallengeQueryService.java#L39)
- **Граничные случаи.** PostgreSQL-тесты обнаружат повтор карточки по курсору, выдачу полной группы, потерю места автора или участника `AWAITING_DECISION` при подсчёте и ошибку на границе срока. В тесте группа без верхнего предела видна за микросекунду до `scheduledAt` и исчезает ровно в срок при статусе `OPEN`. Группа, закрытая между запросами, исчезает со следующей страницы. Также проверены пустая страница, лимит по умолчанию `20`, допустимый `100` и ответ `400` на неверные параметры. [ChallengeServiceApplicationTest.java](/C:/Projects/java/myappproject/services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/ChallengeServiceApplicationTest.java:356)

Хостовый `mvnw.cmd verify` завершился `BUILD SUCCESS`. В Gateway прошли 50 из 50 тестов, в Challenge — 107 из 109. Два пропуска относятся к клиенту Coins. Сквозная приёмка с работающими сервисами предусмотрена в T005. [Журнал Maven](/C:/Projects/java/myappproject/.takt/runs/host-verify-15d352d22c084a73808ce87727b3350f.log:5762)

**Сбой инструмента.** PowerShell отклонил первоначальную команду чтения с фигурными скобками в пути. Повтор с явными путями вернул содержимое обоих документов.

## T004 — принято ревьюером

[Протокол TAKT](../../.takt/runs/20261202-075958-task-id-t004-task-t004-post-ap/logs/20261202-105958-p72a88.jsonl)

### test

**Тесты T004 готовы к `host_tests`.** Команда из корня репозитория — `.\mvnw.cmd verify` с Docker Desktop. `git diff --check` прошёл. Maven в этой фазе не запускался. Число прошедших и пропущенных тестов подтвердит хостовый прогон.

| Сценарий | Что проверяют тесты |
|---|---|
| Coins подтвердил чужой активный резерв | `ChallengeJoinTest` ожидает `409 stake_already_reserved` при повторе POST и `FAILED` с той же причиной при чтении операции. Проверка охватывает потерю ответа Coins и отсутствие вызова возврата чужого резерва. |
| Новый ключ при незавершённой попытке | Для публичной группы `ChallengeJoinTest` ожидает `409 join_in_progress`. Для приватной группы новый `JoinVisibilityTest` ожидает `challenge_not_found` на уровне сервиса. |
| Обновление существующих данных | `ChallengeJoinMigrationTest` применяет миграцию 008 к ранее сохранённому отказу и проверяет новый код, сохранность ID, ключа и окончательного статуса. |
| Запрос через Gateway | `JwtValidationTest` проверяет ответы `401` и `503` до обращения к Challenge, а при активной сессии — передачу Bearer-токена, ключа и POST с телом и без него. |
| Гонки, срок и восстановление | `ChallengeJoinTest` и `JoinDeadlineTest` покрывают последнее место, проверку времени под блокировкой, повтор ключа, потерю ответов и неопределённый исход `COMMIT`. |

В тестах Challenge ответы Coins моделируются. Проверка фактических балансов и проводок через работающие сервисы остаётся в T005.

### review

**FIX_CODE — T004.** Контроллер вступления принимает некорректный `Idempotency-Key` и передаёт команду в `ChallengeJoinService`. Ответственный — backend-разработчик. [ChallengeController.java:65](C:/Projects/java/myappproject/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/publication/controller/ChallengeController.java:65)

**Воспроизведение.** В MockMvc отправлен `POST /api/v1/challenges/{challengeId}/joins` с корректным `challengeId` и заголовком `Idempotency-Key: 1-1-1-1-1`. Фактический контроллер вызвал подставной сервис с ключом `00000001-0001-0001-0001-000000000001` и вернул `202`. Таким образом, две разные строки обозначают одну попытку, а запрос с ошибочным ключом может запустить резервирование. По контракту Challenge должен вернуть `400 invalid_request` до регистрации попытки и обращения в Coins. [Спецификация 024, строка 53](C:/Projects/java/myappproject/specs/024-challenge-discovery-and-join/spec.md:53) · [OpenAPI](C:/Projects/java/myappproject/contracts/openapi/challenge-v1.yaml:234)

**Критерий исправления.** Добавить в существующий тест проверки заголовка случай `1-1-1-1-1`. Проверить `400 invalid_request`, отсутствие строки попытки и вызовов Coins. Полная UUID-запись того же значения должна по-прежнему приниматься. [ChallengeJoinTest.java:354](C:/Projects/java/myappproject/services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/ChallengeJoinTest.java:354)

**Остальные результаты.** Хостовый Maven завершился `BUILD SUCCESS`. Прошли все 51 тест Gateway и все 18 тестов `ChallengeJoinTest`, включая гонку за последнее место, повтор после потери ответов резерва и возврата, а также восстановление после потери результата `COMMIT`. Отдельные тесты подтвердили проверку срока после блокировки и сокрытие непубличной группы. Миграции 007 и 008 обновляют только данные. Сквозная сверка балансов работающего Coins относится к T005. [Журнал Maven](C:/Projects/java/myappproject/.takt/runs/host-verify-2ef3cf277c7047ca8c9a6ccd62d2f089.log:6253) · [Границы T005](C:/Projects/java/myappproject/specs/024-challenge-discovery-and-join/tasks.md:116)

**Сбои инструментов.** Первые команды чтения с шаблонами путей и первый запуск Groovy через stdin завершились ошибками. Чтение и проверка MockMvc выполнены повторно успешно. `javap` также сообщил об ограничении доступа после вывода байткода. Результат HTTP-проверки получен отдельным запуском с кодом выхода 0.

### test

**Тесты T004 готовы к повторному `host_tests`.**

- `rejectsMissingMalformedOrRepeatedKeyBeforeReserving` проверяет, что `Idempotency-Key: 1-1-1-1-1` даёт `400 invalid_request`. Для этой группы число записанных попыток и вызовов Coins должно остаться нулевым. [ChallengeJoinTest.java](C:/Projects/java/myappproject/services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/ChallengeJoinTest.java:354)
- `acceptsFullUuidKeyAndReplaysItsCanonicalForm` проверяет полную запись того же UUID и UUID с заглавными буквами. Первый запрос и повтор должны вернуть `200 JOINED`, а Coins должен получить ровно один вызов резервирования. [ChallengeJoinTest.java](C:/Projects/java/myappproject/services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/ChallengeJoinTest.java:369)

`git diff --check` прошёл. Выполнение новых тестов ещё не подтверждено. Следующий шаг — `.\mvnw.cmd verify` из корня репозитория на хосте с Docker.

### review

**FIX_CODE — T004.** Проверка `Idempotency-Key` исправлена. Оба контроллера по-прежнему принимают сокращённый UUID в пути. По контракту они должны вернуть `400 invalid_request` до вызова сервиса. Ответственный — backend-разработчик. [Контракт вступления](C:/Projects/java/myappproject/contracts/openapi/challenge-v1.yaml:233) · [Контракт чтения операции](C:/Projects/java/myappproject/contracts/openapi/challenge-v1.yaml:294)

Дефект воспроизведён в MockMvc на текущих контроллерах с подставным сервисом. HTTP-статусы ниже получены в этой проверке.

| Запрос | Что произошло |
|---|---|
| `POST /api/v1/challenges/1-1-1-1-1/joins` с корректным ключом | Контроллер передал в `join` ID `00000001-0001-0001-0001-000000000001` и вернул `202`. При наличии такой группы запрос может начать резервирование. [ChallengeController.java:65](C:/Projects/java/myappproject/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/publication/controller/ChallengeController.java:65) |
| `GET /api/v1/challenge-operations/1-1-8000-1-1` | Контроллер передал в `status` ID `00000001-0001-8000-0001-000000000001` и вернул `200`. Некорректный путь дошёл до чтения операции. [ChallengeOperationController.java:32](C:/Projects/java/myappproject/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/publication/controller/ChallengeOperationController.java:32) |

Критерий исправления — оба запроса возвращают `400 invalid_request` до вызова `join` или `status`. Полные UUID должны по-прежнему приниматься независимо от регистра.

**Прежнее замечание закрыто.** Для сокращённого UUID в заголовке тест подтвердил `400`, отсутствие записи попытки и вызовов Coins. Полный ключ в верхнем регистре и его повтор в нижнем дают один резерв. [ChallengeJoinTest.java:354](C:/Projects/java/myappproject/services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/ChallengeJoinTest.java:354)

**Свежая сборка** завершилась `BUILD SUCCESS`. Прошли все 51 тест Gateway и все 20 тестов `ChallengeJoinTest`. Тест гонки подтверждает, что из двух игроков с резервами последнее место получает один. При потере ответа на возврат операция второго остаётся `PENDING`, повтор использует прежний ID возврата, а `challenge_full` становится окончательным после `RELEASED`. Миграции 007 и 008 обновляют существующие строки. Сквозная сверка балансов и проводок работающего Coins остаётся в T005. [Тест гонки](C:/Projects/java/myappproject/services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/ChallengeJoinTest.java:186) · [Журнал Maven](C:/Projects/java/myappproject/.takt/runs/host-verify-3710e610a0264b67a8681c0c0e61694e.log:6257) · [T005](C:/Projects/java/myappproject/specs/024-challenge-discovery-and-join/tasks.md:116)

### test

**T004 готова к повторному `host_tests`.** Регрессию с сокращёнными UUID проверяют три сценария.

- `rejectsShortChallengeIdBeforeReserving` ожидает `400 invalid_request` для `POST /api/v1/challenges/1-1-1-1-1/joins` и проверяет, что попытка не записана и вызовов Coins нет. [ChallengeJoinTest.java](C:/Projects/java/myappproject/services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/ChallengeJoinTest.java:356)
- `servesOwnerStatusAndHidesOtherOperations` ожидает `400 invalid_request` для сокращённых ID публикации и вступления. Для корректных чужого и неизвестного UUID тест по-прежнему требует одинаковый `404`. Полный ID публикации в верхнем регистре должен вернуть владельцу её результат. [ChallengeServiceApplicationTest.java](C:/Projects/java/myappproject/services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/ChallengeServiceApplicationTest.java:521)
- `joinsAndReadsOwnOperationWithUppercasePathIds` проверяет успешное вступление и чтение своей операции по полным UUID в верхнем регистре. [ChallengeJoinTest.java](C:/Projects/java/myappproject/services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/ChallengeJoinTest.java:367)

`git diff --check` прошёл. Maven в этой фазе не запускался. Команда для хостового прогона с Docker — `.\mvnw.cmd verify` из корня репозитория.

### review

**APPROVED — T004.** Оба замечания по UUID закрыты. Свежий хостовый `mvnw.cmd verify` завершился `BUILD SUCCESS`. Прошли все 51 тест Gateway и все 22 теста `ChallengeJoinTest`. В модуле Challenge прошёл 131 из 133 тестов, два пропуска относятся к `CoinReservationClientTest`. [Журнал Maven](C:/Projects/java/myappproject/.takt/runs/host-verify-07f4e3d81c9a402399ea4f5057f3cc72.log:6262)

- **Входные данные.** Сокращённый UUID в `challengeId`, `operationId` или `Idempotency-Key` даёт `400 invalid_request`. При некорректном POST попытка не записывается и Coins не вызывается. Полные UUID принимаются в обоих регистрах. Повтор ключа в другом регистре возвращает исходный результат с одним резервированием. [Проверка UUID пути](C:/Projects/java/myappproject/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/shared/web/ChallengePathBinding.java:16) · [Тесты вступления](C:/Projects/java/myappproject/services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/ChallengeJoinTest.java:356) · [Тест чтения операции](C:/Projects/java/myappproject/services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/ChallengeServiceApplicationTest.java:539)
- **Доступ.** Gateway проверяет сессию перед передачей запроса и передаёт Bearer и ключ для POST с телом и без него. Challenge ищет операцию по ID и владельцу. Тест сравнивает ответы для чужой и неизвестной операций и получает одинаковый `404 operation_not_found`. [Тест Gateway](C:/Projects/java/myappproject/services/gateway-service/src/test/java/io/github/returnaction/fitness/gateway/JwtValidationTest.java:408) · [Тест доступа](C:/Projects/java/myappproject/services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/ChallengeJoinTest.java:136)
- **Последнее место и возврат.** Challenge сохраняет попытку до обращения в Coins. Когда два игрока получают резерв, Challenge проверяет место и время под блокировкой. Победителю одной транзакцией записываются участие и успех. При потере ответа на возврат проигравший видит `PENDING`. Повтор использует прежние ID возврата и резерва. После `RELEASED` игрок получает окончательный `challenge_full`. [Транзакция подтверждения](C:/Projects/java/myappproject/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/join/service/JoinTransactions.java:117) · [Тест гонки](C:/Projects/java/myappproject/services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/ChallengeJoinTest.java:188)
- **Срок и восстановление.** Тесты различают истечение срока во время ожидания блокировки и поздний `COMMIT` после своевременной проверки. При потере результата `COMMIT` восстановление учитывает сохранённое состояние и оставляет ровно одного нового участника. [Тесты срока и восстановления](C:/Projects/java/myappproject/services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/ChallengeJoinTest.java:269)
- **Хранение.** Поля `ChallengeJoinOperationEntity` сопоставлены со столбцами `challenge_join_operations`. Миграции 007 и 008 обновляют существующие строки. Тест обновления схемы прошёл. [JPA-сущность](C:/Projects/java/myappproject/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/program/entity/ChallengeJoinOperationEntity.java:19) · [Результат теста миграции](C:/Projects/java/myappproject/.takt/runs/host-verify-07f4e3d81c9a402399ea4f5057f3cc72.log:3076)

**Остаётся для T005:** сквозная приёмка через работающие Gateway, Challenge и Coins с перезапуском и сверкой фактических балансов, резервов и проводок. [Границы T005](C:/Projects/java/myappproject/specs/024-challenge-discovery-and-join/tasks.md:116)

## T005 — принято ревьюером

[Протокол TAKT](../../.takt/runs/20261202-094439-task-id-t005-task-t005-mvnw-cm/logs/20261202-124439-33cvwn.jsonl)

### test

**Тесты T005 готовы к этапу `host_tests`.** Команда для хоста с Docker — `.\mvnw.cmd verify` из корня репозитория. T005 остаётся открытой до результата полного прогона.

Дополнен тест гонки за последнее место. После возврата ставки проигравшему победитель повторяет запрос с исходным ключом. Тест проверяет `200 JOINED` для того же челленджа, ровно двух участников вместе с автором и отсутствие дополнительных вызовов Coins. `git diff --check` прошёл. [Изменение в ChallengeJoinTest.java](C:/Projects/java/myappproject/services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/ChallengeJoinTest.java:220)

| Критерий | Проверка |
|---|---|
| Гонка и балансы | В журнале Gateway зафиксированы одно новое участие, 20 доступных и 10 в резерве у победителя, 30 и 0 у проигравшего. Coins зарегистрировал два вызова резерва и один возврат. |
| Граница срока | `ChallengeJoinTest` проверяет истечение срока при ожидании блокировки и фиксацию после срока при своевременном решении. `JoinDeadlineTest` проверяет точное равенство. |
| Потеря ответов и восстановление | `ChallengeJoinTest` проверяет повтор резерва и возврата, а также разрыв до и после `COMMIT`. Перезапуск и повтор после потери HTTP-ответа зафиксированы в локальной приёмке. |
| Выдача, доступ и публикация 021 | `JwtValidationTest` и `ChallengeServiceApplicationTest` покрывают маршрутизацию и выдачу. `ChallengeJoinTest` сравнивает ответы для чужой и неизвестной операции при одинаковом `requestId`. `ChallengeJoinMigrationTest` проверяет обновление схемы с данными публикации. |

Предыдущий Maven-прогон остановился в `accounts-service` из-за недоступности Docker. Для этого модуля записаны одна ошибка и 21 пропуск. Maven пропустил `challenge-service`, поэтому выполнение изменённого теста ещё не подтверждено. [Журнал Maven](C:/Projects/java/myappproject/target/t005-4839764f-observations/maven-verify.txt) · [Журнал приёмки Gateway](C:/Projects/java/myappproject/target/t005-4839764f-observations/gateway.txt)

### review

**FIX_TEST — T005. Ответственный — тестировщик.** Сквозная гонка за последнее место через Gateway с работающим Coins остаётся непроверенной.

Единственное изменение добавляет повторный POST победителя с исходным ключом. Тест обнаружит потерю сохранённого ответа `200 JOINED`, появление второго участника при повторе или лишний вызов Coins. Однако запрос проходит через MockMvc напрямую в Challenge, а резерв и возврат моделирует Mockito. Тест останется зелёным, даже если Coins неверно изменит баланс или создаст повторную проводку. Хостовый `.\mvnw.cmd verify` завершился `BUILD SUCCESS`. Все 22 теста `ChallengeJoinTest` прошли. [Тест гонки](services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/ChallengeJoinTest.java#L188) · [Журнал Maven](.takt/runs/host-verify-79ab1657629e4cf5b760c49c346b4046.log#L6289)

**Для закрытия замечания** воспроизвести через Gateway две параллельные заявки на одно место при исходных 30 монетах у каждого игрока и ставке 10. После резервирования обеих ставок и потери ответа на возврат проверить `PENDING` у проигравшего, затем `409 challenge_full` после подтверждения `RELEASED`. Зафиксировать состав из автора и победителя, доступный баланс и резерв победителя `20/10`, проигравшего `30/0`. Повторить оба POST с исходными ключами и сверить проводки до и после повтора. Сохранить команды, HTTP-ответы, идентификаторы операций и число вызовов. [Матрица приёмки](specs/024-challenge-discovery-and-join/plan.md#L59)

**Остальные неподтверждённые критерии сквозной приёмки** — выдача и маршрутизация через Gateway, проверка времени под блокировкой до, ровно в и после срока, поздняя фиксация и поздний HTTP-ответ, восстановление после потери ответов RPC и результата `COMMIT` с перезапуском. Также отсутствует запись сквозной проверки повторов ключей, отказа после пополнения при повторе старого ключа, одинакового `404` для чужой и неизвестной операций и регрессии публикации 021 на прежних данных. Запись проверки заканчивается результатами T004. [Критерии готовности](specs/024-challenge-discovery-and-join/spec.md#L98) · [Запись проверки](specs/024-challenge-discovery-and-join/verification.md#L154)

### test

**Замечание ревью по T005 закрыто.** Сквозной тест прошёл через работающие Gateway, Challenge и Coins на отдельном PostgreSQL. Код завершения — `0`. [Исполняемый тест](C:/Projects/java/myappproject/services/challenge-service/src/test/resources/acceptance/gateway_join_race.py) · [Фактические ответы и проводки](C:/Projects/java/myappproject/services/challenge-service/src/test/resources/acceptance/t005-gateway-observations.txt)

Оба игрока начали с 30 монет и зарезервировали по 10 до решения о последнем месте. Победитель получил `200 JOINED`. Проигравший получил `202 PENDING` после потери ответа Coins на возврат. Чтение его операции ещё показывало `PENDING`, когда Coins уже записал `RELEASED`. После перезапуска Challenge операция перешла в `FAILED`, а повтор POST вернул `409 challenge_full`.

| Результат после повтора обоих POST | Победитель | Проигравший |
|---|---:|---:|
| Доступно монет | 20 | 30 |
| В резерве попытки | 10 | 0 |
| Участие | Второе место после автора | Отсутствует |

Строки проводок до и после повтора совпали, включая идентификаторы. За весь сценарий JFR зафиксировал два вызова резервирования и два вызова возврата. Вторая попытка возврата оставила одну проводку возврата.

В журнал также включены результаты предыдущих сквозных проверок выдачи, границы срока, позднего HTTP-ответа, восстановления до и после `COMMIT`, доступа к чужой операции и публикации 021 после миграции. [Журнал приёмки](C:/Projects/java/myappproject/services/challenge-service/src/test/resources/acceptance/t005-gateway-observations.txt:31)

**Тесты готовы к `host_tests`.** Предыдущий хостовый `.\mvnw.cmd verify` завершился `BUILD SUCCESS`. Все 22 теста `ChallengeJoinTest` прошли, в других классах реактора было пять пропусков. Новый сквозной сценарий выполнен отдельно. Следующая проверка — повторный `.\mvnw.cmd verify` из корня репозитория. [Хостовый журнал](C:/Projects/java/myappproject/.takt/runs/host-verify-79ab1657629e4cf5b760c49c346b4046.log:6289)

### review

**FIX_TEST — T005.** Ответственный — тестировщик. Остался один сценарий сквозной приёмки: исключение уже вступившего игрока из персональной выдачи, пока в группе ещё есть место. [Критерий готовности](specs/024-challenge-discovery-and-join/spec.md#L100)

В сохранённом прогоне запрос списка после гонки выполнил проигравший. К этому моменту группа на двоих была заполнена автором и победителем. Пустая выдача подтверждает фильтр вместимости, но такой результат получится и при ошибке в фильтре участия. Для закрытия замечания достаточно через Gateway вступить вторым игроком в открытую группу на троих и сохранить два ответа `GET /api/v1/challenges`. У вступившего игрока карточка должна исчезнуть, а у третьего — остаться с `joined: 2` и `maxParticipants: 3`. [Команды прогона](target/t005-4839764f-observations/commands.txt#L117) · [Фактические ответы](target/t005-4839764f-observations/gateway.txt#L21)

**Предыдущее замечание о денежной гонке закрыто.** После двух резервов по 10 последнее место получил один игрок. После потери ответа на возврат проигравший увидел `PENDING`, а после перезапуска Challenge и подтверждения возврата — `challenge_full`. Итоговые балансы составили `20/10` и `30/0`. Зафиксированы два вызова резервирования и два вызова возврата при одной проводке возврата. Повтор обоих POST сохранил состав и все четыре исходные проводки, включая резерв автора. Свежий Maven `verify` завершился `BUILD SUCCESS`, прошли все 51 тест Gateway и все 22 теста `ChallengeJoinTest`. [Сквозная гонка](services/challenge-service/src/test/resources/acceptance/t005-gateway-observations.txt#L7) · [Журнал Maven](.takt/runs/host-verify-4af6c83488d94430a968a431aef1be44.log#L6258)

**Прочие результаты.** Журналы подтверждают проверку под блокировкой до, ровно в и после срока, поздний HTTP-ответ, восстановление после потери ответов RPC и результата `COMMIT`, одинаковый `404 operation_not_found` для чужой и неизвестной операций и чтение публикации 021 после обновления схемы. Полные команды и ответы этих проверок находятся в игнорируемом `target/`. Для сохранения результатов T005 нужно перенести их в материалы приёмки или приложить к отчёту до очистки каталога сборки. [Наблюдения](services/challenge-service/src/test/resources/acceptance/t005-gateway-observations.txt#L31) · [Команды](target/t005-4839764f-observations/commands.txt#L21)

**Сбои инструментов.** В ранних попытках зафиксированы ошибка вызова функции Python, отсутствие зависимости Liquibase CLI, ошибка побайтового сравнения ответов с разными `requestId` и ошибка кодировки консоли. Последующие прогоны дали результаты соответствующих проверок. [Журнал повторов](target/t005-4839764f-observations/commands.txt#L19)

### test

**Замечание T005 закрыто.** Сквозной тест `verify_member_visibility` прошёл через Gateway на изолированном PostgreSQL. До вступления оба игрока видели одну и ту же группу с одним занятым местом из трёх. После `200 JOINED` вступивший игрок получил `200` с пустым `items`, а третий игрок по-прежнему видел эту группу с `joined: 2` и `maxParticipants: 3`. Код завершения теста — `0`. [Исполняемый тест](C:/Projects/java/myappproject/services/challenge-service/src/test/resources/acceptance/gateway_join_discovery.py:20) · [Фактические HTTP-ответы](C:/Projects/java/myappproject/services/challenge-service/src/test/resources/acceptance/t005-gateway-observations.txt:110)

Полные команды и ответы предыдущей приёмки сохранены в тестовых материалах. Их SHA-256 совпадают с исходными журналами в `target`. [Команды](C:/Projects/java/myappproject/services/challenge-service/src/test/resources/acceptance/t005-gateway-commands.txt) · [Ответы](C:/Projects/java/myappproject/services/challenge-service/src/test/resources/acceptance/t005-gateway-responses.txt)

**Готово к `host_tests`.** Предыдущий хостовый `.\mvnw.cmd verify` завершился `BUILD SUCCESS`. После добавления нового сценария полный Maven-прогон ещё предстоит. Команда для хоста — `.\mvnw.cmd verify` из корня репозитория. [Журнал предыдущего прогона](C:/Projects/java/myappproject/.takt/runs/host-verify-4af6c83488d94430a968a431aef1be44.log:6258)

### review

**APPROVED — T005.** Оба замечания предыдущих ревью закрыты. Свежий хостовый `.\mvnw.cmd verify` завершился `BUILD SUCCESS`. Прошли все 51 тест Gateway и все 22 теста `ChallengeJoinTest`. В реакторе пропущены пять условных тестов. Все критерии T005 подтверждены материалами локальной приёмки. [Журнал Maven](.takt/runs/host-verify-2f55f0a463d84e72952de598ea0eca28.log#L6258)

- **Персональная выдача.** До вступления оба игрока видели группу с одним участником из трёх. После `200 JOINED` вступивший получил пустой список, а сторонний игрок увидел ту же группу с двумя участниками из трёх. Свободное место сохранялось в обоих запросах. [Ответы Gateway](services/challenge-service/src/test/resources/acceptance/t005-gateway-observations.txt#L115)
- **Последнее место и деньги.** При исходных 30 монетах и ставке 10 место получил один игрок. У победителя осталось 20 доступных и 10 в резерве, у проигравшего после возврата — 30 и 0. При потере ответа на возврат операция оставалась `PENDING`. После перезапуска Challenge повторил возврат и зафиксировал `challenge_full`. Два вызова возврата создали одну проводку. Повтор обоих POST сохранил состав и проводки. [Ответы, балансы и число вызовов](services/challenge-service/src/test/resources/acceptance/t005-gateway-observations.txt#L7)
- **Срок, восстановление и совместимость.** Истечение срока при ожидании блокировки привело к возврату ставки. Проверка до срока сохранила участие при поздней фиксации и позднем HTTP-ответе. Зафиксированы также отказ ровно в срок, восстановление после потери ответов RPC и результата `COMMIT`, одинаковый `404 operation_not_found` для чужой и неизвестной операций и успешное чтение публикации 021 после миграции. [Результаты приёмки](services/challenge-service/src/test/resources/acceptance/t005-gateway-observations.txt#L50)

**Сбои инструментов.** В промежуточных прогонах возникли ошибки Python, кодировки консоли, запуска Liquibase CLI и побайтового сравнения ответов с разными `requestId`. Результаты повторных проверок сохранены вместе с полными командами и ответами. [Команды](services/challenge-service/src/test/resources/acceptance/t005-gateway-commands.txt#L19) · [Ответы](services/challenge-service/src/test/resources/acceptance/t005-gateway-responses.txt#L325)

## T006 — принято ревьюером

[Протокол TAKT](../../.takt/runs/20261202-105553-task-id-t006-task-t006/logs/20261202-135553-zvts09.jsonl)

### audit

**T006 готова к ревью и приёмке владельцем. Все шесть критериев спецификации 024 подтверждены локальными проверками.** Обязательных сценариев без результата и открытых блокеров не выявлено. Аудит выполнен по сохранённым командам, HTTP-ответам, данным PostgreSQL и журналу хостовой сборки на ветке `53-challenge-drafts-spec`. Контрольные суммы `spec.md`, `plan.md` и `tasks.md` совпали с заданием T006. [Критерии готовности](C:/Projects/java/myappproject/specs/024-challenge-discovery-and-join/spec.md:98)

| Критерий | Наблюдаемый результат |
|---|---|
| 1. Персональная выдача через Gateway | Автор получил пустой список, другой игрок увидел группу. После вступления в группу на троих карточка исчезла у вступившего, а третий игрок по-прежнему видел её с `joined: 2` и `maxParticipants: 3`. Проверены пустая страница, продолжение по курсору без повтора, исключение полной и закрытой групп и выдача группы с `maxParticipants: null`. [Команды проверки](C:/Projects/java/myappproject/services/challenge-service/src/test/resources/acceptance/t005-gateway-commands.txt:96) · [Ответы персональной выдачи](C:/Projects/java/myappproject/services/challenge-service/src/test/resources/acceptance/t005-gateway-observations.txt:115) |
| 2. Ставка и идемпотентность | При исходных 30 монетах и ставке 10 успешное вступление дало одну запись участника и один активный резерв. У победителя осталось 20 доступных и 10 в резерве, у проигравшего после возврата — 30 и 0. Последовательные повторы сохранили все идентификаторы проводок. Параллельный повтор с тем же ключом вернул тот же `operationId` и завершился одной проводкой резерва игрока. [Проводки до и после повтора](C:/Projects/java/myappproject/services/challenge-service/src/test/resources/acceptance/t005-gateway-observations.txt:13) · [Параллельный повтор](C:/Projects/java/myappproject/services/challenge-service/src/test/resources/acceptance/t005-gateway-responses.txt:260) |
| 3. Срок под блокировкой | Решение до `scheduledAt` сохранило место и дало `200 JOINED`, хотя фиксация и HTTP-ответ произошли после срока. При точном равенстве получен `409 scheduled_start_passed`. Когда срок истёк в ожидании блокировки, Coins подтвердил `RELEASED`, операция завершилась отказом, баланс восстановился до 30/0. [Время решения, фиксации и ответа](C:/Projects/java/myappproject/services/challenge-service/src/test/resources/acceptance/t005-gateway-observations.txt:53) |
| 4. Последнее место и нехватка средств | Два игрока зарезервировали по 10 на одно место. В составе остались автор и один победитель. Проигравший увидел `PENDING`, затем после подтверждения возврата — `challenge_full`. Два вызова возврата создали одну проводку. В отдельном сценарии после пополнения старый ключ повторил `409 insufficient_coins`, новый дал `200 JOINED`. [Гонка и возврат](C:/Projects/java/myappproject/services/challenge-service/src/test/resources/acceptance/t005-gateway-observations.txt:7) · [Пополнение и повтор](C:/Projects/java/myappproject/services/challenge-service/src/test/resources/acceptance/t005-gateway-commands.txt:198) |
| **5. Реализовано.** Потеря ответа и восстановление | Проверены потеря ответов Coins на резерв и возврат, разрыв HTTP-соединения после отправки POST и потеря результата `COMMIT`. При разрыве до фиксации в базе сразу наблюдалось 0 новых участников, после фиксации — 1. После восстановления обе попытки вступления дали `SUCCEEDED` с одним новым участником и сохранённой ставкой. Повтор POST вернул `200 JOINED`. [Ответы, состояния БД и число RPC](C:/Projects/java/myappproject/services/challenge-service/src/test/resources/acceptance/t005-gateway-observations.txt:72) |
| 6. Доступ к операции и совместимость с 021 | Владелец прочитал промежуточный и окончательный статусы. Для чужого и неизвестного UUID Gateway вернул `404 operation_not_found` с одинаковыми кодом, сообщением и деталями. Различался только `requestId` отдельных запросов. После обновления схемы с пяти до восьми changeset прежняя публикация 021 сохранила результат `OPEN/JOINED` и участие автора. Для новой публикации подтверждены `202 PENDING`, последующий `SUCCEEDED`, повторный `201` и один резерв автора на 10. [Обновление данных 021](C:/Projects/java/myappproject/services/challenge-service/src/test/resources/acceptance/t005-gateway-observations.txt:99) · [Публикация и проверка доступа](C:/Projects/java/myappproject/services/challenge-service/src/test/resources/acceptance/t005-gateway-responses.txt:315) |

**Совместимость контрактов подтверждена отдельно.** В T001 сверены четыре операции Gateway и Challenge, 28 проверок текущих примеров, 16 проверок ответов публикации 021 и пример успешного вступления. После изменения контракта Challenge в T005 повторно провалидированы оба OpenAPI-файла, а по схемам Challenge проверены 25 примеров и 82 ответа. Текущий SHA-256 Challenge совпадает с записью T005, Gateway — с записью T001. [Проверка T001](C:/Projects/java/myappproject/specs/024-challenge-discovery-and-join/verification.md:3) · [Проверка T005](C:/Projects/java/myappproject/services/challenge-service/src/test/resources/acceptance/t005-gateway-commands.txt:10)

**Сборка и пропуски.** Последний хостовый `.\mvnw.cmd verify` завершился `BUILD SUCCESS`. Прошли 51 из 51 теста Gateway и 22 из 22 `ChallengeJoinTest`. В реакторе пропущены пять условных проверок локальной конфигурации сертификатов. [Журнал Maven](C:/Projects/java/myappproject/.takt/runs/host-verify-2f55f0a463d84e72952de598ea0eca28.log:6258)

- В Identity пропущены `ProfileCreationClientLocalTest` и `WalletCreationClientLocalTest`, в Accounts — `LocalStepCaSmokeTest`. Подключения с сертификатами локального Step CA этими тремя тестами не подтверждены. [Identity](C:/Projects/java/myappproject/.takt/runs/host-verify-2f55f0a463d84e72952de598ea0eca28.log:821) · [Accounts](C:/Projects/java/myappproject/.takt/runs/host-verify-2f55f0a463d84e72952de598ea0eca28.log:1323)
- В `CoinReservationClientTest` пропущены создание клиента из локальных настроек и вызов обоих методов через mTLS с этой конфигурацией. Сквозная приёмка проверила резерв и возврат с временными сертификатами на изолированном PostgreSQL. [Пропуски Challenge](C:/Projects/java/myappproject/.takt/runs/host-verify-2f55f0a463d84e72952de598ea0eca28.log:5479) · [Условия стенда](C:/Projects/java/myappproject/services/challenge-service/src/test/resources/acceptance/t005-gateway-commands.txt:14)

В T006 сборка и стенд повторно не запускались. Ранние сбои Docker, доступа к кэшу Maven, Python, Liquibase CLI, кодировки и сравнения разных `requestId` закрыты последующими прогонами. Решение о приёмке остаётся за владельцем.

### review

**Ревью T006 пройдено. Все шесть критериев готовности спецификации 024 подтверждены локальными проверками.** Отчёт готов к приёмке владельцем. Зависимость T005 прошла ревью. Ветка — `53-challenge-drafts-spec`. SHA-256 файлов `spec.md`, `plan.md` и `tasks.md`, рассчитанные с окончаниями строк LF по правилам TAKT, совпадают с заданием. [Критерии готовности](C:/Projects/java/myappproject/specs/024-challenge-discovery-and-join/spec.md:98) · [Результат T005](C:/Projects/java/myappproject/specs/024-challenge-discovery-and-join/verification.md:225)

| Критерий | Фактический результат и свидетельства |
|---|---|
| 1. Персональная выдача через Gateway | Автор получил пустой список. Два других игрока увидели группу с одним участником из трёх. После вступления одного из них его список стал пустым, а второй по-прежнему видел группу с `joined: 2` и `maxParticipants: 3`. Это проверяет исключение участника, пока свободное место ещё есть. Также подтверждены пустая страница, продолжение по курсору без повтора, исключение полной и закрытой групп и выдача группы без верхнего предела. [Ответы трём игрокам](C:/Projects/java/myappproject/services/challenge-service/src/test/resources/acceptance/t005-gateway-observations.txt:115) · [Проверка страниц и фильтров](C:/Projects/java/myappproject/services/challenge-service/src/test/resources/acceptance/t005-gateway-commands.txt:191) |
| 2. Ставка и идемпотентность | При исходных 30 монетах и ставке 10 успешное вступление создало одну запись участника и один активный резерв. У победителя осталось 20 доступных монет и 10 в резерве, у проигравшего после возврата — 30 и 0. Повтор обоих POST сохранил идентификаторы всех проводок. При параллельном повторе с тем же ключом оба ответа `202` содержали один `operationId`, а в журнале Coins осталась одна проводка резерва игрока. [Проводки до и после повтора](C:/Projects/java/myappproject/services/challenge-service/src/test/resources/acceptance/t005-gateway-observations.txt:13) · [Ответы и резерв при параллельном повторе](C:/Projects/java/myappproject/services/challenge-service/src/test/resources/acceptance/t005-gateway-responses.txt:260) |
| 3. Срок вступления под блокировкой | Когда проверка прошла до `scheduledAt`, игрок получил место и `200 JOINED`, хотя транзакция завершилась и HTTP-ответ пришёл после срока. При точном равенстве времени получен `409 scheduled_start_passed`. Когда срок истёк в ожидании блокировки, Coins подтвердил `RELEASED`, Challenge завершил операцию отказом, а баланс вернулся к 30 доступным монетам и нулевому резерву. [Время решения, состояния операции и баланс](C:/Projects/java/myappproject/services/challenge-service/src/test/resources/acceptance/t005-gateway-observations.txt:53) |
| 4. Последнее место и повтор после пополнения | Два игрока зарезервировали по 10 монет на последнее место. В составе остались автор и один новый участник. После потери ответа на возврат операция проигравшего оставалась `PENDING`. После перезапуска Challenge и подтверждения возврата она перешла в `FAILED`, а повтор POST вернул `409 challenge_full`. Два вызова возврата дали одну проводку. В отдельной проверке после пополнения старый ключ воспроизвёл `409 insufficient_coins`, а новый дал `200 JOINED`. [Гонка, состав и проводки](C:/Projects/java/myappproject/services/challenge-service/src/test/resources/acceptance/t005-gateway-observations.txt:7) · [Пополнение и повтор](C:/Projects/java/myappproject/services/challenge-service/src/test/resources/acceptance/t005-gateway-commands.txt:197) |
| **5. Реализовано.** Потеря ответа и восстановление | Проверены потеря ответов Coins на резерв и возврат, разрыв HTTP-соединения после отправки POST и неизвестный результат `COMMIT`. Сразу после сбоя до фиксации в БД было 0 новых участников, после сбоя за точкой фиксации — 1. После восстановления в каждом из двух прогонов операция завершилась `SUCCEEDED` с одним новым участником и сохранённой ставкой. Повтор POST вернул `200 JOINED`. [Состояния БД, ответы и число RPC](C:/Projects/java/myappproject/services/challenge-service/src/test/resources/acceptance/t005-gateway-observations.txt:72) · [Разрыв HTTP и повтор](C:/Projects/java/myappproject/services/challenge-service/src/test/resources/acceptance/t005-gateway-commands.txt:204) |
| 6. Доступ к операции и совместимость с 021 | Владелец прочитал промежуточный и окончательный статусы. Для чужого и неизвестного UUID Gateway вернул `404 operation_not_found`. Код, сообщение и детали совпали, отдельные запросы получили разные `requestId`. После обновления схемы с пяти до восьми changeset прежняя публикация 021 сохранила `OPEN/JOINED` и участие автора. Для новой публикации зафиксированы `202 PENDING`, затем `SUCCEEDED`, повторный `201` и один резерв автора на 10 монет. [Данные 021 после обновления](C:/Projects/java/myappproject/services/challenge-service/src/test/resources/acceptance/t005-gateway-observations.txt:99) · [Публикация и ответы Gateway](C:/Projects/java/myappproject/services/challenge-service/src/test/resources/acceptance/t005-gateway-responses.txt:315) |

**Совместимость контрактов.** В T001 сверены методы, пути, `operationId` и схемы четырёх операций Gateway и Challenge. Прошли 28 проверок текущих примеров, 16 проверок примеров ответов публикации 021 и проверка успешного результата вступления. В T005 оба OpenAPI-файла прошли повторную валидацию, по схемам Challenge проверены 25 примеров и 82 ответа. Текущий SHA-256 Challenge совпал с записью T005, Gateway — с записью T001. [Сравнение с 021](C:/Projects/java/myappproject/specs/024-challenge-discovery-and-join/verification.md:12) · [Валидация T005](C:/Projects/java/myappproject/services/challenge-service/src/test/resources/acceptance/t005-gateway-commands.txt:10)

**Сборка, пропуски и границы проверки.** Последний хостовый `.\mvnw.cmd verify` завершился `BUILD SUCCESS`. Прошли все 51 тест Gateway и все 22 теста `ChallengeJoinTest`. В реакторе пропущены пять условных проверок. [Журнал Maven](C:/Projects/java/myappproject/.takt/runs/host-verify-2f55f0a463d84e72952de598ea0eca28.log:6258)

- В Identity пропущены `ProfileCreationClientLocalTest` и `WalletCreationClientLocalTest`, в Accounts — `LocalStepCaSmokeTest`. Подключения этих клиентов с сертификатами локального Step CA остались непроверенными в данном прогоне. [Identity](C:/Projects/java/myappproject/.takt/runs/host-verify-2f55f0a463d84e72952de598ea0eca28.log:821) · [Accounts](C:/Projects/java/myappproject/.takt/runs/host-verify-2f55f0a463d84e72952de598ea0eca28.log:1323)
- В `CoinReservationClientTest` пропущены создание клиента из локальных настроек и вызов обоих методов через mTLS с этой конфигурацией. Сквозная приёмка подтвердила резерв и возврат на стенде с временными сертификатами и изолированными базами PostgreSQL. [Пропуски Challenge](C:/Projects/java/myappproject/.takt/runs/host-verify-2f55f0a463d84e72952de598ea0eca28.log:5479) · [Конфигурация стенда](C:/Projects/java/myappproject/services/challenge-service/src/test/resources/acceptance/t005-gateway-commands.txt:14)

T006 — сверка сохранённых результатов T005. Повторного запуска сборки и стенда в T006 не было. Для каждого обязательного критерия найден фактический результат. Решение о приёмке спецификации остаётся за владельцем.

## Приёмка владельцем

2026-12-02 владелец принял T001–T006. Позднее карточка челленджа вошла в 024 отдельной задачей T007.

## T007 — локальная проверка карточки

Таблица `challenges` допускает только видимость `PUBLIC`. Чтение карточки по ID проверяет статус группы. Сквозная проверка ответа `404` для существующей приватной группы станет возможна при расширении схемы. [Ограничение таблицы](../../services/challenge-service/src/main/resources/db/changelog/changes/001-create-challenges.sql) · [Чтение карточки](../../services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/discovery/service/ChallengeQueryService.java)

Сквозной `GatewayChallengeDetailAcceptanceTest` прошёл через Gateway. Для группы из 200 участников проверены один RPC в Accounts, порядок и содержимое полного состава и отметка автора. Для группы в ACTIVE проверено получение 111 000 профилей одним RPC. При неполном ответе, отсутствии профиля или недоступности Accounts проверялся `503 profile_unavailable`. [Сценарий проверки](../../services/challenge-service/src/test/resources/acceptance/gateway_challenge_detail.py)

После локального сброса владелец подтвердил запуск Challenge с миграциями 001–006.

## Итог 024

2026-12-09 по решению владельца спецификации присвоен статус `implemented`. T001–T006 приняты 2026-12-02. Для карточки T007 сохранён успешный сквозной прогон. [Поэлементный результат приёмки](spec.md#критерии-готовности)

- [ ] **Не выполнено.** Логирование вызова Accounts и технический сигнал при `NOT_FOUND` отложены. Ответ `503 profile_unavailable` и успешное чтение после восстановления профиля проверены.
- [ ] **Не выполнено.** Проверка видимости при чтении карточки и сквозной `404` для существующей `PRIVATE`-группы. Сейчас БД разрешает создавать только `PUBLIC`.
- [ ] **Не подтверждено для итоговой версии.** Полный прогон `mvnw.cmd verify`. В имеющемся отчёте `ChallengeJoinTest` также нет двух методов проверки карточки: отказа до запроса профилей и одновременного вступления при чтении состава. Оба теста есть в [ChallengeJoinTest](../../services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/ChallengeJoinTest.java).
