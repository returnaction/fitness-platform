# Проверка видео · внутренние вызовы v1

Синтетические примеры для [032 T002](../../../../specs/032-video-review/tasks.md).
Имя файла до `--` задаёт полное имя сообщения Protobuf, после него идёт сценарий.
Поля обязательны по контракту, кроме явно оговорённых. Получатель проверяет
UUID, положительные версии, значения enum и состав сообщений. Время в UTC.

## Доставка из Outbox

В [DeliverBatch](../../../proto/video-review-events-v1.proto) поле `data` содержит
один типизированный вариант. Его имя в textproto указывает тип данных из
[логической оболочки](../../../../system-design/interactions/44-video-moderation-handoff.md).
`correlation_id` связывает события одной отправки по `submission_id`.

1. В `video` Video Proof передаёт Challenge два разных факта. В `partial`
   порядок результатов изменён. По `event_id` видно, что готовность MP4 принята,
   а подтверждённое опоздание другой отправки нужно повторить. Пара `retry`
   показывает повтор только второго события и подтверждение после фиксации.
2. В `admitted` Challenge передаёт Moderation снимок обычных отжиманий.
   При занятости анализатора ответ `busy` оставляет событие в Outbox.
   Challenge повторяет тот же `admitted` до подтверждения. Отдельный пример
   `plank` с целью в секундах пропускает анализ. Если раньше него доставлен
   `revoked` версии 2, допуск версии 1 не открывает карточку.
3. В `approve` Moderation отправляет решение без поля `reason`.
   `technique` показывает альтернативное решение с обязательной причиной.
   Если после commit в Challenge ответ потерян, повтор исходного `approve`
   получает тот же `ACCEPTED` без второго применения решения.

Только однозначный `ACCEPTED` для исходного `event_id` позволяет заполнить
`published_at`. Он подтверждает фиксацию у получателя, включая ожидание или
карантин. При `RETRY`, пропуске результата или таймауте отправитель повторяет
неподтверждённые записи с задержкой и с тем же содержимым.

## Доступ и анализ

- [CheckReviewAdmission](../../../proto/challenge-review-admission-v1.proto)
  использует один запрос для Moderation и Video Proof. Только `ACTIVE` с
  запрошенной версией разрешает работу. В `inactive` версия уже изменилась.
- [CheckPlaybackAccess](../../../proto/moderation-playback-access-v1.proto)
  получает от Video Proof проверенные `sub` и `sid` после проверки роли
  `MODERATOR`. Повтор требует новой проверки. В `deny` код `CASE_CLOSED`
  означает неизвестную или закрытую карточку. При несовпадении файла
  возвращается `ASSET_MISMATCH`. В `inactive` карточка ещё `OPEN` и файл
  совпал, но Challenge уже ответил `INACTIVE` до доставки события отзыва.
  Moderation возвращает `ADMISSION_INACTIVE`, Video Proof не выдаёт ссылку.
- [CountPushUps](../../../proto/video-proof-analysis-v1.proto) после проверки
  доступа возвращает `ok` с тремя числами в [порядке порогов](../../../../local/video-processing/ai/counter.json).
  Первое даёт подсказку 28 REP. В `zero` это 0 REP. Оба дают `SUCCESS`.
  `disabled` означает `DISABLED`. В `not-recognized` есть версия счётчика,
  а числа нет. Карточка получает `NOT_RECOGNIZED`. Для прежнего неоднозначного
  `no-estimate` и пустого ответа нужен повтор без открытия карточки.

### Примеры ошибок gRPC

При статусе gRPC вне `OK` ответного сообщения Protobuf нет.

| Условие | Статус gRPC и результат |
| --- | --- |
| Не подтверждена идентичность сервиса | `UNAUTHENTICATED`. Не подтверждать событие, исправить конфигурацию до повтора. |
| У вызывающего сервиса нет права на метод | Только в этом случае возвращается `PERMISSION_DENIED`. Не подтверждать событие, исправить конфигурацию до повтора. |
| Неверный UUID в запросе проверки доступа или анализа | `INVALID_ARGUMENT`. Исправить запрос. |
| Допуск неизвестен из-за недоступности Challenge или истечения deadline | `UNAVAILABLE` или `DEADLINE_EXCEEDED`. Не выдавать ссылку, не читать MP4 и не открывать карточку. При обработке события допуска вернуть `RETRY` без подтверждения. |
| При подсчёте Challenge ответил `INACTIVE` для запрошенной версии | `FAILED_PRECONDITION` для `CountPushUps`. Video Proof не читает MP4. Moderation завершает устаревшее событие без открытия карточки и возвращает `ACCEPTED` только после commit Inbox с этим исходом. |
| Анализатор ещё обрабатывает предыдущую запись | `RESOURCE_EXHAUSTED` для `CountPushUps`, затем `RETRY` в `DeliverBatch`. Ожидание не расходует время анализа. |
| Нет worker, ошибка чтения MP4, сбой процесса или неверный ответ | `UNAVAILABLE` → `RETRY` после восстановления, без карточки и без расхода попытки. |
| Начатый анализ превысил 15 минут | `ABORTED`. Первые два раза `RETRY`, на третий Moderation фиксирует техническую ошибку и Inbox, затем отвечает `ACCEPTED`. Карточки нет. |

## Проверка формата

В PowerShell из корня проекта после генерации контрактов Maven на Windows x64
следующая команда кодирует каждый пример. Она проверяет синтаксис и типы
полей. Межсервисные права, повторы и бизнес-ограничения проверяются отдельно.

```powershell
$ErrorActionPreference = 'Stop'
$protoc = "$HOME/.m2/repository/com/google/protobuf/protoc/3.25.9/protoc-3.25.9-windows-x86_64.exe"
& $protoc --version
$timestamp = Get-ChildItem contracts/grpc-contracts/target/protobuf-maven-plugin -Recurse -Filter timestamp.proto |
    Select-Object -First 1
$include = $timestamp.Directory.Parent.Parent.FullName
$schemas = (Get-ChildItem contracts/proto/*.proto).Name
$OutputEncoding = [System.Text.UTF8Encoding]::new($false)
$examples = Get-ChildItem contracts/examples/video-review-v1/grpc/*.textproto
foreach ($example in $examples) {
    $type = ($example.BaseName -split '--')[0]
    Get-Content -Raw -Encoding utf8 -LiteralPath $example.FullName |
        & $protoc -Icontracts/proto "-I$include" "--encode=$type" @schemas > $null
    if ($LASTEXITCODE -ne 0) { throw $example.Name }
}
$examples.Count
```
