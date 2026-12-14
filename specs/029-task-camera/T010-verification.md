# 029 · T010 · Начало записи

## Независимое ревью и исправления 14 декабря 2026

**Задача.** 029 T010, ветка `53-challenge-drafts-spec`. Проверенная поставка и база исправлений
[ea64a4003104c79f44fafe5fe4ecd76f06ee7692](https://github.com/returnaction/fitness-platform/commit/ea64a4003104c79f44fafe5fe4ecd76f06ee7692).
Ревью выявило три дефекта, требующих исправления. Исправления проверены в изолированной копии.
Первоначальный отчёт и результаты Samsung сохранены ниже. T011 не запускали, P11 остаётся отложенным.

**Ревью.** Повторную проверку и исправления выполнял один агент в режиме Fast.
Независимые эксперименты до исправлений воспроизвели потерю команды, рассогласование времени
и приём числового значения enum. Транзакции, сохранение INITIAL, исходные сроки и число SQL
подтвердились. В исходном тесте Flutter проверялся один обрыв сети. Он пропускал HTTP 504,
двойную потерю ответа и отмену при неизвестном результате.

**Изменения и регрессионные проверки**

- **№1.** [Создание](../../apps/mobile/lib/features/video_proof/capture_controller.dart).
   До исправления после успешного create и потери ответа подготовка на сервере возвращала
   409 capture_already_active. Повтор с исходным ключом вернул ту же попытку и позволил
   выполнить start без второго вызова Challenge. Теперь при сетевой ошибке, таймауте или
   HTTP 5xx Flutter повторяет create один раз автоматически. После второго сбоя доступна
   кнопка Retry start. Команда сохраняет исходный ключ даже в последнюю минуту.
   Проверены 504, две потери, двойное нажатие, исходные сроки, смена сессии и UI.
- **№1.** [Отмена и восстановление](../../apps/mobile/lib/features/video_proof/capture_recovery.dart).
   Обычный повтор после ухода мог бы впервые создать попытку. Поэтому для операции 4 добавлен
   необязательный [replayOnly](../../contracts/openapi/video-proof-v1.yaml). При true сервер
   только читает прежний результат по владельцу и ключу, сверяет задание и устройство.
   Для отсутствующей попытки проверены 404, один SELECT и отсутствие RPC. Для найденной
   проверены прежний ID, срок и подписанный abort. Проверены уход без сети и сверка при
   следующем открытии задания. Камера не запускается. Обычный запрос по-прежнему содержит
   два поля. Сначала обновить Video Proof, поскольку старая версия отвергает неизвестные поля.
- **№2.** При срабатывании локального таймера или сигнала Android захват останавливается.
   Раньше интерфейс объявлял окончательное истечение срока даже после 409 invalid_capture_state.
   Теперь обновляется список заданий. После такого конфликта выполняется подписанный GET.
   Закрытую попытку не меняем. Для AUTHORIZED сообщаем об ошибке запуска, для CAPTURING
   о прерывании камеры. Сервер повторно проверяет срок под блокировкой.
- **№3.** [Причина отмены](../../services/video-proof-service/src/main/resources/application.yaml).
   До исправления Jackson принял числовой 0 с действительной подписью USER_CANCELLED.
   Включён штатный запрет числовых enum, как в accounts-service. HTTP-тест подтвердил
   400 invalid_request, сохранение AUTHORIZED и успешную отмену со строковой причиной.

**Решение владельца по замечанию №4.** В первой версии оставляем стандартный разбор заголовка
Idempotency-Key. Приложение генерирует полный UUID. Дополнительные ограничения формата
и проверки сокращённых значений не вводились.

**Повторные проверки после исправлений**

| Проверка | Результат |
| --- | --- |
| `flutter test --no-pub -r expanded`, `flutter analyze --no-pub` | 353 теста прошли, замечаний нет |
| Gradle 9.3.1 `--offline :app:testDebugUnitTest :app:assembleDebug` | 20 тестов JVM прошли, debug APK собран |
| Maven 3.9.11, `-o -pl services/video-proof-service -am test` с выбором тестов | 125 модульных, 20 CaptureAttemptIntegrationTest, 40 VideoProofSecurityIntegrationTest прошли |
| Maven `-o -pl services/gateway-service -am test` | 87 Gateway и 5 общих тестов прошли |
| `python contracts/openapi/verify_video_proof.py`, `python contracts/examples/video-proof-v1/verify.py` | 14 операций и 13 векторов TVP1 прошли |

Docker Desktop не предоставил доступ к каналу Docker. В копии HTTP-теста подключение Testcontainers
заменили на отдельный локальный PostgreSQL 17 с миграцией Liquibase и теми же проверками.
Challenge подменён, запросы выполнялись по HTTP к Tomcat. Изменения стенда в Git не включены.
Использованы ранее сгенерированные исходники gRPC с `-Dprotobuf.skip=true` и Java 25.0.5.
Полный verify и SpotBugs повторно не запускались. Пользовательская БД не затрагивалась.

**Границы.** Ключ и отложенная сверка живут в текущей сессии приложения. После уничтожения
процесса незавершённую попытку закрывает серверный планировщик. На телефоне исправления
повторно не запускались. Для следующей проверки на одном Samsung остаётся пройти реальную
цепочку Gateway → Video Proof → Challenge, потерять ответ create, повторить запуск и проверить
отмену без открытия камеры. Фрагменты и их передача по-прежнему относятся к T011.

## Первоначальная поставка


**Задача.** [T010](tasks.md) на ветке `53-challenge-drafts-spec`. До правок
`dce7b300263e201a2b36085d96abd141e07d25a0`, рабочее дерево чистое.
Во время разработки появились `5f2184c` и `d755a97`. Они дополняют отчёт T009
и документацию команды. Исходники T010 не затронуты. T010 выполнена в границах запуска записи.
Отправка метаданных смоделирована, проверка реальных частей остаётся в T011.
P11 остаётся отложенным.

**Изменения.** [Video Proof](../../services/video-proof-service/README.md#начало-записи)
реализует операции 4, 5 и 6, подписанные abort и чтение состояния для восстановления
при сбое, а также закрытие зависших попыток. Используются существующие таблицы, ключ
регистрации и маршруты Gateway. [Flutter](../../apps/mobile/lib/features/video_proof/capture_controller.dart)
управляет подготовкой, повторами и отсчётом. [Android](../../apps/mobile/android/app/src/main/kotlin/io/github/returnaction/fitness/mobile/TaskCapture.kt)
запускает Camera2 и AudioRecord, сообщает о первом кадре и звуке и останавливает
захват при прерывании. START и подтверждение INITIAL подписываются раздельно.

**Проверки.** 14 декабря 2026, Windows, Temurin 25.0.5, Maven Wrapper,
Flutter 3.47.2, Dart 3.13.2, Gradle 9.3.1, Android SDK 37.
Числа относятся к отдельным запускам. Общие тесты gRPC не суммируются.

**Ревью.** Critical. Архитектор проверил границы до разработки. Реализацию
разделили между java_developer и двумя flutter_developer (Android и Dart).
Основной агент проверил интеграцию, подписи и запуск на Samsung.
code_reviewer, test_engineer и security_reviewer независимо и параллельно
проверили один набор из 63 файлов. После замечаний повторили затронутые тесты.

- Успешный ответ start или complete терялся при задержке более 3 с. Теперь повтор
  не отменяет предыдущий запрос. В Flutter оба порядка ответов на 4-й секунде
  дали один переход. Поздний дубликат не сбросил отсчёт.
- Пришедший с опозданием create продлевал сроки. Теперь они считаются от отправки
  соответствующего запроса по монотонным часам. Задержка 31 с исключила запуск,
  повтор после 9 с с доставкой за 2,5 с оставил 18,5 с на запуск.
- Постоянный отказ при сверке мог заблокировать повторный вход. Проверены отзыв,
  требование новой регистрации и потеря доступа к ключу. Сетевая ошибка сохраняет
  необходимость сверки. Старые ключи приложение не удаляет.
- В HTTP-тестах синхронизированы вход в Challenge и ожидания блокировок PostgreSQL.
  Два INSERT с одним ключом для разных заданий и устройств дали 201 и 409,
  осталась одна строка. Проверены отказ после PREVIEW и сбой RPC без записи,
  а также запрет пересъёмки после FAILED с sealed_at.
- IDEA не завершила анализ вызовов общего обработчика по таймауту. Вызовы
  сверены поиском. SQL тестов проверен на PostgreSQL.

## Проверки по критериям

Команды выполнялись из корня проекта, для Flutter из apps/mobile, для Gradle из apps/mobile/android.

| Команда | Результат |
| --- | --- |
| `python -E contracts/openapi/verify_video_proof.py` | PASS, 14 операций |
| `python contracts/examples/video-proof-v1/verify.py` | PASS, 13 векторов TVP1 |
| `.\mvnw.cmd -B -ntp -pl services/gateway-service -am verify` | PASS, 87 тестов Gateway, 5 общих, SpotBugs 0 |
| `.\mvnw.cmd -B -ntp -pl services/video-proof-service -am verify` | PASS, 264 тестов Video Proof, 5 общих, SpotBugs 0 |
| `flutter analyze --no-pub` и `flutter test --no-pub -r expanded` | PASS, без замечаний, 343 тестов |
| `.\gradlew.bat --offline :app:testDebugUnitTest` | PASS, 20 тестов JVM |
| `flutter build apk --debug --no-pub` | PASS, сборка штатного приложения без установки |

[HTTP](../../services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/capture/CaptureAttemptIntegrationTest.java)
и [права](../../services/video-proof-service/src/test/java/io/github/returnaction/fitness/videoproof/capture/service/CaptureAccessTest.java)
проверяются командой Video Proof. [Flutter](../../apps/mobile/test/capture_test.dart)
проверяет переходы с управляемыми часами и ответами.
[Запуск](../../apps/mobile/android/app/src/test/kotlin/io/github/returnaction/fitness/mobile/CaptureStartTest.kt)
и [подписи](../../apps/mobile/android/app/src/test/kotlin/io/github/returnaction/fitness/mobile/CaptureProofTest.kt)
проверяются командой Gradle.

| Критерий | Результат и граница доказательства |
| --- | --- |
| Повторный допуск и запрет запуска | PASS, HTTP и Flutter. Ровно 60 секунд допускают создание, ниже порога нет новой попытки. Проверены отказы и ожидание блокировки. Реальный Challenge в этих тестах заменён. |
| Конкуренция и повтор | PASS, HTTP. Одна попытка и один INITIAL, исходные сроки и 16 настроек сохранены. Повтор с изменёнными данными даёт конфликт. Ошибка вставки INITIAL откатывает переход в CAPTURING. Это проверка гонок, не нагрузочный тест. |
| Запросы к БД | PASS, HTTP. Для create, start, complete, GET соответственно 5, 4, 4, 1 SQL в Video Proof. Повторы start и complete по 3. SQL других сервисов не измеряли. |
| Действия, подписи, время запуска | PASS, права, JVM и Flutter. Выбор из четырёх кодов через SecureRandom, локализация каждого, привязка подписи к операции, попытке и подсказке. На [телефоне](#samsung) проверен один код. |
| Потеря start | PASS, HTTP и Flutter. Первый кадр и звук на 27-й секунде, потеря ответа на 28-й, тот же INITIAL на 31-й. Первый start на 31-й отклонён. Ожидание 10 и 4 секунды, поздний успех на 37-й игнорируется. GET и abort с INITIAL_PROMPT_TIMEOUT, без перезапуска камеры. |
| Подтверждение | PASS, HTTP и Flutter. Нажатие до первого медиафрагмента, двойное нажатие, потеря ответа, ответ после остановки. Один отсчёт после 200, 3 и 5 секунд. Порядок отправки метаданных во время подтверждения и отсчёта проверяется на модели очереди. Реальная передача относится к T011. |

## Границы проверки

- Тесты сервиса обращались к Video Proof по HTTP с тестовой сессией, тестовым ключом
  P-256, PostgreSQL в Testcontainers и подменой Challenge. Проверки Gateway шли отдельно.
  Единую цепочку Samsung → Gateway → Video Proof → Challenge не запускали.
- До T011 приложение получает кадры и PCM в памяти, не сохраняет видео и не
  отправляет фрагменты. Очередь имитируется в тесте. Без подтверждений захват
  прерывается по networkTimeoutSeconds (по умолчанию 30 с). Финального действия,
  завершения сдачи и загрузки нет. Это проверка запуска записи.
- [Повторная сверка](../../apps/mobile/lib/features/video_proof/capture_recovery.dart)
  при отсутствии сети выполняется при следующем открытии задания в той же сессии.
  После уничтожения процесса локальная очередь сверки не восстанавливается.
- Параметры снимка и очистки добавлены в YAML и шаблон. Сверены имена и порядок
  в локальном .env без вывода значений. Локальный файл игнорируется Git.
  Деплоя и миграций пользовательской БД не было.

## Samsung

Samsung Galaxy S25 Ultra SM-S938B, Android 16, масштаб 100%.
[Вход стенда](../../apps/mobile/tool/task_preview_smoke.dart) подменяет сессию
и HTTP-ответы. На устройстве работают настоящие Keystore, камера и микрофон.
Стенд проверяет наличие подписи. Криптографическая проверка идёт отдельно по векторам и в HTTP-тестах.

В отдельной копии apps/mobile изменить только applicationId на
`io.github.returnaction.fitness.mobile.t010`. Пакет до проверки отсутствовал.
Команды сборки из этой копии и наблюдения через ADB:

```powershell
flutter pub get --offline
$fixture = [Convert]::ToBase64String([IO.File]::ReadAllBytes("$PWD/test/fixtures/my_tasks_boris.json"))
flutter build apk --debug --no-pub -t tool/task_preview_smoke.dart "--dart-define=TASKS=$fixture"
# Для позднего start добавить --dart-define=START_DELAY_MS=4000 или 12000
$pkg = 'io.github.returnaction.fitness.mobile.t010'
adb -s $deviceId install -r build/app/outputs/flutter-apk/app-debug.apk
adb -s $deviceId shell pm grant $pkg android.permission.CAMERA
adb -s $deviceId shell pm grant $pkg android.permission.RECORD_AUDIO
adb -s $deviceId shell am start -W -n "$pkg/io.github.returnaction.fitness.mobile.MainActivity"
adb -s $deviceId exec-out uiautomator dump /dev/tty
adb -s $deviceId shell dumpsys media.camera | Select-String 't010|Dims: 1280 x 720|Frames produced'
adb -s $deviceId shell dumpsys audio | Select-String 'mobile.t010'
adb -s $deviceId logcat -d --pid=$appPid -t 500 | Select-String 'T010 fixture:'
```

Первый запуск выявил VerifyError в CaptureMicrophone на Android 16. Выход из
синхронизированного блока внутри потока заменён отдельными синхронизированными
методами. После пересборки выполнены обе проверки.

1. PASS. Duel with Anna, 20 повторений. После Start recording два потока 1280 × 720
   (0x22 и 0x23), CAMCORDER mono PCM 16 bit 48 кГц, silenced=false. Видны
   «Подними открытую ладонь», Done и 09:55. После Done видно Exercise in progress,
   09:47. Back и Stop recording отключили камеру в 21:55:02. Каждую цифру отсчёта
   проверяли в автоматических тестах.
2. PASS. Задержка ответа 12 с при лимите 10 с. Подписанные start в 21:56:54,
   21:56:57 и 21:57:01. В 21:57:04 камера отключилась, стенд получил подписанные
   GET и abort INITIAL_PROMPT_TIMEOUT. После позднего ответа активных аудиосессий
   пакета нет, показано сообщение об истечении времени ожидания, подсказка не появилась.

3. PASS после исправлений. Задержка 4 с. Две подписи start в 22:09:18 и
   22:09:21, подсказка и Done при 09:53, одно подтверждение в 22:09:27,
   Exercise in progress при 09:46. Back и Stop recording, отключение в 22:09:43.
4. PASS после исправлений. Задержка 12 с. Четыре start с 22:10:16 по 22:10:25,
   отключение камеры, GET и abort в 22:10:26. После запоздалого ответа показана
   ошибка ожидания. Активных аудиосессий пакета нет.

После прогона `adb -s $deviceId uninstall io.github.returnaction.fitness.mobile.t010`
вернул Success, pm path пуст, масштаб остался 1.0. Основной пакет, его данные
и ключи не менялись. Видео и звук не сохранялись.

## Передача

Пользователь разрешил commit и push в `53-challenge-drafts-spec`.
Версию поставки определяет коммит с этим отчётом и ссылкой из tasks.md.
Слияние и развёртывание не выполнялись.
