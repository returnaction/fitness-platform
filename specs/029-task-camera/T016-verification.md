# 029 · T016 · Итог передачи

**Задача.** [Показать итог передачи](tasks.md) на ветке `53-challenge-drafts-spec`, 15 декабря 2026 года. Исходный HEAD `bdafb86d91c4622fb83e3c51c7714e82778dcec3` совпал с GitHub, рабочее дерево было чистым. Критерии T016 выполнены. Два ограничения [T015](T015-verification.md) остаются открытыми.

**Изменения.** [Экран передачи](../../apps/mobile/lib/features/video_proof/upload_summary.dart) показывает подтверждённые байты в процентах, количество частей, ожидание сети и сверку. Только UPLOADED даёт экран 08 без повторной съёмки. При отказе игрок видит причину. Использован существующий механизм удаления локального видео после подтверждённого отказа. REST, БД, S3 и серверная логика не менялись.

**Проверки.** Прошли 449 тестов Flutter, анализатор, 69 тестов Android JVM, 3 инструментальных теста на эмуляторе и 52 теста Video Proof. Оба debug APK собраны. Отдельно проверена очистка в новом процессе на эмуляторе. Живой MinIO и физический телефон в этом прогоне не использовались.

**Ревью.** Critical. Архитектор проверил границы до разработки. Два исполнителя роли flutter_developer разделили Kotlin и Dart. Независимые code_reviewer, test_engineer и security_reviewer параллельно проверили 16 мобильных файлов, включая новый upload_summary.dart, относительно исходного HEAD. Первичный снимок файлов имел SHA-256 `A57CFD2AE12488B879F672A6B0C9F6F27C7EC04E2912C8460A4C85BD06D23F5D` по списку хешей и путей. Основной исполнитель воспроизвёл и исправил три замечания, повторил проверки и подготовил публикацию одним коммитом с отчётом. Время ревью отдельно не измерялось.

## Поведение

- [UploadGateway](../../apps/mobile/android/app/src/main/kotlin/io/github/returnaction/fitness/mobile/UploadGateway.kt) проверяет ответы confirm-parts и GET передачи. [UploadState](../../apps/mobile/android/app/src/main/kotlin/io/github/returnaction/fitness/mobile/UploadState.kt) проверяет согласованность статуса и сумм. Через существующий канал передаются идентификаторы владельца, задания, попытки, статус и абсолютные счётчики. PUT, пустая локальная очередь или 100% при VERIFYING сами по себе не подтверждают успех.
- [CaptureRecovery](../../apps/mobile/lib/features/video_proof/capture_recovery.dart) связывает результат с сессией и taskId. [Карточка задания](../../apps/mobile/lib/features/challenges/my_task_screen.dart) при повторном входе в той же сессии сразу показывает известный итог. После перезапуска без локальной очереди точкой входа остаётся Start task по [плану](plan.md). Ответ UPLOADED на GET подготовки открывает результат без камеры и регистрации. При отсутствии счётчиков экран не выдумывает количество частей.
- Для активного экрана при локальной отправке доступность сети Android проверяется раз в 3 секунды. Эта проверка не доказывает доступность Gateway или S3. При отсутствии новых событий экран сверяется с GET подготовки через 15 секунд и учитывает Retry-After. При уходе с экрана, паузе или успехе опрос останавливается. Фоновая доставка не зависит от таймеров экрана.
- HTTP-ошибка не разрешает удаление. Для локальной очереди используется подписанное чтение исходной попытки. [CapturePartQueue](../../apps/mobile/android/app/src/main/kotlin/io/github/returnaction/fitness/mobile/CapturePartQueue.kt) сохраняет зашифрованную причину перед очисткой, завершает прерванное удаление при чтении квитанции и не затрагивает соседнюю запись.

## Критерии

Обозначения отсылают к [командам и средам](#команды-и-среды).

| Критерий | Результат и доказательство | Ограничение |
| --- | --- | --- |
| Прогресс, повтор и сеть | PASS F, A, E. [Widget-тесты](../../apps/mobile/test/device_registration_test.dart) показали 75% при 1 из 3, без отката или суммирования при повторе. [JVM](../../apps/mobile/android/app/src/test/kotlin/io/github/returnaction/fitness/mobile/UploadStateTest.kt) проверяет 64-битные счётчики. | Смену сети имитировал канал Flutter. На эмуляторе проверен сам вызов Android. |
| VERIFYING, успех, повторное открытие, изоляция | PASS F, A. [Сценарии T016](../../apps/mobile/test/device_registration_test.dart) включают 100% при VERIFYING, неполный UPLOADED, запоздалый GET, другой аккаунт, возврат к списку и повторный вход. [My Tasks](../../apps/mobile/test/my_tasks_test.dart) проверяет разные taskId и сохранение прокрутки. | Канал проверялся с обеих сторон раздельно. |
| Подтверждение и фоновая сверка без команды завершения | PASS J, F, C. [UploadUrlIntegrationTest](../../services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/upload/UploadUrlIntegrationTest.java) проверяет гонку последнего подтверждения, потерю ответа и сверку после срока. В сценарии без телефона получены UPLOADED и 609 байт. Экран обнаружил результат только чтением. | Время и ответ хранилища задавал тестовый PartVerifier. Недостоверное время позднего PUT остаётся ограничением T015. |
| Причины отказа и немедленная очистка только своей попытки | PASS F, A, E. [Capture](../../apps/mobile/test/capture_test.dart), [VideoDeliveryTest](../../apps/mobile/android/app/src/test/kotlin/io/github/returnaction/fitness/mobile/VideoDeliveryTest.kt) и [CaptureDeliveryCleanupTest](../../apps/mobile/android/app/src/androidTest/kotlin/io/github/returnaction/fitness/mobile/CaptureDeliveryCleanupTest.kt) проверяют причины после SEALED, повтор, прерванное удаление и соседнюю запись. | На эмуляторе использованы синтетические байты и локальная квитанция. |
| Таймаут, 202, VERIFYING, потеря сети после срока | PASS F, A. [После 202 и при потере сети](../../apps/mobile/test/capture_test.dart) файлы сохраняются до подписанного отказа. [После SocketTimeoutException](../../apps/mobile/android/app/src/test/kotlin/io/github/returnaction/fitness/mobile/VideoDeliveryTest.kt) читаются все три части. После подтверждения init остаются обе неподтверждённые части. | Срок и ошибки сети смоделированы. |
| Хранение отдельных объектов без удаления, просмотра, зачёта, обработки и модерации | PASS C, J, F и проверка изменений. [Доставка](../../apps/mobile/android/app/src/main/kotlin/io/github/returnaction/fitness/mobile/VideoUploadWorker.kt) использует прежний PUT. Экран завершает путь возвратом к заданиям. Новых операций над S3 и команд для Challenge нет. | N/A для повторного сквозного прогона с физическим Samsung и MinIO в T016. [Прошлая проверка T014](T014-verification.md) отделена от текущей. Сквозной прогон относится к T018. |

## Команды и среды

Windows, 15 декабря 2026 года. Команды F из apps/mobile, A из apps/mobile/android, J и C из корня.

- F · Flutter 3.47.2, Dart 3.13.2. `flutter analyze --no-pub` без замечаний. `flutter test --no-pub -r expanded` прошёл 448 тестов до ревью, 449 после исправлений. В первом фокусном прогоне двух новых тестов не хватало явного состояния resumed у тестового binding. После настройки прошли 229 целевых тестов.
- A · Gradle 9.3.1, Kotlin 2.4.0, compileSdk 37, WorkManager 2.10.1. `.\gradlew.bat --offline --max-workers=3 :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest`. Сборка прошла до и после исправлений Flutter. В XML JUnit 69 тестов, 0 ошибок, падений и пропусков. Осталось предупреждение Gradle об устаревшем подключении Kotlin.
- E · Временный AVD T016, профиль Pixel 7, Android 17 API 37 x86_64, Android Keystore. После установки обоих APK выполнено `adb -s emulator-5590 shell am instrument -w -e class io.github.returnaction.fitness.mobile.CaptureDeliveryCleanupTest io.github.returnaction.fitness.mobile.test/androidx.test.runner.AndroidJUnitRunner`. Результат OK (3 tests). Проверены вызов сети без аргументов, отложенная до выхода из записи журнала очистка и восстановление после INTEGRITY_CHECK_FAILED. Прогон сделан до правок по ревью, Kotlin после него не менялся.
- E · Отдельный временный тест T016ProcessProbe запускался той же командой с суффиксами `#stage` и `#recover` в двух процессах. Первый записал init и медиа для двух попыток, зашифрованную квитанцию UPLOAD_DEADLINE_PASSED для первой и PID. Второй проверил смену PID и чтение файла до обработки квитанции, отсутствие обеих частей первой попытки после чтения отказа и расшифровку обеих частей второй. Дважды OK (1 test). Временный тест и AVD удалены.
- J · Temurin 25.0.5, Maven Wrapper 3.9.11, Spring Boot 4.1.2. `docker info --format '{{.ServerVersion}}'` вернул 27.3.1 в окружении Maven. `.\mvnw.cmd -B -ntp -pl services/video-proof-service -am "-Dtest=UploadUrlIntegrationTest,TaskPreparationIntegrationTest,TaskPreparationServiceTest" "-Dsurefire.failIfNoSpecifiedTests=false" test` прошёл 29 + 18 + 5 тестов без пропусков. PostgreSQL 17-alpine в Testcontainers. Пользовательские БД не подключались.
- C · Python 3.14.10. `python -B contracts/openapi/verify_video_proof.py` прошёл 14 операций Gateway. `python -B contracts/examples/video-proof-v1/verify.py` прошёл 13 векторов TVP1 Kotlin и Java.

## Исправления по ревью

Код и покрытие проверялись независимо. Security reviewer не нашёл подтверждённых дефектов. Локальный HTTP по условиям 029 не обеспечивает конфиденциальность в публичной сети.

| Замечание | Исправление и повторная проверка |
| --- | --- |
| code_reviewer и test_engineer · P2. После VERIFYING смена на RESUME_UPLOAD меняла только текст | При таком переходе с локальной очередью выполняются подписанный GET 11 и восстановление исходной передачи. Два опроса дали один recoverUpload. Переход проверен на модели разрешённого контрактом ответа. |
| test_engineer · P2. Ранний повтор после 429 | На Retry-After 60 за первые 59 секунд лишних запросов нет. На 60-й секунде разрешён повтор. |
| code_reviewer · P2. Без исходной очереди экран обещал фоновую отправку | Пользователь получает подсказку открыть приложение на устройстве записи. Камера и повторная запись недоступны. |

Все три сценария воспроизвелись до исправления. Затем прошли 6 из 6 по команде `flutter test --no-pub -r expanded test/capture_test.dart test/device_registration_test.dart --name 'T016|E03 E04 E07 RESUME_UPLOAD'`, полный прогон F и сборка A. Изменения предназначены для commit и push только в `53-challenge-drafts-spec`. T017 и следующие задачи не запускались.
