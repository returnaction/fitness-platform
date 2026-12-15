# Локальный MinIO для Video Proof

Для обычного запуска используйте [готовый контейнер](../../LOCAL-SETUP.md#video-proof-и-minio-для-samsung-по-usb). Команды ниже выполняйте в PowerShell из корня проекта на изолированном ПК с Docker Desktop.

## Первый запуск

Установите зависимости в Python 3.11+. Если образ уже собран, пропустите `build`.

```powershell
python -m pip install -r local/minio/requirements.txt
docker compose -p fitness-s3 -f local/minio/compose.yaml build minio
$env:MINIO_BIND_IP = '127.0.0.1'
python -B local/minio/start.py --video-proof --processing
docker port fitness-s3-minio-1
```

[Скрипт](start.py) создаёт внешний том `fitness-s3_video`, закрытый бакет `fitness-video` с версиями и шифрованием, а также файлы `root_user`, `root_password` и `kms` в `local/minio/secrets/`. Сохраните исходные ключи вместе с данными стенда. Флаг `--video-proof` создаёт отдельную учётную запись для сервиса. В корневом `secrets/` появятся `video-proof-s3-access-key` и `video-proof-s3-secret-key`. Оставьте в [настройках сервиса](../../services/video-proof-service/.env.example) пути к этим файлам. Административные ключи сервису не нужны.

Для [сборки 031](../video-processing/README.md) флаг `--processing` создаёт
отдельную пару `secrets/video-processing-access-key` и `secrets/video-processing-secret-key`.
На готовом стенде 029 выполните `python -B local/minio/start.py --processing` до запуска Java.
Сохраните существующие ключи, том и привязки портов. При прерывании повторите ту же команду.
У сборщика есть чтение версий частей и право создавать и читать версии в `v1/playback/`.
История доступна только в этом префиксе. Удаление запрещено. У ключей 029 доступа к MP4 нет.

Сборщик подписывает `If-None-Match: *` на каждый PUT. В этой версии MinIO нельзя потребовать
такой заголовок через условие IAM `s3:if-none-match`. Обладатель ключей сборки может
самостоятельно создать другую версию того же ключа. Храните их только у Video Proof.
При восстановлении ключ с неоднозначной версией отклоняется. Принятая запись ссылается
на конкретную неизменяемую версию.

Проверьте вывод `docker port`. При подключении по USB все три порта привязаны к `127.0.0.1`.

| Порт ПК | Назначение |
| ---: | --- |
| 19000 | API для Video Proof и [проверка готовности](http://127.0.0.1:19000/minio/health/ready) |
| 19001 | Загрузка с телефона по подписанной ссылке через USB |
| 19002 | [Консоль MinIO](http://127.0.0.1:19002) для просмотра объектов |

Для входа в консоль на ПК используйте локальные `root_user` и `root_password`. Не публикуйте ключи и подписанные ссылки. Перейдите к [настройке камеры](../../services/video-proof-service/README.md#настройка-камеры-для-local).

## Восстановление

Проверьте состояние контейнера, внешний том и привязки портов.

```powershell
docker compose -p fitness-s3 -f local/minio/compose.yaml ps -a minio
docker volume inspect fitness-s3_video
docker port fitness-s3-minio-1
```

- **Пропал том или ключ шифрования**. Остановитесь и восстановите исходный комплект. Не удаляйте том и не генерируйте новые ключи для существующих данных.
- **Прервалось создание учётной записи**. Сохраните `secrets/video-proof-s3-secret-key.pending` и повторите `python -B local/minio/start.py --video-proof` с той же привязкой порта. При потере одного из активных ключей восстановите исходную пару.
- **Порт 19001 привязан к Wi-Fi**. Скрипт остановится при несовпадении привязок. Для перехода на USB проверьте наличие тома и всех трёх исходных файлов в `local/minio/secrets/`. Дождитесь окончания загрузок. Если допустимо пересоздать контейнер с тем же томом, выполните команды ниже.

```powershell
$env:MINIO_BIND_IP = '127.0.0.1'
docker compose -p fitness-s3 -f local/minio/compose.yaml up -d --no-build --pull never minio
python -B local/minio/start.py --video-proof
docker port fitness-s3-minio-1
```
