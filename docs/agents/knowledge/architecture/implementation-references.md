# Образцы реализации микросервисов

Перед правкой выбери ближайший рабочий пример для каждого затронутого слоя. Открой код и тесты примера. Применяй подход к одинаковому поведению с учётом [инженерных стандартов](../../../engineering-standards.md). Если контракт требует отличия, назови требование и покажи проверку.

| Область | Пример в проекте | Что сверять |
| --- | --- | --- |
| REST | [ChallengeDiscoveryController](../../../../services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/discovery/controller/ChallengeDiscoveryController.java) | Типы параметров по контракту, UUID преобразует Spring MVC. Для обычного внедрения зависимостей используй Lombok `@RequiredArgsConstructor`. |
| Доступ за Gateway | [SecurityConfiguration](../../../../services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/shared/security/SecurityConfiguration.java), [ChallengeAuthenticationFilter](../../../../services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/shared/security/ChallengeAuthenticationFilter.java) | Явные маршруты, источник идентификатора игрока, порядок фильтров |
| HTTP-ошибки | [SecurityExceptionHandler](../../../../services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/shared/security/SecurityExceptionHandler.java), [ApiExceptionHandler](../../../../services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/shared/web/error/ApiExceptionHandler.java) | Единый ответ. Привязывай доменный код ошибки к конкретной причине. |
| gRPC | [CoinReservationClient](../../../../services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/publication/client/coins/CoinReservationClient.java) | Создание и закрытие канала, сборка запроса, ограничение времени, проверка ответа |
| Настройки при старте | [RefundClaimService](../../../../services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/refund/service/RefundClaimService.java) | Для простого ограничения достаточно явного условия и понятной ошибки |
| Чтение | [MyTasksService](../../../../services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/discovery/service/MyTasksService.java), [MyTasksRepository](../../../../services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/discovery/repository/MyTasksRepository.java) | Границы транзакции и проекция результата. Закрой транзакцию до сетевого вызова. |
| JPA | [ChallengeEntity](../../../../services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/program/entity/ChallengeEntity.java) | Располагай сущность в пакете владельца таблицы. Переиспользуй её для разных сценариев. |
| Конфигурация | [application.yaml](../../../../services/video-proof-service/src/main/resources/application.yaml), [.env.example](../../../../services/challenge-service/.env.example) | После стандартных блоков Spring идут настройки сервиса. Отделяй параметры приложения от соединений. |
| Локальный запуск | [Инициализация](../../../../scripts/initialize-local-env.ps1), [проверка в отдельном каталоге](../../../../scripts/verify-challenge-grpc-bootstrap.py) | Новая установка, обновление существующего окружения, повторный запуск без потери значений и ключей |

## Перед передачей результата

- Сопоставь итоговый diff с выбранными примерами. Убери повторные проверки, ручные преобразования, классы и зависимости без конкретной задачи. Сохрани обязательные проверки прав и контракта.
- При изменении настроек выполни [правила окружения](../../../engineering-standards.md#14-конфигурация-и-секреты). Проверь отдельно шаблон, доступный локальный `.env` и тестовые параметры. В отчёте достаточно статуса каждого файла без значений.
- Если изменились обязательные условия запуска, проверь локальный профиль с временной БД и тестовыми сертификатами. Отдельно укажи, какие внешние сервисы были заменены и что осталось непроверенным.
