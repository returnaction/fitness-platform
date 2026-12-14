# План реализации: выполнение задания через камеру

> **Спецификация:** [029](spec.md)
> **Статус:** in-progress
>
> **Связанные документы system-design:** [право записи](../../system-design/interactions/41-challenge-video-authorization.md) · [Video Proof](../../system-design/services/video-proof/40-video-proof-service.md) · [срок доставки](../../system-design/services/video-proof/42-video-upload-deadline.md)

## Краткое решение

Сценарий 029 согласован. T004, T005 и T006.1 приняты по `e91c6e1` включительно. [T006.2](gateway-verification.md) и [T006.3](preparation-verification.md) приняты. [T007.1](task-access-verification.md) принята по `c9b7928`. [T007.2](proof-authorization-verification.md) и серверная часть T007 приняты по `c13d4b0` включительно. T006 и T013 открыты. При переносе Kotlin учитывать [выводы T001–T003](camera-analysis.md). Сохранить привязку к устройству, два действия и защиту TVP1 без AI/ML. После записи Android отправляет фрагменты напрямую в закрытое S3. Останавливаемся на доставке всех частей.

В [028](../028-my-tasks/plan.md) точкой входа служит Start task в подробностях упражнения. Передавать выбранный `taskId`, при возврате обновлять состояние этого задания. Если задача исчезла, не искать замену по названию. После смены дня не добавлять в My Tasks строку прошлого дня или отдельный блок загрузок. Android продолжает уже разрешённую передачу по локальной очереди.

## Затрагиваемые границы

| Область | Предлагаемое изменение | Владелец |
| --- | --- | --- |
| Flutter | Разделить подготовку, запись, ожидание ответа и фоновую отправку. Блокировать повторный старт на экране. | Мобильное приложение |
| Android | Проверить повторное использование Camera2, предварительных проверок, шифрования и возобновления передачи. | Нативная часть клиента |
| Gateway | Пропускать только согласованные операции авторизованного игрока. | Gateway |
| Challenge | Проверять участие, задание и срок. Отдельно фиксировать начало загрузки. | Challenge |
| Video Proof | Связывать устройство, попытку и фрагменты. Управлять разрешениями, лимитом записи и восстановлением загрузки. | [Video Proof](../../services/video-proof-service/README.md), каркас приложения и схема PostgreSQL |
| S3 | Хранить отдельные объекты по путям, назначенным сервером. Исключить перезапись. | Video Proof управляет доступом |

### Окружения и параметры

- Локально запускать MinIO в Docker. Проверить доступность подписанного адреса с физического телефона, включая корректный адрес хоста.
- Для тестового сервера рассмотреть MinIO или другое S3-совместимое хранилище. Провайдер для рабочего сервера не выбран. Адрес, регион и бакет задавать конфигурацией окружения. Проверить поддержку подписей, контрольных сумм, запрета перезаписи и версий объектов.
- Video Proof фиксирует в настройках попытки предел съёмки (600 с) и [запас на завершение](spec.md#технический-запас-на-завершение) (30 с). Android получает оба значения при создании попытки.

**Оценки SQL.** Числа запросов и команд в плане и задачах служат ориентирами для измерения. При расхождении объяснить причину и проверить отсутствие лишних обращений, особенно запросов по одному на каждую часть. Не объединять запросы ценой нарушения транзакций или читаемости. Требования к отсутствию побочных эффектов, внешних вызовов в транзакции и повторных записей остаются обязательными.

### Что смотреть в старом коде

| Участок | Источники и проверка перед переносом |
| --- | --- |
| Flutter и Kotlin | [Pigeon](https://github.com/returnaction/flutter/blob/main/mobile/pigeons/trusted_capture_api.dart) связывает Flutter с Android. Сверить команды и состояния с [экраном](https://github.com/returnaction/flutter/blob/main/mobile/lib/features/trusted_capture/trusted_capture_screen.dart). Проверить разрешения, возврат из настроек и освобождение камеры. |
| Запись и очередь | [Camera2](https://github.com/returnaction/flutter/blob/main/mobile/android/app/src/main/kotlin/com/bang/fitnesschallenge/mobile/trustedcapture/Camera2CaptureEngine.kt), [фрагменты](https://github.com/returnaction/flutter/blob/main/mobile/android/app/src/main/kotlin/com/bang/fitnesschallenge/mobile/trustedcapture/Tvp1AttemptSpool.kt), [локальное шифрование](https://github.com/returnaction/flutter/blob/main/mobile/android/app/src/main/kotlin/com/bang/fitnesschallenge/mobile/trustedcapture/EncryptedFragmentStore.kt), [фоновая отправка](https://github.com/returnaction/flutter/blob/main/mobile/android/app/src/main/kotlin/com/bang/fitnesschallenge/mobile/trustedcapture/Tvp1UploadWorker.kt). Разделить сбой съёмки и сбой отправки уже завершённой записи. |
| Устройство и защита | [Ключи](https://github.com/returnaction/flutter/blob/main/mobile/android/app/src/main/kotlin/com/bang/fitnesschallenge/mobile/trustedcapture/TrustedCaptureKeyManager.kt), [проверка подписей](https://github.com/returnaction/flutter/blob/main/backend/app/modules/verification/application/proof_verifier.py), [TVP1](https://github.com/returnaction/flutter/blob/main/docs/trusted-video-proof/trusted-video-proof-tvp1.md). TVP1 — старый протокол связывания фрагментов с устройством и попыткой. Для совместимости нужны одинаковые подписываемые байты и проверочные примеры на Android и Java. |
| Сервер | [Сдача](https://github.com/returnaction/flutter/blob/main/backend/app/modules/submissions/application/service.py), [попытка и загрузка](https://github.com/returnaction/flutter/blob/main/backend/app/modules/verification/application/service.py). Проверить, какие правила зависели от одной базы Python. |

## Данные и миграции

У существующих таблиц владелец Challenge. Предполагается чтение для проверки права без изменений схемы этих таблиц.

| Таблица и определяющая миграция | Что проверить |
| --- | --- |
| [challenges](../../services/challenge-service/src/main/resources/db/changelog/changes/001-create-challenges.sql) | Название и ACTIVE |
| [challenge_days](../../services/challenge-service/src/main/resources/db/changelog/changes/002-create-challenge-days.sql) | Порядок, начало и срок каждого дня |
| [challenge_tasks](../../services/challenge-service/src/main/resources/db/changelog/changes/003-create-challenge-tasks.sql) | ID задания, порядок, снимки инструкции и цели |
| [challenge_participants](../../services/challenge-service/src/main/resources/db/changelog/changes/004-challenge-participants.sql) | Отбор по игроку, турниру и статусу участия |

[Модель Challenge](../../system-design/services/challenge/38-challenge-data-model.md) и [модель Video Proof](../../system-design/services/video-proof/40-video-proof-service.md) — проектные материалы. В T006.1 миграции затрагивают только базу fitness_video_proof. Для Video Proof согласованы [семь таблиц и их связи](spec.md#модель-данных-video-proof). В [T006.1](database-verification.md) проверены физическая схема, повторный запуск Liquibase и конкурентная запись на уровне ограничений PostgreSQL. Проверки логики старта, повтора после сбоя и сверки комплекта остаются за пределами этого этапа. В миграциях 029 оставить ограничения PK, UNIQUE, FK и проверки данных. Дополнительные индексы для оптимизации не добавлять.

Для Challenge предусмотрена отдельная [таблица разрешений](spec.md#challenge_proof_authorizations). Существующие таблицы программы не меняются. Сверка с Liquibase 002–004 приведена ниже. В T007.2 выполнить миграцию 008 из T013 с русскими комментариями к таблице и восьми полям. В разрешение не добавлять task_snapshot или task_snapshot_version.

Старый монолит мог заблокировать строку сдачи в общей базе. В новой системе каждый сервис меняет только свои данные. Проверку конкурирующих записей обеспечить на уровне базы владельца. Сетевой вызов выполнять вне транзакции. При потере ответа восстанавливать результат той же операции.

## Контракты и взаимодействия

| Направление | Тип | Назначение | Совместимость |
| --- | --- | --- | --- |
| Flutter → Gateway → Challenge | HTTP v1 | [Чтение My Tasks из 028](../028-my-tasks/spec.md#api-и-контракты) | Не добавлять побочных эффектов в GET |
| Flutter → Gateway → Video Proof | HTTP v1 | [14 согласованных операций](spec.md#rest-api-video-proof) | Авторизованные маршруты с одинаковыми путями, без передачи видео через Gateway |
| Video Proof → Challenge | gRPC | `CheckTaskAccess` при подготовке и повторно для новой попытки. `BeginProofUpload` при завершении | [Проверка допуска](spec.md#api-и-контракты) согласована. [BeginProofUpload](spec.md#контракт-beginproofupload) согласован для того же сервиса v1. |
| Android → S3 | HTTP PUT | После съёмки отправлять по одному объекту на фрагмент по Presigned URL | Без передачи постоянных ключей. Проверить ограничения на выбранном провайдере. |

### Группы REST API и количество запросов

Разделить контроллеры Video Proof по четырём группам из [перечня операций](spec.md#rest-api-video-proof) — подготовка (1), регистрация устройств (2), попытки записи (8), передачи (3). DTO и обработку HTTP держать в соответствующей группе. Правила переходов и повторов выполняют сервисы. В Gateway подключить контракт Video Proof по ссылкам, проверить маршруты и авторизацию каждой операции. В локальной версии Gateway сохраняет исходные байты запроса, отклоняет параметры URL и задаёт заголовок `Cache-Control: no-store` для клиента. Video Proof сохраняет исходные байты для проверки подписи, применяет Spring Security и проверяет права на объект в прикладном коде.

Для зарегистрированного устройства без ошибок и дополнительных чтений считаем шесть фиксированных вызовов — подготовка, создание попытки, start, подтверждение INITIAL, final-prompt и finish. К ним добавляем по одному commitment на объект, включая init, и два запроса на партию (upload-urls и confirm-parts). Расчёт при ровной нарезке по 10 с и партиях до пяти объектов.

| Видео | Объекты | Партии | Через Gateway | PUT в S3 | Всего с телефона |
| --- | --- | --- | --- | --- | --- |
| 45 с | 6 | 2 | 16 | 6 | 22 |
| 2 мин | 13 | 3 | 25 | 13 | 38 |
| 10 мин | 61 | 13 | 93 | 61 | 154 |

Первая регистрация добавляет два запроса. Чтение My Tasks из 028 и внутренние вызовы сервисов исключены. Частичные подтверждения партий, сбои и восстановление увеличивают число обращений.

### Операции и транзакции

Контракты T004 согласованы. В таблице приведены действия для нового успешного запроса без гонки. Числа отражают план обращений, фактическое количество SQL проверяется при реализации. Запросы к Identity для авторизации сюда не включены. GET выполняет только чтение. Внутри транзакции записи нет сетевых вызовов. После блокировки проверять изменяемые условия, при повторе возвращать уже принятый результат до проверки сроков новой команды.

| № | Граница Video Proof и работа с PostgreSQL | Внешнее действие или повтор |
| --- | --- | --- |
| 1 | SELECT состояния по игроку и taskId с передачей | Только при отсутствии локального решения один CheckTaskAccess, в Challenge один SELECT без записи |
| 2 | Транзакционная блокировка игрока, SELECT ключа и квоты, INSERT только для новой выдачи | Один Idempotency-Key на выдачу, повтор не сдвигает expiresAt |
| 3 | SELECT challenge, проверка сертификатов вне транзакции, SELECT FOR UPDATE, INSERT устройства и UPDATE challenge вместе | Повтор по владельцу, challenge и ключу. Технический [лимит проверок](spec.md#сохранение-регистрации-устройства) до проверки цепочки |
| 4 | SELECT повтора и SELECT устройства, затем после RPC в транзакции блокировка пары игрок/задание, SELECT изменяемых условий, INSERT | Один CheckTaskAccess только для новой попытки, без RPC при известном повторе |
| 5 | Чтение ключа, под блокировкой попытки и регистрации UPDATE попытки и INSERT INITIAL вместе | Повтор читает сохранённую подсказку |
| 6 | Чтение ключа, блокировка, SELECT INITIAL, условный UPDATE времени | Повтор сохраняет completed_at |
| 7 | Чтение ключа, блокировка, SELECT номера и цепочки, сумма длительности, INSERT и UPDATE активности вместе | Ключ из attemptId и номера. Прежний хеш не обновляет время |
| 8 | Чтение ключа, блокировка, SELECT подсказок, для новой FINAL контроль последнего медиа и INSERT | При повторе вернуть прежнюю FINAL без новой проверки свежести |
| 9 | Чтение ключа, блокировка, SELECT подсказок и описаний, UPDATE FINAL и SEALED. После RPC отдельная транзакция блокирует попытку, создаёт передачу и меняет состояние | Один BeginProofUpload после commit. У Challenge два SELECT и INSERT при выдаче. При 202 восстановить с прежними ID |
| 10 | Чтение ключа, блокировка и один UPDATE открытой попытки | У закрытой попытки не менять исход |
| 11 | SELECT попытки, ключа, возможной передачи и максимального номера | Без RPC, S3 и обновления активности |
| 12 | SELECT передачи с ключом и партии, окончательный допуск под блокировкой регистрации и передачи | Подписать ссылки локально под блокировкой, без INSERT. Повтор ограничен прежним сроком |
| 13 | Чтение партии, затем после S3 блокировка регистрации и передачи, проверка версии, пакетная вставка новых video_parts и атомарный переход передачи и попытки при окончательном результате | Сверить точные версии без блокировок. Повтор не переписывает результат и не удваивает байты |
| 14 | Один SELECT с LEFT JOIN по передаче и номеру, суммы с init | Только локальное состояние, без обращения к S3 |

**Совместимость с 028.** [Проверка 028](../028-my-tasks/verification.md) и [фикстура](../../apps/mobile/test/fixtures/my_tasks_boris.json) различают две цели одного упражнения по taskId. Для 029 выбран отдельный день и набор UUID. GET My Tasks остаётся без побочных эффектов и дополнительных полей. После исчезновения задания из списка состояние передачи читают по сохранённым ID. [Схема Challenge](../../services/challenge-service/src/main/resources/db/changelog/changes/) связывает challenge_tasks.challenge_day_id с challenge_days.id и участника с турниром и игроком. В 003 запрет изменения заданий сохраняет исходные снимки. ID упражнения и варианта SMALLINT помещаются в int32, значение цели BIGINT передаётся как int64. Для разрешения достаточно восьми полей из [спецификации](spec.md#challenge_proof_authorizations). Миграция разрешения относится к T013.

### Путь задания

**Согласовано для 029.** После Gateway первым вызывается Video Proof. Предпросмотр не создаёт попытку. В [общем проекте взаимодействия](../../system-design/interactions/41-challenge-video-authorization.md) подготовка включала создание попытки. В 029 этот шаг перенесён на «Начать запись». Внешний GET согласован. Порядок чтения и внутренний вызов CheckTaskAccess согласованы. [T007.1](task-access-verification.md) проверяет сквозное чтение и количество SQL-команд. Нагрузочные испытания в этот этап не входят.

#### 01–03. От задания до камеры

Боря выбирает 20 отжиманий в дуэли с Аней. Упражнение из группы на 10 повторений имеет другой `taskId`. Передаём идентификатор строки дуэли из ответа 028. Задание, цель, участника и срок сервер устанавливает по своим данным.

```mermaid
sequenceDiagram
    participant M as Flutter и Android
    participant G as Gateway
    participant V as Video Proof
    participant C as Challenge
    M->>G: 01. Начать выполнение, только taskId
    G->>V: Запрос авторизованного игрока
    V->>V: Найти состояние игрока по taskId
    alt Результат, текущая передача или активная съёмка известны
        V->>V: Определить локальный результат
    else Нужен допуск к предпросмотру
        V->>C: CheckTaskAccess по userId и taskId
        C-->>V: Решение и время проверки
    end
    V-->>G: Результат подготовки
    G-->>M: Подготовка, восстановление, результат или отказ
    opt PREVIEW, разрешения получены и нужна регистрация
        M->>G: POST registration-challenges
        G->>V: Сессия и ключ повтора
        V-->>G: Значение, ID и срок
        G-->>M: Получить значение до создания ключа
        M->>M: Создать пару в Android Keystore
        M->>G: POST devices
        G->>V: Проверить устройство игрока
        V-->>G: Устройство подтверждено
        G-->>M: 03. Можно открыть предпросмотр
    end
    opt Новая команда «Начать запись», оценка остатка не менее 60 с
        M->>G: 03. Начать запись, задание, устройство и ключ повтора
        G->>V: Запрос старта
        V->>C: CheckTaskAccess после проверки устройства
        C-->>V: Допуск с challengeId и сроком либо отказ
        alt Допуск получен, устройство активно и осталось не менее 60 с
            V->>V: Создать AUTHORIZED и сохранить настройки
            V-->>G: Разрешение на запись
            G-->>M: 04. Начать захват и таймер
        else Отказ
            V-->>G: Причина без новой попытки
            G-->>M: Не включать запись
        end
    end
```

#### Чтение для подготовки

**Согласованный порядок для [GET подготовки](spec.md#api-и-контракты).** Сначала одно локальное чтение. Только если нужен предпросмотр новой записи, выполняется один вызов Challenge. Оценки относятся к бизнес-данным без служебной проверки сессии Gateway. Поиск выполняется только для пары из проверенного игрока и выбранного задания. Состояние из чужой попытки никогда не возвращается.

1. Video Proof одним SELECT читает состояние записи и передачи из проектных [video_capture_attempts и video_submissions](../../system-design/services/video-proof/40-video-proof-service.md) по `user_id` и `task_id`. Связь по `capture_attempt_id`. Для попытки без передачи нужна левая связь (LEFT JOIN). История оборванных попыток не должна перекрывать подтверждённую передачу. Если локальное чтение завершилось ошибкой, новый старт не предлагать.
2. Если состояние позволяет рассматривать новую запись, Video Proof завершает локальное чтение и вызывает Challenge по gRPC. Challenge один раз получает время через `Clock.instant()`. Возвращает решение и срок без записи в БД. Настроенный предел длительности добавляет Video Proof.
3. Для продолжения уже разрешённой передачи используем сохранённые `task_deadline_at` и `upload_deadline_at`. Время ответа берём через Clock в Video Proof. На этом пути не требуем, чтобы день задания оставался открытым. При восстановлении отдельно проверяем устройство и разрешение. GET не выдаёт ссылки S3 и не скачивает части.

| Состояние | Ответ игроку | SELECT в Video Proof / Challenge | Вызовы CheckTaskAccess |
| --- | --- | --- | --- |
| Подтверждена полная своевременная доставка | 200 `UPLOADED` | 1 / 0 | 0 |
| UPLOADING и срок передачи ещё не истёк | 200 `RESUME_UPLOAD` | 1 / 0 | 0 |
| VERIFYING либо UPLOADING после истечения срока без доказанного итога | 200 `VERIFYING` | 1 / 0 | 0 |
| SEALED без передачи | 200 `WAIT_FOR_AUTHORIZATION` с attemptId | 1 / 0 | 0 |
| Доказан пропуск срока доставки | 409 `upload_deadline_passed` | 1 / 0 | 0 |
| Активна съёмка | 409 `capture_already_active` | 1 / 0 | 0 |
| Другой FAILED после фиксации | 409 `integrity_check_failed` или `proof_upload_denied`, без PREVIEW | 1 / 0 | 0 |
| Нет блокирующей попытки, Challenge разрешил | 200 `PREVIEW` | 1 / 1 | 1 |
| Нет задания или участия игрока | 404 `task_not_found` | 1 / 1 | 1 |
| Срок задания истёк либо участие недоступно | 409 `task_deadline_passed` либо `task_unavailable` | 1 / 1 | 1 |

Если запись уже завершена, а ответ о начале передачи потерян, не показывать `PREVIEW` или ложный успех. Для SEALED без передачи вернуть WAIT_FOR_AUTHORIZATION. На исходном телефоне продолжить чтение через операцию 11, как после 202 от finish. GET сам не запускает восстановление. Для подтверждённого разрешения приоритет имеет состояние [передачи](spec.md#video_submissions), затем попытка с sealed_at, затем активная съёмка. История прерываний до фиксации не блокирует новый допуск. `UPLOADED` сообщает только о доставке частей.

**Пример чтения Challenge.** Один SELECT по [существующим таблицам](#данные-и-миграции). В запросе оставляем видимыми статусы и границы, чтобы отличить недоступность от истечения срока.

```sql
SELECT c.id AS challenge_id, c.status AS challenge_status, p.status AS participant_status,
       d.opens_at, d.deadline_at
FROM challenge_tasks t
JOIN challenge_days d ON d.id = t.challenge_day_id
JOIN challenges c ON c.id = d.challenge_id
JOIN challenge_participants p ON p.challenge_id = c.id AND p.user_id = :userId
WHERE t.id = :taskId
```

Нет строки — `NOT_FOUND`. Если день ещё не назначен, отсутствует одна из границ или время меньше `opens_at`, вернуть `UNAVAILABLE`. При `now >= deadline_at` вернуть `DEADLINE_PASSED`. При `opens_at <= now < deadline_at` нужны турнир `ACTIVE` и участник `ACTIVE` либо `AWAITING_DECISION` по правилам 028. Иначе вернуть `UNAVAILABLE`. Таймаут gRPC не означает отказа в участии. Число запросов проверить интеграционным тестом.

#### Структура Java-кода

Рабочая разбивка для T006 и T007 по [стандартам проекта](../../docs/engineering-standards.md). Пути указаны относительно корневого Java-пакета каждого сервиса. Реализованная часть отмечена в [задачах](tasks.md).

| Video Proof Service | Ответственность |
| --- | --- |
| `preparation/controller/TaskPreparationController.java` | Получить `taskId` и пользователя из доверенного контекста, передать их сервису и вернуть HTTP-ответ |
| `preparation/service/TaskPreparationService.java` | Выбрать локальный результат или запросить допуск. Сформировать ответ с полями для выбранного действия |
| `preparation/repository/TaskPreparationRepository.java` | Прочитать состояние игрока по заданию одним SELECT с LEFT JOIN. Завершить чтение до сетевого вызова |
| `preparation/client/ChallengeAccessClient.java` | Вызвать CheckTaskAccess и BeginProofUpload, различить бизнес-ответ, отсутствие данных и технический сбой |
| `preparation/dto/TaskPreparationResponse.java` | Представить согласованный JSON ответа GET |
| `preparation/dto/NextAction.java` | Значения `PREVIEW`, `WAIT_FOR_AUTHORIZATION`, `RESUME_UPLOAD`, `VERIFYING` и `UPLOADED` |

| Challenge Service | Ответственность |
| --- | --- |
| `access/grpc/ChallengeTaskAccessGrpcService.java` | Преобразовать два UUID CheckTaskAccess или четыре UUID BeginProofUpload через `UUID.fromString`, вызвать сервис и вернуть ответ или статус gRPC |
| `access/service/ChallengeTaskAccessService.java` | Один раз взять время из Clock, применить правила дня и участия |
| `access/repository/ChallengeTaskAccessRepository.java` | Прочитать четыре таблицы одним запросом из раздела выше |
| `access/dto/TaskAccessResult.java` | Представить решение о допуске внутри Challenge |

Не держать транзакцию Video Proof открытой во время gRPC. Для нового старта повторно проверять право независимо от результата GET. При недоступности Challenge не подменять отсутствие решения значением `ALLOWED`.

#### Проверки перед съёмкой

- **T007.** Для подготовки Video Proof проверяет состояние передачи игрока. Существующую разрешённую загрузку проверять по её сроку отдельно от допуска к новой записи. Если загрузки нет, Challenge проверяет участие, день и срок. Отказ сети не означает окончание дня.
- **T008.** [Регистрация устройства](spec.md#регистрация-устройства-android) выполняется отдельно от GET и создания попытки. Переиспользовать ключ текущего аккаунта между запусками. При старте связать попытку с проверенной регистрацией, при восстановлении сверить исходную привязку. Проверить конкурентное подтверждение одной регистрации на разных экземплярах Video Proof.

**Выдача регистрационного значения (T008.1).** Следовать [HTTP-контракту](spec.md#выдача-регистрационного-значения). В пакете `device` разместить `controller/CaptureDeviceController`, `dto/RegistrationChallengeResponse`, `service/DeviceRegistrationService`, `repository/DeviceRegistrationChallengeRepository`, `entity/DeviceRegistrationChallengeEntity`, `security/RegistrationChallengeGenerator` и `configuration/DeviceRegistrationProperties`. DTO тела запроса не нужен. Ответ — Java record с полями `UUID registrationChallengeId`, `String challenge`, `Instant expiresAt`. Переопределить toString без данных ответа. Генератор переиспользует SecureRandom.

Одна транзакция READ COMMITTED. Сначала отдельная команда `pg_advisory_xact_lock` по стабильному для всех подов ключу игрока, затем один SELECT для повтора и скользящего лимита, включая время освобождения квоты. Только для новой выдачи — INSERT. Итого три SQL-команды на создание, две на повтор. Проверка сессии Gateway учитывается отдельно. При конкуренции с погашением брать найденную строку по ключу FOR SHARE до проверки consumed_at, квоту читать отдельной подвыборкой того же запроса без блокировки агрегата. Не вызывать Challenge, S3, Redis или Kafka. Хранение должно покрывать окно лимита.

```yaml
video-proof:
  device-registration:
    challenge-ttl: 5m
    max-requests-per-hour: 10
    retention: 24h
    cleanup-interval: 1h
    cleanup-batch-size: 100
```

**POST devices (T008).** [Контракт и повторы](spec.md#сохранение-регистрации-устройства). В пакете device разделить CaptureDeviceController, DeviceRegistrationService, DeviceRegistrationTransactions, AndroidKeyAttestationVerifier и DeviceSignatureVerifier. Доступ к данным через DeviceRegistrationChallengeRepository и TrustedCaptureDeviceRepository. DTO — Java record RegisterDeviceRequest(UUID registrationChallengeId, List<String> certificateChain, String signature) с валидацией и скрытым содержимым toString, RegisterDeviceResponse(UUID deviceId, CaptureDeviceStatus status, Instant registeredAt).

Цель для успешной новой регистрации — четыре SQL-команды без учёта Gateway. Первым SELECT прочитать challenge владельца. За пределами транзакции сохранения проверить подпись и аттестацию. Затем в DeviceRegistrationTransactions выполнить SELECT FOR UPDATE, прочитать Clock.instant() после блокировки, повторно проверить условия, выполнить INSERT устройства и UPDATE challenge. При гонке повторно проверить сохранённую регистрацию, использовать UNIQUE отпечатка и откатить конфликт без второго устройства. На этом пути нет вызовов Challenge, S3, Kafka или Redis. Новых таблиц и дополнительных индексов нет. При INSERT сохранить attestation_mode из выполненной серверной проверки. Возврат прежней регистрации не меняет режим. После переключения LOCAL → STRICT сверять режим сохранённого ключа, даже если его статус ACTIVE. Для нового допуска нужна новая регистрация STRICT.

**Установка APK.** Следовать [правилам тестового стенда](spec.md#разработка-с-установленным-вручную-apk). Передать приложению доступный с телефона адрес Gateway. Настроить на сервере режим, доверенные корни и допустимых подписантов для пакета `io.github.returnaction.fitness.mobile`. У текущей сборки даже release использует debug-ключ. Для production потребуется отдельная подпись.

- **T009.** Android проверяет камеру, микрофон и ресурсы телефона. После возврата из настроек можно повторить подготовку. При выходе из предпросмотра освободить камеру. Отменять на сервере нечего. До старта применить minBatteryPercent (по умолчанию 10) с исключением для подключённого питания. Таймер отсчитывает maxDurationSeconds без сокращения по дедлайну. Контролировать срок задания отдельно и остановить захват при его наступлении. Не добавлять отдельного предупреждения о дедлайне. Учитывать фактический остаток места перед каждой записью, после ответа операции 4 перепроверить по полученному профилю. При нехватке места закрыть AUTHORIZED с INSUFFICIENT_STORAGE до запуска камеры.
- **T010.** Реализовать [создание попытки](spec.md#создание-попытки-записи) отдельно от start. В предпросмотре Flutter отсчитывает остаток от serverTime и deadlineAt монотонным таймером. При остатке меньше минуты заблокировать кнопку без возможности продолжить. Для уже созданной попытки использовать cameraStartDeadlineAt и текущее состояние.

#### Создание попытки и конкуренция

DTO Java — `CreateCaptureAttemptRequest(UUID taskId, UUID deviceId)`, `CreateCaptureAttemptResponse(UUID attemptId, CaptureAttemptState state, Instant taskDeadlineAt, Instant serverTime, Instant cameraStartDeadlineAt, CaptureSettings captureSettings)`. В CaptureSettings шестнадцать целочисленных полей по JSON контракта. Собирать настройки из сохранённого снимка. Не пересчитывать по новой конфигурации.

Gateway отвечает за авторизацию запроса, Video Proof — за принадлежность регистрации и попытки. Допуск PREVIEW мог устареть, если за время установки телефона игрок выбыл из турнира. Поэтому при новой команде Challenge заново проверяет участие. Первичное чтение в Video Proof позволяет вернуть сохранённый результат без RPC и отсеять чужое устройство до обращения в Challenge. Пока идёт RPC, устройство могут отозвать, а другой экземпляр может создать попытку. Поэтому после блокировки повторно читаем только изменяемое локальное состояние и проверяем фактический остаток времени. Эти проверки не требуют второго вызова Challenge.

Целевой путь новой успешной команды без конкуренции — пять SQL-команд Video Proof и один SELECT в Challenge, без учёта Gateway. Фактическое число проверить тестами.

1. В Video Proof найти попытку по игроку и Idempotency-Key. Для повтора с совпадающими параметрами проверить доступ и вернуть сохранённый результат без нового RPC. При изменении taskId или deviceId вернуть конфликт.
2. Проверить владельца и активность устройства отдельным SELECT. Вне транзакции записи повторно вызвать CheckTaskAccess. Для ALLOWED получить challenge_id и deadline_at из того же SELECT Challenge, что при подготовке.
3. В короткой транзакции Video Proof сериализовать создание по паре игрока и задания транзакционной advisory-блокировкой. Повторным SELECT проверить устройство с блокировкой его строки от параллельного отзыва, ключ повтора и [блокирующие попытки](spec.md#ограничения-и-индексы). Сначала разрешить гонку повторов. Проверить запрет пересъёмки после фиксации, включая FAILED с sealed_at.
4. После ожидания блокировок получить Clock.instant(). Проверить окончание срока и затем порог 60 с без округления. При допуске одним INSERT создать AUTHORIZED с исходными сроками и снимком. При конфликте UNIQUE откатить транзакцию и перечитать результат отдельно, различая повтор, изменённые параметры и конкурирующий старт. Не держать блокировки во время gRPC.

#### Подтверждение запуска и выдача INITIAL

[Контракт start](spec.md#подтверждение-запуска-записи) · T006 и T010. В пакете capture использовать общий CaptureAttemptController для создания, start и abort. CaptureAttemptService координирует проверку и вызывает CaptureAttemptTransactions. Сущности VideoCaptureAttempt и CapturePrompt обслуживают VideoCaptureAttemptRepository и CapturePromptRepository.

- `StartCaptureRequest(@NotBlank String signature)` исключает подпись из toString.
- `StartCaptureResponse(UUID attemptId, CaptureAttemptState state, Instant startedAt, Instant serverTime, CapturePromptResponse prompt)`.
- `CapturePromptResponse(UUID promptId, CapturePromptPhase phase, CaptureAction action, Instant issuedAt)` используется также для FINAL в операции 8.

Цель первого успешного start — четыре SQL-команды Video Proof. Проверить фактическое количество в интеграционном тесте.

1. SELECT по attemptId и владельцу с JOIN регистрации получает устройство и ключ. Вне транзакции записи проверить подпись через DeviceSignatureVerifier.
2. В короткой транзакции READ COMMITTED повторить SELECT с INNER JOIN и FOR UPDATE OF для обеих строк. За время проверки подписи устройство могли отозвать, попытку отменить, закрыть по таймауту или запустить на другом экземпляре. Сверить привязку к проверенному ключу, статус регистрации и состояние попытки. После блокировки получить Clock.instant().
3. Для CAPTURING отдельным SELECT после получения блокировки прочитать сохранённый INITIAL, чтобы увидеть результат конкурентного запуска. Вернуть его без записи. Для AUTHORIZED проверить срок, выбрать действие через CaptureActionProvider и SecureRandom. Одним UPDATE установить CAPTURING, started_at, last_activity_at и updated_at равными по времени, увеличить version.
4. INSERT в capture_prompts с фазой INITIAL, issued_at равным started_at и пустым completed_at. Использовать существующее UNIQUE (attempt_id, phase). При ошибке откатить обе записи. Ответ отправить после коммита.

На Android различать первую отправку start и восстановление ответа. Пока идёт захват, повтор уже отправленного start разрешён до истечения ожидания INITIAL от первого кадра и звука с учётом срока задания. Для первого перехода из AUTHORIZED сервер всегда проверяет cameraStartDeadlineAt. Для CAPTURING возвращает прежний INITIAL даже после этой границы.

#### Ручное подтверждение INITIAL

[Операция 6](spec.md#подтверждение-первого-действия) · T006 и T010. В пакете capture метод CapturePromptController.completePrompt передаёт идентификаторы и подпись в CapturePromptService.completeInitialPrompt. Владельца брать из проверенного контекста. DTO — `CompletePromptRequest(@NotBlank String signature)` с маскировкой подписи в toString и `CompletePromptResponse(UUID attemptId, UUID promptId, CapturePromptPhase phase, Instant completedAt, Instant serverTime)`.

1. Через VideoCaptureAttemptRepository получить попытку владельца с привязанным устройством и ключом. Вызвать DeviceSignatureVerifier вне транзакции записи. Без повторной аттестации, Challenge и S3.
2. В CapturePromptTransactions заблокировать попытку и регистрацию в том же порядке, что при start. Проверить привязку ключа и отзыв. Пока проверялась подпись, игрок мог прервать запись, устройство могли отозвать, а другой запрос мог подтвердить действие.
3. Через CapturePromptRepository прочитать подсказку по attemptId и promptId после захвата блокировок. Проверить INITIAL. Если completed_at уже заполнено, вернуть сохранённое время без записи. Иначе проверить CAPTURING и сроки по Clock после ожидания блокировок.
4. Выполнить один условный UPDATE и проверить, что изменена одна строка. При нуле строк перечитать результат, не выдавать вымышленное время. Отправить 200 после коммита. Новые таблицы и индексы не нужны.

```sql
UPDATE capture_prompts
SET completed_at = :now
WHERE id = :promptId
  AND attempt_id = :attemptId
  AND phase = 'INITIAL'
  AND completed_at IS NULL
```

Flutter обрабатывает успешный ответ только при переходе из ожидания подтверждения текущей подсказки в отсчёт. Повторный ответ и перерисовка экрана не создают новый таймер. Общий таймер продолжает идти.

#### Выдача FINAL

[Операция 8](spec.md#выдача-финального-действия) · T006 и T012. CapturePromptController принимает FinalPromptRequest с обязательной строкой signature, исключённой из toString. FinalPromptResponse содержит UUID attemptId, CaptureAttemptState state, Instant serverTime и существующий CapturePromptResponse prompt.

1. CapturePromptService получает попытку владельца с привязанным ключом и вызывает DeviceSignatureVerifier вне транзакции записи.
2. CapturePromptTransactions блокирует попытку и регистрацию в порядке start. Во время проверки подписи устройство могли отозвать, а другой экземпляр мог принять часть, выдать FINAL или закрыть попытку. Сверить привязку ключа и отзыв. После блокировки через CapturePromptRepository прочитать обе фазы. Существующий FINAL вернуть без записи и запроса к фрагментам.
3. Для новой выдачи проверить CAPTURING и completed_at у INITIAL. Через CaptureCommitmentRepository выбрать последнюю медиафрагмент. Использовать составной PK без нового индекса.

```sql
SELECT part_number, received_at, commitment_hash
FROM capture_commitments
WHERE attempt_id = :attemptId
  AND part_number >= 0
ORDER BY part_number DESC
LIMIT 1
```

4. По Clock после блокировок проверить общие сроки до возврата ошибки ожидания. Сравнить время без округления с received_at плюс maxCommitmentAgeSeconds. После разрыва ожиданием нового фрагмента управляет Android. При отсутствии подходящей части сразу вернуть 409 и освободить блокировки. Не ждать поступления части внутри транзакции.
5. Исключить INITIAL из списка CaptureActionProvider, выбрать действие через SecureRandom и выполнить один INSERT в capture_prompts. Использовать UNIQUE (attempt_id, phase). Ответить после коммита. Обращений к Challenge и S3 нет.

Flutter связывает ожидание с текущей попыткой. Если новое подходящее подтверждение пришло, пока запрос был в пути, обработать его при получении 409. Для одного подтверждения планировать не более одного автоматического повтора, не дублировать параллельные запросы. После потери ответа на уже отправленный final-prompt повторить этот же POST в пределах сроков. Если запрос не дошёл, сервер применит обычные правила первой выдачи. Не добавлять чтение FINAL в GET попытки.

#### 04–06. Одна непрерывная запись

Управляющие запросы телефона к Video Proof и ответы идут через Gateway. Само переключение экрана не требует нового запроса.

| Действие | Телефон | Video Proof | Следующее состояние |
| --- | --- | --- | --- |
| 03 → 04. Начать запись | Запрашивает старт. После разрешения включает запись со звуком и запускает общий таймер, вызывает start после первого кадра и звука. Ждёт INITIAL в пределах initialPromptTimeoutSeconds с начала съёмки | Повторно получает допуск, создаёт AUTHORIZED. После запуска фиксирует CAPTURING и INITIAL | 04. Подсказка поверх изображения |
| 04. Действие выполнено | Передаёт подтверждение конкретной подсказки | Проверяет принадлежность, порядок и общий срок попытки, сохраняет подтверждение игрока | После ответа отсчёт по countdownSeconds (обычно 3, 2, 1) и экран 05 |
| 04–06. Съёмка | Шифрует части локально, передаёт их номера и подписанные подтверждения | Проверяет порядок и возвращает подтверждения приёма данных о частях | Запись продолжается, файлы остаются на устройстве |
| 05. Завершить упражнение | Запрашивает финальное действие, камера и таймер продолжают работать | Проверяет CAPTURING, подтверждение INITIAL и свежесть фрагмента. Назначает отличное от INITIAL действие FINAL | 06. Финальная подсказка |
| 06. Подтвердить и отправить | Закрывает последнюю часть, досылает подтверждения и вызывает finish с FINAL и манифестом | Фиксирует SEALED и запрашивает разрешение Challenge | 07 при успехе, ожидание при 202, причина при отказе |

**Выдача и повтор.** В Video Proof отделить [источник вариантов](spec.md#capture_prompts) от выбора и сохранения. В короткой транзакции под блокировкой попытки проверить владельца, устройство и прежний результат. Для новой команды проверить [порядок этапов](spec.md#случайные-действия), состояние и сроки. Если подсказка уже выдана, повторно её не выбирать. Подтверждение сохранять один раз. При гонке двух экземпляров оба должны вернуть один сохранённый результат. Не удерживать блокировку на сетевых вызовах.

**Отмена и разрыв (T010–T012).** При отказе от отмены съёмка продолжается. При подтверждении отмены или нарушении непрерывности остановить захват изображения и звука. Прерванную запись нельзя доснять. Если потерялся ответ на завершение, сначала восстановить состояние той же попытки. До сверки локальные файлы сохранять.

#### Отмена и чтение попытки

[Операция 10](spec.md#прерывание-записи) · T006 и T012. CaptureAttemptController передаёт reason и подпись в CaptureAttemptService. Проверить владельца, регистрацию и подпись через DeviceSignatureVerifier. В CaptureAttemptTransactions заблокировать попытку и регистрацию в том же порядке, что при start. Пока проверялась подпись, завершение или планировщик могли закрыть попытку. Под блокировкой применить правила повторов по актуальному состоянию. Для ещё открытой попытки перед отменой проверить дедлайн по Clock. При истёкшем сроке сохранить TASK_DEADLINE_PASSED. Для допустимого перехода одним UPDATE установить state, finished_at и updated_at из Clock, failure_code только при FAILED, увеличить version. Ответить после commit. Не изменять манифест и не удалять историю.

[Операция 11](spec.md#чтение-состояния-попытки) · T006 и T015. В методе чтения использовать @Transactional(readOnly = true) и одну проекцию Spring Data JPA. Получать userId из проверенной сессии. Проверить [подпись запроса](spec.md#подпись-запросов-устройства) по исходной регистрации из проекции. Не возвращать ключ и device_id в ответе. Время ответа взять из Clock.

```sql
SELECT a.id AS attempt_id, a.task_id, a.device_id, a.state,
       d.public_key, d.status AS device_status,
       a.authorization_block_reason IS NOT NULL AS authorization_recovery_blocked,
       a.started_at, a.sealed_at, a.finished_at, a.failure_code,
       a.task_deadline_at, s.id AS submission_id,
       s.state AS submission_status, s.upload_deadline_at,
       (SELECT MAX(c.part_number)
        FROM capture_commitments c
        WHERE c.attempt_id = a.id) AS last_accepted_part_number
FROM video_capture_attempts a
JOIN trusted_capture_devices d ON d.id = a.device_id AND d.user_id = a.user_id
LEFT JOIN video_submissions s ON s.capture_attempt_id = a.id
WHERE a.id = :attemptId AND a.user_id = :userId
```

LEFT JOIN сохраняет попытки без передачи. UNIQUE на capture_attempt_id исключает размножение строк. MAX использует существующую нумерацию частей, не подменять null значением −1. Один SELECT без блокировки строк, обновлений активности и внешних вызовов. Новых индексов нет. Из проекции вернуть authorizationRecoveryBlocked только при SEALED. Причина остаётся на сервере.

**Зависшие попытки.** По [правилам времени](spec.md#время-и-причины-сбоев) запускать Spring Scheduler каждые 15 секунд. В короткой транзакции выбирать просроченные AUTHORIZED и CAPTURING небольшими партиями через PostgreSQL `FOR UPDATE SKIP LOCKED`. Под блокировкой повторно сверять состояние, активность и время. Закрывать подтверждённые зависания с причиной, включая превышение длительности с учётом технического допуска. При получении нового подтверждения фрагмента обновлять активность, повтор старого сообщения время не сдвигает. Срок проверять и при поступлении команды, независимо от запуска планировщика. Для CAPTURING с выданным FINAL применять [общую границу завершения](spec.md#технический-запас-на-завершение) в запросе фонового отбора и под блокировкой, как в commitments и finish. До finish сервер видит выдачу FINAL, а подтверждение игрока получает только с манифестом. Поэтому нельзя требовать заполненного completed_at у FINAL для предоставления запаса.

SEALED и UPLOAD_STARTED исключить из очистки зависшей съёмки. Восстанавливать разрешение с прежними ID и сверять объекты S3 вне транзакций. Перед записью результата повторно проверять версию и состояние. Одним локальным commit фиксировать UPLOADED передачи и COMPLETED попытки только при полном комплекте и соблюдении срока.

#### Завершение на Android

T011–T012 следуют [этапу 9.1](spec.md#завершение-записи). Flutter блокирует повторную отправку. Kotlin сохраняет намерение завершить попытку, сразу прекращает захват и дописывает буферы кодировщика. Сохранить признак успешного закрытия только после записи всех непустых частей и данных очереди. При сбое до закрытия проверить целостность локального комплекта. Само нажатие не гарантирует, что на диске есть полный файл.

После приёма всех commitments собрать [манифест](spec.md#подписанный-манифест) по сохранённым описаниям. Проверить совпадение бинарных данных и хешей на Kotlin и Java, проверить подпись Android на сервере. Сохранить запрос, подпись и ключ повтора атомарно до отправки. При восстановлении использовать исходный запрос без повторного формирования подписи. Не сохранять закрытый ключ и не выводить содержимое подписанного запроса в логи.

#### Фиксация finish в Video Proof

[Этап 9.2](spec.md#контракт-finish) · T006 и T013. CaptureAttemptController принимает запрос. CaptureFinishService координирует DeviceSignatureVerifier, CaptureFinishTransactions и внешний вызов. CaptureManifestValidator сверяет состав в памяти без доступа к репозиториям.

Целевой путь до первого обращения к Challenge — шесть SQL-команд Video Proof без учёта Gateway. Фактическое число проверить на PostgreSQL. Восстановление после конфликтов и вторая транзакция считаются отдельно.

1. SELECT через VideoCaptureAttemptRepository получает попытку владельца, регистрацию и ключ. Вне транзакции записи проверить привязку ID, подпись манифеста и наличие сохранённого результата.
2. В короткой транзакции SELECT FOR UPDATE блокирует попытку и регистрацию в порядке start. При проверке подписи мог завершиться конкурентный finish, прийти фрагмент, произойти отзыв или закрытие планировщиком. Под блокировкой сверить привязку, активность регистрации и ключ повтора. Для новой фиксации проверить состояние и сроки по Clock после ожидания блокировок.
3. Одним SELECT через CapturePromptRepository получить обе фазы. Проверить завершённый INITIAL и ожидаемый FINAL данной попытки.
4. Одним SELECT через CaptureCommitmentRepository прочитать все описания по первичному ключу. За один проход проверить [состав манифеста](spec.md#подписанный-манифест) и суммы в 64-битных целых с контролем переполнения. Отдельные COUNT, SUM и запрос на каждую часть не нужны.

```sql
SELECT part_number, duration_ms, size_bytes, commitment_hash
FROM capture_commitments
WHERE attempt_id = :attemptId
ORDER BY part_number
```

5. UPDATE capture_prompts фиксирует completed_at только для выданного FINAL этой попытки.
6. UPDATE video_capture_attempts сохраняет SEALED, sealed_at, signed_manifest, finish_operation_id, pending_submission_id, begin_operation_id, next_authorization_retry_at для первого фонового повтора и updated_at, увеличивает version. Обе записи должны изменить по одной строке, иначе откатить транзакцию. При конфликте UNIQUE откатить изменения и отдельно сверить попытку и манифест по ключу игрока, не раскрывая чужих данных.

Вызвать BeginProofUpload только после успешного commit без блокировок PostgreSQL. При разрешении отдельная транзакция создаёт передачу с сохранённым ID и переводит попытку в UPLOAD_STARTED. Возвращать 200 после её commit. При неопределённом результате Challenge вернуть 202 для сохранённого SEALED и восстановить разрешение с исходными ID. GET попытки только читает состояние.

Для 029 использовать время разрешения Challenge. Срок передачи считать от дедлайна задания плюс час даже при позднем восстановлении ответа. Если нового разрешения до дедлайна не было, после подтверждённого окончательного отказа сохранить FAILED и sealed_at без создания передачи. Ни локальный таймер Android, ни таймаут gRPC не могут установить отсутствие разрешения.

**Источник данных BeginProofUpload.** При выдаче и восстановлении разрешения читать challenge_tasks по task_id и challenge_days по challenge_day_id. Использовать сохранённые exercise_snapshot и target_snapshot, как в [PublishedTaskReader](../../services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/discovery/service/PublishedTaskReader.java), и day_number связанного дня. Для повтора использовать исходное задание даже после смены дня. ID разрешения, передачи, участия, задания и сроки брать из разрешения. Челлендж и владельца определять по участию. Повтор не зависит от списка текущих My Tasks или доступности Catalog.

[Контракт BeginProofUpload](spec.md#контракт-beginproofupload) и CheckTaskAccess используют [общий proto3-файл](../../contracts/proto/challenge-task-access-v1.proto) с google/protobuf/timestamp.proto. Не копировать сгенерированные классы в сервисы. В ProofAuthorizationMapper взять day_number из challenge_days, exercise_id, variation_id, exercise_name, variation_name, description и instructions из опубликованного упражнения, target.metric, target.value и target.unit из сохранённой цели. Для ProofTaskSnapshot v1 передать task_snapshot_version = 1. В Video Proof записать снимок и версию вместе с созданием video_submissions. При повторе не перезаписывать сохранённые условия.

**Обработка результата в Video Proof.** Сверять operation_id до применения любого бизнес-решения. При AUTHORIZED проверить submission_id, challenge_id и task_id по зафиксированной попытке, наличие authorization_id и participant_id, времена и поддерживаемую версию снимка. Неверный ответ не должен создать передачу или удалить запись. Соблюдать [таблицу исходов](spec.md#результаты-и-восстановление-beginproofupload). Перехватывать технические статусы отдельно от outcome. Первый вызов выполнять после commit SEALED с одним дедлайном без дополнительных попыток внутри finish. GET не запускает повтор.

```yaml
video-proof:
  challenge:
    grpc:
      deadline: 3s
    authorization-recovery:
      fixed-delay: 15s
      batch-size: 20
```

Настройки относятся к BeginProofUpload и его восстановлению. Установить положительные значения. Для случаев, требующих разбора, применять [остановку повторов](spec.md#остановка-автоматических-повторов). Не использовать окончательный FAILED для технических сбоев.

#### Сохранение разрешения в Video Proof

[Этап 9.4](spec.md#создание-передачи-в-video-proof) · T013 и T015. CaptureFinishService и UploadAuthorizationRecoveryJob используют общий ProofUploadAuthorizationService. Он вызывает ChallengeAccessClient вне транзакции, разбирает результат и передаёт корректное разрешение в VideoSubmissionTransactions. Первую транзакцию фиксации манифеста по-прежнему выполняет CaptureFinishTransactions.

Ориентир второй транзакции для первой успешной выдачи — три SQL-команды. Выполнять через Spring Data JPA. Не искать передачу отдельным запросом для каждой новой попытки.

**1. Заблокировать попытку.** Во время RPC фоновый обработчик мог уже сохранить передачу или причину блокировки. Под блокировкой проверить актуальное состояние, версию и связь с исходной командой.

```sql
SELECT id, state, user_id, challenge_id, task_id, task_deadline_at,
       pending_submission_id, begin_operation_id, authorization_block_reason, version
FROM video_capture_attempts
WHERE id = :attemptId
FOR UPDATE
```

Если состояние уже изменилось, восстановить сохранённый результат. Для существующей передачи прочитать её через VideoSubmissionRepository и сверить capture_attempt_id, submission_id (ключ id) и authorization_id. Чужое или противоречивое разрешение не применять. При изменении версии не перетирать решение другого обработчика устаревшим ответом.

**2. Для разрешённой SEALED создать передачу.** Взять now из Clock после блокировки. Выбрать UPLOADING только до срока, иначе VERIFYING. Владелец и задание берутся из попытки, участник, снимок и сроки из проверенного ответа. Начальный version равен 1. Поля завершения и ошибки остаются NULL.

```sql
INSERT INTO video_submissions (
    id, capture_attempt_id, authorization_id, user_id, challenge_id,
    participant_id, task_id, task_snapshot, task_snapshot_version, state,
    task_deadline_at, upload_started_at, upload_deadline_at,
    version, created_at, updated_at
) VALUES (
    :pendingSubmissionId, :attemptId, :authorizationId, :userId, :challengeId,
    :participantId, :taskId, :taskSnapshot, :taskSnapshotVersion, :state,
    :taskDeadlineAt, :uploadStartedAt, :uploadDeadlineAt,
    1, :now, :now
)
```

**3. Перевести попытку в UPLOAD_STARTED в этой же транзакции.**

```sql
UPDATE video_capture_attempts
SET state = 'UPLOAD_STARTED', next_authorization_retry_at = NULL, updated_at = :now, version = version + 1
WHERE id = :attemptId AND state = 'SEALED'
  AND authorization_block_reason IS NULL
  AND version = :version
```

При нуле изменённых строк или конфликте UNIQUE откатить транзакцию. В отдельном чтении проверить сохранённый результат. Совпадающую передачу использовать повторно, конфликт не считать успехом. Обычный путь finish без конкуренции и восстановления — 6 команд Video Proof до RPC, 3 в Challenge и 3 в Video Proof после RPC. Всего 7 SELECT, 2 INSERT, 3 UPDATE и один gRPC-вызов. Фактическое число измерить на PostgreSQL.

**Восстановление.** Короткой транзакцией выбрать готовые строки и до освобождения блокировок перенести их следующий запуск. Сначала строки с наиболее ранним сроком повтора. При равенстве использовать sealed_at и id. Параметр :retryAt строго позже :now. Интервал должен покрывать нормальную обработку партии с учётом таймаута RPC. Ниже одна команда PostgreSQL.

```sql
WITH candidates AS (
    SELECT id
    FROM video_capture_attempts
    WHERE state = 'SEALED'
      AND authorization_block_reason IS NULL
      AND (next_authorization_retry_at IS NULL OR next_authorization_retry_at <= :now)
    ORDER BY next_authorization_retry_at NULLS FIRST, sealed_at, id
    LIMIT :batchSize
    FOR UPDATE SKIP LOCKED
)
UPDATE video_capture_attempts a
SET next_authorization_retry_at = :retryAt
FROM candidates c
WHERE a.id = c.id
RETURNING a.id, a.begin_operation_id, a.pending_submission_id,
          a.user_id, a.task_id, a.version
```

Вызвать BeginProofUpload только после commit. Служебный перенос времени не меняет версию бизнес-состояния и не отменяет ответ уже выполняющегося finish. Перед сохранением результата сверить актуальное состояние, версию и ID. Даже если обработка заняла больше интервала, повтор использует те же ID. При сбое после выбора строки снова доступны с :retryAt. При временной ошибке не откатывать выборку. Старые неуспешные попытки переходят за те, которые уже ждали обработки. Отдельный индекс не добавлять.

Фиксировать причину блокировки только для актуальной версии SEALED. При снятии после разбора проверять ID попытки, состояние и ожидаемую причину. Изменение причины и её очистка обновляют version и updated_at. Не менять sealed_at, манифест и ID. Повторный запуск планировщика использует исходные параметры. При блокировке или выходе из SEALED обнулить next_authorization_retry_at. При снятии блокировки назначить ближайший запуск на текущее время. При UPLOAD_ALREADY_STARTED перечитать собственную передачу по попытке и исходным ID. Совпадающий результат вернуть без повторной записи. Если совпадения нет, сохранить причину UPLOAD_ALREADY_STARTED и остановить повторы.

#### Выдача разрешения в Challenge

[BeginProofUpload](spec.md#разрешение-на-загрузку) · T007.2. Оба RPC принимает один ChallengeTaskAccessGrpcService. В пакете `proof` сервис ProofAuthorizationService вызывает методы `issue` и `recover` отдельного бина ProofAuthorizationTransactions с `@Transactional`. ChallengeProofAuthorizationRepository читает контекст ProofTaskContext и работает с ChallengeProofAuthorizationEntity. [Миграция разрешений](spec.md#challenge_proof_authorizations) из T013 нужна уже на этом шаге.

Одна локальная транзакция READ COMMITTED на методе выдачи. SQL с блокировками оформить через native query в JPA-репозитории. Сетевых вызовов внутри транзакции нет. Для выдачи не нужны Kafka, Redis или распределённая транзакция.

**1. Найти контекст игрока и заблокировать его до принятия решения.**

```sql
SELECT c.id AS challenge_id, c.status AS challenge_status,
       p.id AS participant_id, p.status AS participant_status,
       d.day_number, d.opens_at, d.deadline_at,
       t.id AS task_id, t.exercise_snapshot, t.target_snapshot
FROM challenge_tasks t
JOIN challenge_days d ON d.id = t.challenge_day_id
JOIN challenges c ON c.id = d.challenge_id
JOIN challenge_participants p
  ON p.challenge_id = c.id AND p.user_id = :userId
WHERE t.id = :taskId
FOR SHARE OF c, d
FOR UPDATE OF p
```

Нет строки — вернуть gRPC OK с outcome TASK_NOT_FOUND. Связь через день исключает участие в другом турнире. Участник может выбыть во время выдачи, поэтому блокируем его строку, а турнир и день защищаем от изменения статуса и расписания общими блокировками. Другие игроки могут получать разрешения одновременно. Условия опубликованного задания неизменны. Фильтры текущего дня и статусов на этом шаге скрыли бы законный повтор после смены дня.

**2. После получения блокировки отдельным SELECT найти все совпадения.**

```sql
SELECT id, operation_id, submission_id, participant_id, task_id,
       upload_started_at, task_deadline_at, upload_deadline_at
FROM challenge_proof_authorizations
WHERE operation_id = :operationId
   OR submission_id = :submissionId
   OR (participant_id = :participantId AND task_id = :taskId)
```

В READ COMMITTED отдельный запрос увидит результат транзакции, которую ждали на первом шаге. Не ограничивать выборку одной строкой. Несколько совпавших строк или изменённые данные при совпадении ID означают конфликт. Если совпала только пара участника и задания с другими ID, загрузка уже начата. Для одной полностью совпавшей записи восстановить исходное разрешение без нового допуска и пересчёта сроков. Владелец уже связан с participant_id первым запросом.

**3. Только при отсутствии разрешения проверить допуск и выполнить INSERT.**

После ожидания блокировок и поиска повтора один раз получить Clock.instant(), привести к микросекундам без округления вверх, как в 028. Проверить статусы и обе границы по [правилам выдачи](spec.md#разрешение-на-загрузку). Для разрешённой команды назначить UUID разрешения, использовать проверенное время как upload_started_at и прибавить час к deadline_at дня для upload_deadline_at. Для дедлайна важен upload_started_at. Успешный commit после границы допустим при своевременной проверке. После отката новая выдача снова проверяет время.

```sql
INSERT INTO challenge_proof_authorizations (
    id, operation_id, submission_id, participant_id, task_id,
    upload_started_at, task_deadline_at, upload_deadline_at
) VALUES (
    :id, :operationId, :submissionId, :participantId, :taskId,
    :uploadStartedAt, :taskDeadlineAt, :uploadDeadlineAt
)
```

Возвращать разрешение только после успешного commit. При гонке за уникальный ID между разными участниками откатить транзакцию и отдельно перечитать результат с проверкой контекста и всех совпадений. Восстановить точный повтор либо вернуть конфликт. Не считать произвольную ошибку БД подтверждённым отказом.

| Сценарий без конкурентного нарушения UNIQUE | SELECT | INSERT |
| --- | ---: | ---: |
| Новое разрешение | 2 | 1 |
| Совпадающий повтор, конфликт существующих данных или отказ по сроку | 2 | 0 |
| Задание или участие не найдено | 1 | 0 |

[Измерения T007.2](proof-authorization-verification.md#транзакция-и-sql) подтвердили эти количества без управления транзакцией. Hibernate генерирует UUID при persist без дополнительного SELECT. При конкурентном нарушении UNIQUE проигравший выполняет ещё два SELECT после отката.

#### 06–08. Завершение записи, передача одной партии и результат

```mermaid
sequenceDiagram
    participant M as Android
    participant G as Gateway
    participant V as Video Proof
    participant C as Challenge
    participant S as S3 или MinIO
    M->>G: 06. POST finish
    G->>V: FINAL, манифест и ключ повтора
    V->>V: Зафиксировать SEALED и оба ID
    Note over V,C: Транзакция Video Proof завершена
    V->>C: BeginProofUpload
    C-->>V: Разрешение, отказ или таймаут
    alt Разрешение получено до конца срока доставки
        V->>V: Сохранить передачу и UPLOAD_STARTED
        V-->>G: UPLOADING, ID и срок
        G-->>M: 07. Можно загружать
        M->>G: POST upload-urls
        G->>V: Номера частей партии
        V-->>G: Подписанные ссылки и заголовки
        G-->>M: Ссылки и ограничения
        loop Для каждой недостающей части
            M->>S: PUT фрагмента по подписанной ссылке
            S-->>M: Результат записи объекта
        end
        M->>G: POST confirm-parts
        G->>V: Сверить доставку
        V->>S: Проверить ожидаемые объекты
        S-->>V: Данные сохранённых частей
        V-->>G: Подтверждённые части и остаток
        G-->>M: 07. Продолжить или 08. Все части доставлены
    else Разрешение восстановлено после срока доставки
        V->>V: Сохранить VERIFYING и UPLOAD_STARTED
        V-->>G: VERIFYING без новых ссылок
        G-->>M: Проверяем доставку
    else Результат Challenge неизвестен
        V-->>G: 202 Accepted, SEALED
        G-->>M: Сохранить файлы и проверить состояние попытки
        V->>C: Восстановить разрешение с прежними ID
    else Начало отклонено
        V-->>G: Причина отказа
        G-->>M: Сообщение без выдачи ссылок
    end
```

**Пример восстановления (T013–T016).** Из 12 демонстрационных фрагментов шесть подтверждены. При отправке седьмого пропала связь. После восстановления Video Proof сверяет с S3 спорную часть. Если совпали объект, размер и контрольная сумма, телефон продолжает с восьмой. Если седьмая отсутствует, телефон получает разрешение на неё повторно. При несовпадении содержимого не перезаписываем объект и не показываем успех. Повтор не меняет срок. Экран 08 доступен только при полном подтверждённом наборе. Никакой дальнейшей обработки видео в 029 нет.

**Размеры и длительности.** Контрольные [векторы](../../contracts/examples/video-proof-v1/vectors.json) охватывают init и медиа. Для профиля 029 типичные 10 секунд занимают около 2 620 000 байт. Ограничения проверять по фактическим байтам и сумме длительностей. Граница по ключевому кадру может сдвинуться, отдельный предел отклонения от 10 секунд не вводится. Для нового профиля проверять вместимость полного манифеста в управляющий запрос. Потеря ответа PUT и точность времени включены в [проверки T005](minio.md).

### Приём подписанных описаний частей

[Операция 7](spec.md#подтверждение-фрагмента) · T006 и T011. CaptureCommitmentController принимает CaptureCommitmentRequest (Integer partNumber, Long sizeBytes, Integer durationMs, String sha256, String previousCommitmentHash, String signature). В toString оставить только номер части. CaptureCommitmentResponse содержит UUID attemptId, int partNumber, Instant receivedAt и Instant serverTime.

1. CaptureCommitmentService получает попытку владельца, регистрацию и ключ. Вне транзакции записи CommitmentHashCalculator вычисляет хеш однозначно закодированного описания, DeviceSignatureVerifier проверяет подпись. Одинаковые тестовые данные Kotlin и Java должны давать одинаковые байты и хеш.
2. CaptureCommitmentTransactions блокирует попытку и регистрацию в порядке start. Пока шла проверка подписи, могли отозвать устройство, закрыть попытку или принять часть на другом экземпляре. Поэтому сверить привязку ключа и отзыв, после блокировки прочитать актуальные данные через CaptureCommitmentRepository. Для принятого номера вернуть прежний результат или конфликт до проверок для новых частей.
3. Для новой части получить по attempt_id последний номер и хеш, сумму duration_ms считать с широким целым типом. При пустой цепочке ожидать −1. По Clock после блокировки проверить состояние и сроки, применить снимок размеров и суммарный лимит, проверить номер и предыдущий хеш. Не прибавлять длительность повтора.
4. В одной транзакции INSERT в capture_commitments и UPDATE video_capture_attempts с одним временем received_at, last_activity_at и updated_at, увеличить version. При ошибке откатить обе операции. Отвечать после коммита. Использовать составной PK без дополнительных индексов. Не обращаться к Challenge, S3, Kafka или Redis.

На Android разделить непрерывный захват и последовательную отправку с диска. Один незавершённый запрос описания на попытку не ограничивает параллельность последующих PUT. После обрыва выполнить [вариант Б](spec.md#обрыв-связи-и-финальное-действие). Для первого запроса FINAL Android ждёт подтверждения медиафрагмента, сформированного после восстановления. Сохранить ожидающее нажатие, не считать приём старой очереди выполнением условия. При новом обрыве до первого вызова снова ждать часть после восстановления. Если запрос уже ушёл и ответ потерян, повторить его без дополнительного GET. Сервер проверяет возраст по received_at, отдельного запроса и поля одноразового значения для фрагментов в 029 нет.

### Доставка фрагментов

Для [HTTP на стенде 029](spec.md#передача-частей-в-s3) настроить адрес Gateway и доступный с Android адрес MinIO отдельно от внутреннего адреса Docker. В Android ограничить разрешение открытого трафика тестовой конфигурацией и нужными адресами. Схему брать из конфигурации, URL после подписи не менять. HTTPS и сертификаты в 029 не настраивать.

1. При старте вернуть сохранённый `fragmentDurationSeconds` из конфигурации Video Proof (по умолчанию 10 с). На Android настроить кодирование и границы частей с учётом ключевых кадров. Проверить, что выбранная длительность совместима с таймаутом подтверждений. Вести захват независимо от сети. Зашифрованные части и очередь [подписанных описаний](spec.md#подтверждение-фрагмента) сохранять локально. Обрабатывать описания по порядку через HTTP, сверять цепочку в Video Proof по [capture_commitments](spec.md#capture_commitments).
2. Закрыть последнюю непустую часть, проверить очередь и [подписанный манифест](spec.md#завершение-записи). Исключить гонку SEALED с добавлением части под блокировкой попытки. Использовать разрешение Challenge с upload_started_at до дедлайна даже при позднем получении ответа. Срок разрешения PUT ограничить оставшимся временем загрузки.
3. Android отправляет части в фоне. Для каждой части проверять номер, размер, контрольную сумму и принадлежность попытке при доставке. Не полагаться только на отчёт телефона. Для фоновой отправки использовать Android WorkManager с восстановлением очереди после перезагрузки и проверкой аккаунта и исходного устройства. Расшифровывать в памяти. Сверять SHA-256 исходных байтов. Проверить серверное шифрование объектов в MinIO и целевом S3. Video Proof сообщает maxPartsPerRequest в успешном finish и GET передачи. Применять к обоим POST загрузки. По умолчанию 5 объектов и срок ссылки 5 минут с ограничением дедлайном. Android обрабатывает записи по очереди без приоритетов, по умолчанию до 3 PUT одновременно на телефон. Камера свободна для следующего задания. Video Proof проверяет конкретные версии вне транзакции, затем в короткой транзакции сверяет состояние под блокировкой передачи и сохраняет [video_parts](spec.md#video_parts) для подтверждённых номеров.
4. После сбоя прочитать состояние передачи через GET и сверить спорные части через confirm-parts. Повторять временные ошибки в пределах срока. Если доступ истёк, перевыпустить ссылку только до срока передачи после проверки владельца и устройства. Серверную сверку продолжать и после срока. Пока передача продолжается, удалять локально только подтверждённые части. Ошибка одной части не блокирует остальные. Перед повтором спорного PUT сверить объект. До трёх быстрых повторов через 2, 4 и 8 секунд, затем WorkManager.

5. При восстановлении на Android применять [правила очистки](spec.md#локальные-файлы-после-завершения) по ID текущей попытки. После подтверждённого сервером окончательного отказа прекратить повторы этой попытки и сразу удалить оставшиеся локальные видеофайлы. Повторная обработка того же результата безопасна, если файлы уже удалены. Не планировать отложенное удаление через 24 часа. При неопределённом результате сохранить файлы и данные для восстановления.
6. Показать «Фрагменты загружены» при полном комплекте. На этом поток заканчивается. Не создавать собранное видео, не ставить сообщения в очередь обработки и не менять результат задания.

#### Проверка и восстановление партии

Для обеих операций чтения 11 и 14, а также команд 12 и 13 использовать один [порядок проверки подписи](spec.md#подпись-запросов-устройства). Gateway передаёт исходные байты, заголовки подписи и доверенный контекст владельца. Video Proof читает ключ через связь передачи с попыткой и регистрацией. Проверять подпись до выдачи данных, обращения к S3 и записи результата. В POST проверять активность регистрации. При отзыве доступно только подписанное чтение владельца исходным ключом. Фоновая серверная сверка продолжается.

| Операция | Действия Video Proof |
| --- | --- |
| [12 · upload-urls](spec.md#выдача-ссылок) | Прочитать передачу по ID и владельцу, проверить регистрацию и срок по Clock. По номерам получить ожидаемые размеры и хеши из capture_commitments этой попытки и наличие video_parts этой передачи. Исключить подтверждённые номера. Перед подписанием ограничить срок каждой ссылки остатком до uploadDeadlineAt. Отдельная запись в БД для ссылки не нужна |
| [13 · confirm-parts](spec.md#подтверждение-доставки) | Получить ожидаемые части и уже сохранённые результаты. Вне транзакции найти однозначную версию каждого спорного объекта, проверить HeadObject, размер, SHA-256 и интервал завершения PUT. При отсутствии достоверной суммы прочитать поток конкретной версии и вычислить хеш. ETag не считать SHA-256 |
| [14 · GET передачи](spec.md#чтение-состояния-передачи) | В режиме readOnly одним запросом получить состояние передачи и ожидаемые части по capture_attempt_id с LEFT JOIN video_parts по submission_id и part_number. Из одного набора строк собрать оба списка, количество и суммы байтов. Не вызывать S3 и не запускать сверку из GET |

**Гонка с отзывом ключа.** У клиентских операций 12 и 13 общий порядок блокировок. Сначала взять строку исходной регистрации FOR SHARE, сверить владельца, режим и ACTIVE, затем строку передачи (FOR SHARE для 12, FOR UPDATE для 13). Для 12 окончательный допуск дать под этими блокировками после проверки статуса, дедлайна и состава партии. Подписывать локально с заранее полученными учётными данными, без сети в транзакции. Для 13 эти блокировки брать в транзакции сохранения уже после сетевой сверки. Если отзыв зафиксирован первым, вернуть 409 device_revoked без ссылок или клиентской записи. При обратном порядке выдача или подтверждение уже состоялись. Ранее выданный URL может действовать до истечения, Android прекращает PUT при получении отказа. Серверный планировщик не действует от имени устройства и продолжает сверку без проверки ACTIVE.

Для confirm-parts и фоновой сверки использовать одну логику сохранения. В короткой транзакции заблокировать строку video_submissions, повторно проверить состояние, версию строки и уже подтверждённые номера. При конкурирующем изменении сверить результат с актуальными данными. Сохранить только новые проверенные части, не заменять ранее подтверждённую версию. Проверить полный состав с init, записать итог передачи и попытки атомарно. Ответ вернуть после commit. Дополнительных таблиц и индексов для операций 12–14 нет. При доказанном пропуске срока зафиксировать FAILED и UPLOAD_DEADLINE_PASSED. Для confirm-parts вернуть 409 invalid_submission_state с чтением итога через GET передачи. Если последний confirm-parts потерян, достаточно восстановления клиентом или плановой серверной сверки после срока.

При потере ответа PUT, HTTP 409 или 412 от хранилища сначала вызвать confirm-parts, при необходимости без versionId. Ответ VERIFYING по одной части не мешает остальным при UPLOADING. Только MISSING позволяет заново отправить спорную часть в срок. При потере ответа confirm-parts заново прочитать GET передачи. Если история отправки утеряна, проверить все неподтверждённые номера перед повторными PUT. После срока сверку продолжает сервер.

Для [подтверждения времени](spec.md#video_parts) сохранить консервативный интервал по серверному наблюдению, если точную версию проверили до срока и известна погрешность часов. При более поздней сверке без такого доказательства использовать только проверенные данные провайдера. Пока время не установлено, сохранить VERIFYING и передать на технический разбор. См. [проверку MinIO и ограничения времени](minio.md). Не добавлять сервис приёма или панель управления.

Применить [правила очереди Android](spec.md#локальные-файлы-после-завершения). Перед работой и после обновления сессии сверять владельца и регистрацию. При выходе приостановить отправку. При возвращении владельца или перезагрузке телефона восстановить очередь и сверить результат, даже если задание исчезло. После потери ключа не привязывать попытку к новой установке. Если файла больше нет на телефоне, сначала запросить сверку хранения.

**Одна сессия для приложения и загрузчика.** Только Flutter обновляет токены через существующие [AuthRepository](../../apps/mobile/lib/features/auth/auth_repository.dart) и [SessionOperationCoordinator](../../apps/mobile/lib/features/auth/session_operation_coordinator.dart). Kotlin не получает refresh-токен и не вызывает refresh. У фоновой очереди нет второй копии пары токенов. Для запросов к Gateway использовать доступный access-токен владельца из текущей сессии, не сохранять его в данных задания WorkManager.

При 401 invalid_access_token, если Flutter активен, передать восстановление сессии тому же экземпляру AuthRepository. Проверить, обновился ли уже токен после параллельного запроса. Для того же аккаунта повторить исходную команду с новым токеном максимум один раз. Когда Flutter недоступен и действующего токена нет, приостановить отправку до следующего восстановления сессии приложением. При потерянном ответе refresh применять [правила Identity](../../contracts/openapi/identity-auth-v1.yaml) и штатный повторный вход. Дедлайн не сдвигать. Не путать ошибку Gateway с отказом S3 по истёкшей ссылке.

**Пример для Android.** При нарезке 43 секунд на 10 + 10 + 10 + 10 + 3 секунды первая партия содержит [-1, 0, 1, 2, 3], вторая — [4]. Если у части 2 потерялся ответ, передать её номер без версии. Когда сервер подтвердил объект, загрузить только 4. При доказанном отсутствии 2 запросить ссылки для [2, 4]. Прогресс считать по confirmedBytes / totalBytes. При восстановлении не уменьшать его из-за запоздалого ответа.

**Для сверки с монолитом.** [Старый клиент сдачи](https://github.com/returnaction/flutter/blob/main/mobile/lib/features/submissions/submissions_repository.dart) создавал `submission` по challengeId и workoutId. [Клиент записи](https://github.com/returnaction/flutter/blob/main/mobile/lib/features/trusted_capture/trusted_proof_repository.dart) регистрировал устройство, вызывал `POST /api/v1/submissions/{submissionId}/capture-attempts` и авторизацию попытки. [Android](https://github.com/returnaction/flutter/blob/main/mobile/android/app/src/main/kotlin/com/bang/fitnesschallenge/mobile/trustedcapture/TrustedCaptureManager.kt) управлял подсказками, началом, подтверждениями фрагментов, завершением и отменой.

Video Proof генерирует ID передачи до [BeginProofUpload](spec.md#разрешение-на-загрузку). Успех, отказ и повтор определены в [контракте Video Proof](../../contracts/openapi/video-proof-v1.yaml). Адреса монолита не переносить в контракт Java автоматически.

## Надёжность и безопасность

### Фоновые задачи Video Proof

Периоды по умолчанию и размеры партий задаются конфигурацией. В 029 используем Spring Scheduler в Video Proof и PostgreSQL без Kafka, Redis и отдельного сервиса.

| Задача | Период | Обязанность |
| --- | --- | --- |
| `RegistrationChallengeCleanupJob` | 1 ч | Партиями удалять [запросы регистрации](spec.md#device_registration_challenges) по истечении retention от expires_at. Сохранить устройства и действующие запросы |
| `CaptureAttemptCleanupJob` | 15 с | Закрывать зависшие попытки съёмки по правилам T010–T012 |
| `UploadAuthorizationRecoveryJob` | 15 с после прохода | До 20 SEALED в партии. Выбирать строки без authorization_block_reason с учётом [времени повтора](#сохранение-разрешения-в-video-proof). Повторять BeginProofUpload с исходными ID даже после дедлайна. Соблюдать [правила восстановления](spec.md#результаты-и-восстановление-beginproofupload) |
| `UploadDeadlineJob` | 30 с | Находить просроченные UPLOADING и переводить в VERIFYING для сверки. Запрет новых ссылок действует с дедлайна независимо от планировщика |
| `UploadVerificationJob` | 30 с | Сверять VERIFYING с манифестом и версиями S3, применять [переходы передачи](spec.md#состояния-передачи) |

На нескольких экземплярах выбирать партии через `FOR UPDATE SKIP LOCKED` в короткой транзакции. Блокировка освобождается при commit. Для вызовов Challenge применять перенос времени повтора. Для сверки S3 применять описанный ниже порядок. gRPC и S3 вызывать вне транзакции. Перед сохранением повторно проверять версию и состояние. Ограничить повторы за проход, при длительных сбоях увеличивать интервал, оставляя неизвестный исход для следующей сверки.

- Личность брать из проверенной сессии, цель и время из Challenge. Проверять владельца при каждом обращении к попытке. Не доверять полям телефона о результате упражнения.
- Для одной и той же команды с ключом повтора повтор должен вернуть прежний результат. Повтор с изменённым заданием и тем же ключом отклонять. Проверить два устройства с разными ключами.
- Хранить минимум диагностических данных — этап, код ошибки, время и обезличенный идентификатор операции. Исключить медиа, секреты и персональные данные.
- Применять [режимы проверки ключа Android](spec.md#режимы-проверки-ключа-android) на стороне Video Proof. В production исключить запуск с LOCAL и использование локальных регистраций. При ошибке Android Key Attestation в STRICT показать причину без раскрытия сертификатов и ключей. Не повторять запрос с ослабленной проверкой. Результаты эмулятора в LOCAL учитывать отдельно от физического устройства в STRICT.

### Распределение сверок S3

В [video_submissions](spec.md#video_submissions) использовать одно nullable-поле next_verification_at. При переходе в VERIFYING оно пустое, при выходе очищается. Выборка и перенос срока выполняются в одной короткой транзакции. Приоритет у самой ранней готовой строки, включая давно ожидающие повторы. Размер партии и период ограничены настройками планировщика.

```sql
WITH due AS (
    SELECT id
    FROM video_submissions
    WHERE state = 'VERIFYING'
      AND (next_verification_at IS NULL OR next_verification_at <= :now)
    ORDER BY COALESCE(next_verification_at, updated_at), id
    LIMIT :batchSize
    FOR UPDATE SKIP LOCKED
)
UPDATE video_submissions s
SET next_verification_at = :retryAt
FROM due
WHERE s.id = due.id
RETURNING s.id, s.version, s.next_verification_at
```

До commit назначить retryAt в будущем. Не менять бизнес-версию при самом подборе. Вне транзакции проверить [версии и время](spec.md#video_parts). При сбое другой экземпляр подхватит запись после retryAt. Если проверка затянулась, возможны два чтения S3. В транзакции сохранения заблокировать передачу и сверить состояние, version и уже подтверждённые части. При изменении бизнес-версии не затирать новый результат. Если изменилось только next_verification_at, применить доказанную доставку при той же версии. Обновлять расписание повторной проверки при неопределённом исходе может только текущий подбор с совпадающим next_verification_at. При выходе из VERIFYING очистить это поле. При изменении состава подтверждённых частей увеличивать version, даже если статус не изменился. При неопределённости сохранить ожидание с новым временем проверки. Клиентский confirm-parts не зависит от расписания и использует общую проверку актуальности данных. Не продлевать срок доставки.

**Проверка двух экземпляров.** Для примера при переносе на 30 с и сверке за 45 с второй экземпляр подбирает строку на 30-й секунде. На 45-й первый сохраняет доказанный полный комплект и увеличивает version. На 75-й второй видит терминальный итог и не меняет его. Если первый завершился аварийно до сохранения, второй сохраняет комплект сам. Дедлайн в обоих вариантах прежний. При отзыве отдельно проверить оба порядка для выдачи URL и отзыва во время обращения к S3 в confirm-parts.

## Проверка

- На Flutter проверить навигацию, двойное нажатие, отказ в разрешениях и смену аккаунта. На Android отдельно проверить начало и прекращение захвата аудио и видео.
- Для согласованных серверных операций использовать фиксированный Clock на границе суток, два экземпляра сервиса и PostgreSQL. Смоделировать потерю ответа после сохранения результата.
- На физическом Samsung пройти [сценарий Бори](spec.md#сценарии) и [матрицу сбоев](tasks.md#проверка-и-выпуск). Для каждого зафиксировать ожидаемое и фактическое состояние телефона и сервера.
- Сравнить ожидаемые фрагменты с объектами MinIO. Проверить недостающую часть, повреждение, повтор PUT, потерю ответа и перезапуск. Убедиться, что после доставки не появляется собранный файл и не запускаются обработка или модерация.

## Риски и решения

| Риск | Что нужно решить |
| --- | --- |
| Перенести старую ошибку вместе с Kotlin | Попробовать воспроизвести известный симптом. Отсутствие воспроизведения не блокирует работу. После проверки выбрать, что оставить, адаптировать или переписать. |
| Потерять сеть на последних повторениях | Проверить [ожидание свежей части](spec.md#обрыв-связи-и-финальное-действие) при задержке, накопленной очереди и достижении таймаута. |
| Подменить проверку жеста кнопкой | Фиксировать подтверждение игрока без утверждения о распознавании жеста или личности. AI/ML исключены. |
| Принять старый срок загрузки | Проверить пример 19:04 → 20:05 из [бизнес-правил](spec.md#бизнес-правила). |
