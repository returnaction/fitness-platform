# Резервное копирование и восстановление

Очистка событий, восстановление после сбоев, сверка Coins и PostgreSQL backup.

В первой версии действует [gRPC + Outbox](../messaging/12-kafka-event-contract-draft.md#доставка-в-первой-версии).
Разделы про Kafka, позиции чтения и повторное чтение топиков относятся
к возможному переходу в будущем. Необходимость резервирования БД сохраняется.

- [Kafka и ожидающие события: хранение и план проверки](52-event-retention-and-validation.md)
- [Защитные записи и восстановление событий: проект v1](53-event-recovery-and-safe-cleanup.md)
- [Восстановление событий и Coins: проект технического контракта](54-event-recovery-contract.md)
- [Снимки восстановления и сверка Coins: проект v1](55-recovery-snapshots-and-coins.md)
- [PostgreSQL backup и WAL: проект учебной системы](56-postgresql-backup-plan.md)

[К началу System Design](../../README.md).
