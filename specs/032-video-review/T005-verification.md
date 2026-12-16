# 032 T005 · Открыть карточку и сохранить решение

**Задача.** [032 T005](tasks.md#реализация) завершена в ветке `53-challenge-drafts-spec`. До правок дерево было чистым, исходный [0b014dd742f3aeab55ee10e51bd7076796dda469](https://github.com/returnaction/fitness-platform/commit/0b014dd742f3aeab55ee10e51bd7076796dda469). Зависимости T001–T004 выполнены. Экран, обучение и общая приёмка остаются в T006–T008.

**Изменения.** [Moderation](../../services/moderation-service/README.md) принимает допуски, открывает очередь, разрешает просмотр и записывает решение модератора. [Challenge](../../services/challenge-service/README.md) определяет результат задания и участия. [Video Proof](../../services/video-proof-service/README.md) подписывает доступ к конкретной версии MP4. [Gateway](../../services/gateway-service/README.md) проверяет токен и сессию на явных маршрутах. Исходная оценка и правка остаются в Moderation. Новых копий видео нет.

**Проверки.** 16 декабря 2026 года, Windows 11 x64. В итоговой выборке 969 тестов прошли, три дополнительных сценария пропущены. Счёт по последнему XML каждого класса, включая точечные перезапуски. SpotBugs прошёл. Изолированный стенд трёх JAR подтвердил путь от готового файла до применения решения и повтор ответа.

**Ревью.** Critical. Сначала architect проверил границы. Три java_developer отвечали за Challenge, приём допусков в Moderation, Gateway и Video Proof. Главный агент реализовал остальную часть Moderation, интеграцию, настройки и стенд. На одной версии параллельно работали code_reviewer, test_engineer и security_reviewer. Исправлены три дефекта и два пробела проверок. Результаты повторной проверки приведены ниже.

## Что зафиксировано

- [Liquibase](../../services/moderation-service/src/main/resources/db/changelog/changes/001-moderation.sql) создаёт семь таблиц в собственной БД Moderation по [описанию 032](spec.md#данные-и-конфиденциальность). Новых операций сверх [контрактов T002](T002-verification.md) нет.
- Для LOCAL работает один отправитель допусков. Challenge пропускает RETRY до следующего прохода. Только ABORTED учитывается в трёх попытках одной версии. На третьем ответе фиксируются аудит и Inbox без открытия дела. Для повторного запуска после трёх таймаутов отдельной процедуры пока нет.
- Сеть вызывается вне транзакций. После проверки допуска запись повторно проверяет OPEN под блокировкой. Ключ, решение, закрытие, аудит, квитанция и Outbox фиксируются вместе. Подтверждение RECORDED означает фиксацию в Moderation. Challenge применяет событие асинхронно в транзакции с Inbox. При потере подтверждения повторяется тот же ID.
- Срок апелляции отсчитывается от момента решения за технику. Ровно через 24 часа новые действия запрещены, даже пока планировщик не перевёл участника в ELIMINATED. Подача апелляции и изменение правил вступления в турниры вне задачи.

## Проверки и доказательства

Общая среда для прогонов V, R, M, C и S — Temurin 25.0.5, Maven Wrapper 3.9.11, Spring Boot 4.1.2, Docker Desktop 27.3.1, временный PostgreSQL 17 Alpine. Перед прогонами выполнен `docker info --format '{{.ServerVersion}}'`. Сборка offline, Mockito 5.23.0 как Java agent. В PowerShell использованы следующие команды.

```powershell
$agent = Join-Path $HOME '.m2/repository/org/mockito/mockito-core/5.23.0/mockito-core-5.23.0.jar'
$common = @('-o','-B','-ntp','-fae',"-DargLine=-javaagent:$agent")
# V, исходная проверка четырёх модулей
.\mvnw.cmd @common -pl services/challenge-service,services/moderation-service,services/video-proof-service,services/gateway-service -am verify
# R, повтор после исправления изолированного окружения Gateway
.\mvnw.cmd @common -pl services/challenge-service,services/moderation-service -am "-Dtest=GatewayChallengeDetailAcceptanceTest,MutualTlsIntegrationTest,ModerationGrpcPropertiesTest,GrpcContractsGenerationTest,ReviewPropertiesTest,AdmissionIntegrationTest,ReviewIntegrationTest,ModerationServiceApplicationTest" "-Dsurefire.failIfNoSpecifiedTests=false" verify
# M, весь Moderation после исправлений
.\mvnw.cmd @common -pl services/moderation-service -am verify
# C, регрессия в Challenge
.\mvnw.cmd @common -pl services/challenge-service -am "-Dtest=GrpcContractsGenerationTest,MutualTlsIntegrationTest,ProofAuthorizationIntegrationTest,MyTasksIntegrationTest,BeginProofUploadGrpcTest,ChallengeTaskAccessGrpcServiceTest,MyTasksServiceTest,ModerationGrpcPropertiesTest" "-Dsurefire.failIfNoSpecifiedTests=false" verify
# S, отдельный запуск с собранными JAR
python -X utf8 -B scripts/verify-video-review-handoff.py
```

| Критерий T005 | Команда и результат | Наблюдение и граница проверки |
| --- | --- | --- |
| Исходы анализа, повтор, отзыв, три таймаута | M · PASS · [AdmissionIntegrationTest](../../services/moderation-service/src/test/java/io/github/returnaction/fitness/moderation/admission/AdmissionIntegrationTest.java) | Успех с нулём, пропуск, DISABLED и неподдерживаемая пара различимы. При сбое нет раннего Inbox или карточки. Три ABORTED одной версии дают один аудит. Другая запись проходит. Ответы анализатора смоделированы. |
| Очередь, aiStatus, выход без решения | M, S · PASS · [ReviewIntegrationTest](../../services/moderation-service/src/test/java/io/github/returnaction/fitness/moderation/review/ReviewIntegrationTest.java) | Открытие и возврат сохраняют элемент, версию и порядок. При отзыве во время проверки возвращаются 404 и CASE_CLOSED. Проверен HTTP, интерфейс в T006. |
| Права и просмотр | V, M, S · PASS · [Gateway](../../services/gateway-service/src/test/java/io/github/returnaction/fitness/gateway/JwtValidationTest.java), [роль в Video Proof](../../services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/shared/security/VideoProofSecurityIntegrationTest.java), [подпись](../../services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/processing/storage/PlaybackStorageTest.java), [mTLS](../../services/moderation-service/src/test/java/io/github/returnaction/fitness/moderation/shared/grpc/MutualTlsIntegrationTest.java) | Подмена заголовком роли не даёт прав. Неверный файл и закрытая карточка не дают новую ссылку. Уже выданная ссылка может действовать до пяти минут. |
| Четыре вердикта, отдельные правки и атомарность | M · PASS · [решения](../../services/moderation-service/src/test/java/io/github/returnaction/fitness/moderation/review/ReviewIntegrationTest.java) | Исходные 28 и наблюдение 30 сохранены отдельно. Проверены пустая оценка, 0, 28, 30 REP, 55 и 6000 SECOND. Для Reject по контракту observed пуст. Сверены сохранённое решение и переданное событие по decisionId. Сбой Outbox откатывает запись. При двух одновременных запросах одна квитанция. |
| Доставка, частичный ответ и применение | M, C, S · PASS · [Challenge gRPC](../../services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/shared/grpc/MutualTlsIntegrationTest.java), [стенд](../../scripts/verify-video-review-handoff.py) | Допуски отправляются по одному. В пачке решений повторяются ID без однозначного подтверждения. Успех даёт COMPLETED и ACTIVE при отсутствии других препятствий. Окончательный отказ и просрочка дают FAILED и ELIMINATED. Гонка с успехом не восстанавливает выбывшего. |
| Граница апелляции | C · PASS · [выдача и повтор](../../services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/ProofAuthorizationIntegrationTest.java), [второе решение](../../services/challenge-service/src/test/java/io/github/returnaction/fitness/challenge/shared/grpc/MutualTlsIntegrationTest.java) | Проверки до срока, ровно в срок, после ожидания блокировки и до запуска фонового обработчика. В тесте выдачи состояние предыдущего задания задано через SQL. В gRPC переход идёт через событие. |
| Подготовка LOCAL и совместимость | PASS · [bootstrap](../../scripts/verify-challenge-grpc-bootstrap.py), [OpenAPI](../../contracts/openapi/verify_video_review.py) | Выполнены `python -B scripts/verify-challenge-grpc-bootstrap.py`, `python -B contracts/openapi/verify_video_review.py`, проверка ссылок и `git diff --cached --check`. Сертификаты выдавались в тестовом каталоге. |
| Устройство, обучение и приёмка всего пути | N/A · [T006–T008](tasks.md) | Реальный проигрыватель, переключение ИИ и точность модели в T005 не проверялись. |

### Ход запусков

1. **V · FAIL.** Gateway и Video Proof прошли verify. В Challenge старый GatewayChallengeDetailAcceptanceTest не поднял сервис после появления обязательных настроек mTLS. В изолированной фикстуре 024 отключена исходящая доставка, которой стенд не пользуется. В Moderation прошли исходные 22 теста, SpotBugs сообщил о конструкторе и возврате неизменяемых protobuf. У Video Proof была диагностическая строка Surefire о завершении JVM после ожидания 30 секунд. Ошибок тестов модуля нет.
2. **R · FAIL по SpotBugs.** Регрессия 024 и остальные выбранные тесты прошли. Один предварительный запуск не дошёл до тестов из-за разбора аргументов PowerShell. В повторной сборке оставались конструктор клиента Challenge и лишнее подавление в Admission. Оба клиента сделаны final. В Admission осталось только адресное исключение EI_EXPOSE_REP для неизменяемых сообщений.
3. **M и C · PASS.** Полный verify Moderation и выбранные проверки Challenge прошли вместе со SpotBugs. Итог по модулям без повторного подсчёта перезапущенных классов — gRPC 6, Gateway 89, Video Proof 557, Moderation 25, Challenge 292. Не включали два теста с `fitness.localGrpcClientSmoke` для Coins и один `VIDEO_STAND_031` для сборки MP4. Эти проверки требуют отдельных окружений и не подтверждены этим прогоном.
4. **S · PASS.** Три JAR, три временные БД, mTLS. Проверены два исходных события, пропуск срока, потеря ACK, карточка DISABLED, HTTP 403 для участника, 404 для другого файла, точная версия в подписанной ссылке, 201 для APPROVE, закрытие просмотра, применение того же decisionId в Challenge и повтор без второго решения. Внутренний HTTP получал синтетический JWT. Вместо реального хранилища HTTPS-обработчик отвечал на HEAD. Проверки подписи JWT и сессии выполнялись отдельно в тестах Gateway.

## Замечания и повторная проверка

Первое ревью проводилось на дереве `9298e267`, повторное на `4643de5c`. Ревьюеры проверяли статически, сборки и стенд запускал главный агент. Номера строк для дефектов относятся к первой проверке.

- **P2 · code_reviewer.** До прохода планировщика сохранялось право новой загрузки и проверки другой карточки дня. Исправлены TaskProgressRepository.java 16–24 и 40–47, ProofAuthorizationTransactions.java 66–69, ReviewAdmissionService.java 88–105 и потребители. Повтор C проверил границу и гонку.
- **P2 · code_reviewer.** AdmissionService.java 36 и 65–67 повторял CountPushUps после PERMISSION_DENIED. В LOCAL действует пауза до исправления доступа и перезапуска Moderation. M проверил новый экземпляр, независимую обработку отзывов и заданий без анализа.
- **P3 · code_reviewer.** ReviewController.java 55 принимал сокращённый UUID. Теперь проверяется полный формат ключа и идентификатора карточки. M проверил 400 без обращения к Challenge и записи.
- **P2 · test_engineer.** ReviewIntegrationTest.java 196–219 и 268–280 не выявлял подмену отказа на APPROVE в событии. Тест теперь сверяет вердикт и причину в БД и protobuf для каждой команды. Строки 155–167 проверяли уже закрытое дело. Добавлен отзыв во время запроса с отказом в чтении, просмотре и записи. Оба сценария прошли в M.
- **security_reviewer** подтвердил проверку роли, разделение прав mTLS и привязку ссылки к файлу. В повторной проверке все три роли подтвердили исправления в своих областях. IDEA не разрешила часть SQL и псевдонимов JPQL, отдельные поиски вызовов завершились по таймауту. Вызовы сверены поиском по дереву, запросы выполнены на PostgreSQL.

## Границы поставки

Внутренние HTTP-порты LOCAL на 127.0.0.1 доверяют Gateway и локальным процессам. Промышленная изоляция и внешний TLS не проверялись. Существующие локальные `.env` четырёх сервисов синхронизированы с шаблонами и исключены из Git. Для первого запуска нужны [настройка и сертификаты](../../LOCAL-SETUP.md). Не изменялись пользовательские БД, учётные записи, видео и исходные объекты. Деплой и merge не выполнялись.

Пользователь разрешил commit и push в `53-challenge-drafts-spec`. Отчёт и реализация входят в один коммит. Время работы до итоговой проверки 16 декабря 2026 года, 16:54–17:32 МСК. Два цикла исправлений, ожидания пользователя и дополнительных вмешательств не было. Общего счётчика токенов команды нет.
