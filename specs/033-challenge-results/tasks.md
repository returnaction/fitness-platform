# Задачи: завершение челленджа и определение победителей

> **Спецификация:** [033](spec.md)\
> **План:** [Порядок и матрица](plan.md)\
> **Статус:** draft

После согласования черновика выполнять по одной задаче, например `$implement-spec-task 033 T001 Critical`. Для всех шагов применимы [контракты](spec.md#api-и-контракты) и [матрица проверок](plan.md#проверка). Зависимость от предыдущего шага включает его проверки. Новые оптимизационные индексы требуют согласования.

## Подготовка

- [ ] **T001 — Зафиксировать контракты результатов**

  **Область и вход** — Challenge, Gateway после 032 и согласования 033. [challenge-v1.yaml](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/contracts/openapi/challenge-v1.yaml), [gateway-v1.yaml](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/contracts/openapi/gateway-v1.yaml), [challenge-task-access-v1.proto](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/contracts/proto/challenge-task-access-v1.proto), [video-review-events-v1.proto](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/contracts/proto/video-review-events-v1.proto).

  Описать три GET, nullable-поля, единственный ключ challengeId, вычисляемые количества, примеры всех исходов, права и курсоры. Согласовать открытые вопросы в spec и проверить совместимость с форматами 026–032. Вне шага — обработчики и изменение формата gRPC.

  **Готовность** — C4/R6. Проверка ссылок OpenAPI, схем примеров и ошибок. Старые enum и маршруты не изменены.

## Реализация

- [ ] **T002 — Добавить четыре поля результата в challenges**

  **Область и вход** — Challenge, PostgreSQL после T001. [001-create-challenges.sql](https://github.com/returnaction/fitness-platform/blob/a60540b0b237a0ddcce35e0f2b5dda87e83985ae/services/challenge-service/src/main/resources/db/changelog/changes/001-create-challenges.sql), [ChallengeEntity.java](https://github.com/returnaction/fitness-platform/blob/a60540b0b237a0ddcce35e0f2b5dda87e83985ae/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/program/entity/ChallengeEntity.java), [010-review-admission.sql](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/main/resources/db/changelog/changes/010-review-admission.sql), [004-challenge-participants.sql](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/main/resources/db/changelog/changes/004-challenge-participants.sql), [AutomaticStartSchemaTest.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/AutomaticStartSchemaTest.java).

  Дополнить [challenges](spec.md#challenges) полями closed_at, finalized_at, outcome, roster_digest и ограничениями из spec. Обновить сущность и чтение. Подготовить диагностику неполных пар и старых отзывов из плана. Вне шага — выбор победителей и включение планировщика.

  **Готовность** — C3/R5. На PostgreSQL перейти с заполненной 032 без создания таблиц и изменения существующих данных. Проверить NULL и обе формы завершения, неверный порядок дат, несовместимый outcome, неполный итог, неверную длину хеша, защиту границы и финала.

- [ ] **T003 — Сериализовать срок и новую сдачу**

  **Область и вход** — Challenge после T002. [ProofAuthorizationTransactions.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/proof/service/ProofAuthorizationTransactions.java), [ChallengeProofAuthorizationRepository.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/proof/repository/ChallengeProofAuthorizationRepository.java), [TaskProgressRepository.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/progress/repository/TaskProgressRepository.java), [TaskProgressService.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/progress/service/TaskProgressService.java), [ProofAuthorizationIntegrationTest.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/ProofAuthorizationIntegrationTest.java).

  Ввести общий порядок блокировок для всех писателей прогресса, заменить выбор просрочек по 20 игрокам пересчётом по турниру. Адаптировать сценарии ProofAuthorizationIntegrationTest с полной программой. Пока c занят, не закрывать турнир частично. После освобождения повторить проход. Отделить назначенные задания от освобождённых. Довести пропуски и истёкшие права до минимального F, сохранить точный replay. Проверять на подготовленной границе closed_at. Вне шага — выбор победителей.

  **Готовность** — C1–C2/R2,R4. Две транзакции по обе стороны срока, 21 одновременный пропуск, повтор через семь дней. Существующие разрешения не потеряны.

- [ ] **T004 — Сохранить значимые проверки прошлых дней**

  **Область и вход** — Challenge, Moderation после T003. [VideoEventService.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/review/service/VideoEventService.java), [ReviewAdmissionService.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/review/service/ReviewAdmissionService.java), [ReviewAdmissionRepository.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/review/repository/ReviewAdmissionRepository.java), [challenge-review-admission-v1.proto](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/contracts/proto/challenge-review-admission-v1.proto), [AdmissionIntegrationTest.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/moderation-service/src/test/java/io/github/returnaction/fitness/moderation/admission/AdmissionIntegrationTest.java).

  Применить правило F к допуску, отзыву, раннему праву, решению и опозданию доставки. Согласовать выборку и запись под замком T003. Проверить существующие случаи в [MutualTlsIntegrationTest.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/shared/grpc/MutualTlsIntegrationTest.java). Защитить финал от любого позднего факта. Изолировать конфликт, не потерять решение дня 1 из-за дня 2. Вне шага — новые виды апелляций.

  **Готовность** — C1,C3/R2,R3. Два порядка доставки, устаревшая версия, разные решения об одной сдаче и тот же ID с иным содержимым. Проверять состояние и отсутствие лишнего Outbox.

- [ ] **T005 — Обеспечить восстановление проверки**

  **Область и вход** — Video Proof, Moderation и Challenge после T004. [ProcessingJobTransactions.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/processing/service/ProcessingJobTransactions.java), [AdmissionTransactions.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/moderation-service/src/main/java/io/github/returnaction/fitness/moderation/admission/service/AdmissionTransactions.java), [AdmissionRepository.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/moderation-service/src/main/java/io/github/returnaction/fitness/moderation/admission/repository/AdmissionRepository.java), [ReviewDeliveryIntegrationTest.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/review/ReviewDeliveryIntegrationTest.java), [ProcessingStandIntegrationTest.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/processing/ProcessingStandIntegrationTest.java).

  Подготовить контролируемые процедуры владельцев из плана, диагностику старых отзывов и сигнал о зависании. Проверять актуальность версии и отсутствие действующего исполнителя перед возобновлением. Покрыть FAILED без события из [UploadUrlIntegrationTest.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/upload/UploadUrlIntegrationTest.java). Прогнать на изолированном контуре. Вне шага — автоматическое прощение ошибки, пользовательская админка.

  **Готовность** — C3/R5. После BLOCKED и трёх таймаутов одно видео доходит до одной карточки. Готовое решение не переоткрыто. Повтор процедуры безопасен.

- [ ] **T006 — Закрыть приём и определить победителей**

  **Область и вход** — Challenge после T005. [ChallengeRepository.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/program/repository/ChallengeRepository.java), [ChallengeParticipantRepository.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/program/repository/ChallengeParticipantRepository.java), [ChallengeStartService.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/start/service/ChallengeStartService.java), [ChallengeStatus.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/program/entity/ChallengeStatus.java), [ChallengeParticipantStatus.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/program/entity/ChallengeParticipantStatus.java).

  Реализовать алгоритм 033 и периодический обход с продолжением. Вызывать общее решение из T003–T004 в транзакции изменения. В одной транзакции обновить статусы участников, подсчитать N и W, вычислить хеш и завершить существующий турнир по его id. В тесте двух пропусков различать промежуточное ELIMINATED и финальное COMPLETED при DRAW. Вместо фиксированного version=1 подтвердить отсутствие изменения версии при повторе и сохранить проверку rollback. Убедиться, что для 034 читаются все участия и соответствующие подтверждённые операции. Вне шага — отправка в Coins.

  **Готовность** — C1–C3/R1–R5. Два процесса, разный порядок, пропуск, остановка перед и после commit. Сверить ID победителей, F, хеш из примера 034, две доли DRAW, отсутствие дублей и число SQL на группе.

- [ ] **T007 — Открыть личные итоги и имена**

  **Область и вход** — Challenge, Gateway, Accounts после T006. [ChallengeQueryService.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/discovery/service/ChallengeQueryService.java), [AccountsProfileClient.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/discovery/client/AccountsProfileClient.java), [accounts-public-profiles-v1.proto](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/contracts/proto/accounts-public-profiles-v1.proto), [GatewayRouteCatalog.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/gateway-service/src/main/java/io/github/returnaction/fitness/gateway/routing/GatewayRouteCatalog.java), [RouteValidationFilter.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/gateway-service/src/main/java/io/github/returnaction/fitness/gateway/routing/RouteValidationFilter.java), [SecurityConfiguration.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/shared/security/SecurityConfiguration.java), [ChallengeHttpSecurityTest.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/shared/security/ChallengeHttpSecurityTest.java).

  Реализовать три GET T001 с проверкой участника, корректной пагинацией и точными правилами доступа. Получать количества из участий, не умножать их на число заданий. Одна проекция на страницу, один вызов Accounts после чтения только для непустой страницы имён. Обновить комментарий контракта о размере выборки при необходимости. Вне шага — новый API профилей.

  **Готовность** — C4/R6. Старые /me и detail, прямой запрос и Gateway, чужие данные, равные даты и отказ Accounts. Личный итог остаётся доступен.

- [ ] **T008 — Показать ожидание и итоги**

  **Область и вход** — Flutter после T007. [challenges_screen.dart](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/apps/mobile/lib/features/challenges/challenges_screen.dart), [challenge_page.dart](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/apps/mobile/lib/features/challenges/challenge_page.dart), [challenge_detail_screen.dart](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/apps/mobile/lib/features/challenges/challenge_detail_screen.dart), [challenge_repository.dart](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/apps/mobile/lib/features/challenges/challenge_repository.dart), [my_challenges_test.dart](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/apps/mobile/test/my_challenges_test.dart).

  Добавить независимую секцию итогов и режим карточки с личным исходом, причиной, ожиданием и постраничными именами. Обновлять по жизненному циклу, убрать дубли и устаревшие ответы. Проверить старый сервер. Вне шага — движения и обещание выплаты.

  **Готовность** — C4,C5/R6,R7. Widget для трёх исходов, отмены, досрочки, пустого списка, повторного входа и сбоя имён. flutter analyze и flutter test.

- [ ] **T009 — Остановить только ненужную запись**

  **Область и вход** — Flutter, Android, Challenge после T008. [my_tasks_controller.dart](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/apps/mobile/lib/features/challenges/my_tasks_controller.dart), [task_preview_screen.dart](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/apps/mobile/lib/features/video_proof/task_preview_screen.dart), [capture_controller.dart](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/apps/mobile/lib/features/video_proof/capture_controller.dart), [capture_recovery.dart](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/apps/mobile/lib/features/video_proof/capture_recovery.dart), [MyTasksRepository.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/discovery/repository/MyTasksRepository.java), [capture_test.dart](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/apps/mobile/test/capture_test.dart).

  Проверять доступность во время записи, обновлять список при возврате, завершать захват с допустимой причиной. Сохранить восстановление разрешённой передачи и чужих заданий. Проверить фильтр ACTIVE. Вне шага — новые Android-разрешения и таймеры фоновой съёмки.

  **Готовность** — C2,C5/R4,R7. Исчезновение задания, сетевая ошибка, гонка finish, выход и смена сессии, живой микрофон проверяется в T011.

## Проверка и выпуск

- [ ] **T010 — Проверить совместимость и повторный запуск**

  **Область и вход** — все затронутые модули после T009. [MyTasksIntegrationTest.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/MyTasksIntegrationTest.java), [ReviewIntegrationTest.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/moderation-service/src/test/java/io/github/returnaction/fitness/moderation/review/ReviewIntegrationTest.java), [GatewayRoutesConfigurationTest.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/gateway-service/src/test/java/io/github/returnaction/fitness/gateway/routing/GatewayRoutesConfigurationTest.java), [my_tasks_test.dart](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/apps/mobile/test/my_tasks_test.dart).

  Прогнать R1–R7, включая две независимые транзакции с барьерами и большой состав. Обновить документацию владельцев и порядок ввода. Проверить чтение источника 034 без отправителя. Вне шага — новый функционал.

  **Готовность** — C1–C5. Maven Wrapper verify затронутых модулей с зависимостями, PostgreSQL, flutter analyze и flutter test. Записаны фактический SQL, риски и открытые проверки.

- [ ] **T011 — Принять 033 отдельно на Samsung**

  **Область и вход** — стенд через Gateway после T010. [T008-verification.md](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/specs/032-video-review/T008-verification.md), [ProofUploadAuthorizationIntegrationTest.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/submission/ProofUploadAuthorizationIntegrationTest.java).

  Зарегистрировать двоих, получить по подарку, создать дуэль со ставкой 10, вступить и проверить два резерва. После автостарта получить задания, снять 6 и 5 отжиманий, загрузить, дождаться MP4, подсказок и вердиктов. Проверить досрочку, остановку камеры и микрофона, сохранение начатой загрузки, затем ничью и группу. Перезапустить, повторить событие и открыть оба аккаунта. Вне шага — выплата и запуск 034.

  **Готовность** — R8/C1–C5. Сверить устройства, Gateway, каждую БД у владельца, день, challengeId, поля финала и неизменный хеш при повторе, закрытые задания и прежние locked. Зафиксировать доказательства без видео и секретов. Не закрывать непроверенное.

## Связанные Pull Request

| Задача | Ветка | Pull Request | Статус |
| --- | --- | --- | --- |
| T001–T011 | 53-challenge-drafts-spec | Не создан | Реализация не начата |
