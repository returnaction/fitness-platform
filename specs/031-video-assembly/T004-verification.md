# 031 · T004 · Приёмка на Windows

**Задача.** [T004](tasks.md#проверка-и-выпуск), 15 декабря 2026 года, Critical.
Ветка `53-challenge-drafts-spec`, исходный SHA `711bb1afc988811b36e750931e212f997867d903`,
рабочее дерево чистое. [T001](T001-verification.md), [T002](T002-verification.md)
и [T003](T003-verification.md) выполнены. T004 и C1–C4 закрыты для локальной версии.
Открытых критериев 031 нет. Ограничение MinIO IAM из T003 сохраняется.

**Изменения.** Расширены [проверка стенда](../../local/video-processing/verify.py),
[имитация отказов](../../local/video-processing/no_space.py) и
[интеграционный тест](../../services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/processing/ProcessingStandIntegrationTest.java).
Обновлены [запуск](../../LOCAL-SETUP.md), [инструкция стенда](../../local/video-processing/README.md)
и [проверка в БД](../../services/video-proof-service/README.md#проверка-результата-сборки).
Код приложения, сервисов, образа, конфигурацию и API в T004 не меняли.

**Проверки.** [Samsung и V27](#samsung-и-v27) · PASS. Приложение закрыто до начала
сборки. В БД одна принятая версия, обе дорожки совпали. [Команды](#команды)
и [матрица](#матрица-приёмки) разделяют телефон, контейнеры и автоматические тесты.

**Ревью.** Critical. Архитектор проверил границы и изоляцию. Java-разработчик
расширил проверку отказов. Flutter-разработчик собрал отдельный APK и провёл
анализ и тесты. Основной агент проверил повторную ошибку записи NO_SPACE,
провёл серверные проверки и физический прогон, сверил версии в S3 и результаты в БД.
На одной редакции code_reviewer и test_engineer независимо проверили изменения и
покрытие, security_reviewer проверил доступ и приватность. Блокирующих замечаний нет.
Исправлена команда PYTHONPATH, уточнены этапы позднего ответа и обработка XML.
После командного ревью в исходной поставке менялись только документы.
[Независимое ревью и исправление T004](#независимое-ревью-и-исправление-t004) закрыли пробел в сверке версий MP4.

**Git.** Для разрешённых commit и push в `53-challenge-drafts-spec` отобраны
только тесты и документы 031 T004. Доставка определяется коммитом с этим отчётом.
Merge, деплой и миграции пользовательских баз не выполнялись.

## Независимое ревью и исправление T004

**Исходная ревизия** — `78a8b18095b360aff56396cbb596f34534eec612`, ветка
`53-challenge-drafts-spec`. ChatGPT сверил изменения, журнал Samsung и сценарий
проверки MP4. Две сверки одной сборки совпали. Приёмка C1–C4 остаётся в силе.
На синтетическом видео с FFmpeg под Windows повторены оба отказа записи ответа,
восстановление NO_SPACE после истечения срока и успешная сборка следующего файла.
Для Windows адаптирован запуск процесса. Очередь в этом опыте не участвовала.

**Замечание.** В тесте стенда Java проверяла путь из БД, а Python читал версии
из списка MinIO. При правильном пути ошибочная ссылка на версию проходила проверку.
В исходном прогоне Samsung точную версию отдельно читали по данным БД.

**Исправление.** В режиме Fast обновлены только тесты и этот отчёт.
`ProcessingStandIntegrationTest` вместо пустой отметки об успехе передаёт через
временный `assets.json` четыре пары `object_key` и `object_version` из `video_assets`.
После проверки состава и содержимого всех шести MP4 `verify.py` сравнивает
каждую принятую версию с `VersionId` MinIO по тому же ключу. Это включает
восстановление со второй и пятой попыток. Для каждого пути стенд требует ровно одну версию.

**Повторные проверки.** Windows 11, JDK 25, Maven 3.9.11, Python 3.14.
В изолированной копии использованы ранее сгенерированные исходники gRPC
из-за ограничения запуска protoc и Mockito как Java-агент.

- `mvn -o -B -ntp -pl services/video-proof-service -am "-Dtest=PlaybackStorageTest,ProcessingStandIntegrationTest" "-Dsurefire.failIfNoSpecifiedTests=false" test` — 16/16 тестов хранилища. Стендовый тест скомпилирован и пропущен без `VIDEO_STAND_031`.
- С `-Dtest=ProcessingJobTransactionsTest` на одноразовом PostgreSQL 17 прошли 28 штатных тестов и один временный опыт с экспортом четырёх результатов через тот же SQL и JsonMapper. Подключение БД и Liquibase менялось только в копии. Кластер удалён.
- В `verify_stand` передали этот экспорт и тестовые ответы S3 для семи задач. Совпали 4/4 пары. Затем по одной подменяли версию в экспорте, оставляя путь и байты прежними. Исходная проверка пропустила 4/4 подмены, исправленная отклонила 4/4 с указанием ключа.
- Полный запуск `python -B -u local/video-processing/verify.py` с MinIO, RabbitMQ и медиаконтейнером после правки остаётся непроверенным. `docker info` вернул отказ в доступе к Docker Engine. Повторного прогона Samsung не было. Ниже приведены результаты исходной поставки.

## Samsung и V27

С согласия владельца использован SM-S938B из 029, USB, ADB 37.0.1, отдельная debug-сборка
1.0.0+1 с обычным `lib/main.dart`. Изменён только applicationId во временной копии.
Пакет `.t004` не читает данные основного приложения. LOCAL, isolated=true,
revocation=false, сертификат подписанта получен из APK до установки.
Жесты, физическое выполнение упражнения и содержимое кадра не оценивались.

| Москва | Наблюдение |
| --- | --- |
| 19:18–19:19 | Семь health UP. Две регистрации, награды, дуэль WHEN_FULL, вступление и My Tasks через Gateway. Открыли задание, камера и микрофон с одноразовыми разрешениями. |
| 19:20:06–19:20:32 | Start recording, Done, завершение упражнения и подтверждение отправки через UI Automator. |
| 19:20:34–19:20:38 | Сервер зафиксировал UPLOADED. Экран «Фрагменты загружены», 100%, 4 из 4. Закрыли тестовое приложение через force-stop. |
| 19:20:41 | Одна передача UPLOADED, одна задача PENDING, ноль попыток и результатов. Ключей сборки ещё нет. |
| 19:20:53–19:21:24 | Установили отдельную пару ключей. Без перезапуска Java и приложения наблюдали RUNNING/1, затем SUCCEEDED/1 и один video_assets. |
| 19:21:48 и 19:22:28 | Две сверки после завершения. Те же время загрузки и время принятия, четыре исходные версии и единственная версия MP4. Папки in и out пусты. |

Временный сценарий читал через `psql -X -qAt -v ON_ERROR_STOP=1` передачу, задачу
и результат по `submission_id`. Для частей связал `video_parts` с
`capture_commitments` по попытке и номеру, сверил размеры, SHA-256 и непрерывность от −1.
Исходник 6 706 304 байта, init и части по 10 033, 9 999 и 5 100 мс.
Через ListObjectVersions проверил состав закрытого бакета без маркеров удаления.
Для каждого GetObject с VersionId из БД совпали версия, AES256, ContentLength
и SHA-256 полного тела. У MP4 проверены ключ задания и номер запуска,
`video/mp4`, 6 707 154 байта и длительность 25 132 мс.
GET этой версии без подписи и с ключами загрузки 029 дал 403 в обоих случаях.

Во второй изолированный процесс переданы только скачанные части по порядку
в `in/source.mp4` и принятая версия в `out/playback.mp4` на томе только для чтения.
[media.inspect и prepare_playback](../../local/video-processing/media/media.py)
проверили готовый файл без новой сборки. V27 · PASS. Совпали полная декодировка,
хеши пакетов, параметры и времена в пределах 100 мс. H.264, 1280 × 720, поворот 90°,
753 кадра, AAC 1 178 пакетов. Проверены порядок ftyp → moov → mdat, перемежение
и допустимые поля метаданных. Плеер, Range, скорость старта и STRICT вне 031.

## Команды

Windows, Temurin 25.0.5, Maven Wrapper 3.9.11, Spring Boot 4.1.2, Docker 27.3.1,
Testcontainers 2.0.5, PostgreSQL 17 Alpine в тестах и 17.5 на Windows для телефона.
RabbitMQ 4.2.5 Alpine, MinIO `fitness-local-minio:2025-10-15`,
FFmpeg/FFprobe 8.0.1-r1, Python 3.14.10, [зависимости MinIO](../../local/minio/requirements.txt).
Команды PowerShell из корня проекта. Для Python использован локальный
`$env:PYTHONPATH=(Resolve-Path target/031-t003-libs).Path` с этими зависимостями.

```powershell
.\mvnw.cmd -B -ntp -pl services/video-proof-service -am -DskipTests package
docker compose -f local/video-processing/compose.yaml build media
docker info --format '{{.ServerVersion}}'
.\mvnw.cmd -B -ntp -pl services/video-proof-service -am verify
python -B -u local/video-processing/verify.py
git diff --exit-code f1d28d0 HEAD -- contracts apps/mobile services/gateway-service
pwsh -NoProfile -File scripts/verify-markdown-links.ps1
git diff --cached --check
```

Android, Flutter 3.47.2, Dart 3.13.2 и Gradle 9.3.1. В копии `apps/mobile`
из исходного HEAD после установки суффикса `.t004` выполнены команды ниже.
Gradle предупредил о compile SDK 37 при проверенной версии до 36.1 для AGP 9.1.0.

```powershell
flutter pub get --offline --enforce-lockfile
flutter analyze --no-pub
flutter test --no-pub -r expanded test/capture_test.dart test/task_preview_smoke_test.dart test/device_registration_test.dart
Set-Location android
$defines=[Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes('API_BASE_URL=http://127.0.0.1:18018'))
gradle.bat --offline --max-workers=3 '-Dorg.gradle.jvmargs=-Xmx3200M -XX:MaxMetaspaceSize=1G' '-Pkotlin.compiler.execution.strategy=in-process' "-Pdart-defines=$defines" -Ptarget-platform=android-arm64 :app:assembleDebug
gradle.bat --offline --max-workers=2 '-Dorg.gradle.jvmargs=-Xmx2400M -XX:MaxMetaspaceSize=1G' '-Pkotlin.compiler.execution.strategy=in-process' :app:testDebugUnitTest --tests '*FragmentMuxerTest'
```

Физический прогон выполняли временными сценариями вне Git. Команды для
уже открытого тестового задания и двух сверок приведены для протокола.
Они требуют локальной оснастки, которой нет в чистой копии репозитория.

```powershell
python -B -u target/t004.py
# В другом окне после входа и выбора задания
python -X utf8 -B -u target/t004-ui.py 'Start recording' Done sleep12 'Завершить упражнение' 'Подтвердить и отправить' '?Фрагменты загружены' show stop
'status' | Set-Content target/t004-control/act
# После наблюдения PENDING/0
'keys' | Set-Content target/t004-control/act
# После SUCCEEDED дважды, дождавшись завершения каждой сверки в t004-check.py
'check' | Set-Content target/t004-control/act
```

Для повторения используйте отдельные порты, свежий каталог данных PostgreSQL на loopback
с SCRAM и временные сертификаты из [оснастки E2E](../../scripts/verify-daily-reward-e2e.py).
Каждый JAR запускали в пустом рабочем каталоге с переменными по шаблонам
и отдельной БД на сервис, без импорта пользовательского окружения из файлов.
При первом запуске исправили перенаправление вывода pg_ctl и чтение цифры 3 в именах
переменных S3 временной оснастки. Затем повторили запуск на чистом стенде.

```powershell
java -Xmx320m -XX:ActiveProcessorCount=3 -jar $jar --spring.profiles.active=local
apksigner.bat verify --print-certs $apk
Get-FileHash $apk
adb -d install --user 0 -t $apk
adb -d reverse --no-rebind tcp:18018 tcp:18018
adb -d reverse --no-rebind tcp:19018 tcp:19018
adb -d shell am start -W -n io.github.returnaction.fitness.mobile.t004/io.github.returnaction.fitness.mobile.MainActivity
adb -d exec-out uiautomator dump /dev/tty
adb -d shell input tap $x $y
adb -d shell am force-stop io.github.returnaction.fitness.mobile.t004
adb -d shell pidof io.github.returnaction.fitness.mobile.t004
adb -d reverse --remove tcp:18018
adb -d reverse --remove tcp:19018
adb -d uninstall --user 0 io.github.returnaction.fitness.mobile.t004
```

Gateway 18018, HTTP внутренних сервисов 18080–18084 и 18086, gRPC 19090–19093.
Закрытый MinIO на tmpfs с портами 19000 и 19018, RabbitMQ на 5672 и media
в отдельном проекте Compose. До записи проверены network_mode none,
read-only root, только PATH, два подключения in (ro) и out (rw).
Оценка часов 1100 мс по [условиям LOCAL](../029-task-camera/T019-verification.md).
UI Automator вызывался из сценария. XML обрабатывался в памяти с отбором
элементов тестового пакета и системного диалога разрешений. Не выводите полную
иерархию экрана в консоль и не сохраняйте её в отчёт. Команда force-stop
выполнена до выдачи ключей. Отсутствие PID проверили после первой сверки.
Тестовый пакет и добавленные USB-правила удалены.
Временный кластер, сервисы и контейнеры остановлены, одноразовые данные удалены.
Постоянные базы, .env, бакет и 17 объектов 029 не использовались.

## Матрица приёмки

Обычный verify · PASS. В Video Proof 488 выполненных тестов, 1 условный пропуск,
ещё 5 тестов gRPC. SpotBugs 4.10.5.0 без замечаний. Условный тест
ProcessingStandIntegrationTest выполнен через verify.py вместе с повтором
16 PlaybackStorageTest, итог 17/17 и 4 проверки Python в образе.
Анализ Flutter чистый, 225 тестов прошли. В Gradle 6/6 FragmentMuxerTest.

| Критерий | Команда и результат | Наблюдение и границы |
| --- | --- | --- |
| C1 | verify · PASS | [Схема](../../services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/VideoProofSchemaTest.java), [подтверждение](../../services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/upload/UploadUrlIntegrationTest.java) и [очередь](../../services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/processing/messaging/ProcessingQueueIntegrationTest.java). Обновление с 029, повторное заполнение, гонка клиента и фона, откат, VERIFYING без работы. После rabbitmqctl stop_app и start_app задача повторно доставлена без расхода попытки. Проверен срок 60 с, для повторного подбора время приближено в тестовой БД. |
| C2 | Samsung, Gradle, FFmpeg и verify.py · PASS | [Физический прогон](#samsung-и-v27) дал короткий хвост. Точную границу задавали программно в [Android-мультиплексоре](../../apps/mobile/android/app/src/test/kotlin/io/github/returnaction/fitness/mobile/FragmentMuxerTest.kt) и в контейнере. На телефоне остановку до миллисекунды не подбирали. |
| C2, HTTP | verify и verify.py · PASS | [PlaybackStorageTest](../../services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/processing/storage/PlaybackStorageTest.java) отклоняет HTTP до запроса для production, смешанных профилей, другого порта, localhost и выключенного path-style. HTTPS в production проверен с подменой адреса на тестовый сервер, без внешнего TLS. На реальном loopback MinIO проверены изоляция, версии и SSE-S3. Это условия стенда, клиент не определяет происхождение тестовых данных. Ключи 029 не читают и не пишут playback, сборщик не пишет исходники и не удаляет готовое. Сохраняется [ограничение IAM](T003-verification.md#граница-прав). |
| C3 | verify и verify.py · PASS | SIGSTOP и перезапуск, остановка дольше 10 с, восстановление после rename без изменения файла. Для прерванного PUT и пятой попытки смоделированы сохранённые версии 1/2 и 1/5, выбраны 2 и 5 без нового PUT. Потеря ответа при PUT проверена на HTTP-двойнике. Дубли, откат и устаревшие владельцы проверены в [транзакциях](../../services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/processing/service/ProcessingJobTransactionsTest.java). |
| C4 | verify и verify.py · PASS | Повреждённый вход и отсутствие звука отклонены, повреждённый выход восстанавливается следующей попыткой. Для исчерпания попыток проверены BLOCKED и RECOVERY_UNCONFIRMED. [Нехватка места](#нехватка-места) проверена на действующей очереди. |
| API 029 | git diff и verify · PASS | От f1d28d0 до поставки нет изменений в contracts, Gateway и apps/mobile. HTTP-контроллеры и DTO Video Proof прежние. 41 тест [HTTP и безопасности](../../services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/shared/security/VideoProofSecurityIntegrationTest.java) прошёл. Подтверждение и чтение по-прежнему сообщают о доставке. |

Для проверки граничных длительностей повторили [команду FFmpeg из T003](T003-verification.md#изолированный-стенд)
в `docker run --rm -i --read-only --network none --cpus 1 --memory 1g --tmpfs /work:rw,mode=1777,size=128m fitness-local-media:8.0.1-r1-031 python3 -B -`.
Для 40 и 43 с получили соответственно 4 и 5 moof, 1 200 и 1 290 видеокадров,
1 876 и 2 017 пакетов AAC, 40 021 и 43 021 мс. Сравнение при сборке прошло.

## Нехватка места

Временный MinIO получил квоту в 1 байт через MinioAdmin.bucket_quota_set.
После отказа PUT квоту сняли. Затем на двух новых передачах [одноразовый процесс](../../local/video-processing/no_space.py)
вызвал штатные outcome и publish. До переименования имитировали отказ rename,
оставив проверенный part. Первая запись ответа получила ENOSPC. После освобождения
места записался NO_SPACE. Во втором случае после rename места не хватило
даже на вторую запись ответа. Процесс прервали. До подтверждения остановки
задача после rename перешла в RETRY_WAIT/1, следующая оставалась PENDING/0.

После старта обычный контейнер увидел маркер и подтвердил поздний NO_SPACE.
[Обработчик](../../services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/processing/messaging/ProcessingListener.java)
фиксирует причину для владельца до уборки и снятия паузы. Все три задачи
BLOCKED/NO_SPACE/1, без сроков повторов и без версий playback. Повторный захват
отклонён. Следующая передача SUCCEEDED/1. Итого 7 задач, 4 результата,
6 версий MP4 с учётом восстановления, 14 подтверждённых версий частей с исходными
SHA-256, пустые in и out. В стендовом тесте планировщик вызывается вручную.
Физический диск не заполняли. Отсутствие уведомлений проверено по коду и контракту.
[Публикация](../../services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/processing/messaging/ProcessingPublisher.java)
отправляет только jobId в video.processing. Внешний трафик не перехватывали.
