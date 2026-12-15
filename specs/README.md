# Спецификации продукта

Эта папка хранит спецификации отдельных продуктовых возможностей, которые ещё
предстоит реализовать или которые уже реализованы. Спецификация отвечает на
вопрос **«что именно должна делать функция»**. Она не заменяет архитектурные
документы в [`system-design`](../system-design/README.md): там описаны общие
границы системы, сервисы и принятые решения.

## Кто выполняет задачи

По умолчанию исполнитель сам проходит согласованные задачи в `tasks.md`.
Единственный признак готовности задачи — её отметка в этом файле после проверки.
Для делегирования работы в Codex явно выберите [Standard или Critical](../docs/agents/workflow.md).
Для работы достаточно трёх документов — `spec.md`, `plan.md` и `tasks.md`.

## Структура

```text
specs/
  templates/                   # Неизменяемые заготовки документов
    spec.md
    plan.md
    tasks.md
  001-user-registration/       # Одна конкретная продуктовая возможность
    spec.md
    plan.md
    tasks.md
```

Каталог вида `001-short-feature-name` создаётся для одной самостоятельной
пользовательской возможности, а не для класса, таблицы или технической
задачи. Номер уникален, последователен и никогда не используется повторно.

## Рабочий процесс

Перед созданием первой спецификации прочитать [конституцию проекта](constitution.md):
она задаёт обязательные технические принципы. Затем:

1. Выбрать рабочую ветку по [правилам ветвления](../AGENTS.md#git-branches).
   В ней создать следующий пронумерованный каталог функции и скопировать
   в него документы из `templates/`.
2. Сначала заполнить `spec.md`: цель, границы, сценарии, правила и критерии
   готовности. После согласования поведения с пользователем присвоить
   спецификации статус `approved`.
3. Заполнить `plan.md`: затрагиваемые сервисы, данные, API/события, риски и
   способ проверки. Ссылаться на конкретные материалы `system-design`.
4. Разбить план в `tasks.md` на небольшие проверяемые шаги. По команде
   пользователя начать реализацию согласованной спецификации в её рабочей ветке.
5. После реализации обновить статус спецификации и отметить проверку
   критериев готовности. Существенное новое поведение — новая спецификация
   либо явно описанное изменение существующей.

## Статусы

- `draft` — черновик, требования ещё обсуждаются.
- `approved` — поведение согласовано, можно планировать реализацию.
- `in-progress` — работа по плану началась.
- `implemented` — критерии готовности выполнены и проверены.
- `superseded` — заменена другой спецификацией; указывается ссылка на неё.

## Границы документов

| Документ | Главный вопрос |
| --- | --- |
| `system-design/` | Как в целом устроена система и какие решения приняты? |
| `specs/<номер>-<функция>/spec.md` | Какое пользовательское поведение и правила должны быть? |
| `plan.md` | Как безопасно реализовать это поведение в данной архитектуре? |
| `tasks.md` | Какие небольшие шаги нужно выполнить и проверить? |
| `contracts/` | Какой точный машинно-читаемый API, gRPC или формат события? |


## Текущий статус

Активна [029 — Выполнение задания через камеру](029-task-camera/spec.md) — `in-progress`. Фронтальная камера Android и загрузка отдельных фрагментов в S3. T004, [T005](029-task-camera/minio.md) и [T006.1](029-task-camera/database-verification.md) приняты. [T006.2](029-task-camera/gateway-verification.md) и [T006.3](029-task-camera/preparation-verification.md) приняты. [T007.1](029-task-camera/task-access-verification.md) и [T007.2](029-task-camera/proof-authorization-verification.md) приняты. [T008.1](029-task-camera/registration-challenge-verification.md) ожидает ревью. T006, T008 и T013 открыты. [Макет камеры](029-task-camera/task-camera.html) · [План](029-task-camera/plan.md) · [Задачи](029-task-camera/tasks.md).

[030 — Упрощение микросервисов](030-service-simplification/spec.md) — `in-progress`. Изменения T001–T015 включены в `53-challenge-drafts-spec`. T016 отложена, T017 открыта. [План](030-service-simplification/plan.md) · [Задачи](030-service-simplification/tasks.md) · [Проверки](030-service-simplification/verification.md).

[031 — Сборка видео из фрагментов и сохранение в S3](031-video-assembly/spec.md) — `draft`. [План](031-video-assembly/plan.md) · [Задачи](031-video-assembly/tasks.md).

[032 — Проверка видео с подсказкой ИИ](032-video-review/spec.md) — `draft`. [Макет v2](032-video-review/video-review-v2.html) · [План](032-video-review/plan.md) · [Задачи](032-video-review/tasks.md).

[028 — Мои задания](028-my-tasks/spec.md) — `implemented`. [Результаты приёмки](028-my-tasks/verification.md). [Макет My Tasks](028-my-tasks/my-tasks.html) · [План](028-my-tasks/plan.md) · [Задачи](028-my-tasks/tasks.md).

[027 — Автоматический старт челленджа](027-automatic-challenge-start/spec.md) — `implemented`. T001–T010 завершены. [Проверки через Gateway и приёмка на Samsung](027-automatic-challenge-start/verification.md).

[026 — Мои челленджи](026-my-challenges/spec.md) — `implemented`. [Проверка Challenge и приёмка на Samsung](026-my-challenges/tasks.md#приёмка-10-декабря-2026).

[025 — мобильный поиск челленджа, карточка и вступление](025-mobile-challenge-discovery-and-join/spec.md) — `implemented`. T001–T006 выполнены в ветке `53-challenge-drafts-spec`. [Приёмка на Android](025-mobile-challenge-discovery-and-join/tasks.md#приёмка-t006-на-android-9-декабря-2026).

[024 — доступные челленджи и вступление](024-challenge-discovery-and-join/spec.md) получила статус `implemented` 2026-12-09. T001–T006 приняты, карточка T007 реализована. [Невыполненные пункты и результаты проверки](024-challenge-discovery-and-join/verification.md#итог-024). [022 — создание челленджа в мобильном приложении](022-mobile-challenge-creation/spec.md) реализована в ветке `53-challenge-drafts-spec`. [Результаты локальной приёмки 022](022-mobile-challenge-creation/verification.md). Серверная часть описана в [021](021-challenge-creation/verification.md).

Реализация [007 — Exercise Catalog](007-exercise-catalog-readonly-mvp/spec.md)
принята 2026-11-18 (`implemented`). Подготовка VPS и локальные проверки завершены.
Первый выпуск и проверки работающего сервиса отслеживаются в [задачах 007](007-exercise-catalog-readonly-mvp/tasks.md).

[019-daily-reward](019-daily-reward/spec.md)
завершена (`implemented`) и принята пользователем 2026-11-17.
Результаты проверок и ограничения сохранены в
[verification.md](019-daily-reward/verification.md).
Закрытие 019 не означает merge, deploy или завершение оставшихся задач 018.

Подготовлена на будущее [020-service-http-structure](020-service-http-structure/spec.md)
(`draft`): структура общих HTTP-компонентов других сервисов по подходу Coins.
Реализация отложена, спецификация не активирована.

Также сохранена завершённая [019-mobile-home-balance](019-mobile-home-balance/spec.md)
из main. Номер 019 был независимо использован двумя ветками; оба каталога
сохранены для истории, ссылки различаются по полному имени. Новые номера
не должны повторяться; 020 уже занята будущей унификацией HTTP-компонентов.
