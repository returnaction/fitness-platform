# T008.4 · Подготовка регистрации в Android Keystore

14 декабря 2026 года, Critical. Ветка `53-challenge-drafts-spec`, исходный HEAD `6f163782f288fe3e29d3b387a9ca4abc5cfdca68`. Владелец принял [T008.3](device-registration-verification.md) по этот коммит включительно.

## Граница проверки

Результат — данные для [регистрации устройства](spec.md#сохранение-регистрации-устройства). Клиент не отправляет POST devices и не считает устройство зарегистрированным. Пользовательский путь не подключён. Права игрока, режим LOCAL или STRICT, доверие к цепочке и погашение challenge остаются на сервере. При ошибке нет перехода на программный ключ.

## От запроса до подписи

1. [RegistrationPreparation](../../apps/mobile/lib/features/video_proof/registration_preparation.dart) представляет одну попытку. Владелец определяется через `profileAccountId()` только для выбора локальных данных. За Bearer и однократное обновление по 401 отвечает [AuthRepository](../../apps/mobile/lib/features/auth/auth_repository.dart). Через [существующий HTTP-клиент](../../apps/mobile/lib/core/network/identity_api_client.dart) уходит POST registration-challenges без тела.
2. Одновременные вызовы одной попытки получают общий Future. При таймауте, 503 и 429 повтор использует прежний Idempotency-Key. При 429 учитывается Retry-After. Только при HTTP 410 следующий вызов использует новый UUID. Локальное истечение срока сохраняет ключ повтора на случай неверных часов. Автоматического цикла нет. Ключ повтора и срок ожидания хранятся в памяти текущей сессии в контейнере Riverpod. При завершении процесса это состояние теряется.
3. До вызова Android проверяются поля выдачи, формат UUID, каноническое представление 32 байт и срок UTC. После ожидания очереди Kotlin проверяет время перед доступом к паре. Dart отбрасывает просроченный результат. Окончательное решение о сроке принимает сервер. Расхождение часов телефона и сервера может привести к локальному отказу.
4. [MainActivity](../../apps/mobile/android/app/src/main/kotlin/io/github/returnaction/fitness/mobile/MainActivity.kt) подключает отдельную фоновую очередь `fitness/device_registration` и снимает обработчик при очистке движка. Существующий `fitness/profile_storage` сохранён. Нет метода подписи произвольных данных.
5. [DeviceRegistrationKeys](../../apps/mobile/android/app/src/main/kotlin/io/github/returnaction/fitness/mobile/DeviceRegistrationKeys.kt) сериализует доступ в процессе приложения. Проверка `hasKey` открывает ключ и инициализирует подпись без генерации. При подготовке свободный alias получает пару EC secp256r1 с PURPOSE_SIGN, SHA-256 и исходными байтами challenge в [setAttestationChallenge](https://developer.android.com/reference/android/security/keystore/KeyGenParameterSpec.Builder#setAttestationChallenge(byte[])). Существующая запись открывается для подписи. Ошибка чтения, генерации или подписи не вызывает удаления или автоматической замены.
6. [RegistrationProof](../../apps/mobile/android/app/src/main/kotlin/io/github/returnaction/fitness/mobile/RegistrationProof.kt) формирует [TVP1, операция 3](../../contracts/examples/video-proof-v1/vectors.json). Последовательно идут 34 байта ASCII `VIDEO_PROOF_DEVICE_REGISTRATION_V1`, UUID выдачи из 16 байт в сетевом порядке, 32 байта challenge и 32 байта SHA-256 от DER SPKI первого сертификата. Все 114 байт подаются в SHA256withECDSA. Цепочка из 1–10 DER-сертификатов от листа к корню сохраняет порядок Keystore. Подпись DER и сертификаты кодируются Base64URL без дополнения и переносов. В JSON только registrationChallengeId, certificateChain и signature.

## Один телефон и два аккаунта

Alias имеет вид `fitness.video.registration.v1.<Base64URL(SHA-256(UTF-8(accountId)))>.<UUID выдачи>`. Kotlin вычисляет имя сам. По UUID выдачи Бори Аня ищет ключ в собственном пространстве имён. При новой выдаче Боря получает другую пару, старый ключ сохраняется. Выход из аккаунта не удаляет пары. Для повторного открытия нужен исходный UUID выдачи. Привязка подтверждённого deviceId к локальному ключу остаётся в T008.5.

Отмена и смена сессии препятствуют выдаче результата. Уже начавшийся вызов Android может завершиться и оставить ключ исходного владельца. Автоматической очистки таких ключей нет. Удалять их без сведений об активных регистрациях и незавершённых записях небезопасно.

## Матрица проверок исходного коммита c2a8ba1

| Сценарии | Проверка и результат |
| --- | --- |
| A01–A08 | [Dart](../../apps/mobile/test/registration_preparation_test.dart) с настоящими AuthRepository, Dio и тестовым HTTP-адаптером. Проверены пустое тело, Bearer, UUID повтора, 201/200, таймаут после выдачи, 401 с обновлением и отказом, 409/410/429/503, Retry-After, ошибочный ответ и отмена. До успешной выдачи вызова генерации нет. |
| B01–B05, B09, B11–B12 | [Android](../../apps/mobile/android/app/src/androidTest/kotlin/io/github/returnaction/fitness/mobile/DeviceRegistrationKeysTest.kt) и [JVM](../../apps/mobile/android/app/src/test/kotlin/io/github/returnaction/fitness/mobile/RegistrationProofTest.kt). Проверены отдельные имена, повторное открытие Бори после Ани, новая выдача без замены прежнего ключа, отсутствие записи. Реального входа игроков не было. |
| B06, B10 | Под тестовым alias помещён непригодный AES-ключ. Чтение и подготовка завершаются ошибкой, запись остаётся. Отдельно провайдер отклоняет 129 байт вместо допустимых 32 при прямом тестовом вызове. После неудачи подпись прежним ключом и прежняя цепочка доступны. Физическую инвалидацию ключа и отказ всей службы Keystore не вызывали. |
| B07–B08 | Управляемые Future с запоздалым успехом и ошибкой при смене аккаунта, отказ refresh во время prepare и hasKey, два нажатия. На Android два потока стартуют через барьер и получают одну цепочку. |
| C01–C11 | На JVM точное равенство 114 байт вектору 3, проверка DER-подписи Java Signature, отказ после изменения сообщения, длина и порядок цепочки, кодирование. Dart проверяет три поля JSON. На Android цепочка сверена с Keystore, проверены подписи соседних сертификатов. |
| D01–D04, D06–D08 | На обоих Android проверены генерация, EC 256 бит, наличие байтов challenge в расширении аттестации листа, подпись, открытие, отсутствие экспортируемого encoded, пропавший ключ и удаление тестовых alias. Это не проверка доверия сервером. |
| D05 | На каждом устройстве два отдельных запуска instrumentation, создание и чтение по одному случайному restartId. При чтении ключ уже существует, повторная подпись сохраняет сертификат, затем ключ удаляется. |
| E01–E06, E09 | Результаты команд ниже. |
| E07–E08 | Обработчик профиля сохранён по diff, Flutter-тесты профиля прошли с подменой flush. Отдельного вызова нативного flush на телефоне не было. Проверены места обработки ошибок, отсутствие логирования в новом коде и строковое представление результата. Полный системный журнал не собирали. |

## Сборка и устройства исходного коммита c2a8ba1

- Из apps/mobile прошли `flutter pub get`, `flutter analyze` без замечаний, `flutter test` (220, в том числе 15 новых), `flutter build apk --debug`. Отдельный прогон нового файла — 15 из 15.
- Из apps/mobile/android прошли задачи `gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest` и `:app:signingReport`. JVM — 4 из 4 без пропусков. Новые зависимости только для тестов — JUnit 4.13.2 и AndroidX Test Runner 1.6.2. Версии инструментов не меняли. Предупреждения сборки касались Kotlin Android plugin, SDK XML и native access JDK.
- Из корня прошли `python -X utf8 contracts/openapi/verify_video_proof.py` (14 операций), `python -X utf8 contracts/examples/video-proof-v1/verify.py` (13 векторов Kotlin/Java), `git diff --check`. Состав файлов проверен через `git status --short -uall`.
- [Gradle](../../apps/mobile/android/app/build.gradle.kts) и aapt подтверждают applicationId и namespace `io.github.returnaction.fitness.mobile`, minSdk 24, compileSdk 37, targetSdk 36. APK проверен apksigner из Build Tools 36.0.0. SHA-256 сертификата подписанта совпал с signingReport. Debug и release используют debug signing. Этот сертификат подписывает приложение и не участвует в подписании TVP1.
- На выделенном эмуляторе T0084 x86_64 Android 17 и отдельно на Samsung SM-S938B Android 16 по USB прошли все 5 сценариев Android. В общем запуске выполняются 4, сценарий перезапуска без аргументов пропускается по условию. Обе его фазы запущены отдельно и прошли на каждом устройстве. Первый вывод потерян из-за ошибки фильтра PowerShell, приведён результат повторного запуска. На Samsung APK обновлён с сохранением данных. Удалён только добавленный тестовый пакет. Временный AVD удалён.

Для воспроизведения на выбранном тестовом устройстве с установленными debug и androidTest APK задать в PowerShell переменную `$serial` его идентификатором из `adb devices -l`. Не использовать групповой запуск на всех подключённых устройствах.

```powershell
$runner = 'io.github.returnaction.fitness.mobile.test/androidx.test.runner.AndroidJUnitRunner'
$class = 'io.github.returnaction.fitness.mobile.DeviceRegistrationKeysTest'
$restartId = [guid]::NewGuid().ToString()
adb -s $serial shell am instrument -w -e class $class $runner
foreach ($phase in 'create','read') {
    adb -s $serial shell am instrument -w -e class "$class#survivesProcessRestart" -e restartId $restartId -e phase $phase $runner
}
```

## Независимое ревью и решения

Архитектор проверил границы до разработки. Flutter-разработчик реализовал мобильный код и тесты. Три роли независимо проверили рабочее дерево от 6f16378. Главный агент сверил замечания с кодом и внёс исправления. Номера строк ниже относятся к версии до исправлений.

- Code reviewer и security reviewer, registration_preparation.dart 59–68, 113–120, 152–159. При отказе параллельного refresh токены удаляются без смены поколения. Принято. Общий checkSession в AuthRepository теперь учитывает сохранённый отказ. Оба отложенных результата отклонены в тестах. Security reviewer перепроверил исправление.
- Code reviewer, registration_preparation.dart 161–169. Спешащие часы расходовали квоту при повторе. Принято. Тест проверяет локальный отказ, прежний UUID до 410 и новый UUID после него.
- Test engineer и security reviewer, DeviceRegistrationKeysTest.kt 49–51, 84–89, а при повторной проверке также проверка срока. Принято. Сравнения через boolean исключают печать цепочек, подписи и материала ключа при ошибке JUnit. Повторно собран и выполнен androidTest.
- Test engineer, DeviceRegistrationKeysTest.kt 96–110 и registration_preparation_test.dart 98–124. Принято. Добавлены отдельные проверки B10 и потери ответа A02/A06, уточнено исключение непригодной записи. Ограничение E07 указано в матрице.

## Исправления после ревью c2a8ba1

- В одном контейнере приложения экран получает попытку через `ref.read(deviceRegistrationsProvider).current`. Повторное открытие во время запроса возвращает ту же операцию. Для явной отмены есть `cancel()`. Повтор после отмены сохраняет Idempotency-Key и срок Retry-After. При смене поколения сессии создаётся независимая попытка. Закрытие одного из двух экранов само по себе не отменяет общую команду.
- [RegistrationChallenge](../../apps/mobile/lib/features/video_proof/registration_challenge.dart) проверяет ответ сервера. Для 32 байт проверяется точное совпадение исходной строки с результатом обратного кодирования Base64URL без дополнения.
- [DeviceRegistrationChannel](../../apps/mobile/android/app/src/main/kotlin/io/github/returnaction/fitness/mobile/DeviceRegistrationChannel.kt) разбирает сообщения Flutter. Чтение и генерация пары остаются в одном общем для движков экземпляре DeviceRegistrationKeys. Вызов getKey возвращает ключ либо отсутствие. При исключении или неподходящем типе записи клиент сообщает об ошибке без генерации.
- [JVM-тесты чтения](../../apps/mobile/android/app/src/test/kotlin/io/github/returnaction/fitness/mobile/DeviceRegistrationKeysReadTest.kt) воспроизводят ошибку чтения через подмену функции, проверяют отсутствие генерации и доступ к тому же ключу после восстановления чтения. Отдельно проверяется отсутствие записи. Тест с AES на Android проверяет только неподходящий тип записи.
- После исправлений прошли flutter analyze, 223 теста Flutter, включая 18 тестов подготовки регистрации, и 6 тестов Kotlin/JVM. Контракт OpenAPI проверен для 14 операций, совпали 13 векторов Kotlin и Java. Gradle собрал debug APK приложения и APK инструментальных тестов. Прогоны на Samsung и эмуляторе выше относятся к исходному коммиту. После изменений на устройствах тесты не запускались.

## Что осталось

T008.4 передана на ревью владельца. T008, T006, T013 и 029 открыты. В T008.5 остаются подключение пользовательского пути, POST devices, сохранение связи аккаунта, deviceId и ключа, повтор регистрации после потери ответа и восстановление после 404. В T008.6 остаётся сквозная проверка с сервером и реальными входами на физическом Android. Работа сервера в STRICT, уровень TEE или StrongBox, переустановка и переход между телефонами этим прогоном не подтверждены.
