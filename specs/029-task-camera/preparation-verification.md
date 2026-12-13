# T006.3 · Проверка подготовки задания

13 декабря 2026 года, ветка `53-challenge-drafts-spec`, исходный HEAD `6e0ef38`.
[Задачи 029](tasks.md) · [Матрица](plan.md#чтение-для-подготовки) · [Конфигурация](../../services/video-proof-service/README.md#настройки-подготовки)

## Повторная проверка после ревью f7d364f

Контроллер принимает `@PathVariable UUID` по образцу Challenge. Для B17 проверены HTTP 400 при ошибке преобразования и обращение за допуском с нормализованным UUID для `1-2-3-4-5`. Требования к идентификатору игрока и ответу Challenge сохранены.

На Temurin 25.0.5 прошли 138 тестов Maven verify без Docker (5 Contracts, 85 Gateway, 48 Video Proof). SpotBugs не нашёл дефектов. Из-за отсутствия Docker ещё 26 тестов выполнены в отдельной копии на временной PostgreSQL 17.5. В трёх классах заменён только способ подключения к БД вместо Testcontainers. Всего проверено 164 сценария. Прошёл `python contracts/openapi/verify_video_proof.py`.

Проверен [скрипт локальной настройки](../../scripts/initialize-local-env.ps1) на чистой установке и с существующим `.env`. Повторный запуск сохранил значения и сертификаты. JAR запущен с профилем local, обновлённым окружением предыдущей версии и одноразовой PostgreSQL. Проверка `/actuator/health` вернула `UP` без запущенного сервера Challenge.

## Исходная проверка T006.3

На Temurin 25.0.5 команда `.\mvnw.cmd -B -ntp -pl services/gateway-service,services/video-proof-service -am verify` завершилась BUILD SUCCESS. Все 163 теста прошли без пропусков. Из них 5 в gRPC Contracts, 85 в Gateway и 73 в Video Proof (22 клиента, 5 сервиса, 18 подготовки с PostgreSQL, 20 Security и 8 схемы и запуска). SpotBugs не нашёл дефектов. Это сборка затронутых модулей с зависимостями.

Прошли `python -E contracts/openapi/verify_video_proof.py`, проверка OpenAPI Video Proof, Gateway и Identity через openapi_spec_validator и 13 векторов TVP1. В изменённых файлах и журналах Maven не обнаружены токены, закрытые ключи или сертификаты.

## Уровни проверки

- **HTTP** — TaskPreparationIntegrationTest, Tomcat и PostgreSQL 17 Testcontainers. Тестовые снимки создаются SQL в собственной базе. Часы и клиент Challenge заменены. Для B27 подменён отказ репозитория. StatementInspector фиксирует команды Hibernate отдельно от SQL подготовки данных. На входе в клиент проверяется отсутствие активной транзакции Spring.
- **Service** — TaskPreparationServiceTest с фиксированными часами и заданной проекцией.
- **RPC** — ChallengeAccessClientIntegrationTest, настоящий клиент и тестовый сервер gRPC с обязательным mTLS и одноразовым CA. Проверены имя сервера, передача обоих ID, решения, технические статусы, предел ожидания и отсутствие вызова после исчерпания бюджета.
- **Security** — VideoProofSecurityIntegrationTest с настоящим контроллером подготовки и подменёнными репозиторием и клиентом.
- **Gateway** — JwtValidationTest с тестовым HTTP upstream и подменой CheckSession. Клиентский срок отброшен. После задержки Identity передан исходный срок, остальные 13 операций Video Proof его не получают.

| Сценарий | Проверенный результат | Тест |
| --- | --- | --- |
| B01 | ALLOWED → PREVIEW с временем Challenge, SEALED другого задания не мешает | HTTP, RPC |
| B02 | Решение UNAVAILABLE → 409 task_unavailable | HTTP, RPC |
| B03 | DEADLINE_PASSED → 409 task_deadline_passed | HTTP, RPC |
| B04 | Чужое и отсутствующее задание дают одинаковый 404 task_not_found | HTTP, RPC |
| B05 | AUTHORIZED → 409 capture_already_active | HTTP |
| B06 | CAPTURING → 409 capture_already_active | HTTP |
| B07 | SEALED без передачи → WAIT_FOR_AUTHORIZATION с attemptId, включая блокировку повторов | HTTP |
| B08 | UPLOADING до срока → RESUME_UPLOAD | HTTP, Service |
| B09 | Ровно в срок и позже → VERIFYING, за 1 нс до срока → RESUME_UPLOAD | HTTP, Service |
| B10 | VERIFYING → VERIFYING | HTTP |
| B11 | UPLOADED сохраняется при поздней сверке доставки | HTTP |
| B12 | Пять причин окончательного отказа дают 409 proof_upload_denied, upload_deadline_passed или integrity_check_failed | HTTP |
| B13 | ABORTED и FAILED до фиксации допускают новую проверку | HTTP |
| B14 | Передача имеет приоритет над 100 прерываниями с равными и более поздними метками | HTTP |
| B15 | Два игрока с одним заданием видят только свои attemptId | HTTP |
| B16 | Отсутствующий и неверный Bearer → 401 | Security, Gateway |
| B17 | Ошибка преобразования UUID → 400 до чтения БД. Распознанный MVC сокращённый UUID проходит проверку прав. | Security |
| B18 | Сбой, таймаут, неизвестный и неполный ответы не дают допуска. Техническая ошибка → 503 service_unavailable | RPC, HTTP, Gateway |
| B19 | Лимит 600 с из тестового окружения, переопределение 420 с, запрет нуля и отрицательных значений | Security, HTTP, Service |
| B20 | Сравнение полного JSON всех пяти nextAction, исключая лишние поля и null | HTTP |
| B21 | В SQL Hibernate при GET нет INSERT, UPDATE, DELETE | HTTP |
| B22 | Один SELECT с LEFT JOIN в read-only транзакции без FOR UPDATE | HTTP |
| B23 | Локальные решения без вызова Challenge | HTTP |
| B24 | Одна проверка допуска с UUID игрока и задания, без повтора при сбое | HTTP, RPC |
| B25 | В момент вызова клиента транзакция Spring завершена | HTTP |
| B26 | После конца дня до срока загрузки возвращается RESUME_UPLOAD | HTTP |
| B27 | Сбой репозитория → 503 без вызова Challenge | HTTP |
| B28 | GET не создаёт попытку. Следующий GET видит SEALED, записанный тестом | HTTP |

## Первоначальное ревью Critical

Архитектор проверил последовательность чтения и границу T007. FK гарантирует существование попытки, поэтому [запрос](../../services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/preparation/repository/TaskPreparationRepository.java) также сопоставляет игрока и задание обеих таблиц.

Три роли независимо проверили один снимок из 28 файлов до оформления отчёта. По замечанию code_reviewer воспроизвели прохождение сокращённого UUID до клиента и первоначально ограничили формат на входе MVC. После ревью владельца перешли на стандартное преобразование Spring, описанное выше. По замечаниям test_engineer добавили второе задание игрока и проверку остатка бюджета после задержки Identity. По замечанию security_reviewer сравнили полное тело 404. При точечной повторной проверке ролей новых замечаний не было.

## Границы

Проверки отдельных участков не подтверждают сквозной вызов реального Challenge, проверку клиентского URI SAN сервером, права участия и один SELECT в Challenge. Это T007. Проверка B14 со сдвигом на микросекунду синтетическая. Сценарии чтения не доказывают переходы будущих команд записи. Пользовательская БД, S3, телефон и deployment не использовались.
