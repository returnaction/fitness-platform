# 031 · T001 · Стенд и входные данные

**Задача.** [T001](tasks.md#подготовка), 15 декабря 2026 года, ветка `53-challenge-drafts-spec`.
Исходный HEAD `f1d28d0b196299b8ca05df646c786ef0d777e09a`, дерево чистое.
Все три пункта T001 прошли локально. На записи [Samsung из T019](../029-task-camera/T019-verification.md#сверка-версий)
после сборки совпали каждый кадр и каждый аудиоблок. Все 17 исходных версий сохранены.

**Изменения.** Добавлены [Compose](../../local/video-processing/compose.yaml),
[права брокера](../../local/video-processing/advanced.config), [образ](../../local/video-processing/media/Dockerfile),
ограничение контекста сборки, шаблон окружения и [запуск](../../local/video-processing/README.md).
Локально созданы игнорируемый `.env` стенда и отдельные каталоги в LocalAppData.
Сервисы, настройки 029, схемы БД, контракты и мобильное приложение не менялись.

**Проверки.** [Контейнеры](#стенд) — PASS, [оба пути 029](#подтверждение-доставки) — PASS,
[вход и сборка](#проверка-записи) — PASS. Новая съёмка, запуск рабочего обработчика, запись
результата в S3 и приёмка C1–C4 — N/A для T001. Сохраняются задачи T002–T004.

**Ревью.** Critical. Архитектор проверил границы и зависимости. Java-разработчик проследил
переходы 029 и подготовил одноразовую сверку БД и S3. Основной агент реализовал стенд,
проверил права, запустил тесты и сравнил медиа. Изменений Flutter нет.
Независимо на одной редакции code_reviewer проверил конфигурацию и запуск,
test_engineer пересчитал таблицу T019 и сверил методику с тестами и Surefire,
security_reviewer проверил изоляцию и приватность публикации. Блокирующих замечаний нет.
По замечаниям P3 добавили в README ожидание готовности брокера и вывод Source для локальной
сверки. Повторили `up -d --build --wait --wait-timeout 75`, проверку AMQP и изоляции.
Оба исходных пути совпали с выделенными каталогами. Проверяющие не обращались к записи.

**Git и локальный стенд.** Для разрешённых commit и push отобраны только шесть файлов
стенда, этот отчёт и ссылка из tasks.md. Локальные ключи, настройки и проверочные
сценарии в поставку не входят. После проверок контейнеры остановлены, том брокера сохранён.

## Стенд

Windows 11 x64, PowerShell 7.7.0, Docker Desktop с Linux containers, Engine 27.3.1,
Compose v2.29.7-desktop.1. После отказа доступа к Docker pipe использован разрешённый
локальный запуск. Права pipe не меняли. Команды ниже из корня проекта.
Для `compose` использовали `docker compose -f local/video-processing/compose.yaml`.

| Проверка | Команды и фактический результат |
| --- | --- |
| Запуск и повтор | PASS. `config --quiet`, `up -d --build`, `ps -a`, `stop`, повторный запуск с тем же томом. RabbitMQ 4.2.5 Alpine healthy, hostname video-broker. `docker port fitness-video-processing-rabbitmq-1` показал только 127.0.0.1:5672. `exec -T media ffmpeg -version` и `ffprobe -version` дали 8.0.1, пакет 8.0.1-r1. Оба базовых образа закреплены по digest. Для новой сборки нужен доступ к пакету в Alpine 3.23. |
| Права RabbitMQ | PASS. `exec -T rabbitmq rabbitmqctl -q list_users` и `list_permissions` показали только video-proof без тегов. Configure и read ограничены video.processing, write — amq.default. До и после рестарта `python -B target/t001_amqp_check.py` (Pika 1.3.2) с Windows открыл AMQP, объявил временную exclusive очередь video.processing, получил подтверждение публикации и прочитал тестовые байты. Объявление другой очереди отклонено с 403. После отключения тестовой очереди нет. Доставка рабочих заданий не проверялась. |
| Изоляция | PASS. До выгрузки и после повторного запуска — `docker inspect fitness-video-processing-media-1`, `docker port`, `exec -T media ip link`, `id`, `ls -la /work /work/in /work/out`. Только lo, нет опубликованных портов, в Config.Env только PATH. Ровно два пустых bind-каталога без других записей, сокета и секретов. `touch in/should-fail` вернул Read-only file system. Созданный через `touch out/probe` файл был виден на Windows и удалён. |
| Ограничения | PASS по inspect. UID/GID 10001, read-only root, no-new-privileges, cap_drop ALL, 2 CPU, память и отдельный файл до 1 ГиБ, 64 процесса, core 0, драйвер логов none. Лимиты на предельной записи не испытывали. |

При первом запуске стандартный пользователь получил тег administrator. Пробный файл
настроек также дал обратный порядок прав read и write. Перешли на явный список
в advanced.config и повторили проверку на чистом томе. Пересоздавали только новые
пустые тестовые тома RabbitMQ после проверки отсутствия очередей и подключений.

## Подтверждение доставки

```powershell
docker info --format '{{.ServerVersion}}'
.\mvnw.cmd -pl services/video-proof-service -am "-Dtest=UploadUrlIntegrationTest,S3PartVerifierTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

PASS. Temurin 25.0.5, Maven 3.9.11, PostgreSQL 17 в Testcontainers.
[UploadUrlIntegrationTest](../../services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/upload/UploadUrlIntegrationTest.java#L524)
— 30, [S3PartVerifierTest](../../services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/upload/storage/S3PartVerifierTest.java)
— 9. Ошибок и пропусков нет. Полный Maven verify не запускали.

[Клиент и фон](../../services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/upload/service/PartConfirmationService.java#L76)
вызывают транзакционные [saveClient и saveBackground](../../services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/upload/service/PartConfirmationTransactions.java#L53).
Фон проверяет VERIFYING и версию под блокировкой. Общий save пересчитывает подтверждения.
При полном комплекте без отказа сохраняет UPLOADED и через finishAttempt — COMPLETED
в одной транзакции. При неполном комплекте без отказа до срока остаётся UPLOADING,
после срока — VERIFYING. Тесты охватывают гонку, откат, потерю последнего подтверждения
и неопределённое время. Сборка ещё не подключена. В T002 точка вставки задачи —
только успешный переход в UPLOADED после finishAttempt.

## Проверка записи

**Вход — PASS.** Постоянный MinIO 029, образ fitness-local-minio:2025-10-15,
существующий том fitness-s3_video. После проверки привязок к loopback —
`docker compose -p fitness-s3 -f local/minio/compose.yaml start minio`.
Python 3.14.10, boto3 1.43.82, cryptography 50.0.0, psql 17.5.
Проверочные сценарии в target одноразовые, вне Git. Порядок воспроизведения приведён ниже.

1. `python -B target/t001_input.py "$work/in/source.mp4"`. Один SELECT в fitness_video_proof
   через `psql -X -w -qAt -v ON_ERROR_STOP=1` с default_transaction_read_only=on.
   Выбор по трём точным временам из [T019](../029-task-camera/T019-verification.md#связи-и-состояния),
   совпадению связей, LOCAL, UPLOADED и COMPLETED. Найдена одна запись. Проверены
   отпечаток ключа, подписи ECDSA манифеста и 17 описаний, цепочка хешей,
   порядок −1…15, размеры и длительности. Итого 41 434 574 байта и 157 382 мс.
2. Ограниченные ключи 029, HTTP 127.0.0.1:19000. ListObjectVersions по префиксу одной
   передачи до и после чтения. Для каждого номера GetObject с VersionId из video_parts.
   Проверены версия ответа, AES256, ContentLength, размер тела и SHA-256 по обеим таблицам.
   В новый файл последовательно записаны init и 16 фрагментов. Перед повтором исправлены
   разрешение путей ключей от корня проекта и закрытие клиента boto3 в локальном сценарии.

**Сборка — PASS.** `python -B -u target/t001_media.py` запускал процессы через
`docker compose -f local/video-processing/compose.yaml exec -T media` без оболочки,
с лимитом 240 с на команду, без вывода содержимого, хешей и необработанной диагностики.
Для двух последних команд вместо FILE по очереди передавали вход и результат.

```text
ffmpeg -nostdin -v error -xerror -n -protocol_whitelist file -f mov -i in/source.mp4 -map 0:v:0 -map 0:a:0 -c copy -map_metadata -1 -map_metadata:s -1 -map_chapters -1 -movflags +faststart out/playback.part.mp4
ffprobe -v error -protocol_whitelist file -f mov -i FILE -show_entries stream=index,codec_name,width,height,sample_rate,channels,start_time,duration,time_base,extradata_hash:stream_side_data=rotation:format=duration,size:packet=stream_index,pts_time,dts_time,duration_time,data_hash -show_data_hash sha256 -of json
ffmpeg -nostdin -v error -xerror -protocol_whitelist file -f mov -i FILE -map 0:v:0 -map 0:a:0 -fps_mode passthrough -f framehash -hash sha256 -
```

| Вход и выход | Количество | Первый PTS, с | Последний PTS, с | Конец дорожки, с |
| --- | ---: | ---: | ---: | ---: |
| H.264, 1280×720, поворот 90° | 4 717 | 0 | 157,348608 | 157,381941 |
| AAC, 48 кГц, моно | 7 379 | 0 | 157,397333 | 157,418667 |

В обеих дорожках совпали последовательности SHA-256 пакетов, PTS и хеши всех
декодированных кадров и аудиоблоков, включая первые и последние. Ошибок декодирования нет.
Максимум модуля разницы между следующим PTS и концом предыдущего пакета
по данным FFprobe — 0 мс для видео и 0,001 мс для аудио. На старте сдвиг 0,
на конце звук длиннее примерно на 36,7 мс в обоих файлах, в пределах допуска 100 мс.
FFprobe показал длительность контейнера 157,418667 с (157 419 мс), она отличается
от суммы в манифесте на 37 мс после округления. Выход — 41 440 596 байт,
порядок блоков ftyp → moov → free → mdat. Фильтр FFmpeg `-af volumedetect`
на выходе показал пик −8,3 дБ. Визуальный просмотр и прослушивание не проводили.

**Сохранность — PASS.** После сборки повторили `python -B target/t001_input.py`
без записи на диск. Снова совпали все 17 версий, размеры и SHA-256, лишних версий
и маркеров удаления нет. Оба временных MP4 удалены, папки пусты. Вернули MinIO
в исходное остановленное состояние через `stop minio`. В S3 ничего не записывали.
