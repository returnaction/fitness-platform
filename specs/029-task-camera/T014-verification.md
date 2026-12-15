# 029 · T014 · Загрузка частей

## Исправления по независимому ревью · 15 декабря 2026

**Задача.** 029 T014, ветка `53-challenge-drafts-spec`. Проверены [реализация ec4df8c2](https://github.com/returnaction/fitness-platform/commit/ec4df8c29871de7d9741c2752e2a555c34253990) и [приёмка a6575c5a](https://github.com/returnaction/fitness-platform/commit/a6575c5aed5d123e61f4f69115cd83a565bafefc). Проверка началась на `a6575c5aed5d123e61f4f69115cd83a565bafefc`. База публикации исправлений — `1cfa074ab78a3d0c6e4ac328ffa1df40bd406822`, добавивший только документацию 031. Все три замечания исправлены. Границы T015 сохранены.

**Ревью.** Fast, независимая проверка и исправления основным исполнителем без делегирования. Время ревью отдельно не измерялось. В старом сценарии 503 приходил сразу. Проверка не выявляла задержку ответа после получения байтов. Штатные 418 тестов Flutter, 24 Kotlin и 68 Video Proof исходной версии прошли, а дополнительные эксперименты выявили следующие проблемы.

| Замечание | Воспроизведение до исправления | Изменения и проверка |
| --- | --- | --- |
| P1. Одна задержка блокирует передачу | HTTP-стенд принял 10–14, ответ 12 удерживался до имитации дедлайна. Ни одного подтверждения, PUT 15–19 не начались. При отдельной имитации 504 на confirm все четыре прохода ушли на 10–14 | [VideoDelivery](../../apps/mobile/android/app/src/main/kotlin/io/github/returnaction/fitness/mobile/VideoDelivery.kt) собирает завершившиеся PUT в порядке готовности. Если следующего результата нет 250 мс, подтверждает готовые номера и использует свободные потоки. Это время объединения ответов, а не таймаут PUT. Журнал обновляется одним потоком. Ошибка confirm оставляет партию спорной до сверки и не блокирует другие номера. При недоступной выдаче ссылок запросы следующих партий ждут следующего прохода. [Тесты](../../apps/mobile/android/app/src/test/kotlin/io/github/returnaction/fitness/mobile/VideoDeliveryTest.kt) проверяют задержку, потерю подтверждения и число обращений за ссылками |
| P2. Проверки S3 превышают лимит Gateway | Десять последовательных LIST и HEAD по 800 мс на пять частей дали 8,602 с при лимите Gateway 7 с | [PartConfirmationService](../../services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/upload/service/PartConfirmationService.java) выполняет независимые проверки новых частей параллельно на виртуальных потоках вне транзакции. Общий лимит ожидания S3 задаёт `video-proof.upload.verification-timeout`, 5 с. На той же модели задержки получено 2,772 с, HTTP 200 и пять строк в БД. [Интеграционный тест](../../services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/upload/UploadUrlIntegrationTest.java) отдельно удерживает одну проверку дольше лимита. Четыре подтверждены, 405 байт, одна VERIFYING. Повтор проверил только её, итого 505 байт. Ограничение относится к S3, полное время зависит также от БД и сети |
| P2. Завершённые попытки повторно попадают в восстановление | После удаления .part остались origin, submission и delivery. Три чтения COMPLETED дали три GET и ноль очисток | [Worker](../../apps/mobile/android/app/src/main/kotlin/io/github/returnaction/fitness/mobile/VideoUploadWorker.kt) запрашивает очистку при подтверждении сервером всех номеров с init. [Flutter](../../apps/mobile/lib/features/video_proof/capture_recovery.dart) очищает также при COMPLETED из finish или GET. [CaptureFiles](../../apps/mobile/android/app/src/main/kotlin/io/github/returnaction/fitness/mobile/CapturePartStore.kt) откладывает удаление каталога и ключа до выхода активного загрузчика. Тест Flutter проверил UPLOAD_STARTED без удаления, затем COMPLETED с одной очисткой и повторный поиск без лишнего GET |

**Проверки после исправления.** Windows, отдельная копия, без изменения пользовательской БД, настроек доступа Docker и локальных секретов.

- Maven Wrapper, Temurin 25.0.5. `mvnw.cmd -o -B -ntp -pl services/video-proof-service -am -Dprotobuf.skip=true -Dtest=UploadUrlIntegrationTest,UploadPropertiesTest,S3PartVerifierTest,S3UploadSignerTest,VideoProofSecurityIntegrationTest,*VectorTest -Dsurefire.failIfNoSpecifiedTests=false verify` с Mockito 5.23.0 как javaagent. Выборочный verify, 72/72 Video Proof, включая 18/18 UploadUrlIntegrationTest и три проверки настройки. SpotBugs без находок. Использованы ранее сгенерированные исходники gRPC. Docker Desktop в данном окружении вернул Access is denied на именованном канале. Временная подстановка подключения к изолированному PostgreSQL 17.5 на loopback вместо Testcontainers только в тестовой копии, отдельная база на каждый прогон, исходные проверки и Liquibase сохранены. Повторный опыт с задержкой использовал настоящий HTTP Video Proof, тестовый HTTP S3 и PostgreSQL, напрямую без Gateway.
- `flutter analyze --no-pub` без замечаний, `flutter test --no-pub -r expanded` 419/419. Прямой запуск K2JVMCompiler 2.4.0 и JUnitCore для CapturePartQueueTest, CaptureProofTest, CaptureFinishTest и VideoDeliveryTest дал 27/27. Оба скрипта `python -B contracts/openapi/verify_video_proof.py` и `python -B contracts/examples/video-proof-v1/verify.py` прошли, 14 операций и 13 примеров TVP1.
- Samsung SM-S938B через USB. С согласия владельца собран отдельный тестовый APK `io.github.returnaction.fitness.t014audit` через Kotlin, aapt2, D8 и apksigner. Сборка выдала предупреждения о версии метаданных Kotlin. Временный запуск через `adb -d shell am instrument --user 0 -w`. [Тест Android Keystore](../../apps/mobile/android/app/src/androidTest/kotlin/io/github/returnaction/fitness/mobile/CaptureDeliveryCleanupTest.kt) проверил отложенное удаление, возможность последней записи в журнал, удаление ключа и сохранение соседней попытки. Дополнительная оснастка использовала штатные VideoDelivery, UploadConnections и зашифрованные файлы, имитировала API выдачи и подтверждения, приняла 10 HTTP PUT по 65 536 синтетических байт на loopback. Максимум три одновременно. Ответ 12 удерживался до подтверждения остальных девяти. Порядок подтверждений 10, 11, 13, 14, 15, 16, 17, 18, 19, 12. Пакет удалён, отсутствие проверено.
- В этом повторе камера, микрофон, основное приложение, запуск самой цепочки WorkManager и предыдущий полный стенд с MinIO не использовались. Результаты прежней сквозной приёмки ниже относятся к прежней сборке. Правила выбора среды для Docker и PostgreSQL уточнены в AGENTS.md.

## Первичная приёмка на Samsung

**Задача.** [029 · T014](tasks.md) выполнена и проверена 15 декабря 2026 года на ветке `53-challenge-drafts-spec`. Обязательных открытых критериев T014 нет. Локальный HEAD до синхронизации — `e2b77dbcac95eb5dc0b41be2303712ca6aee74b4`. Исходная ревизия реализации после синхронизации — [ec4df8c29871de7d9741c2752e2a555c34253990](https://github.com/returnaction/fitness-platform/commit/ec4df8c29871de7d9741c2752e2a555c34253990).

**Изменения.** Усилены [Flutter-тесты](../../apps/mobile/test/capture_test.dart), [проверка файла на Android](../../apps/mobile/android/app/src/test/kotlin/io/github/returnaction/fitness/mobile/VideoDeliveryTest.kt) и [интеграционный тест Video Proof](../../services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/upload/UploadUrlIntegrationTest.java). Код приложения, сервисов, схема и API в этом продолжении не менялись. Обновлены статусы T014 в tasks.md и AGENTS.md.

**Проверки.** [Сборки и тесты](#сборки-и-тесты) прошли. На Samsung S25 Ultra проверены [четыре записи](#результаты-на-телефоне), 56 точных версий и 26 841 248 байт. Во всех четырёх случаях передача завершилась в UPLOADED, попытка в COMPLETED. Для прежних блокеров A и M получен PASS. Два необязательных теста локальных сертификатов Challenge отключены в штатной конфигурации.

**Ревью.** Critical. Архитектор проверил T005, T013 и границу T015. Java-разработчик подготовил изолированный запуск и усилил проверку БД, Flutter-разработчик подготовил автоматизацию записи и усилил мобильные тесты. Основной агент интегрировал стенд, выполнил сборки и проверку на телефоне. Независимые code_reviewer, test_engineer и security_reviewer параллельно проверили реализацию, затем изменения трёх тестов. Подтверждённых дефектов рабочего кода T014 не осталось. Отдельный замер длительности ревью не проводился.

## Сборки и тесты

Windows, Temurin 25.0.5, Maven Wrapper 3.9.11, Spring Boot 4.1.2, Docker Engine 27.3.1, Testcontainers с PostgreSQL 17-alpine. Gradle 9.3.1, compileSdk 37, Flutter 3.47.2, Dart 3.13.2. Команды выполнены в рабочем дереве. Первая команда Gradle проверяет выбранную версию в debugRuntimeClasspath. При повторном запуске достаточно двух задач сборки и тестов.

```powershell
.\mvnw.cmd -B -ntp -pl services/video-proof-service,services/gateway-service,services/challenge-service -am verify
.\mvnw.cmd -B -ntp -pl services/video-proof-service -am verify
Push-Location apps/mobile
flutter analyze --no-pub
flutter test --no-pub -r expanded
Push-Location android
.\gradlew.bat :app:dependencyInsight --dependency androidx.work:work-runtime --configuration debugRuntimeClasspath :app:testDebugUnitTest :app:assembleDebug
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
Pop-Location
Pop-Location
```

| Критерий | Результат и доказательство |
| --- | --- |
| Сервер, права, ошибки партии, гонка и откат | PASS. Первый verify за 7 мин 56 с. gRPC 5/5, Gateway 87/87, Challenge 263 прошли из 265, Video Proof 354/354. SpotBugs прошёл. В CoinReservationClientTest два локальных smoke-теста требуют явного `fitness.localGrpcClientSmoke=true`, к T014 не относятся. Интеграционные тесты и генерацию gRPC не заменяли |
| Повтор после изменения теста БД | PASS. Второй verify за 2 мин 39 с. gRPC 5/5 и Video Proof 354/354, включая 17/17 UploadUrlIntegrationTest. Конкурентный HTTP и reconcile дали 6 строк, 609 байт и версию передачи 3. После повтора с подсказкой another у части 4 осталась verified-4 |
| Зависимость, Kotlin и APK | PASS. Gradle выбрал `androidx.work:work-runtime:2.10.1`. Прошли compileDebugKotlin и assembleDebug, найдены VideoUploadWorker.class и CapturePartsChannel.class. Оба прогона unit-тестов успешны, в 11 XML-отчётах 50 тестов, 0 ошибок и пропусков. Предупреждения Gradle об устаревших настройках сохраняются |
| Flutter | PASS. До и после усиления тестов анализ без замечаний, 418/418 тестов прошли. Для изменённого теста Dart форматирование не требуется |
| История замечаний | PASS. Повторно сверены обработка CONFLICT, повреждения GCM, строгие номера и проверка активности после HTTP, вычитание времени ожидания, переход на GET при неверной сумме. [Прежние выводы и исправления](#независимое-ревью-и-исправления) сохранены |

Инженер по тестированию обнаружил три пробела. Прежний бюджет в 1 мкс округлялся до нуля даже при ошибочном расчёте. Теперь ответ задержан на 10 мс при бюджете 2 мс, после 202 отдельно проверяется пустая очередь. При VERIFYING тест читает байты реально сохранённой части и проверяет её удаление только после CONFIRMED. При повторном подтверждении тест перечитывает object_version из PostgreSQL. Все три роли повторно проверили правки без замечаний.

## Изолированный стенд

**M · PASS.** Стенд на основе [T005](minio.md) поднят отдельно от прежнего контейнера с привязкой к Wi-Fi. Образ `fitness-local-minio:2025-10-15`, Compose-проект `fitness-t014-acc`, свой временный том и ключ SSE-S3. Python 3.14.10, boto3 1.43.82, MinIO SDK 7.2.18. В локальном .env Video Proof сверены адреса, bucket, регион, путь и имена настроек. Пустые пути ключей и погрешность заданы для тестового процесса через переменные окружения. Пользовательский .env сохранён без изменений.

- Внутренний адрес `http://127.0.0.1:19000`, адрес подписи `http://127.0.0.1:19001`, us-east-1, path-style, закрытый bucket fitness-t005-video на отдельном томе. Версионирование Enabled, шифрование AES256. Административные ключи использованы только для настройки. Приложение получило пути к файлам отдельной учётной записи.
- Разрешены PutObject и GetObjectVersion для `v1/submissions/*`, ListBucketVersions для bucket с тем же ограничением префикса. Тестовые PUT, история, чтение версии, размер и SHA-256 прошли. Перечисление bucket, история и PUT/GET вне префикса, удаление версии вернули 403. Особенность этого MinIO — GetObjectVersion также позволяет прочитать текущую версию внутри префикса. Условие s3:VersionId отвергнуто как неподдерживаемое, явный Deny GetObject блокирует и GET по версии. В действующей политике нет отдельного разрешения GetObject. Video Proof требует точный versionId.
- `VIDEO_PROOF_S3_CLOCK_ERROR_MILLIS=1000` только для этого стенда. Challenge и Video Proof используют системное время одного хоста. До и после каждого прогона выполнено по пять сравнений с HTTP Date MinIO. Разность между отправкой запроса и Date с точностью до секунды составила 39–764 мс, RTT до 194 мс. С учётом округления Date и задержки границы наблюдений укладывались в ±1 с. Для каждой строки проверено `storage_completed_to < upload_deadline_at`. Это локальная оценка на время теста. Last-Modified не использовался как доказательство. Гарантии внешнего S3 не проверялись.
- Gateway проверял JWT и сессию Identity. Accounts, Coins, Challenge, Video Proof, Identity и Gateway запущены из JAR с временными сертификатами, отдельным кластером PostgreSQL 17 и новыми БД на loopback. Тестовый игрок создан через Gateway, задания — из proof-task.sql с отдельными ID. Аттестация LOCAL с пакетом и отпечатком тестового APK. Длительность фрагмента 2 с.

**A · PASS.** Samsung SM-S938B, Android 16, USB. Во временной копии приложения изменены applicationId на `io.github.returnaction.fitness.mobile.t014`, точка входа для получения одноразовой сессии и автоматических действий в TaskPreviewScreen, добавлена диагностика runAttemptCount без идентификаторов. Вызовы регистрации, камеры, микрофона, подписи, finish, очереди и PUT штатные. Команды сгруппированы по средам запуска. Серверный сценарий получил отпечаток уже собранного APK. Файлы запуска из target служили временной оснасткой и в Git не входят.

```powershell
python -B target/acc014/storage.py
python -B -u target/acc014/run.py
# В тестовой копии apps/mobile
flutter pub get --offline
flutter build apk --debug --no-pub --target=tool/t014.dart --dart-define=API_BASE_URL=http://127.0.0.1:18015 --target-platform android-arm64
adb -d install -t build/app/outputs/flutter-apk/app-debug.apk
adb -d reverse --no-rebind tcp:18014 tcp:18014
adb -d reverse --no-rebind tcp:18015 tcp:18015
adb -d reverse --no-rebind tcp:19001 tcp:18016
```

Порт 18014 выдавал тестовую сессию однократно, 18015 передавал API в Gateway, 18016 направлял PUT в MinIO с сохранением подписанных Host, пути, параметров и байтов. Наблюдатель удерживал запросы на 250 мс для измерения параллельности, имитировал HTTP 503 для указанных номеров до записи объекта. Сервис сверял S3 напрямую. Клиент не подменял адрес. По USB использовался HTTP, публичных портов не открывали.

## Результаты на телефоне

Каждый finish вернул 200 и UPLOADING. Для каждой записи WorkManager запустился автоматически. Время ниже в секундах от начала соответствующего прогона по монотонным часам наблюдателя.

| Прогон | Лимит обоих POST | finish | Строк video_parts с init | Байт | Итог PostgreSQL |
| --- | ---: | ---: | ---: | ---: | --- |
| 1, первое задание | 5 | 39,483 | 19 | 9 256 110 | UPLOADED / COMPLETED |
| 1, второе задание | 5 | 56,723 | 9 | 3 949 077 | UPLOADED / COMPLETED |
| 2, отдельная партия 10–14 | 5 | 37,692 | 19 | 9 428 658 | UPLOADED / COMPLETED |
| 3, уменьшенный лимит | 3 | 19,754 | 9 | 4 207 403 | UPLOADED / COMPLETED |

| Критерий | Результат и наблюдение |
| --- | --- |
| Память и транспорт | PASS. [CapturePartQueue.media](../../apps/mobile/android/app/src/main/kotlin/io/github/returnaction/fitness/mobile/CapturePartQueue.kt) расшифровывает в ByteArray, [Worker](../../apps/mobile/android/app/src/main/kotlin/io/github/returnaction/fitness/mobile/VideoUploadWorker.kt) очищает его в finally. Проверено по коду и совпадению байтов. Дамп памяти не снимался. Для каждого PUT проверены Content-Length, video/mp4 либо video/iso.segment, If-None-Match, SHA-256 тела, отсутствие Authorization, заголовков устройства и Transfer-Encoding. Multipart не применялся |
| Порядок и общий предел | PASS. Пик одновременно обрабатываемых PUT во всех прогонах равен 3. В первом прогоне upload-urls начался в 39,635. Вторая камера записывала уже в 42,199 при незавершённых PUT первой. Второй finish пришёл до завершения первой передачи. Последний confirm первой получен в 89,495, первый upload-urls второй в 89,589. Пересечения PUT двух записей не было |
| Паузы и WorkManager | PASS. В первом прогоне 503 для первых четырёх PUT части 12. От завершения предыдущего прохода до следующих upload-urls прошло 2,097 / 4,091 / 8,079 с, затем 30,120 с. Это включает накладные расходы HTTP. В журнале процесса первый Worker перешёл от runAttemptCount=0 к 1, для второй записи новый Worker начал с 0. На пятой попытке 12 подтверждена. Между повторами счётчик оставался 8 726 919 байт |
| Независимое подтверждение | PASS. Init сдвигает обычные пятёрки. Во втором прогоне при первом проходе 503 для 10–14 в двух соседних партиях дал MISSING по этим пяти номерам. Клиент сам сформировал [10, 11, 12, 13, 14] в 43,109. Теперь отказала только 12. В 43,954 получены CONFIRMED, CONFIRMED, MISSING, CONFIRMED, CONFIRMED. До финального успеха учтено 8 877 868 байт. Следующие обращения касались только 12 |
| Файлы и повторы | PASS. В каталоге конкретной попытки через `adb -d shell run-as` перед повтором найдены ровно 10–14, затем только 12. После подтверждения всех частей в каждой из четырёх попыток не осталось .part. Для всех номеров сопоставлены количества вызовов с заданными отказами. После успешного PUT повторов не было |
| Смена 5 → 3 | PASS. Для первой записи исходные партии по 5, 5, 5 и 4. После перезапуска только Video Proof с `VIDEO_PROOF_MAX_PARTS_PER_REQUEST=3` тот же APK получил 3 из нового finish. Оба POST по очереди передали [−1, 0, 1], [2, 3, 4], [5, 6, 7]. Смена лимита после 400 внутри текущей передачи проверена тестом Kotlin с имитацией GET 14. Реальный GET относится к T015 |
| Версии и учёт | PASS. У каждого из 56 ключей одна версия без маркеров удаления. Для каждого номера сверены versionId ответа PUT, история, object_version из БД и GET этой версии. Проверены AES256, размер, SHA-256 полученного потока, video_parts и capture_commitments. Номера непрерывны от −1, количество и сумма совпали с finish и итоговым confirm. Отдельная гонка двух подтверждений проверена на Testcontainers |

После проверки остановлен и удалён только тестовый пакет, отсутствие пакета и временных reverse проверено. Шесть сервисов и отдельный кластер остановлены, временные БД, том с записями, контейнер и ключи стенда удалены. Основное приложение, прежний MinIO и пользовательские базы не менялись. Тест не проверял визуальное содержание записи, восстановление после смерти процесса, смену аккаунта или внешнее хранилище.

## Передача после приёмки

Проверены хеши всех 40 путей поставки. К моменту синхронизации 21 файл совпадал с родителем, 19 с опубликованными новыми файлами. Локальная ветка перемотана на ec4df8c2 без повторного коммита реализации. В ходе работы отдельно опубликован [коммит документации 031](https://github.com/returnaction/fitness-platform/commit/b09260884471bad1d6e44c47bef0fc62d93bf73b). В diff приёмки T014 входят только три теста, этот отчёт и два указателя статуса. T015, T016 и 031 не изменялись в рамках T014.

## Первая поставка до приёмки

Ниже сохранены исходные доказательства и ограничения предыдущего запуска. Статусы BLOCKED относятся к тому окружению.

**Задача.** [029 · T014](tasks.md) на `53-challenge-drafts-spec`. Стартовый SHA `adf4951871588649932e282b173991616d774086`. Реализация передана частично. T014 остаётся открытой до проверки APK, WorkManager и реальной доставки с телефона в MinIO.

**Изменения.** После finish 200 с UPLOADING клиент ставит запись в очередь. Android расшифровывает части в памяти, отправляет их напрямую и передаёт номера на проверку. Video Proof реализует подписанный POST confirm-parts. Сервис сверяет конкретные версии вне транзакции и атомарно фиксирует итог передачи и попытки. Публичный контракт и схема БД прежние. Сборка MP4, планировщик T015 и экраны T016 в поставку не входят.

**Проверки.** 15 декабря 2026 года, Windows. 68 тестов Video Proof в изолированной копии, включая 17 с PostgreSQL. В рабочем дереве отдельно прошли 51 из этих тестов и 5 проверок gRPC, SpotBugs без находок. Анализ Flutter, 418 тестов Flutter и 24 теста Kotlin на JVM прошли. HTTP-стенды воспроизводили ответы хранилища и передачу байтов. Реальное серверное шифрование и системную очередь Android они не подтверждают.

**Ревью.** Critical. Архитектор проверил зависимости T005, T006, T013 и границы T015. Java-разработчик реализовал обработку партии, транзакции и интеграционные тесты. Flutter-разработчик выполнил мобильную часть. Основной агент реализовал проверку S3, интегрировал изменения и проверил сервер. Независимые code_reviewer, test_engineer и security_reviewer проверили один набор изменений. Подтверждённые дефекты исправлены. Время полного запуска не измерялось.

### Реализация

- [Обработка партии](../../services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/upload/service/PartConfirmationService.java) проверяет владельца, исходную регистрацию, подпись TVP1 и всю партию до S3. [Транзакция](../../services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/upload/service/PartConfirmationTransactions.java) повторно проверяет регистрацию после сети, блокирует передачу и читает актуальные части. Фоновая сверка использует тот же метод сохранения. Уже подтверждённая версия остаётся прежней.
- [Проверка S3](../../services/video-proof-service/src/main/java/io/github/returnaction/fitness/videoproof/upload/storage/S3PartVerifier.java) использует путь из операции 12. История учитывает страницы, точный ключ и маркеры удаления. При отличающейся подсказке возвращается CONFLICT. При неоднозначной истории, неподтверждённом шифровании или времени возвращается VERIFYING. Для точной версии проверяются размер и SHA-256. При отсутствии надёжной суммы выполняется потоковый GET. Доказанное повреждение фиксируется как FAILED. Успешная последняя часть вместе с init даёт UPLOADED и COMPLETED.
- [Настройки](../../services/video-proof-service/README.md#завершение-записи-и-получение-ссылок) дополнены внутренним адресом, таймаутом и границей погрешности часов. Шаблон и игнорируемый локальный файл окружения синхронизированы с сохранением прежних значений. Пути к ключам остались пустыми. Без ключей выдача ссылок недоступна, без известной погрешности время доставки не доказано. 100 мс используются только в тестах.
- [Android](../../apps/mobile/android/app/src/main/kotlin/io/github/returnaction/fitness/mobile/VideoDelivery.kt) ведёт зашифрованный журнал. Полученный versionId сохраняется как подсказка. До повтора спорной части требуется MISSING. Данные WorkManager содержат только ID попытки. Токен берётся из сессии, в S3 отправляются исходные байты без Bearer и заголовков устройства. Серверный GET передачи, полное восстановление сессии и перезапуска остаются в T015.

### Проверки и доказательства

| Проверка | Результат | Наблюдение |
| --- | --- | --- |
| Владение, регистрация, права, TVP1 12–13, недопустимые партии, срок и уже подтверждённые номера | PASS · J, P | [HTTP и PostgreSQL](../../services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/upload/UploadUrlIntegrationTest.java) проверяют fixed-length и chunked, отказ до S3 и отзыв во время проверки |
| CONFIRMED, MISSING, VERIFYING, CONFLICT, независимый учёт, гонка и откат | PASS · P | Одновременный HTTP и вызов серверной сверки через reconcile. Шесть частей дают 609 байт один раз. Для первых пяти новых частей измерено 11 SQL, для повтора без записи 5. При сбое обновления попытки транзакция откатывается. Сам планировщик относится к T015 |
| Версия, SHA-256 потоком, размер, история, отсутствие и время | PASS · J, P | [8 HTTP-тестов](../../services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/upload/storage/S3PartVerifierTest.java) проверяют в том числе повреждённую сумму, другой versionId при GET и неполный поток. Проверены сформированные запросы и разбор заголовка шифрования. Реальный провайдер подпись здесь не проверяет |
| Finish 200, 202, истечение бюджета, отсутствие разрешения на отправку при VERIFYING | PASS · F | [Тесты Flutter](../../apps/mobile/test/capture_test.dart) перехватывают команду платформенного канала |
| Расшифровка, HTTP PUT без multipart, SHA-256, три параллельные отправки, партия 10–14 | PASS · K | [Тесты Kotlin](../../apps/mobile/android/app/src/test/kotlin/io/github/returnaction/fitness/mobile/VideoDeliveryTest.kt) проверяют байты на loopback, сохранение части 12, три повтора через 2, 4, 8 с с тестовой задержкой и запрос следующей попытки. Запуск повторной работы самой ОС не проверен |
| Изменение лимита 5 → 3 для обоих POST | PASS · K | При 400 имитируется одно чтение GET с уменьшенным размером партии. Сохраняются номера и версии. Живой GET 14 ещё не реализован |
| APK, работа системной очереди, вторая запись и MinIO | BLOCKED · A, M | [Открытые проверки](#открытые-проверки) |

#### Команды

**J.** Temurin 25.0.5, Maven Wrapper 3.9.11, Spring Boot 4.1.2, Mockito 5.23.0. В переменной `$agent` путь к локальному JAR mockito-core версии 5.23.0. Из корня проекта выполнено

```powershell
.\mvnw.cmd -o -B -ntp -pl services/video-proof-service -am "-DargLine=-javaagent:$agent" "-Dtest=VideoProofSecurityIntegrationTest,S3*Test,GrpcContractsGenerationTest" "-Dsurefire.failIfNoSpecifiedTests=false" verify
```

**P.** Docker Engine вернул отказ в доступе. В отдельной копии тех же исходников для UploadUrlIntegrationTest заменено только подключение Testcontainers на одноразовую БД PostgreSQL 17.5, созданную в новом кластере на loopback. Пользовательские БД не использовались. Из-за ошибки запуска protoc в копии использован 61 сгенерированный файл gRPC из рабочего проекта. Изменения запуска в Git не входят. Тем же Wrapper с `-f` на POM копии выполнено

```powershell
.\mvnw.cmd -o -B -ntp -f target/t014/check/pom.xml -pl services/video-proof-service -am "-Dprotobuf.skip=true" "-DargLine=-javaagent:$agent" "-Dtest=UploadUrlIntegrationTest,VideoProofSecurityIntegrationTest,S3*Test" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

Первая проверка обнаружила неверный тип PostgreSQL в CASE для uploaded_at и failed_at и устаревшую проверку TVP1 через тестовый обработчик. Добавлено приведение к timestamptz, проверка операции 13 перенесена на настоящий контроллер. После исправления 66 тестов прошли. После расширения проверок S3 прошли 68 без ошибок и пропусков. Кластер остановлен.

**F.** Flutter 3.47.2, Dart 3.13.2. Из apps/mobile через flutter_tools.snapshot из временной копии установленного SDK выполнены `analyze --no-pub` и `test --no-pub -r expanded` с `--no-version-check`. Анализ чистый, после исправлений 418 тестов прошли.

**K.** Kotlin 2.4.0, JUnit 4.13.2, Temurin 25.0.5, Android 37.0 и Flutter embedding debug из кеша. Прямой вызов `K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17` и `JUnitCore` для CapturePartQueueTest, CaptureProofTest, CaptureFinishTest и VideoDeliveryTest. Итог 24 теста. VideoUploadWorker и CapturePartsChannel в эту компиляцию не входили.

### Независимое ревью и исправления

| Наблюдение | Исправление и повторная проверка |
| --- | --- |
| P1 · VideoDelivery прекращал отправку следующих партий после CONFLICT | Клиент сохраняет номер, убирает спорную подсказку и продолжает остальные партии. В K проверена сверка без повторного PUT |
| P2 · повреждённый GCM-тег останавливал соседние части | Ошибка локализована в media. K повреждает последний байт файла и проверяет доставку других частей |
| P2 · запоздалый ответ после выхода мог удалить часть, дробный номер мог быть округлён | После ответов 12 и 13 повторно проверяется активность. Номера принимаются строго как Int. K проверяет выход. Строгий разбор проверен по коду без отдельного теста Android JSON |
| P2 · ожидание finish и токена продлевало локальный бюджет | Из разницы серверных отметок вычитается прошедшее время. Android фиксирует срок до ожидания блокировки. F проверяет отсутствие постановки при исчерпанном бюджете |
| P2 · неверный Base64 в checksum не приводил к чтению версии | Реализован переход на потоковый GET, тесты J и P проверяют совпадающую и другую версии |

При повторном просмотре security_reviewer подтвердил исправления по доступу, номерам и контрольной сумме. Пробелы в проверке реальной очереди и MinIO остаются открытыми.

### Открытые проверки

- **A · BLOCKED.** `.\gradlew.bat --offline :app:testDebugUnitTest :app:assembleDebug` остановился на доступе к кешу. В изолированной копии Gradle 9.3.1 команда `gradle --offline :app:dependencies --configuration debugCompileClasspath` показала недоступный `androidx.work:work-runtime:2.10.1`. ADB на стандартном порту не запустился, на отдельном порту 5047 список устройств пуст. Приложение на телефон не устанавливалось. Нужна проверка сборки, очередности двух записей, съёмки второго задания во время отправки первого, общего лимита и фактического повтора WorkManager.
- **M · BLOCKED.** `docker info` вернул отказ в доступе, проверка MinIO на портах 19000 и 19001 не получила ответа. Для сквозного прогона нужны отдельные ключи с ограниченными правами, настроенная погрешность часов, проверка SigV4, SSE и чтения версии после PUT с телефона. [Результаты T005](minio.md) относятся к прежнему стенду.

### Передача

Во время работы в ветке появился отдельный [коммит документации 031](https://github.com/returnaction/fitness-platform/commit/e2b77dbcac95eb5dc0b41be2303712ca6aee74b4). Он не входит в изменения T014. Пользователь разрешил commit и push в `53-challenge-drafts-spec`. Локально создание index.lock запрещено, Git не разрешил имя github.com. Для публикации используется подключение GitHub с проверкой исходной вершины и дерева файлов. Локальный файл окружения исключён.
