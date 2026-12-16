# Локальный стенд сборки

[031 T001](../../specs/031-video-assembly/T001-verification.md) проверяет RabbitMQ и инструменты
FFmpeg на Windows 11 с Docker Desktop (Linux containers). В T003 медиаконтейнер
автоматически читает запросы Video Proof. [MinIO и отдельные ключи сборки](../minio/README.md#первый-запуск)
подготовьте до старта Java. Телефон для работы очереди не нужен.

## Первый запуск

Из корня репозитория в PowerShell 7.7 создайте отдельную папку вне Git и облачной
синхронизации. Подключайте только пустые `in` и `out` для одной записи. Используйте
обычные локальные каталоги без ссылок и точек подключения. Не помещайте туда секреты.

```powershell
$ErrorActionPreference='Stop'
$work = Join-Path $env:LOCALAPPDATA 'Fitness/VideoProcessing'
$localEnv='local/video-processing/.env'
if ((Test-Path $localEnv) -or (Test-Path $work)) { throw 'Existing setup' }
New-Item -ItemType Directory -Path "$work/in","$work/out" | Out-Null
$password=[Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
$template=Get-Content -Raw -Encoding utf8 local/video-processing/.env.example
$template.Replace('RABBITMQ_PASSWORD=',"RABBITMQ_PASSWORD=$password").Replace('VIDEO_PROOF_PROCESSING_WORK_DIR=',"VIDEO_PROOF_PROCESSING_WORK_DIR=$($work.Replace('\','/'))") | Set-Content -NoNewline -Encoding utf8NoBOM $localEnv
```

Сохраните локальный `.env` вместе с томом брокера. Пароль и начальные права применяются
при инициализации пустого тома. Смена файла сама по себе существующего пользователя не меняет.
Не публикуйте содержимое `.env`, вывод полного `compose config` или окружение RabbitMQ.

[Перенесите логин, пароль и путь](../../services/video-proof-service/README.md#локальный-запуск)
из `local/video-processing/.env` в `services/video-proof-service/.env`.
При пустом `VIDEO_PROOF_PROCESSING_WORK_DIR` Video Proof не запустится.

## Обычный запуск

```powershell
docker compose -f local/video-processing/compose.yaml config --quiet
docker compose -f local/video-processing/compose.yaml up -d --build --wait --wait-timeout 75
docker compose -f local/video-processing/compose.yaml ps
docker compose -f local/video-processing/compose.yaml exec -T rabbitmq rabbitmqctl -q list_permissions
docker compose -f local/video-processing/compose.yaml exec -T media ffmpeg -version
docker compose -f local/video-processing/compose.yaml exec -T media ffprobe -version
```

Параметр `--wait` дожидается `healthy` у RabbitMQ. На хосте опубликован только `127.0.0.1:5672`.
Учётная запись `video-proof` создаёт и читает очередь `video.processing`,
публикует через стандартный обменник с пустым именем (`amq.default` при проверке прав).
Постоянный том — `fitness-video-processing_rabbit-data`. Для остановки без удаления данных
используйте `docker compose -f local/video-processing/compose.yaml stop`.

## Изоляция и рабочая папка

```powershell
$media = docker inspect fitness-video-processing-media-1 | ConvertFrom-Json
$media.Mounts | Select-Object Type,Source,Destination,RW
$media.Config.Env | ForEach-Object { ($_ -split '=')[0] }
$media.HostConfig | Select-Object NetworkMode,ReadonlyRootfs,CapDrop,SecurityOpt
docker compose -f local/video-processing/compose.yaml exec -T media ip link
docker compose -f local/video-processing/compose.yaml exec -T media ls -la /work/in /work/out
```

Ожидаются два bind-каталога `/work/in` (только чтение) и `/work/out` (запись),
пустые до проверки. Убедитесь, что источники монтирования соответствуют выделенной
папке на хосте. Не публикуйте пути из `Source`. В окружении образа только `PATH`,
сеть `none`, интерфейс только `lo`,
корневая ФС доступна только для чтения, все capabilities сняты, включён
`no-new-privileges`. При расхождениях остановите проверку до копирования записи.
После старта Java не меняйте содержимое рабочей папки вручную. Если контейнер остановлен
с активным запросом, запустите его снова. После ответа именно этой попытки Video Proof
удалит запрос и временные файлы и возобновит очередь. Пока ответа нет, очередь ждёт.
Файл `out/no-space` сохраняет причину ошибки между перезапусками, когда не удалось записать ответ.

## Анализ по запросу Video Proof

При выключенном анализе шаги не нужны. При обновлении с первой версии T004
пересоберите `ai` командой ниже вместе с обновлением Video Proof. Старый worker
не различает технический сбой и отсутствие распознавания. Для T004 и разовых запусков T001 создайте два отдельных
подкаталога в том же `$work`, что указан в `VIDEO_PROOF_PROCESSING_WORK_DIR` у Compose и Video Proof.
Используйте обычные локальные каталоги вне Git без ссылок. Не подключайте сюда папки FFmpeg.

```powershell
$compose = 'local/video-processing/compose.yaml'
New-Item -ItemType Directory -Force -Path "$work/ai/in","$work/ai/out" | Out-Null
docker compose -f $compose --profile ai config --quiet
docker compose -f $compose up -d --build ai
```

Для [запросов анализа](../../services/video-proof-service/README.md#подсчёт-отжиманий)
установите `VIDEO_PROOF_AI_ANALYSIS_ENABLED=true` в `services/video-proof-service/.env`
и перезапустите Video Proof. Запускайте один экземпляр `ai`. Сеть выключена,
вход подключён только для чтения. Java публикует в `ai/in` проверенный `input.mp4`,
затем `request.json` с новым UUID и сроком начала. После захвата за 5 секунд worker
получает до 15 минут на подсчёт. В `ai/out` он отмечает занятость файлом `running`
и публикует `result.json` с тем же UUID. Только завершённый подсчёт даёт `OK` с числами или `NOT_RECOGNIZED` с версией.
`ERROR` требует повтора после восстановления. При `TIMEOUT` worker завершает дочерний процесс
до публикации результата. Docker перезапускает аварийно завершившийся контейнер.
Видео и кадры для обучения не сохраняются.

Для выключения верните `false`, перезапустите Video Proof и выполните
`docker compose -f $compose stop ai`. При отмене или штатной остановке worker завершает
дочерний процесс перед снятием `running`. Java убирает файлы входа и результата.
Пустой `ai/workspace.lock` остаётся вне контейнера для блокировки между экземплярами Java.
Если после аварийного завершения контейнера остался `running`, запустите тот же
`docker compose -f $compose up -d ai`. При старте worker снимает старый маркер.
Video Proof завершает очистку на следующем проходе восстановления или запросе.
До остановки процесса не удаляйте файлы вручную. После сбоя проверьте, что обе папки пусты.

## Локальный подсчёт отжиманий · 032 T001

Для [эксперимента T001](../../specs/032-video-review/tasks.md#подготовка) используйте только
разрешённые владельцем записи с камеры 029. Профиль `ai` не входит в обычный запуск 031.
Compose читает существующий локальный `.env` для разбора конфигурации 031. Сам анализатор
не получает эти переменные. При сборке нужны Docker Hub, Debian, PyPI и модель Google.
На запуске контейнер работает без сети. Java, БД и работающий брокер не нужны.

В PowerShell из корня репозитория выполните

```powershell
$compose = 'local/video-processing/compose.yaml'
docker compose -f $compose build ai
docker compose -f $compose run --rm --no-deps -T ai python -m unittest -v
```

Для одного локального MP4 вне Git и облачных папок подключите сам файл только на чтение.
Не используйте общую рабочую папку сборщика. Не публикуйте путь, команды с подставленными
значениями, содержимое записи или вывод Docker с параметрами монтирования.

```powershell
$mp4 = Get-Item -LiteralPath (Read-Host 'Путь к разрешённому MP4') -ErrorAction Stop
if ($mp4.PSIsContainer -or $mp4.Extension -ne '.mp4' -or $mp4.LinkType) { throw 'Expected a regular MP4 file' }
docker compose -f $compose run --rm --no-deps -T -v "$($mp4.FullName):/input.mp4:ro" ai python analyze.py
```

Для уже собранного faststart MP4 из 031 можно передать байты через stdin команды
`docker compose -f $compose run --rm --no-deps -T ai python analyze.py --stdin`.
Поток должен быть бинарным. Чтение разрешённой версии выполняется снаружи контейнера.
Вторую копию на диске не создавайте. Процесс не запрашивает ключи или ссылку на запись.

При `OK` в `counts` идут три результата в порядке [нижних порогов](ai/counter.json).
Первый — основной. При `NO_ESTIMATE` передаётся версия счётчика без чисел. `elapsedMs` включает загрузку
модели, декодирование и подсчёт внутри процесса. При ошибке обработки процесс возвращает
`ERROR` и код 1. В этом случае замер не засчитывается.

Запишите версию, три результата и время обработки. Первый результат служит подсказкой.
Для [T001](../../specs/032-video-review/T001-verification.md) достаточно получить подсказку
на реальных записях. Если позже будете подбирать углы, разделите ролики для настройки
и независимой проверки. При смене алгоритма или порогов обновите версию и пересоберите образ.

## Изолированная проверка T003 и T004

Нужны образы из этого Compose и [локального MinIO](../minio/README.md), свободный
`127.0.0.1:19000`, Python с [зависимостями](../minio/requirements.txt), JDK и Docker Desktop.
Из корня репозитория выполните

```powershell
docker compose -f local/video-processing/compose.yaml build media
docker info --format '{{.ServerVersion}}'
python -B -u local/video-processing/verify.py
```

[Сценарий](verify.py) запускает MinIO с временными ключами и tmpfs, отдельный
медиаконтейнер и через Maven Wrapper тест с PostgreSQL и RabbitMQ в Testcontainers.
Проверка использует синтетическую запись. Не подключайте к ней постоянный том или реальные ключи.
На время проверки квота одноразового бакета уменьшается до одного байта.
[Тестовый процесс](no_space.py) имитирует отказ записи ответа до и после
переименования MP4. Диск заполнять не требуется. После восстановления проверяются
причины блокировки, обработка следующей задачи и сохранность исходных версий.
