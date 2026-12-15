# Локальный стенд сборки

[031 T001](../../specs/031-video-assembly/T001-verification.md) проверяет RabbitMQ и инструменты
FFmpeg на Windows 11 с Docker Desktop (Linux containers). Медиаконтейнер ждёт ручной команды
`compose exec`. Автоматическое чтение запросов появится в T003. [MinIO](../minio/README.md)
запускается отдельно. Java и телефон для запуска этих двух контейнеров не нужны.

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

## Перед разовой проверкой записи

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
[Методика T001](../../specs/031-video-assembly/T001-verification.md#проверка-записи)
предполагает разрешённую запись в состоянии `UPLOADED` и удаление временных копий после сверки.
