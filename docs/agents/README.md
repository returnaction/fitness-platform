# Команда Codex

Начни с [правил проекта](../../AGENTS.md). В [порядке работы команды](workflow.md) описаны режимы Fast, Standard и Critical, делегирование, повторное ревью и разрешение разногласий.

## Шпаргалка по работе с агентами

Для новой идеи начни с шага 1. Для задачи из уже согласованной спецификации переходи к шагу 2. Скопируй только нужный блок. В примерах замени `029`, `T009` и `53-challenge-drafts-spec` на свои значения. Для локальной работы убери строки с разрешением на commit и push.

### 1. Создать черновик спецификации · Codex Desktop

```text
$create-spec Critical
Моя идея — [что должен уметь пользователь и зачем].
```

Замени текст в скобках своей идеей. [Выбери режим](workflow.md#режимы-создания-спецификации) — Fast для самостоятельной подготовки, Standard для работы с архитектором и тестировщиком, Critical для проверки реализуемости и независимого ревью. Без режима действует Fast.

[Команда](../../.agents/skills/create-spec/SKILL.md) подготовит `spec.md`, `plan.md` и `tasks.md` в статусе `draft`. Текущая спецификация останется активной. Согласуй требования и отдельно разреши переход к новой спецификации, когда будешь готов. [Правила создания спецификации](../../specs/README.md#рабочий-процесс).

### 2. Выполнить одну задачу · Codex Desktop

Открой корень проекта в новом чате. Выбери [режим работы](workflow.md#выбор-режима). Без указания режима действует Fast.

```text
$implement-spec-task 029 T009 Critical
Разрешаю commit и push в ветку 53-challenge-drafts-spec.
```

[Команда запуска](../../.agents/skills/implement-spec-task/SKILL.md) проверяет зависимости и ограничивает работу одной задачей. Если нужен физический телефон, отдельно укажи устройство и разрешённые действия.

### 3. Запросить независимое ревью · ChatGPT в браузере

После подтверждения push открой чат проекта с доступом к GitHub. Для [ревью без правок](../../AGENTS.md#task-handoff-between-codex-desktop-and-chatgpt) достаточно ID задачи.

```text
Проверь T009.
```

### 4. Исправить подтверждённые ошибки · ChatGPT в браузере

Если ревью выявило ошибки, продолжи в том же чате.

```text
Исправь подтверждённые замечания по T009 и повтори затронутые проверки.
В отчёте T009 сохрани выводы независимого ревью, исправления и результаты проверок.
Сделай commit и push в ветку 53-challenge-drafts-spec.
```

### 5. Разобрать пропущенные ошибки · Codex Desktop

Обнови локальную ветку после публикации исправлений. Если замечания остались только в браузере, добавь их к сообщению.

```text
$improve-agents 029 T009
```

[Разбор](../../.agents/skills/improve-agents/SKILL.md) вернёт предложения в чат без изменения файлов. Выбери, какие рекомендации принять.

### 6. Применить согласованные улучшения · Codex Desktop

Продолжи в чате шага 5, если есть согласованные изменения.

```text
Примени согласованные изменения инструкций агентов по итогам T009.
Проверь изменения. Сделай commit и push в ветку 53-challenge-drafts-spec.
```

## Роли

В [roles](roles/) описаны обязанности и результаты работы. Имена агентов и ссылки на инструкции задаются в [конфигурациях Codex](../../.codex/agents/).

| Агент | Инструкция |
| --- | --- |
| architect | [Границы системы и порядок изменений](roles/architect.md) |
| java_developer | [Серверная разработка и самопроверка](roles/java-developer.md) |
| flutter_developer | [Мобильный клиент и проверка на устройстве](roles/flutter-developer.md) |
| code_reviewer | [Регрессии и качество кода](roles/code-reviewer.md) |
| test_engineer | [Стратегия тестирования и доказательства](roles/test-engineer.md) |
| security_reviewer | [Права доступа и защита данных](roles/security-reviewer.md) |

## Технические знания

Для разработки и ревью Java, включая тесты, обязательны [инженерные стандарты](../engineering-standards.md), [инструкция роли](roles/java-developer.md) и [технические правила Java](knowledge/java/standards.md). Остальные справочники открывай по задаче.

| Тема | Справочники |
| --- | --- |
| Java | [Язык](knowledge/java/language.md) · [Производительность](knowledge/java/performance.md) · [Паттерны GoF](knowledge/java/design-patterns.md) |
| Spring | [Spring Boot](knowledge/spring/boot.md) · [Выполнение операций](knowledge/spring/execution.md) · [HTTP-клиенты](knowledge/spring/http-client.md) |
| Базы данных | [Hibernate и JPA](knowledge/database/hibernate-jpa.md) · [Запросы](knowledge/database/hibernate-queries.md) · [PostgreSQL](knowledge/database/postgresql.md) |
| Архитектура | [Образцы реализации микросервисов](knowledge/architecture/implementation-references.md) · [Распределённые операции](knowledge/architecture/distributed-systems.md) · [Проверка результата по SDD](knowledge/architecture/review-and-delivery.md) |
