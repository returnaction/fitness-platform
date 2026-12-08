# Challenge Service

Challenge публикует публичные дуэли и групповые тренировки. Клиент отправляет полную программу через Gateway. После подтверждения ставки сервис сохраняет челлендж в `OPEN`, все дни и задания, а также участие автора в `JOINED` с номером 1.

## Локальный запуск

Из корня репозитория подготовьте файлы окружения и сертификаты по [инструкции локального запуска](../../LOCAL-SETUP.md). В локальной PostgreSQL сервису нужны база `fitness_challenge` и роль `fitness_challenge_app`. При старте Liquibase применяет changelog, а Hibernate сверяет схему. [Подготовка PostgreSQL](../../docs/database-setup.md#challenge-service)

Параметры БД, адрес Catalog и сертификаты для Coins берутся из `services/challenge-service/.env`. В `services/gateway-service/.env` задайте `CHALLENGE_HTTP_BASE_URL=http://127.0.0.1:8083`. Значения для новой установки приведены в [шаблоне Challenge](.env.example) и [шаблоне Gateway](../gateway-service/.env.example).

Команды сборки и запуска выполняются из корня проекта в PowerShell.

```powershell
.\mvnw.cmd -pl services/challenge-service -am -DskipTests package
java -jar services/challenge-service/target/challenge-service-0.1.1.jar --spring.profiles.active=local
```

Проверьте состояние процесса командой `Invoke-RestMethod http://127.0.0.1:8083/actuator/health`. Для публикации запустите также Accounts, Coins, Identity, Exercise Catalog и Gateway. Каталог должен содержать выбранные варианты, а в кошельке автора должно хватать доступных монет. [Порядок запуска сервисов](../../LOCAL-SETUP.md)

## API публикации

Оба запроса отправляются через локальный Gateway на `http://127.0.0.1:8088` с Bearer-токеном действующей сессии.

| Запрос | Результат |
| --- | --- |
| `POST /api/v1/challenges` с UUID в `Idempotency-Key` | `201` с `challengeId`, `OPEN` и `JOINED` после публикации. Пока результат выясняется, `202` с `operationId` и `statusUrl`. |
| `GET /api/v1/challenge-operations/{operationId}` | Для автора `200` со статусом `PENDING`, `SUCCEEDED` с результатом или `FAILED` с причиной. Для неизвестной или чужой операции `404`. |

При потере ответа повторите POST с исходным ключом и программой. После наступления даты старта такой повтор также возвращает сохранённый результат. Для него Challenge не обращается в Catalog. Изменение условий под тем же ключом даёт `409 idempotency_key_conflict`. После окончательного отказа для новой попытки нужен новый ключ. Полный пример программы, ограничения полей и ответы приведены в [OpenAPI Challenge](../../contracts/openapi/challenge-v1.yaml).

## Снимки, резерв и восстановление

Для новой операции Challenge читает Exercise Catalog одним прямым GET с токеном автора. В `challenge_creation_operations` сохраняются условия, дни, цели, текст выбранных вариантов и постоянные ID операции и челленджа. После коммита Challenge вызывает Coins по gRPC с клиентским mTLS-сертификатом Challenge. Coins меняет баланс, hold и журнал в своей БД. [Контракт Coins](../../contracts/proto/coins-challenge-reservations-v1.proto)

После подтверждения резерва Challenge под блокировкой операции проверяет время и фиксирует всю программу одной транзакцией. Снимки в `challenge_tasks` остаются неизменными. Если к финализации время старта уже наступило, Challenge сначала сохраняет `RELEASING` и ID возврата. Клиент получает окончательный отказ `scheduled_start_passed` после подтверждения Coins. [Схема Challenge и переходы операции](../../specs/021-challenge-creation/spec.md)

Обработчик каждые пять секунд выбирает готовые операции. После временного сбоя интервалы повторов составляют 5, 15, 30 и далее 60 секунд. После перезапуска обработчик использует сохранённую программу и ID команд. Ожидание более пяти минут отражается в журнале с ID операции. При окончательном техническом конфликте `review_reason` содержит причину для ручной сверки, `next_attempt_at` пусто, внешний статус остаётся `PENDING`.

## Локальная приёмка

Для полной проверки подготовьте локальные файлы окружения и комплект mTLS по [руководству запуска](../../LOCAL-SETUP.md). Из корня репозитория выполните команды в PowerShell.

```powershell
.\mvnw.cmd verify '-Dfitness.localGrpcClientSmoke=true' '-Dfitness.localStepCaSmoke=true'
python scripts/verify-challenge-grpc-bootstrap.py
python scripts/verify-challenge-publication-e2e.py
```

Параметры Maven включают проверки gRPC-клиентов с локальными сертификатами. Первый Python-сценарий проверяет выпуск и ротацию CA во временном каталоге. Второй запускает собранные JAR, проводит запросы через Gateway и сверяет записи в тестовых БД Challenge и Coins. Для проверки потери связи при финализации он подключает тестовый JDBC-драйвер из `services/challenge-service/target/test-classes`. Для сквозного прогона нужны Docker, Python и OpenSSL. [Результаты и покрытие](../../specs/021-challenge-creation/verification.md)

Карточка `GET /api/v1/challenges/{challengeId}` доступна через Gateway для публичных челленджей OPEN и ACTIVE. Challenge читает опубликованную программу и состав в REPEATABLE READ, затем одним RPC запрашивает публичные профили в Accounts. Параметры `CHALLENGE_ACCOUNTS_GRPC_*` в `.env.example` задают адрес, сертификаты mTLS и срок вызова. По умолчанию используется удостоверение Challenge для Coins.

Значение `CHALLENGE_ACCOUNTS_GRPC_PORT` должно совпадать с портом пакетного чтения `ACCOUNTS_PUBLIC_PROFILES_GRPC_PORT` в Accounts. По умолчанию оба используют 9094.
