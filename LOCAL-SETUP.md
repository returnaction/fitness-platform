# Локальный запуск на Windows

Команды PowerShell выполняйте из корня проекта, если не указан другой каталог. На новом ПК начните с [первоначальной настройки](#первоначальная-настройка).

## Ежедневный запуск

### Video Proof и MinIO для Samsung по USB

Убедитесь, что PostgreSQL работает в Windows, и откройте Docker Desktop. Если контейнер MinIO остановлен, запустите его.

```powershell
docker compose -p fitness-s3 -f local/minio/compose.yaml start minio
```

Дождитесь [готовности MinIO](http://127.0.0.1:19000/minio/health/ready) (HTTP 200). [Консоль MinIO](http://127.0.0.1:19002) · [Порты и восстановление](local/minio/README.md) · [Где найти видео](services/video-proof-service/README.md#где-найти-видео)

Для сборки MP4 [запустите RabbitMQ и медиаконтейнер](local/video-processing/README.md#обычный-запуск). При недоступном брокере Video Proof сохранит задачи в PostgreSQL и повторит отправку позже. После подтверждения загрузки телефон можно отключить. [Как проверить результат сборки](services/video-proof-service/README.md#проверка-результата-сборки).

### Микросервисы в IntelliJ IDEA

В **Run → Edit Configurations** выберите модуль каждого сервиса, рабочий каталог `$PROJECT_DIR$` и один профиль `local`. Spring сам загрузит `.env` сервиса. Запускайте по порядку, дожидаясь готовности каждого. Уже работающие сервисы пропустите.

| Порядок | Класс запуска | HTTP | gRPC |
| ---: | --- | ---: | ---: |
| 1 | `AccountsServiceApplication` | 8081 | 9091 |
| 2 | `CoinsServiceApplication` | 8082 | 9092 |
| 3 | `IdentityServiceApplication` | 8080 | 9090 |
| 4 | `ExerciseCatalogServiceApplication` | 8086 | — |
| 5 | `ChallengeServiceApplication` | 8083 | 9093 |
| 6 | `VideoProofServiceApplication` | 8084 | 9094 |
| 7 | `ModerationServiceApplication` | 8085 | 9095 |
| 8 | `GatewayApplication` | 8088 | — |

[Запуск через PowerShell без IDEA](services/README.md#запуск-через-powershell). После запуска [Video Proof](http://127.0.0.1:8084/actuator/health) и [Gateway](http://127.0.0.1:8088/actuator/health) должны вернуть `UP`.

### Samsung и Flutter

Подключите один разблокированный телефон по USB, разрешите отладку. Для фоновой загрузки оставьте Wi-Fi или мобильную сеть. После каждого подключения проверьте порты Gateway (8088) и MinIO (19001).

```powershell
$adb = "$env:USERPROFILE\AppData\Local\Android\Sdk\platform-tools\adb.exe"
& $adb -d reverse --list
# Добавьте только отсутствующие пары. При конфликте порта проверьте его назначение.
& $adb -d reverse --no-rebind tcp:8088 tcp:8088
& $adb -d reverse --no-rebind tcp:19001 tcp:19001
& $adb -d reverse --list
```

Если актуальная USB-сборка уже установлена, откройте приложение. Для разработки запустите Flutter из `apps/mobile`.

```powershell
flutter run --dart-define=API_BASE_URL=http://127.0.0.1:8088
```

[Выбор устройства и обновление APK без удаления данных](apps/mobile/README.md#physical-phone-over-usb) · [Эмулятор](apps/mobile/README.md#local-android-emulator)

## Первоначальная настройка

### Программы и проект

| Установите | Настройка или проверка |
| --- | --- |
| [Git for Windows](https://git-scm.com/install/windows) | `git --version` |
| [Temurin JDK 25.0.5](https://github.com/adoptium/temurin25-binaries/releases/tag/jdk-25.0.5%2B8) | Укажите `JAVA_HOME`, добавьте `bin` в `PATH` |
| [IntelliJ IDEA](https://www.jetbrains.com/idea/download/other/) | Для запуска из IDE |
| [Docker Desktop](https://docs.docker.com/desktop/setup/install/windows-install/) | WSL 2, `docker version`, `docker compose version` |
| [PostgreSQL 17](https://www.postgresql.org/download/windows/) и [DBeaver](https://dbeaver.com/edition/community/) | Подключитесь к `localhost:5432` под `postgres` |
| [Python 3.11+](https://www.python.org/downloads/windows/) | Для настройки MinIO, `python --version` |
| [Flutter](https://docs.flutter.dev/install/manual) и [Android Studio](https://developer.android.com/studio/) | Android SDK, Platform-Tools и Build Tools, `flutter doctor -v` |

```powershell
git clone https://github.com/returnaction/fitness-platform.git
cd fitness-platform
```

Если работаете в отдельной ветке, переключитесь на неё перед настройкой (например, `git switch 53-challenge-drafts-spec`). Откройте корень проекта в IDEA, выберите Temurin 25.0.5 в **Project Structure → Project → SDK** и обновите Maven-проекты. В PowerShell проверьте JDK командой `.\mvnw.cmd -v`. Maven Wrapper скачает Maven при первом запуске.

### Окружение и ключи

```powershell
.\scripts\initialize-local-env.ps1
```

Скрипт создаёт недостающие файлы `.env` и с помощью OpenSSL готовит сертификаты gRPC и ключи JWT. Существующие значения, включая пустые, [сохраняются](docs/environment-configuration.md). Храните `.env` и `secrets/` локально.

### Базы и адреса Gateway

В DBeaver выполните [шаги 1–5](docs/database-setup.md) для Accounts, Coins, Identity, Exercise Catalog, Challenge, Video Proof и Moderation. Каждому сервису нужны своя роль с правами и отдельная база в PostgreSQL. В файле `.env` каждого сервиса задайте пароль его роли в `DATABASE_PASSWORD`.

Gateway работает без своей базы. В `services/gateway-service/.env` сверьте семь HTTP-адресов с [шаблоном](services/gateway-service/.env.example).

```dotenv
IDENTITY_HTTP_BASE_URL=http://127.0.0.1:8080
ACCOUNT_HTTP_BASE_URL=http://127.0.0.1:8081
COINS_HTTP_BASE_URL=http://127.0.0.1:8082
CHALLENGE_HTTP_BASE_URL=http://127.0.0.1:8083
VIDEO_PROOF_HTTP_BASE_URL=http://127.0.0.1:8084
MODERATION_HTTP_BASE_URL=http://127.0.0.1:8085
EXERCISE_CATALOG_HTTP_BASE_URL=http://127.0.0.1:8086
```

Права и настройки очереди описаны в [Moderation](services/moderation-service/README.md). Для [Notifications](services/notifications-service/README.md) база и адрес Gateway пока не нужны.

### Сборка и камера

```powershell
.\mvnw.cmd -pl services/accounts-service,services/coins-service,services/identity-service,services/exercise-catalog-service,services/challenge-service,services/video-proof-service,services/moderation-service,services/gateway-service -am -DskipTests package
```

Дождитесь `BUILD SUCCESS`. Сборка пропускает тесты. На изолированном ПК с тестовыми аккаунтами один раз выполните следующие шаги.

1. [Создайте хранилище MinIO и ключи Video Proof](local/minio/README.md#первый-запуск).
2. [Настройте RabbitMQ и рабочую папку Video Proof](local/video-processing/README.md#первый-запуск). Если стенд уже создан, перенесите в `.env` сервиса значения из существующего `local/video-processing/.env`.
3. [Укажите подписанта Android и настройте Video Proof](services/video-proof-service/README.md#настройка-камеры-для-local).

Перейдите к [ежедневному запуску](#ежедневный-запуск).

## Частые проблемы

- **Истёк сертификат gRPC** (срок 30 дней) или для выпуска недостающего сертификата нет `secrets/ca.key`. Выполните `.\scripts\initialize-local-env.ps1 -RotateGrpcCertificates` и перезапустите все сервисы с gRPC. Старый комплект останется в `secrets/grpc-backup-*`, ключи JWT сохранятся.
- **Старые порты**. [Обновите настройки](docs/environment-configuration.md) и перезапустите затронутые сервисы.
- **MinIO не стартует**. [Проверьте контейнер, том и ключи](local/minio/README.md#восстановление). Не удаляйте данные.
- **Телефон не регистрируется**. [Сверьте подпись установленной сборки](services/video-proof-service/README.md#настройка-камеры-для-local). После изменения `.env` перезапустите Video Proof.
- **Liquibase сообщает о несовпадении контрольных сумм**. Остановите запуск, сверьте схему с веткой и сохраните историю миграций.
