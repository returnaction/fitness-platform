# Задачи: распределение призового фонда

> **Спецификация:** [034](spec.md)\
> **План:** [Порядок и матрица](plan.md)\
> **Статус:** draft

После согласования черновика выполнять по одной задаче, например `$implement-spec-task 034 T001 Critical`. Для всех шагов применимы [контракты](spec.md#api-и-контракты) и [матрица проверок](plan.md#проверка). Зависимость от предыдущего шага включает его проверки. Новые оптимизационные индексы требуют согласования.

## Подготовка

- [ ] **T001 — Описать передачу и чтение расчёта**

  **Область и вход** — Coins, Challenge, Gateway после приёмки 033 и согласования 034. [coins-challenge-reservations-v1.proto](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/contracts/proto/coins-challenge-reservations-v1.proto), [coins-wallet-v1.yaml](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/contracts/openapi/coins-wallet-v1.yaml), [gateway-v1.yaml](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/contracts/openapi/gateway-v1.yaml), [CoinReservationClient.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/publication/client/coins/CoinReservationClient.java).

  Согласовать открытые вопросы, определить новый protobuf и обе операции OpenAPI по spec. Зафиксировать единый challenge_id в SubmitPage, подтверждении и личном расчёте. Пересчитать оба хеша из примера независимо и сверить с 033. Сохранить совместимость резервов. Вне шага — бизнес-обработчики.

  **Готовность** — C1,C4/S2,S7. Генерация контрактов, независимая проверка digest, ошибок и старых клиентов без новых обязательных полей.

## Реализация

- [ ] **T002 — Подготовить хранилище Coins**

  **Область и вход** — Coins, PostgreSQL после T001. [005-coin-stake-sets.sql](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/coins-service/src/main/resources/db/changelog/changes/005-coin-stake-sets.sql), [003-create-coin-holds.sql](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/coins-service/src/main/resources/db/changelog/changes/003-create-coin-holds.sql), [002-create-daily-reward.sql](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/coins-service/src/main/resources/db/changelog/changes/002-create-daily-reward.sql), [StakeReservationIntegrationTest.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/coins-service/src/test/java/io/github/returnaction/fitness/coins/stake/StakeReservationIntegrationTest.java).

  На заполненной БД после 005 создать через Liquibase одну таблицу [coin_settlements](spec.md#coin_settlements) с PK challenge_id, ожидаемыми N и W и прогрессом приёма. Расширить [coin_holds](spec.md#coin_holds) полями position, role, payout и posted_at. Добавить CHECK и два частичных уникальных индекса для принятого состава. Вне шага — проводки и включение доставки.

  **Готовность** — C1/S2,S3. На PostgreSQL проверить FK расчёта на набор, уникальность расчёта, позиций и игроков, допустимые состояния резерва, суммы, хеш, этапы и остаток. У старых резервов все четыре поля NULL. Возвращённый резерв того же игрока не мешает приёму нового.

- [ ] **T003 — Согласовать закрытие набора и поздний возврат**

  **Область и вход** — Coins, Challenge после T002. [StakeReservationService.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/stake/service/StakeReservationService.java), [StakeReleaseService.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/stake/service/StakeReleaseService.java), [CoinStakeSetRepository.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/stake/repository/CoinStakeSetRepository.java), [ChallengeCoinReservationGrpcService.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/stake/grpc/ChallengeCoinReservationGrpcService.java), [ChallengeJoinService.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/join/service/ChallengeJoinService.java), [JoinTransactions.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/join/service/JoinTransactions.java), [ChallengeJoinTest.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/ChallengeJoinTest.java).

  Реализовать порядок замков плана и защиту принятого резерва при Release с момента записи position. Сохранить ответы по прежним ключам до проверок состояния. Обработать точный stake_set_sealed в PENDING_RESERVE на стороне Challenge под замком операции при закрытом составе. Вне шага — изменение старта 027 и иных постоянных ошибок.

  **Готовность** — C1,C3/S3,S5. Подготовленный состав, возврат до и после закрытия, старый успех RESERVE с потерей ответа и поздняя первая попытка. Нет зависших вступлений.

- [ ] **T004 — Принять страницы и сверить состав**

  **Область и вход** — Coins после T003. [SecureGrpcServer.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/shared/grpc/SecureGrpcServer.java), [ServiceAuthorizationInterceptor.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/shared/grpc/ServiceAuthorizationInterceptor.java), [CoinHoldRepository.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/stake/repository/CoinHoldRepository.java), [CoinStakeSetEntity.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/stake/entity/CoinStakeSetEntity.java), [MutualTlsIntegrationTest.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/coins-service/src/test/java/io/github/returnaction/fitness/coins/wallet/grpc/MutualTlsIntegrationTest.java).

  Реализовать SubmitPage, проверку единственной служебной идентичности и roster_digest из 033, последовательности, связей и полноты, сверку повторов, атомарное закрытие и seed T002. Записать position и role в существующие резервы вместе с прогрессом страницы. Проверить конкуренцию с Release T003. Вне шага — изменение кошельков.

  **Готовность** — C1,C3/S2,S3. ACK только после commit. Сверить 501 и 1001 строку, неверный размер, чужой сертификат, изменённый исход и хеш того же challenge_id, потерю ACK, повтор после SETTLED и откат всей страницы при повторе игрока или позиции. Нет выдачи долей при неполном наборе.

- [ ] **T005 — Назначить доли**

  **Область и вход** — Coins после T004. [LedgerEntryType.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/wallet/entity/LedgerEntryType.java), [WalletEntity.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/wallet/entity/WalletEntity.java), [35-coins-large-settlement.md](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/system-design/services/coins/35-coins-large-settlement.md).

  Выполнить ALLOCATING после закрытия, применить seed и [временную сортировку при остатке](spec.md#settlement_ranks), заполнить payout только у принятых резервов, проверить сумму и точность. Измерить ресурсы сортировки и сохранить решение до списаний. Вне шага — кредитование.

  **Готовность** — C2/S4. Девять примеров, включая пять победителей из десяти, контроль рангов, R=0, W−1, пределы BIGINT и рестарт между seed и назначением. Сохранённые назначения не изменяются.

- [ ] **T006 — Провести пакеты и завершить расчёт**

  **Область и вход** — Coins после T005. [WalletRepository.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/wallet/repository/WalletRepository.java), [LedgerEntryRepository.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/wallet/repository/LedgerEntryRepository.java), [CoinHoldEntity.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/stake/entity/CoinHoldEntity.java), [DailyRewardClaimTransactionService.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/dailyreward/service/DailyRewardClaimTransactionService.java), [StakeReservationIntegrationTest.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/coins-service/src/test/java/io/github/returnaction/fitness/coins/stake/StakeReservationIntegrationTest.java).

  Реализовать одну транзакцию на пакет COLLECTING и PAYING, защиту остатка и сверку COMPLETED. Перед каждым пакетом проверить покрытие всех активных резервов владельцев и исходные LOCK по плану. Для каждого участника вместе с кошельком, журналом и остатком установить SETTLED и posted_at в его строке coin_holds. Проверить под контролируемой конкуренцией. Вне шага — внешняя доставка и публичный API.

  **Готовность** — C2,C3/S4–S6. Две игры и подарок, сбой в середине пакета, нулевая прибыль, повтор. Сверить обе дельты и сохранность с учётом escrow после каждого commit.

- [ ] **T007 — Возобновлять работу Coins после сбоев**

  **Область и вход** — Coins после T006. [StakeOperationService.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/stake/service/StakeOperationService.java), [LockFailures.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/shared/persistence/LockFailures.java), [WalletRepositoryTest.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/coins-service/src/test/java/io/github/returnaction/fitness/coins/wallet/WalletRepositoryTest.java).

  Добавить планировщик по сроку и фазе с пропуском занятого набора. Связать шаги T005–T006. Реализовать классификацию ошибок, остановку, диагностику и процедуру продолжения с проверкой прогресса. Вне шага — новая административная роль.

  **Готовность** — C3/S5,S6. Два процесса, недоступная БД, зависший исполнитель, расхождение журнала, рестарт между пакетами. Другие игры продолжаются.

- [ ] **T008 — Сформировать надёжную очередь финалов**

  **Область и вход** — Challenge после T007. [ReviewOutboxRepository.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/review/repository/ReviewOutboxRepository.java), [ReviewDeliveryJob.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/review/scheduler/ReviewDeliveryJob.java), [ChallengeParticipantRepository.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/program/repository/ChallengeParticipantRepository.java), [010-review-admission.sql](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/main/resources/db/changelog/changes/010-review-admission.sql).

  Сначала разделить типы исходящих сообщений. Добавить создание события при новом FINISHED и повторяемый перенос из challenges по id с тем же ключом события. Считать N и W по всем участиям до пагинации, брать сохранённый roster_digest. Собрать страницы по join_sequence с проверкой обеих операций. Подготовить счётчики сверки. Вне шага — вызов Coins.

  **Готовность** — C1/S1,S3. Финалы до и после подключения 034, повтор переноса, одновременная отправка одного challenge_id, пропуски в последовательности, две записи на участника, отсутствие связи. Ничего лишнего не уходит в Moderation.

- [ ] **T009 — Доставить итог до подтверждения**

  **Область и вход** — Challenge → Coins после T008. [CoinReservationClient.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/publication/client/coins/CoinReservationClient.java), [ChallengeJoinRecoveryScheduler.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/join/scheduler/ChallengeJoinRecoveryScheduler.java), [ChallengeParticipantRepository.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/main/java/io/github/returnaction/fitness/challenge/program/repository/ChallengeParticipantRepository.java), [CoinReservationClientTest.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/publication/client/coins/CoinReservationClientTest.java).

  Добавить обработчик очереди T008, защищённый клиент T001, короткий захват работы и отправку вне транзакции. Проверять ACK. Для многостраничной передачи сохранить N и W вместе с первой подтверждённой позицией. Последний ACK закрывает доставку и убирает оба временных счётчика из payload. Проверить продолжение старых результатов. Вне шага — повторное определение победителей.

  **Готовность** — C1,C3/S1–S3,S6. Два отправителя, просроченный ответ, рестарт после commit, остановка Coins, конфликт. Единственный расчёт, счётчик продвигается только вперёд.

- [ ] **T010 — Открыть личный расчёт и историю**

  **Область и вход** — Gateway, Coins после T009. [GatewayRouteCatalog.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/gateway-service/src/main/java/io/github/returnaction/fitness/gateway/routing/GatewayRouteCatalog.java), [RouteValidationFilter.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/gateway-service/src/main/java/io/github/returnaction/fitness/gateway/routing/RouteValidationFilter.java), [SecurityConfiguration.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/shared/security/SecurityConfiguration.java), [CoinsWebConfiguration.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/shared/web/configuration/CoinsWebConfiguration.java), [WalletController.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/coins-service/src/main/java/io/github/returnaction/fitness/coins/wallet/controller/WalletController.java), [WalletHttpSecurityTest.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/coins-service/src/test/java/io/github/returnaction/fitness/coins/wallet/WalletHttpSecurityTest.java).

  Реализовать два GET T001 с проверкой sub, разрешениями и no-store. Для личного расчёта проверять заполненную position у резерва владельца. Выдавать payout и net только при наличии posted_at. Изолировать курсор истории по владельцу. Исключить запросы к Challenge на каждую запись. Вне шага — редактирование журнала и публичная выдача чужого расчёта.

  **Готовность** — C4/S7. Проверить 401, 404 при наличии только лишнего резерва, 400, обработку таймаута, равные даты, ноль, частично проведённую группу и отсутствие утечек через прямой запрос и Gateway.

- [ ] **T011 — Показать монеты в приложении**

  **Область и вход** — Flutter после T010. [challenge_detail_screen.dart](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/apps/mobile/lib/features/challenges/challenge_detail_screen.dart), [home_screen.dart](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/apps/mobile/lib/features/home/home_screen.dart), [wallet_store.dart](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/apps/mobile/lib/features/home/wallet_store.dart), [join_repository.dart](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/apps/mobile/lib/features/challenges/join_repository.dart), [daily_reward_controller.dart](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/apps/mobile/lib/features/coins/daily_reward_controller.dart), [wallet_balance.dart](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/apps/mobile/lib/features/home/wallet_balance.dart), [wallet_balance_test.dart](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/apps/mobile/test/wallet_balance_test.dart).

  Добавить блок расчёта и историю, независимое обновление кошелька и подарка. Не показывать успешную выплату по одному FINAL. Учитывать смену пользователя, повтор, фон и старый сервер. Вне шага — новые вкладки и кнопка выдачи приза.

  **Готовность** — C4/S7. Widget для ожидающего, ошибки, временного 404, подтверждённого нуля, +100 и −100, частичной группы, смены сессии, активного подарка. flutter analyze и flutter test.

## Проверка и выпуск

- [ ] **T012 — Проверить восстановление и выпуск**

  **Область и вход** — все затронутые модули после T011. [StakeReservationIntegrationTest.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/coins-service/src/test/java/io/github/returnaction/fitness/coins/stake/StakeReservationIntegrationTest.java), [DailyRewardPersistenceTest.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/coins-service/src/test/java/io/github/returnaction/fitness/coins/dailyreward/DailyRewardPersistenceTest.java), [GatewayRoutesConfigurationTest.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/gateway-service/src/test/java/io/github/returnaction/fitness/gateway/routing/GatewayRoutesConfigurationTest.java), [wallet_repository_test.dart](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/apps/mobile/test/wallet_repository_test.dart).

  Пройти S1–S7 на тестовой PostgreSQL, измерить пакеты и большие группы, проверить порядок обновления версий. Сверить контракты и инструкции разборов с реализованным поведением. Вне шага — выпуск в production.

  **Готовность** — C1–C4. Maven Wrapper verify с зависимостями, flutter analyze, flutter test. Есть протокол повторов и сверки на каждой фазе, измерения и незакрытые ограничения.

- [ ] **T013 — Принять весь путь на физическом Samsung**

  **Область и вход** — стенд через Gateway после T012. [T008-verification.md](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/specs/032-video-review/T008-verification.md), [GatewayChallengeDetailAcceptanceTest.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/GatewayChallengeDetailAcceptanceTest.java), [ReviewIntegrationTest.java](https://github.com/returnaction/fitness-platform/blob/639a0c0618e3924cae4b712a8ba483e03877e8ce/services/moderation-service/src/test/java/io/github/returnaction/fitness/moderation/review/ReviewIntegrationTest.java).

  Сначала рассчитать сохранённую дуэль 033. Отдельно зарегистрировать игроков, получить по 10 монет подарком, создать дуэль по 10, вступить, сверить резервы, автостарт и задания. Снять 6 и 5 повторов, загрузить, собрать MP4, проверить подсказки ИИ, зачёт и отказ. Дождаться одного FINISHED, проведения и обновления обоих кошельков, истории и карточек. Повторить доставку при потере ACK и после рестарта. Проверить также группу с остатком. Вне шага — манипуляции с реальными балансами.

  **Готовность** — S8/C1–C5. На новых кошельках итог 20/0 и 0/0, чистыми +10 и −10. Сверить challengeId, хеш, очередь, участников, резервы, нулевой escrow и неизменный набор ledger до и после повтора. Сохранить обезличенный отчёт по факту.

## Связанные Pull Request

| Задача | Ветка | Pull Request | Статус |
| --- | --- | --- | --- |
| T001–T013 | 53-challenge-drafts-spec | Не создан | Реализация не начата |
