# Gateway HTTP v1

Владелец входной маршрутизации — Gateway. Владелец тел, успешных ответов,
бизнес-ошибок, транзакций и идемпотентности auth — Identity;
см. [контракт сессий](../system-design/services/identity/31-identity-login-sessions.md)
и [регистрацию](../system-design/services/identity/30-identity-registration.md).

| Метод и путь | Авторизация Gateway | Upstream |
| --- | --- | --- |
| POST /api/v1/auth/register | Без access JWT; Idempotency-Key проверяет Identity | Тот же путь Identity |
| POST /api/v1/auth/login | Без access JWT; пароль проверяет Identity | Тот же путь Identity |
| POST /api/v1/auth/refresh | Без access JWT; refresh проверяет Identity | Тот же путь Identity |
| POST /api/v1/auth/logout | Без access JWT; refresh проверяет Identity | Тот же путь Identity |
| POST /api/v1/auth/logout-all | ES256 JWT + CheckSession ACTIVE | Тот же путь Identity |
| GET /api/v1/accounts/me | ES256 JWT + CheckSession ACTIVE | Тот же путь Accounts |
| PUT /api/v1/accounts/me | ES256 JWT + CheckSession ACTIVE | Тот же путь Accounts |
| GET /api/v1/coins/me | ES256 JWT + CheckSession ACTIVE | Тот же путь Coins |
| GET /api/v1/coins/daily-reward/status | ES256 JWT + CheckSession ACTIVE | Тот же путь Coins |
| POST /api/v1/coins/daily-reward/claims | ES256 JWT + CheckSession ACTIVE; Idempotency-Key проверяет Coins | Тот же путь Coins |
| GET /api/v1/exercise-catalog | ES256 JWT + CheckSession ACTIVE | Exercise Catalog |
| GET /api/v1/challenges | ES256 JWT + CheckSession ACTIVE | Доступные челленджи |
| GET /api/v1/challenges/{challengeId} | ES256 JWT + CheckSession ACTIVE | Карточка челленджа |
| POST /api/v1/challenges/{challengeId}/joins | ES256 JWT + CheckSession ACTIVE | Вступление в челлендж |
| POST /api/v1/challenges | ES256 JWT + CheckSession ACTIVE, Idempotency-Key проверяет Challenge | Тот же путь Challenge (контракт 021) |
| GET /api/v1/challenges/me | ES256 JWT + CheckSession ACTIVE | Тот же путь Challenge (контракт 026) |
| GET /api/v1/challenges/me/tasks | ES256 JWT + CheckSession ACTIVE | Текущие задания игрока (контракт 028), без параметров |
| GET /api/v1/challenge-operations/{operationId} | ES256 JWT + CheckSession ACTIVE, владельца проверяет Challenge | Тот же путь Challenge (контракт 021) |

По [контракту Challenge](openapi/challenge-v1.yaml) POST возвращает 201 после публикации или 202 со ссылкой на операцию.
По этой ссылке автор получает 200 с состоянием PENDING, SUCCEEDED или FAILED. Для чужого и неизвестного UUID ответ одинаковый — 404 operation_not_found.
Ещё 14 операций Video Proof описаны [ниже](#проект-029-управление-записью).

Пример: `POST /api/v1/auth/login`, `Content-Type: application/json`,
`{"email":"test@example.com","password":"<password>"}`. Для logout-all:
`Authorization: Bearer <accessToken>`, без тела. DTO и ответы Identity сохраняются.
Для GET /api/v1/challenges и GET /api/v1/challenges/me разрешены одиночные параметры
`limit` (20–100) и `cursor` (UUID с дефисами, регистр букв произвольный).
Gateway отклоняет неверные, повторные и посторонние параметры с 400 `invalid_request`.
Дополнительные параметры для 032 приведены [ниже](#проверка-видео-032).
Другие маршруты отклоняют query string (400). Неизвестный путь — 404, другой метод
известного пути — 405 с Allow разрешённых методов (POST для auth; GET, PUT для /accounts/me;
GET для /coins/me и /coins/daily-reward/status; POST для /coins/daily-reward/claims). Recovery, JWKS, actuator и gRPC наружу
не маршрутизируются. Собственный Actuator Gateway принимает разрешённые GET на том же HTTP-порту только через loopback.

Gateway передаёт Content-Type, Accept, Authorization для защищённых операций, Idempotency-Key,
сгенерированный Gateway X-Request-Id и X-Forwarded-For из TCP peer.
Для GET карточки челленджа, GET подготовки задания и POST finish Gateway сам задаёт `X-Request-Deadline-Millis`.
Правила передачи заголовков устройства приведены в разделе Video Proof.
Gateway всегда создаёт новый UUID; клиентский X-Request-Id игнорируется, даже корректный. Клиентские user/role,
Cookie, Forwarded и X-Forwarded-* не являются доверенным контекстом.
Identity доверяет X-Forwarded-For только от настроенного IP Gateway.

Accounts владеет формой, ответами и бизнес-ошибками собственного профиля:
[OpenAPI](openapi/accounts-profile-v1.yaml). Gateway пересылает исходный Bearer,
метод, путь, тело и request_id, возвращает статус/тело и no-store. Поля профиля
Gateway не валидирует. Маршрутизация и GET/PUT проверены сквозным сценарием Spec 014 T009.

## Контракт Coins (Spec 017 и daily reward; реализован и проверен локально)

`GET /api/v1/coins/me`, `GET /api/v1/coins/daily-reward/status` и
`POST /api/v1/coins/daily-reward/claims` требуют JWT + CheckSession ACTIVE и
пересылаются в Coins по тем же путям с Authorization и X-Request-Id. Владелец
ответов и ошибок — [Coins OpenAPI](openapi/coins-wallet-v1.yaml); Gateway
подключает пути через `$ref`. Ответы содержат integer/int64 и no-store.
Coins извлекает claims по локальной модели доверия Accounts без повторной
валидации подписи и сессии. userId и query string не принимаются.
Статус возвращает available/amount/nextClaimAt/serverTime и
текущий баланс, поэтому отдельный GET баланса при открытии экрана не обязателен.
Claim требует `Idempotency-Key` (UUID); Gateway пересылает его без изменений.
Повтор того же ключа возвращает сохранённый снимок. Новый ключ в недоступный
период возвращает granted=false и claimedAmount=0 без начисления.
Успешное начисление возвращает granted=true. Правило доступности:
не менее 24 часов с предыдущего получения, без календарного ограничения.
Ошибки Coins 500 wallet_invariant_violation, 500 internal_error и 503
coins_unavailable передаются с единым телом ошибки и requestId. Для 503 Coins
возвращает `Retry-After: 1`; занятость кошелька ограничена lock_timeout 2s.
В OpenAPI `x-gateway-policy.upstream-errors` описывает ошибки upstream; `errors`
сохраняет коды самого Gateway. Недоступный upstream (502) отличается от ответа
Coins 503.

## Проверки авторизации

JWT: ES256/P-256, доверенные issuer/audience, обязательные UUID sub/sid/jti,
iat/exp, срок не более 900 секунд. Тип roles проверяется по контракту 005;
отсутствующие/неизвестные роли не дают полномочий. Logout-all требует
аутентификации, но не определённой роли; Gateway не назначает роли сам.
JWKS загружается при старте из конфигурации; до готовности API возвращает 503.
После успешной загрузки ключи не обновляются до перезапуска Gateway;
неизвестный kid даёт 401 без сетевого запроса. Закрытые ключи JWKS запрещены.
Подробности локального запуска — в [README Gateway](../services/gateway-service/README.md).

CheckSession выполняется каждый раз, без кеша и без автоматических повторов,
по mTLS с URI SAN `spiffe://fitness.local/gateway-service`; deadline — остаток общего бюджета запроса Gateway (7s).
Общий gRPC-канал создаётся при запуске. При недоступности Identity защищённые запросы отклоняются.
INVALID — 401 invalid_access_token; сбой/неизвестный ответ — 503 identity_unavailable.
Проверка до подтверждения logout может разрешить уже начатый запрос.

Общий deadline Gateway — 7s, включая CheckSession, HTTP upstream и передачу ответа.
При deadline HTTP-вызов отменяется; до начала ответа возвращается 504,
после начала — соединение закрывается. Регистрация при необходимости повторяется
клиентом с тем же Idempotency-Key. Автоматических повторов Gateway нет.
Gateway не устанавливает собственных ограничений на размер тела и частоту запросов. Общий срок задан в
[application.yaml](../services/gateway-service/src/main/resources/application.yaml).

HTTP transport failure — 502 upstream_unavailable, timeout — 504 upstream_timeout.
Ошибки самого Gateway имеют `{"error":{"code":"…","message":"…",
"details":[],"requestId":"<uuid>"}}`, Cache-Control: no-store и X-Request-Id.
401 содержит WWW-Authenticate: Bearer. Непредвиденная ошибка — 500 internal_error
без исходного исключения. Изменяющие запросы, включая refresh, не повторяются.
Сообщения Gateway приведены в таблице.

| Код | message |
| --- | --- |
| invalid_request | Check the request format. |
| invalid_access_token | Authentication required. |
| method_not_allowed | HTTP method is not supported. |
| identity_unavailable | Identity service is unavailable. |
| internal_error | Unexpected server error. |
| not_found | Resource not found. |
| upstream_unavailable | Service is unavailable. |
| upstream_timeout | Service response timed out. |
| access_denied | Access denied. |
| unsupported_media_type | Content type is not supported. |

Для ошибок Gateway поле `details` содержит пустой массив.

Ответ Identity сохраняется, включая 403 и 503. Redirect автоматически не выполняется.

Только мобильный клиент; разрешающие CORS-заголовки не выдаются. При временном
503 будущий клиент сохраняет токены. Его переключение в эту поставку не входит.

## Проверка видео (032)

Контракт T002, подключение в T005. Для каждой операции Gateway проверяет JWT и
CheckSession ACTIVE, пересылает исходный Bearer владельцу. Владелец проверяет
`MODERATOR` в `roles`. Не принимать роль, пользователя или сессию из заголовков клиента.
Защита от кеширования — `Cache-Control: no-store`. Заголовков устройства 029 нет.

| Метод и путь | Владелец | Параметры |
| --- | --- | --- |
| GET /api/v1/moderation/review-cases | [Moderation](openapi/moderation-v1.yaml) | Необязательные limit от 1 до 100 (20 по умолчанию) и непрозрачный cursor |
| GET /api/v1/moderation/review-cases/{id} | Moderation | UUID карточки |
| POST /api/v1/moderation/review-cases/{id}/decisions | Moderation | UUID карточки и заголовок Idempotency-Key (UUID) |
| GET /api/v1/video-proof/assets/{assetId}/playback | [Video Proof](openapi/video-proof-v1.yaml) | UUID файла и обязательный query caseId (UUID) |

Повторные и посторонние параметры отклонять с 400. Команды Gateway не повторяет.
Байты MP4 через Gateway не передаются. Не журналировать ответ со ссылкой.

## Проект 029. Управление записью

[Gateway](openapi/gateway-v1.yaml) ссылается на 14 операций [Video Proof](openapi/video-proof-v1.yaml).
Это перечень разрешённых пар метод + путь, без маршрута по произвольному суффиксу.
Маршруты подключены в T006.2. Путь, метод, статус, тело и коды владельца сохраняются.
Для всех маршрутов обязательны Bearer и CheckSession ACTIVE. Gateway не добавляет userId
из запроса клиента, не принимает query string и не повторяет команды. Бюджет 7 с общий.
В Video Proof для GET подготовки и POST finish Gateway передаёт `X-Request-Deadline-Millis`,
абсолютный срок в миллисекундах Unix-времени из остатка общего бюджета.
Значение клиента отбрасывается. Video Proof ограничивает этим сроком синхронные вызовы
CheckTaskAccess и BeginProofUpload. Если после фиксации SEALED времени не осталось,
разрешение восстанавливается в фоне с теми же ID и собственным таймаутом RPC.
Сетевой сбой или 504 не доказывают откат. Сохранять no-store, Retry-After и WWW-Authenticate.

Публичные схемы 429 и 503 учитывают источник ошибки для всех 14 операций.

| HTTP | Gateway | Video Proof |
| --- | --- | --- |
| 429 | `rate_limited` (зарезервировано) | `registration_rate_limit_exceeded` для операций 2 и 3, `rate_limit_exceeded` для остальных |
| 503 | `identity_unavailable` | `service_unavailable` для всех операций, также `attestation_unavailable` для операции 3 |

Для `registration_rate_limit_exceeded` Video Proof обязательно передаёт Retry-After
в секундах. При `rate_limited` заголовок может отсутствовать. Клиент сохраняет
исходный ключ повтора, если он предусмотрен операцией.

В дополнение к общим заголовкам выше передавать X-Device-Id и X-Device-Signature
только для GET попытки, POST upload-urls, POST confirm-parts и GET передачи.
Исходные байты JSON передавать без разбора и повторной сериализации. Для подписанных GET
хешируется пустая последовательность. Idempotency-Key обязателен для выдачи challenge,
создания попытки и finish. Номера операций и проверка ключа заданы [в 029](../specs/029-task-camera/spec.md#подпись-запросов-устройства).

Для всех 14 операций Gateway задаёт `Cache-Control: no-store` в ответе клиенту.
Видео, подписанные адреса в логах, отладочный вывод сертификатов и подписей исключены.
PUT идёт от Android в S3 без Bearer и заголовков устройства.

## Граница локального доверия

Identity local слушает только 127.0.0.1; Gateway upstream — этот адрес.
Локальные процессы пользователя являются доверенной средой: запрета обхода
для вредоносного процесса на том же компьютере loopback не даёт. С других
сетевых интерфейсов прямой HTTP Identity должен быть недоступен. Публичный
запуск здесь не подготавливается и его защита не заявляется. По решению Spec 013
обязательного HTTPS для Identity/JWKS в профиле production нет; HTTP разрешён.
