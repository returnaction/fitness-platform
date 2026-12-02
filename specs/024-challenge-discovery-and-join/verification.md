# Проверка 024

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

**Тесты T003 готовы к повторному `host_tests`.** В [ChallengePageTest.java](C:/Projects/java/myappproject/services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/discovery/dto/ChallengePageTest.java) добавлены две регрессионные проверки:

- `retainsOrderedItemsWhenTheSourceListChanges` проверяет `EI_EXPOSE_REP2` — после изменения исходного списка страница сохраняет прежние карточки и их порядок.
- `itemsCannotBeRemovedThroughTheAccessor` проверяет `EI_EXPOSE_REP` — попытка удалить карточку через `items()` вызывает `UnsupportedOperationException`.

После исправления конструктора SpotBugs для Challenge сообщил **0 находок и 0 ошибок**. `git diff --check` прошёл. Новые тесты ожидают хостового запуска `.\mvnw.cmd verify` из корня репозитория.

### review

**APPROVED — T003.** Защищённый `GET /api/v1/challenges` на ветке `53-challenge-drafts-spec` соответствует контракту. Проверены изменённые и новые файлы. Контрольные суммы спецификации, плана, задач и обоих контрактов совпали с заданием. Замечание предыдущего ревью закрыто в T002. Изменений Liquibase в T003 нет.

- **Доступ через Gateway.** Тесты подтвердили передачу Bearer и параметров страницы. При неактивной сессии Gateway возвращает `401`, при недоступности Identity — `503`. В обоих случаях Challenge не получает запрос. [JwtValidationTest.java](/C:/Projects/java/myappproject/services/gateway-service/src/test/java/io/github/returnaction/fitness/gateway/JwtValidationTest.java:373)
- **Отбор и пагинация.** Контроллер получает UUID из проверенного контекста и передаёт параметры страницы сервису. Репозиторий одним запросом отбирает `PUBLIC` и `OPEN`, исключает участие текущего игрока, проверяет вместимость и срок до ограничения выдачи. Сервис читает `limit + 1` строку и при наличии продолжения возвращает UUID последней выданной карточки. [ChallengeRepository.java](/C:/Projects/java/myappproject/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/publication/repository/ChallengeRepository.java:19) · [ChallengeDiscoveryService.java](/C:/Projects/java/myappproject/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/discovery/service/ChallengeDiscoveryService.java:22)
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

**FIX_CODE — T004.** Контроллер вступления принимает некорректный `Idempotency-Key` и передаёт команду в `ChallengeJoinService`. Ответственный — backend-разработчик. [ChallengeJoinController.java:27](C:/Projects/java/myappproject/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/join/controller/ChallengeJoinController.java:27)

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
| `POST /api/v1/challenges/1-1-1-1-1/joins` с корректным ключом | Контроллер передал в `join` ID `00000001-0001-0001-0001-000000000001` и вернул `202`. При наличии такой группы запрос может начать резервирование. [ChallengeJoinController.java:26](C:/Projects/java/myappproject/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/join/controller/ChallengeJoinController.java:26) |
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
- **Хранение.** Поля `ChallengeJoinOperationEntity` сопоставлены со столбцами `challenge_join_operations`. Миграции 007 и 008 обновляют существующие строки. Тест обновления схемы прошёл. [JPA-сущность](C:/Projects/java/myappproject/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/join/entity/ChallengeJoinOperationEntity.java:19) · [Результат теста миграции](C:/Projects/java/myappproject/.takt/runs/host-verify-07f4e3d81c9a402399ea4f5057f3cc72.log:3076)

**Остаётся для T005:** сквозная приёмка через работающие Gateway, Challenge и Coins с перезапуском и сверкой фактических балансов, резервов и проводок. [Границы T005](C:/Projects/java/myappproject/specs/024-challenge-discovery-and-join/tasks.md:116)
