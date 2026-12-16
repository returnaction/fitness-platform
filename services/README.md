# Сервисы платформы

Приложение отправляет HTTP-запросы в Gateway. Каждый прикладной сервис за Gateway работает со своей базой PostgreSQL. Чтобы получить данные другого сервиса или изменить их, сервис вызывает его API. Каждый каталог сервиса — отдельный Maven-модуль.

## Порты сервисов

Номер сервиса задаёт последнюю цифру обоих портов. HTTP API и Actuator используют
один порт Tomcat `808X`. Для входящего gRPC выделен `909X`. Клиент указывает порт
сервиса, к которому обращается. Резерв не открывает сетевое соединение.

| Сервис | HTTP и Actuator | gRPC | Состояние gRPC-сервера |
| --- | ---: | ---: | --- |
| Identity | 8080 | 9090 | CheckSession |
| Accounts | 8081 | 9091 | Работает |
| Coins | 8082 | 9092 | Работает |
| Challenge | 8083 | 9093 | Доступ, начало загрузки, CheckReviewAdmission и DeliverBatch по mTLS |
| Video Proof | 8084 | 9094 | CountPushUps по mTLS для Moderation |
| Moderation | 8085 | 9095 | DeliverBatch от Challenge и CheckPlaybackAccess от Video Proof по mTLS |
| Exercise Catalog | 8086 | 9096 | Резерв |
| Notifications | 8087 | 9097 | Резерв |
| Gateway | 8088 | 9098 | Резерв |

Для локальной проверки используйте `http://127.0.0.1:<порт HTTP>/actuator/health`.
Identity и Gateway разрешают служебные GET только через локальное соединение.
[Обновление существующих .env](../docs/environment-configuration.md)

## Работающие сервисы

| Сервис | За что отвечает | Кто его вызывает | Кого он вызывает |
| --- | --- | --- | --- |
| [Gateway](gateway-service/README.md) | Принимает запросы приложения, проверяет доступ и направляет запрос в нужный сервис. | Мобильное приложение по HTTP. | По HTTP передаёт запросы в Identity, Accounts, Coins, Exercise Catalog, Challenge, Video Proof и Moderation. У Identity получает ключи для проверки токена по HTTP и проверяет активность сессии по gRPC. |
| [Identity](identity-service/README.md) | Регистрирует и активирует пользователей, выдаёт токены и управляет сессиями. | Gateway обращается к Identity для регистрации, входа, обновления токенов, выхода и проверки сессии. | При регистрации запрашивает по gRPC создание профиля в Accounts и кошелька в Coins. |
| [Accounts](accounts-service/README.md) | Хранит профили пользователей, их никнеймы и публичные ID. | Gateway читает и обновляет профиль игрока по HTTP. Identity запрашивает создание профиля по gRPC. Challenge получает публичные профили участников одним gRPC-запросом для карточки челленджа. | — |
| [Coins](../system-design/services/coins/README.md) | Ведёт кошельки и баланс, начисляет ежедневную награду, резервирует и возвращает ставки. | Gateway запрашивает кошелёк, статус и получение награды по HTTP. Identity запрашивает создание кошелька по gRPC. Challenge запрашивает резерв или возврат ставки при публикации и вступлении по gRPC. | — |
| [Exercise Catalog](exercise-catalog-service/README.md) | Хранит категории, упражнения и их варианты. | Gateway получает каталог для приложения по HTTP. Challenge при публикации напрямую читает каталог по HTTP и сохраняет выбранные упражнения в программе. | — |
| [Challenge](challenge-service/README.md) | Публикует челленджи, показывает доступные челленджи, текущие участия игрока и карточку, обрабатывает вступление и возвращает статус операции. | Gateway передаёт запросы игрока по HTTP. Video Proof проверяет допуск по gRPC. | При публикации читает Exercise Catalog по HTTP. Для карточки получает профили из Accounts по gRPC. Для публикации и вступления обращается в Coins по gRPC. |
| [Video Proof](video-proof-service/README.md) | Принимает запись, собирает MP4 и по запросу считает отжимания. | Gateway передаёт запрос игрока. CountPushUps доступен Moderation. | Challenge проверяет задание, разрешает загрузку, принимает события и подтверждает допуск к анализу. Moderation разрешает просмотр. |
| [Moderation](moderation-service/README.md) | Ведёт очередь и сохраняет решения модератора. | Gateway передаёт HTTP, Challenge присылает допуски и отзывы, Video Proof проверяет право просмотра. | Проверяет допуск и передаёт решение в Challenge, запрашивает подсказку Video Proof и варианты Exercise Catalog. |

Прочерк означает, что сервис обрабатывает перечисленные запросы без исходящих вызовов в другие сервисы платформы. Пути и тела HTTP-запросов описаны в [OpenAPI](../contracts/openapi), методы gRPC — в [Protobuf-контрактах](../contracts/proto).

## Заготовки сервисов

У этих модулей пока есть только служебные эндпоинты Actuator. Бизнес-вызовов между ними и работающими сервисами пока нет.

- [Notifications](notifications-service/README.md) — уведомления.

## Локальный запуск

Для внутренних gRPC-вызовов подготовьте сертификаты mTLS и задайте пути к ним в `.env` соответствующих сервисов. Accounts, Coins и Challenge проверяют свои файлы при запуске. [Подготовка окружения и порядок запуска](../LOCAL-SETUP.md)

В спецификации 011 изменились имена gRPC-методов создания профиля и кошелька. При переходе со старых сборок пересоберите и перезапустите Identity, Accounts и Coins вместе, чтобы клиенты и серверы использовали одинаковые имена методов.

### Запуск через PowerShell

После [сборки и первоначальной настройки](../LOCAL-SETUP.md#сборка-и-камера)
убедитесь, что PostgreSQL и MinIO работают. Запускайте каждый JAR из корня проекта
в отдельном окне PowerShell. Дождитесь готовности сервиса перед следующей командой.
Если сервис уже работает в IDEA, пропустите его.

```powershell
java -jar services/accounts-service/target/accounts-service-0.1.4.jar --spring.profiles.active=local
java -jar services/coins-service/target/coins-service-0.1.5.jar --spring.profiles.active=local
java -jar services/identity-service/target/identity-service-0.1.3.jar --spring.profiles.active=local
java -jar services/exercise-catalog-service/target/exercise-catalog-service-0.1.2.jar --spring.profiles.active=local
java -jar services/challenge-service/target/challenge-service-0.1.3.jar --spring.profiles.active=local
java -jar services/video-proof-service/target/video-proof-service-0.1.2.jar --spring.profiles.active=local
java -jar services/moderation-service/target/moderation-service-0.1.1.jar --spring.profiles.active=local
java -jar services/gateway-service/target/gateway-service-0.1.6.jar --spring.profiles.active=local
```

Если версия модуля изменилась, укажите имя собранного JAR из его каталога `target`.
[Проверка готовности и запуск приложения](../LOCAL-SETUP.md#микросервисы-в-intellij-idea).
