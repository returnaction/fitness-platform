# Локальный запуск

## Шаг 1. Что установить на Windows

1. **Git for Windows** — чтобы скачать проект. Для обычного ПК выбери **x64 Setup**. После установки открой новый PowerShell и выполни `git --version`. [Скачать Git](https://git-scm.com/install/windows)
2. **Java 25 LTS — Eclipse Temurin JDK 25.0.5**. Это версия, указанная в проекте. Для обычного ПК выбери **Windows x64, JDK, `.msi`**. В установщике включи добавление в `PATH` и настройку `JAVA_HOME`. В новом PowerShell проверь `java -version` и `javac -version`. Обе команды должны показать `25.0.5`. [Скачать Temurin JDK 25.0.5](https://github.com/adoptium/temurin25-binaries/releases/tag/jdk-25.0.5%2B8)
3. **IntelliJ IDEA 2026.3** — для работы с Java-кодом. У JetBrains версия называется `2026.3`. Открой в IDEA корневую папку проекта и выбери установленный Temurin 25 в **Project SDK**. Сборка через PowerShell доступна и без IDE. [Скачать IntelliJ IDEA 2026.3](https://www.jetbrains.com/idea/download/other/)
4. **Docker Desktop** — для контейнерной инфраструктуры и интеграционных тестов. На Windows выбери вариант с **WSL 2**. После установки запусти Docker Desktop и проверь `docker version` и `docker compose version`. У `docker version` должны появиться разделы `Client` и `Server`. [Скачать Docker Desktop и посмотреть требования к WSL 2](https://docs.docker.com/desktop/setup/install/windows-install/)
5. **PostgreSQL 17.x** — да, для нашей локальной настройки выбирай ветку **17**. Установи сервер прямо в Windows. Оставь порт `5432`, если он свободен, и сохрани пароль администратора `postgres`. Один сервер PostgreSQL обслуживает отдельные базы сервисов. В интеграционных тестах проекта тоже используется PostgreSQL 17. [Скачать PostgreSQL для Windows через официальный установщик EDB](https://www.postgresql.org/download/windows/)
6. **DBeaver Community** — установи, чтобы пройти нашу инструкцию создания баз и пользователей. В DBeaver создай подключение к `localhost:5432` под `postgres` и нажми **Test Connection**. DBeaver нужен для настройки и просмотра баз. Сервисы подключаются к PostgreSQL напрямую. [Скачать DBeaver Community](https://dbeaver.com/edition/community/) · [Инструкция по базам в проекте](docs/database-setup.md)

**Maven отдельно устанавливать не нужно.** В репозитории уже есть Maven Wrapper. После клонирования его можно проверить из корня проекта командой `.\mvnw.cmd -v`. Spring Boot 4.1.2 подтянется как зависимость проекта. [README проекта](README.md)

### Если разработчик запускает Android-приложение

7. **Flutter SDK**. В записях проекта указана проверенная версия **3.47.2 stable**. Добавь папку `flutter\bin` в `PATH`. [Установка Flutter](https://docs.flutter.dev/install/manual) · [Запись о проверенной версии](specs/015-mobile-profile/tasks.md)
8. **Android Studio и Android SDK**. В Android Studio установи SDK и Platform-Tools. Если запуск будет на эмуляторе, создай устройство в **Device Manager**. В PowerShell проверь окружение через `flutter doctor -v`. [Скачать Android Studio](https://developer.android.com/studio/) · [Настройка Android для Flutter](https://docs.flutter.dev/platform-integration/android/setup)

## Шаг 2. Скачать проект

В PowerShell выполните:

```powershell
git clone https://github.com/returnaction/fitness-platform.git
cd fitness-platform
```

Для разработки 029 до слияния в main после свежего клонирования выполните `git switch 53-challenge-drafts-spec`.

## Шаг 3. Открыть проект в IntelliJ IDEA и выбрать JDK

1. Нажмите **File → Open** и выберите папку `fitness-platform`, в которой лежат `pom.xml` и `mvnw.cmd`.
2. Откройте **File → Project Structure → Project**. В Windows можно нажать `Ctrl+Alt+Shift+S`.
3. В поле **SDK** выберите **Eclipse Temurin 25.0.5**. Если установлено несколько JDK, сверяйте название **Temurin** и версию **25.0.5**.
4. Если нужного JDK в списке нет, нажмите **Add JDK from disk** и выберите папку установленного JDK, например `C:\Program Files\Eclipse Adoptium\jdk-25.0.5+8`. Это папка, внутри которой находится `bin`.
5. Нажмите **Apply → OK**. Справа откройте панель **Maven** и нажмите **Reload All Maven Projects**.

В PowerShell из папки проекта выполните:

```powershell
.\mvnw.cmd -v
```

В выводе должна быть версия Java **25.0.5**. Если показана другая версия, укажите папку Temurin 25.0.5 в переменной Windows `JAVA_HOME`, откройте новый PowerShell и повторите команду. Настройка SDK в IDEA и выбор Java в PowerShell проверяются отдельно.

## Шаг 4. Подготовить и запустить серверы

Все команды PowerShell выполняйте из корня проекта, где лежит `mvnw.cmd`.
В этом разделе описан локальный запуск Accounts, Coins, Identity, Exercise Catalog, Challenge, Video Proof и Gateway.

### 4.1. Создать .env, сертификаты gRPC и ключи JWT

```powershell
.\scripts\initialize-local-env.ps1
```

При переходе со старых портов запустите `.\scripts\initialize-local-env.ps1 -UpdateServicePorts`.
Проверьте [порты сервисов](services/README.md#порты-сервисов) и перезапустите затронутые процессы.

Скрипт создаёт недостающие `.env` из шаблонов для всех сервисов. Через
OpenSSL он создаёт в `secrets` сертификаты и ключи gRPC для mTLS между
сервисами и отдельную пару ключей для подписи JWT в Identity. Пути к файлам
уже есть в новых `.env`.

Скрипт сохраняет закрытый ключ локального центра сертификации в
`secrets/ca.key` и выпускает для Challenge отдельные пары `challenge-client` и
`challenge-server`. Для вызова CheckTaskAccess запустите Challenge перед
Video Proof. Сервер слушает `127.0.0.1:9093` и проверяет сертификат `video-proof-client`. Повторный запуск
сохраняет существующие сертификаты и добавляет недостающие, если доступен ключ CA.

Если комплект создан старой версией скрипта и `secrets/ca.key` отсутствует,
перевыпустите все локальные gRPC-сертификаты командой:

```powershell
.\scripts\initialize-local-env.ps1 -RotateGrpcCertificates
```

Скрипт сохранит предыдущий комплект в каталоге `secrets/grpc-backup-*`.
После перевыпуска перезапустите все сервисы, использующие gRPC-сертификаты,
чтобы они загрузили новый CA и свои ключи. JWT-ключи сохраняются.
Сертификаты gRPC действуют 30 дней. Для их перевыпуска используйте ту же команду.

### 4.2. Создать базы и вписать пароли

В DBeaver выполните шаги 1–5 из [инструкции по базам](docs/database-setup.md)
для Accounts, Coins, Identity, Exercise Catalog, Challenge и Video Proof.
Для каждого сервиса создайте свою роль и базу в локальном PostgreSQL, выдайте роли права и укажите её пароль
в строке `DATABASE_PASSWORD` файла `.env` соответствующего сервиса.

Gateway работает без собственной базы. В файле `services/gateway-service/.env`
проверьте HTTP-адреса всех шести подключённых сервисов по [шаблону Gateway](services/gateway-service/.env.example).

```dotenv
IDENTITY_HTTP_BASE_URL=http://127.0.0.1:8080
ACCOUNT_HTTP_BASE_URL=http://127.0.0.1:8081
COINS_HTTP_BASE_URL=http://127.0.0.1:8082
CHALLENGE_HTTP_BASE_URL=http://127.0.0.1:8083
VIDEO_PROOF_HTTP_BASE_URL=http://127.0.0.1:8084
EXERCISE_CATALOG_HTTP_BASE_URL=http://127.0.0.1:8086
```

[Moderation](services/moderation-service/README.md) и [Notifications](services/notifications-service/README.md)
пока существуют как заготовки. Для них не нужно создавать базы или добавлять адреса в Gateway.

### 4.3. Собрать сервисы

```powershell
.\mvnw.cmd -pl services/accounts-service,services/coins-service,services/identity-service,services/exercise-catalog-service,services/challenge-service,services/video-proof-service,services/gateway-service -am -DskipTests package
```

Дождитесь `BUILD SUCCESS`. Эта команда собирает JAR для первого запуска
и пропускает выполнение тестов. Файл `test-environment.properties`
уже есть в Git и используется тестами. Для запуска с профилем `local`
его заполнять не нужно.

### Video Proof и MinIO для Samsung по USB

**Если стенд уже настроен**, откройте Docker Desktop. Из корня проекта проверьте контейнер и запустите его, только если он остановлен.

```powershell
docker compose -p fitness-s3 -f local/minio/compose.yaml ps -a minio
# Только для существующего остановленного контейнера
docker compose -p fitness-s3 -f local/minio/compose.yaml start minio
docker port fitness-s3-minio-1
```

На 127.0.0.1 должны быть доступны 19000 (Video Proof), 19001 (загрузка с Samsung) и 19002 (консоль). Дождитесь [готовности MinIO](http://127.0.0.1:19000/minio/health/ready) (HTTP 200). Перейдите к [запуску сервисов](#44-запустить-сервисы) и [подключению Samsung](#45-запустить-android-приложение). Уже работающие сервисы повторно не запускайте. Для [приёмки T019](specs/029-task-camera/tasks.md#локальная-приёмка-на-samsung) нужен этот же стенд. Если ожидаемый контейнер или том пропал, сначала выясните причину.

#### Первоначальная настройка

Для нового стенда выполните шаги 4.1–4.3. Используйте изолированный ПК и тестовые аккаунты. Контейнер, бакет, учётная запись и файлы ключей сохраняются между запусками. PostgreSQL остаётся в Windows.

**Хранилище.** В корне проекта выполните команды ниже. Установка зависимостей нужна один раз для Python 3.11+. Сборку пропустите, если локальный образ уже есть.

```powershell
python -m pip install -r local/minio/requirements.txt
docker compose -p fitness-s3 -f local/minio/compose.yaml build minio
$env:MINIO_BIND_IP = '127.0.0.1'
python -B local/minio/start.py --video-proof
docker port fitness-s3-minio-1
```

Флаг `--video-proof` создаёт сервисную учётную запись в MinIO и два файла в корневом `secrets/`. При обрыве создания сохраните `video-proof-s3-secret-key.pending` и повторите ту же команду. Если потерян один из действующих ключей, восстановите исходную пару. Не используйте административные ключи в Video Proof. [Параметры S3 и границы доступа](services/video-proof-service/README.md#локальный-запуск).

При старой привязке 19001 к Wi-Fi скрипт остановится. Перед сменой привязки убедитесь, что есть внешний том `fitness-s3_video` и исходные `local/minio/secrets/{root_user,root_password,kms}`. Если можно прервать загрузки, с тем же `MINIO_BIND_IP` выполните `docker compose -p fitness-s3 -f local/minio/compose.yaml up -d --no-build --pull never minio` и повторите запуск скрипта. Это пересоздаст контейнер с существующим томом. Не удаляйте том или ключ шифрования.

**Часы.** Challenge и Video Proof на одном ПК используют системное время. В `services/video-proof-service/.env` задайте оценку погрешности серверных часов `VIDEO_PROOF_S3_CLOCK_ERROR_MILLIS`. На [проверенном стенде](specs/029-task-camera/minio.md) оставили 1100 мс только для LOCAL. При пустом значении возможен `VERIFYING`. [Проверка срока](services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/upload/storage/S3PartVerifier.java) использует время начала передачи и завершения серверной проверки. HTTP Date MinIO не определяет эту погрешность и не доказывает момент завершения PUT.

**Подписант APK.** В каталоге `apps/mobile` соберите debug APK. В примере Android SDK установлен в стандартный каталог Windows. При другой версии Build Tools укажите её вместо 36.0.0.

```powershell
flutter build apk --debug --dart-define=API_BASE_URL=http://127.0.0.1:8088
$tools = "$env:USERPROFILE\AppData\Local\Android\Sdk\build-tools\36.0.0"
& "$tools\apksigner.bat" verify --print-certs build/app/outputs/flutter-apk/app-debug.apk
```

Из строки `Signer #1 certificate SHA-256 digest` скопируйте только 64 строчных hex-символа в `VIDEO_PROOF_ATTESTATION_DEBUG_SIGNERS` локального файла `services/video-proof-service/.env`. Используйте сертификат своей сборки. Не публикуйте его в шаблоне. Пересоздавать debug.keystore при каждом запуске не нужно.

Сверьте [шаблон](services/video-proof-service/.env.example) с существующим .env вручную. Скрипт шага 4.1 добавляет недостающие имена и сохраняет старые значения, включая пустые. Для камеры нужны `LOCAL`, изоляция, заполненный DEBUG_SIGNERS, отключённая сетевая проверка отзывов, оба пути S3 и оценка часов. RELEASE_SIGNERS и LOCAL_ROOT в этом сценарии пусты. Для production такой профиль недопустим.

### 4.4. Запустить сервисы

В IntelliJ IDEA откройте **Run → Edit Configurations**. Для каждого класса приложения в порядке ниже укажите модуль соответствующего сервиса, рабочий каталог `$PROJECT_DIR$` (корень с pom.xml) и единственный активный профиль `local`. Выберите **Run** и дождитесь запуска каждого сервиса. В частности, `ChallengeServiceApplication` должен слушать gRPC 9093 до запуска `VideoProofServiceApplication`. Gateway запускайте последним. Профиль local сам импортирует .env нужного сервиса. Проверьте, что старые переменные процесса не переопределяют импорт. После правок .env перезапустите соответствующий процесс.

Проверьте [Video Proof](http://127.0.0.1:8084/actuator/health) и [Gateway](http://127.0.0.1:8088/actuator/health). Оба должны вернуть UP. Если Liquibase сообщает о несовпадении сумм старых миграций, остановите запуск и сверьте структуру БД с текущей веткой. Не сбрасывайте историю миграций.

Для запуска через PowerShell вместо IDEA выполните каждую команду в отдельном окне из корня проекта.
Оставляйте окна открытыми и дожидайтесь запуска сервиса перед следующей командой.

```powershell
java -jar services/accounts-service/target/accounts-service-0.1.3.jar --spring.profiles.active=local
java -jar services/coins-service/target/coins-service-0.1.4.jar --spring.profiles.active=local
java -jar services/identity-service/target/identity-service-0.1.2.jar --spring.profiles.active=local
java -jar services/exercise-catalog-service/target/exercise-catalog-service-0.1.2.jar --spring.profiles.active=local
java -jar services/challenge-service/target/challenge-service-0.1.2.jar --spring.profiles.active=local
java -jar services/video-proof-service/target/video-proof-service-0.1.1.jar --spring.profiles.active=local
java -jar services/gateway-service/target/gateway-service-0.1.5.jar --spring.profiles.active=local
```

Откройте [проверку Gateway](http://127.0.0.1:8088/actuator/health).
Ожидаемый статус — `UP`.

### 4.5. Запустить Android-приложение

Подключите один разблокированный Samsung по USB и разрешите отладку. Для WorkManager оставьте Wi-Fi или мобильную сеть подключённой. В `apps/mobile` проверьте перенаправления после каждого подключения.

```powershell
$adb = "$env:USERPROFILE\AppData\Local\Android\Sdk\platform-tools\adb.exe"
& $adb -d reverse --list
# Добавьте только отсутствующие пары. При конфликте порта проверьте его назначение.
& $adb -d reverse --no-rebind tcp:8088 tcp:8088
& $adb -d reverse --no-rebind tcp:19001 tcp:19001
& $adb -d reverse --list
```

8088 ведёт в Gateway, 19001 принимает части напрямую в MinIO. Для T019 используйте обычную debug-сборку с адресом ПК через USB. Если уже установлена актуальная сборка с этим адресом, просто откройте её. Для установки или обновления без очистки данных из `apps/mobile` выполните команды по очереди.

```powershell
flutter build apk --debug --dart-define=API_BASE_URL=http://127.0.0.1:8088
& $adb -d install -r build/app/outputs/flutter-apk/app-debug.apk
```

При ошибке сборки или установки остановитесь. Не удаляйте приложение и ключи. Для обычной разработки доступен [flutter run по USB](apps/mobile/README.md#physical-phone-over-usb).

Войдите участником активного челленджа. В «Моих заданиях» откройте доступное задание с запасом времени, разрешите камеру и микрофон, выполните оба действия и дождитесь подтверждения загрузки. Если список пуст, сначала нужен стартовавший челлендж с текущим днём. В [консоли MinIO](http://127.0.0.1:19002) войдите локальными данными из `local/minio/secrets/root_user` и `root_password`. Откройте `fitness-video → v1 → submissions → <submissionId>`. Появятся `init.mp4` и `parts/00000.m4s`, `00001.m4s` и далее. Сборка целого видео в 029 не предусмотрена.

### Остальные скрипты

Настройки сервисов готовит `initialize-local-env.ps1`, хранилище 029 — `local/minio/start.py`.

- `verify-registration-e2e.py` проверяет сценарий регистрации.
- `verify-challenge-publication-e2e.py` проверяет публикацию, резерв, восстановление и возврат на временном стеке.
- `verify-daily-reward-e2e.py` проверяет ежедневную награду через реальные Gateway, Identity, Accounts и Coins с временным PostgreSQL.
- `verify-markdown-links.ps1` проверяет ссылки в документации.
