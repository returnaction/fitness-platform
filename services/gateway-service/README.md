# Gateway Service

Реализация [Spec 012](../../specs/012-gateway-refactor/spec.md).
Настройки валидируются при запуске. Тринадцать операций каталога проксируются после
загрузки ключей и проверок доступа: пять auth-операций в Identity, GET/PUT
`/api/v1/accounts/me` в Accounts по [Spec 014](../../specs/014-accounts-profile/spec.md)
и три операции Coins: GET `/api/v1/coins/me` по [Spec 017](../../specs/017-coins-wallet-realtime/spec.md),
GET `/api/v1/coins/daily-reward/status` и POST `/api/v1/coins/daily-reward/claims`.
Защищённый GET `/api/v1/exercise-catalog` возвращает полный каталог упражнений по [Spec 007](../../specs/007-exercise-catalog-readonly-mvp/spec.md).
Для Challenge доступны защищённые `POST /api/v1/challenges` и `GET /api/v1/challenge-operations/{operationId}`. Локальный адрес сервиса задаёт `CHALLENGE_HTTP_BASE_URL=http://127.0.0.1:8083`. [Публикация и восстановление](../challenge-service/README.md)

GET/PUT профиля реализованы в Accounts и проверены сквозным сценарием через Gateway
на временной тестовой среде (Spec 014 T009).
Баланс Coins реализован и проверен локальным сквозным сценарием через Gateway (Spec 017 T005).
Daily reward реализован в Coins; маршруты и forwarding проверены тестами Gateway,
сквозной сценарий через Gateway ещё не выполнялся.
Добавлены собственный request ID, контекст общего deadline и единый JSON ошибок.
gRPC и HTTP используют общий deadline, включая передачу тела.
Сервис не владеет БД и не запускает Liquibase.

## Настройки

Local — профиль по умолчанию. Если .env ещё нет, скопируйте .env.example в .env
внутри модуля и задайте адреса Identity и Accounts, issuer/audience и пути к TLS-файлам.
Для Accounts обязательна переменная `ACCOUNT_HTTP_BASE_URL`, локально
`http://127.0.0.1:8081`. Это origin без пути `/api/v1/accounts/me`.
Для Coins обязательна переменная `COINS_HTTP_BASE_URL`, локально
`http://127.0.0.1:8082`; это origin без пути `/api/v1/coins`.
Для Exercise Catalog задайте `EXERCISE_CATALOG_HTTP_BASE_URL`, локально `http://127.0.0.1:8086`.
В существующий .env добавляйте отсутствующие параметры, сохраняя свои значения.
Local импортирует .env из текущего каталога и services/gateway-service/.env;
второй файл имеет приоритет. Секреты и .env не добавляются в Git.
Шаблон согласован с .env.example Identity: HTTP 8080, gRPC 9093,
issuer http://localhost:8080. При изменении Identity обновите соответствующие
значения Gateway. Пути в шаблоне рассчитаны на рабочий каталог в корне репозитория;
для другого каталога используйте абсолютные пути с `/`.

Production получает переменные окружения процесса, не импортирует .env
и допускает HTTP для Identity и JWKS без обязательного HTTPS. Логи — ECS.
Test импортирует test-environment.properties и не использует локальный .env.
В тестах HTTP gRPC-клиент подменяется mock. Транспортный тест создаёт временные
сертификаты и настоящий gRPC-сервер с обязательным mTLS.
Для запуска приложения нужны действительные CA, сертификат Gateway и private key.

Общий timeout в конфигурации — 7s. Management привязан к 127.0.0.1.
При старте Gateway загружает JWKS из настроенного адреса Identity. Попытка имеет
бюджет 3s; после ошибки пауза 5s, затем новая попытка без общего предела.
Пустые/повреждённые наборы, дубли kid и закрытые ключи не принимаются.
До загрузки прямое обращение к API возвращает 503 с request ID.
Management работает только на отдельном loopback-порту: health/liveness остаётся
доступным, health/readiness возвращает 503 до готовности и 200 после неё.
Адреса: /actuator/health/liveness и /actuator/health/readiness на MANAGEMENT_PORT.
На пользовательском порту эти пути не обходят защиту.

После загрузки повторов и обновления ключей нет; отказ Identity не снимает
готовность Gateway. Остановка отменяет текущую загрузку/ожидание повтора.
После готовности каталог допускает POST register/login/refresh/logout/logout-all
под /api/v1/auth/ и GET/PUT /api/v1/accounts/me, GET /api/v1/coins/me,
GET /api/v1/coins/daily-reward/status, POST /api/v1/coins/daily-reward/claims и GET /api/v1/exercise-catalog.
Неизвестный путь даёт 404, неверный метод — 405 с Allow: POST для auth,
Allow: GET, PUT для профиля, Allow: GET для каталога упражнений, баланса и статуса Coins,
Allow: POST для claim, наличие query string — 400 (включая пустой вопросительный знак).
OPTIONS не получает исключения для preflight; разрешающие CORS-заголовки отсутствуют.
Локальная проверка JWT подключена для logout-all, обоих маршрутов профиля,
каталога упражнений, баланса, статуса и claim Coins: ES256, kid из загруженного
набора, issuer/audience, обязательные UUID/даты и формат roles. Неизвестный kid
даёт 401 без сетевой загрузки. Публичные операции пропускают JWT decoder.
После корректного JWT выполняется CheckSession по переиспользуемому mTLS-каналу:
INVALID даёт 401, технический сбой или истечение deadline — 503 identity_unavailable.
В gRPC передаются проверенные sub/sid, новый request ID и остаток общего deadline.
Публичные операции пропускают проверку сессии и передаются без Authorization.
После ACTIVE защищённый запрос передаётся в свой сервис с исходным проверенным bearer.
Клиентские user/role headers не дают доступа и не передаются в Identity, Accounts или Coins.

Общий Apache HTTP-клиент не повторяет запросы, не следует redirects, не хранит
cookies и не распаковывает ответы. Передаются Content-Type, Accept, Idempotency-Key,
bearer защищённого маршрута, новый X-Request-Id и непосредственный адрес клиента
в X-Forwarded-For. Присланные forwarded-заголовки удаляются.
Путь и тело сохраняются; автоматическое добавление charset и разбор form/multipart
в Gateway отключены. Проверку тела выполняет сервис назначения: Identity для auth,
Accounts для профиля, Coins для баланса, статуса и claim. Статусы, тела ответов и Cache-Control: no-store передаются
клиенту. Успешный GET `/api/v1/exercise-catalog` возвращается без `Cache-Control`. Gateway всегда создаёт собственный X-Request-Id, игнорируя клиентский,
даже корректный UUID; этот ID передаётся сервису и возвращается клиенту.
Один планировщик отменяет HTTP-вызов по общему deadline; регистрация живёт до
завершения передачи тела и финального flush. До начала ответа таймаут даёт 504
upstream_timeout, недоступность upstream — 502 upstream_unavailable. После начала
ответа соединение закрывается без дописывания JSON. Клиентский обрыв не считается 502.
Отмена ожидания не отменяет уже выполненную операцию сервиса назначения и не запускает retry.

Отмена чтения/записи клиента использует адаптер закреплённого Tomcat HTTP/1.1:
перед чтением задаётся остаток бюджета, при зависшей записи закрывается соединение.
Tomcat получает запрет дочитывать отменённую загрузку. max-swallow-size=0B относится
к отброшенному телу, а не к лимиту размера принимаемого запроса; проверено тело 2 МиБ.
При замене контейнера или включении HTTP/2 адаптер требует отдельной реализации
и проверки.

Сквозной тест запускает настоящие Gateway, Identity, Accounts и Coins с временными
сертификатами и одноразовым PostgreSQL-контейнером. Для каждого сервиса создаётся
отдельная тестовая БД. Локальные .env и пользовательские БД не используются;
процессы, контейнер и временные файлы очищаются в finally.
Сценарий проверяет пять auth-операций, public bearer bypass, refresh/replay, отзыв сессий,
отказ Identity, request ID, отсутствие секретов в логах, смену JWKS при рестарте
и баланс Coins через Gateway.

Для плановой смены ключей сначала опубликуйте в Identity старый и новый открытые
ключи, перезапустите Gateway и проверьте readiness; затем переключайте выдачу
токенов на новый ключ. Старый удаляется после истечения старых токенов, после
чего Gateway нужно перезапустить снова. Поддержка двойного набора в Identity
этой задачей не проверялась; бесшовность смены не гарантируется.
При компрометации остановите экземпляры со старым набором, замените ключи,
перезапустите Gateway и проверьте отказ старым токенам.
Эти операции здесь не выполнялись.

## Проверка из корня

```powershell
.\mvnw.cmd -pl services/gateway-service -am verify
```

## Локальный запуск

Сначала запустите Identity с его PostgreSQL и сертификатами. Для успешной
регистрации Identity также нужны Accounts и Coins; у Gateway собственной БД нет.
Для запросов профиля Accounts должен быть доступен по ACCOUNT_HTTP_BASE_URL.
Для баланса, статуса и claim Coins сервис должен быть доступен по COINS_HTTP_BASE_URL.
Для успешно зарегистрированного пользователя GET возвращает созданный профиль.
Из корня репозитория после сборки:

```powershell
java -jar services/gateway-service/target/gateway-service-0.1.0-SNAPSHOT.jar
curl.exe http://127.0.0.1:9088/actuator/health/readiness
```

9088 — management-порт из шаблона; используйте свой MANAGEMENT_PORT, если он изменён.
API по шаблону доступен на 127.0.0.1:8088. Readiness должен вернуть UP до начала
пользовательских запросов. В production явно задавайте SPRING_PROFILES_ACTIVE=production.

## Сквозная проверка

Сквозная проверка требует Docker, Python и OpenSSL в PATH. Подготовка и запуск
из корня репозитория:

```powershell
.\mvnw.cmd -pl services/identity-service,services/accounts-service,services/coins-service,services/gateway-service -am -DskipTests package
python -B services/gateway-service/src/test/python/verify_gateway_e2e.py
```

Упаковка с `-DskipTests` подготавливает jar для четырёх процессов; она не заменяет
отдельный `verify` выше. Сквозной сценарий сохраняет общий deadline Gateway 7s.
Если регистрация не успела завершиться, тест явно повторяет запрос с тем же
Idempotency-Key; автоматического повтора внутри Gateway нет.

Сценарий запускает настоящие Gateway, Identity, Accounts и Coins с временными
сертификатами и отдельными базами в одноразовом PostgreSQL-контейнере.
Личные .env и пользовательские базы не используются. Помимо auth/JWKS/mTLS,
проверяются регистрация двух владельцев, вход → GET → PUT → GET профиля,
нормализация и очистка полей, конфликты версии/ника, ошибки DTO и доступа,
no-store и замена клиентского request-id новым ID Gateway.
Сценарий временно запрещает соединения только с тестовой базой Accounts,
проверяет 503 и восстановление, затем отсутствие профиля без его пересоздания.
Для этой проверки ожидание соединения в тестовом Accounts ограничено 1 секундой;
это локальная настройка теста, а не дополнительное требование к таймаутам приложения.

Защищённый маршрут `GET /api/v1/challenges/{challengeId}` передаёт запрос в Challenge после проверки сессии, вместе с оставшимся сроком обработки.
