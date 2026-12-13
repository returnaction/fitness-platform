# Команда Codex

Начни с [правил проекта](../../AGENTS.md). В [порядке работы команды](workflow.md) описаны режимы Fast, Standard и Critical, делегирование, повторное ревью и разрешение разногласий.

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
