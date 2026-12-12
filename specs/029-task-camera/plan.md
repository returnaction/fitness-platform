# План реализации: выполнение задания через камеру

> **Спецификация:** [029](spec.md)  
> **Статус:** draft  
> **Связанные документы system-design:** [право записи](../../system-design/interactions/41-challenge-video-authorization.md) · [Video Proof](../../system-design/services/video-proof/40-video-proof-service.md) · [срок доставки](../../system-design/services/video-proof/42-video-upload-deadline.md)

## Краткое решение

Сначала воспроизвести ошибки старой версии и выбрать последний экран 029. Затем сверить результат 028 в основной рабочей ветке. До этого момента ниже приведены варианты проектирования без утверждения интерфейсов, таблиц и зависимостей.

В [028](../028-my-tasks/plan.md) точкой входа служит Start task в подробностях упражнения. Передавать выбранный `taskId`, при возврате обновлять состояние этого задания. Если задача исчезла, не искать замену по названию.

## Затрагиваемые границы

| Область | Предлагаемое изменение | Владелец |
| --- | --- | --- |
| Flutter | Разделить подготовку, запись, ожидание ответа и фоновую отправку. Блокировать повторный старт на экране. | Мобильное приложение |
| Android | Проверить повторное использование Camera2, предварительных проверок, шифрования и возобновления передачи. | Нативная часть клиента |
| Gateway | Пропускать только согласованные операции авторизованного игрока. | Gateway |
| Challenge | Проверять участие, задание и срок. Отдельно фиксировать начало загрузки. | Challenge |
| Video Proof | Связывать устройство, техническую попытку и файлы. Уточнить границу с Challenge до реализации. | [Video Proof](../../services/video-proof-service/README.md), пока заготовка |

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

[Модель Challenge](../../system-design/services/challenge/38-challenge-data-model.md) и [модель Video Proof](../../system-design/services/video-proof/40-video-proof-service.md) — проектные материалы. До выбора границы 029 миграции не планируются. Если появится сохраняемое разрешение или попытка, сначала дополнить [описание данных](spec.md#данные-и-конфиденциальность), затем определить миграции и тесты ограничений на PostgreSQL.

Старый монолит мог заблокировать строку сдачи в общей базе. В новой системе каждый сервис меняет только свои данные. Проверку конкурирующих записей обеспечить на уровне базы владельца. Сетевой вызов выполнять вне транзакции. При потере ответа восстанавливать результат той же операции.

## Контракты и взаимодействия

| Направление | Тип | Назначение | Совместимость |
| --- | --- | --- | --- |
| Flutter → Gateway → Challenge | HTTP v1 | [Чтение My Tasks из 028](../028-my-tasks/spec.md#api-и-контракты) | Не добавлять побочных эффектов в GET |
| Flutter → Gateway → Video Proof | Вариант HTTP | Подготовка записи по заданию и повтор после потери ответа | Контракт и маршруты открыты |
| Video Proof → Challenge | Вариант gRPC, внутренний запрос между сервисами | Право записи и отдельное начало загрузки | [Проект взаимодействия](../../system-design/interactions/41-challenge-video-authorization.md), требует решения |

**Для сверки с монолитом.** [Старый клиент сдачи](https://github.com/returnaction/flutter/blob/main/mobile/lib/features/submissions/submissions_repository.dart) создавал `submission` по challengeId и workoutId. [Клиент записи](https://github.com/returnaction/flutter/blob/main/mobile/lib/features/trusted_capture/trusted_proof_repository.dart) регистрировал устройство, вызывал `POST /api/v1/submissions/{submissionId}/capture-attempts` и авторизацию попытки. [Android](https://github.com/returnaction/flutter/blob/main/mobile/android/app/src/main/kotlin/com/bang/fitnesschallenge/mobile/trustedcapture/TrustedCaptureManager.kt) управлял подсказками, началом, подтверждениями фрагментов, завершением и отменой.

В новой модели несколько заданий одного дня должны различаться по `taskId`. Прежде чем закрепить операции в [spec.md](spec.md#api-и-контракты), решить, кто выдаёт идентификатор сдачи и как восстановить состояние при повторе. Для каждой команды согласовать пример успешного ответа, отказа и повтора. До этого адреса монолита нельзя использовать как контракт Java.

## Надёжность и безопасность

- Личность брать из проверенной сессии, цель и время из Challenge. Проверять владельца при каждом обращении к попытке. Не доверять полям телефона о результате упражнения.
- Для одного и того же запроса повтор должен вернуть прежний результат. Повтор с изменённым заданием и тем же ключом отклонять. Проверить два устройства с разными ключами.
- Хранить минимум диагностических данных — этап, код ошибки, время и обезличенный идентификатор операции. Исключить медиа, секреты и персональные данные.
- При отказе проверки устройства показывать конкретную причину. Не отключать проверку ради прохождения теста.

## Проверка

- На Flutter проверить навигацию, двойное нажатие, отказ в разрешениях и смену аккаунта. На Android отдельно проверить начало и прекращение захвата аудио и видео.
- Для согласованных серверных операций использовать фиксированный Clock на границе суток, два экземпляра сервиса и PostgreSQL. Смоделировать потерю ответа после сохранения результата.
- На физическом Samsung пройти [сценарий Бори](spec.md#сценарии) и [матрицу сбоев](tasks.md#проверка-и-выпуск). Для каждого зафиксировать ожидаемое и фактическое состояние телефона и сервера.

## Риски и решения

| Риск | Что нужно решить |
| --- | --- |
| Перенести старую ошибку вместе с Kotlin | Сначала воспроизвести симптом. После проверки выбрать, что оставить, адаптировать или переписать. |
| Потерять сеть на последних повторениях | Проверить зависимость от свежего подтверждения фрагмента. Обсудить допустимую паузу и последствия для игрока. |
| Подменить проверку жеста кнопкой | Согласовать способ проверки с владельцем продукта. Отдельно оценить данные, которые действительно доступны проверяющему. |
| Принять старый срок загрузки | Проверить пример 19:04 → 20:05 из [бизнес-правил](spec.md#бизнес-правила). |
