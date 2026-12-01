# Проверка 024

## T001. Совместимость контрактов

Проверены файлы ветки `53-challenge-drafts-spec` после коммита `45d115a`. Версии инструментов взяты из [requirements-validation.txt](../../contracts/openapi/requirements-validation.txt).

```powershell
python -m openapi_spec_validator contracts/openapi/challenge-v1.yaml
python -m openapi_spec_validator contracts/openapi/gateway-v1.yaml
```

Обе команды вернули OK. Индекс контрактов ссылается на оба файла. После разрешения ссылок четыре операции из [таблицы маршрутов](plan.md) совпали у Gateway и Challenge, включая методы, пути, operationId и схемы. Все три пути перечислены в protected-paths Gateway. Ошибка проверки сессии 503 identity_unavailable описана в общей политике Gateway.

JSON Schema Draft 2020-12 с проверкой форматов: прошли 28 проверок текущих примеров, 16 проверок примеров ответов публикации 021 и отдельная проверка SUCCEEDED с результатом вступления. Сравнение с коммитом 021 `ac7efe2` подтвердило сохранение HTTP-статусов и схем ответов прежних операций. Для успешного чтения операции добавлен второй допустимый тип результата. Старый результат публикации и новый результат вступления различаются обязательным полем status публикации, которое схема вступления запрещает.

SHA-256 вычислен по правилам TAKT (UTF-8 без BOM, переводы строк LF).

| Файл | SHA-256 |
|---|---|
| [contracts/openapi/challenge-v1.yaml](../../contracts/openapi/challenge-v1.yaml) | `2d57a22a6deffe1bc85a547980e40d5c21ba03b7c099fa989699e4c6bbf7469a` |
| [contracts/openapi/gateway-v1.yaml](../../contracts/openapi/gateway-v1.yaml) | `ecef6ee28f85d702ed124689522ad082608aa76755a47715bc3c3cba70b6eeca` |
| [contracts/README.md](../../contracts/README.md) | `a170b0fd130f23ecdc7a2e905134d088d59fc8e3bdab1169257fb103165ac8bf` |

Проверка выполнена на уровне контрактов. Сборка и сквозная проверка работающих сервисов относятся к T005.

## T002. Проверка с Docker на хосте

2 декабря 2026 года команда `.\mvnw.cmd -pl services/challenge-service -am verify` завершилась с BUILD SUCCESS. Docker Engine 27.3.1 доступен на хосте. В песочнице обращение к именованному каналу Docker Desktop вернуло Access is denied.

Challenge: 98 тестов учтено, 96 прошли, ошибок и падений нет, 2 условные проверки mTLS пропущены. ChallengeJoinMigrationTest выполнил 1 тест, ChallengeServiceApplicationTest — 32, без пропусков. Модуль gRPC-контрактов выполнил ещё 3 теста. [Локальный журнал сборки](../../services/challenge-service/target/t002-host-verify.log). Автоматический запуск TAKT остановился до ревью.

### Автоматический прогон TAKT и ревью T002

TAKT выполнил `host_tests` в запуске `20261201-213331-maven-module-services-challeng`. Maven завершился с кодом 0. В Challenge прошли 96 тестов из 98, 2 условных теста mTLS пропущены. ChallengeJoinMigrationTest и все 32 теста ChallengeServiceApplicationTest выполнились. Шаг review получил BUILD SUCCESS, результаты классов и патч семи файлов из review_paths. [Локальный вывод Maven](../../.takt/runs/host-verify-40542ae635fd40cda4316150623df2fa.log) · [Журнал TAKT](../../.takt/runs/20261201-213331-maven-module-services-challeng/logs/20261202-003331-ot685i.jsonl)

Ревьюер нашёл пробел: тест повторяет ключ игрока в том же челлендже, но должен также проверить повтор для другого челленджа. Иначе ошибочная уникальность по тройке (игрок, челлендж, ключ) может пройти тест. Итог ревью — blocked: вложенный Codex не смог самостоятельно прочитать рабочее дерево и сверить спецификацию. T002 открыта.

### T002 — повторное ревью завершено

TAKT выполнил host_tests → review (FIX_TEST) → test → host_tests → review (APPROVED). Тестировщик проверил уникальность ключа одного игрока между двумя челленджами и успешное вступление с новым ключом. Повторный Maven verify завершился успешно. В Challenge выполнено 96 тестов, 2 условных теста пропущены. Ревьюер сверил изменения в рабочем дереве с патчем повторной сборки. [Журнал TAKT](../../.takt/runs/20261201-213926-task-id-t002-task-t002-changes/logs/20261202-003926-zcjy0m.jsonl) · [Повторная сборка](../../.takt/runs/host-verify-bace29913b9b4ad380dc9becacb046e9.log).
