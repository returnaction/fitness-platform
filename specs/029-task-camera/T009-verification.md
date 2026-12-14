# 029 · T009 · Предпросмотр задания на Android

## Повторное независимое ревью T009

**Задача.** 029-task-camera, ветка `53-challenge-drafts-spec`. Проверены [5fe6bed](https://github.com/returnaction/fitness-platform/commit/5fe6bedd5ef46d335f1b2bdd43720fe379f451a0),
[9c85180](https://github.com/returnaction/fitness-platform/commit/9c8518058965b5933ce9d632e664fdbc0be9757a) и последнее исправление [eec24a8](https://github.com/returnaction/fitness-platform/commit/eec24a8d0e64f7776cbe5dcf4af06a0b7e2d573c).
Рекомендую принять T009. Блокирующих дефектов предпросмотра не выявлено.

**Изменения.** На момент публикации ревью HEAD `dce7b300263e201a2b36085d96abd141e07d25a0`.
После `eec24a8` код приложения и документы 029 не менялись. Этот коммит дополняет только отчёт.

**Проверки.** В отдельной копии на Windows прошли `flutter test --no-pub -r expanded` (304/304),
`flutter analyze --no-pub` без замечаний и Gradle offline `:app:testDebugUnitTest :app:assembleDebug`
(13/13 JVM-тестов, debug APK собран).

Временные проверки ревью выполнялись отдельно от штатных тестов и в репозиторий не добавлялись.

- Шесть сценариев Flutter с подменой канала проверили оба порядка событий Android и Flutter до и после
  первого кадра, запоздалый сигнал старого экрана после повторного входа и отображение ошибок камеры.
- В шести сценариях Kotlin с имитацией Android и Flutter проверены освобождение ресурсов, поздние
  ответы камеры и различие между паузой и отказом. На `9c85180` пауза до команды открытия приводила
  к `CAMERA_UNAVAILABLE`. На `eec24a8` та же проверка получила `PREVIEW_PAUSED`.

**Ревью.** Fast, независимая проверка основным агентом. При изменении канала полезно закрепить
проверки отправителя в Kotlin вместе с тестами получателя во Flutter. Прогон на Samsung ниже
выполнен разработчиками при масштабе 100%. В ходе ревью телефон не использовался. Визуальная
проверка границ кадра при крупном тексте на устройстве остаётся открытой. Обработка поворота на 180°
отложена по решению владельца. P11 относится к T008.6. T010 не начинали.

## Возврат после Home · 14 декабря 2026

**Задача.** 029 / [T009](tasks.md), ветка `53-challenge-drafts-spec`, исходный SHA
`9c8518058965b5933ce9d632e664fdbc0be9757a`, дерево перед правкой чистое.
Исправление, тесты и отчёт входят в один коммит T009. В ходе работы HEAD перешёл на
`7c114fd`, изменения не затронули apps/mobile и 029. T010 не начинали.

**Изменения.** После [5fe6bed](https://github.com/returnaction/fitness-platform/commit/5fe6bed)
и [9c85180](https://github.com/returnaction/fitness-platform/commit/9c85180) на Samsung дважды
воспроизводилось ложное сообщение о недоступности камеры. Android успевал сообщить
об ошибке раньше события hidden во Flutter. Теперь [TaskPreview.kt](../../apps/mobile/android/app/src/main/kotlin/io/github/returnaction/fitness/mobile/TaskPreview.kt)
при ON_PAUSE освобождает камеру и завершает ожидающий start кодом PREVIEW_PAUSED
либо отправляет paused после первого кадра. [Flutter](../../apps/mobile/lib/features/video_proof/task_preview_screen.dart)
закрывает экран без сообщения. Ошибки камеры по-прежнему видны.

**Проверки.** Windows, Flutter 3.47.2, Gradle 9.3.1, отдельная копия.
Два новых [теста](../../apps/mobile/test/device_registration_test.dart) до исправления упали
при `flutter test --no-pub test/device_registration_test.dart --plain-name "T009 Android pauses" -r expanded`.
После исправления PASS для `flutter test --no-pub --reporter expanded` (304/304),
`flutter analyze --no-pub` (без замечаний) и `gradlew.bat --offline :app:testDebugUnitTest` (13/13).

**Samsung S25 Ultra, Android 16, 100% — PASS.** [Сборка и ADB](#samsung) с отдельным
пакетом .t009, тестовой подготовкой и регистрацией. Масштаб 1.0 до и после, настройки
не менялись. После `adb shell input keyevent HOME` возвращались через
`am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000`
с компонентом тестового пакета. Проверены дерево UI и события dumpsys media.camera.

| Действие | CONNECT → DISCONNECT | Результат |
|---|---|---|
| Home и возврат | 21:33:13 → 21:33:18 | Задание с целью 20, Start task, без ошибки и автозапуска |
| Повторный запуск, Home и возврат | 21:33:39 → 21:33:44 | Тот же результат |
| Ручной запуск и Back | 21:33:53 → 21:33:58 | 1280 × 720, 131 кадр на момент замера, возврат без ошибки |

Удалён только созданный пакет .t009. Основное приложение, данные и ключи не трогали.

**Ревью.** Fast, самопроверка. На устройстве проверена пауза после первого кадра.
Пауза до первого кадра и настоящий отказ камеры проверены в тестах с подменой канала.
Серверы и запись не запускались.

## Исправления по независимому ревью

**Задача.** 029-task-camera / [T009](tasks.md), ветка `53-challenge-drafts-spec`.
Исходная реализация [5fe6bed](https://github.com/returnaction/fitness-platform/commit/5fe6bedd5ef46d335f1b2bdd43720fe379f451a0).
Перед исправлениями HEAD `28c586becc529f903b9981193d7d06435f7f6ba0`, рабочее дерево чистое.
Подтверждённые дефекты компоновки и проверки тайм-аута исправлены. Визуальная проверка
обновлённого предпросмотра на физическом телефоне остаётся открытой. T010 не начинали.

**Изменения.** В [TaskPreviewScreen](../../apps/mobile/lib/features/video_proof/task_preview_screen.dart)
панель с целью, подсказкой и кнопкой занимает до трети доступного места сбоку в широком окне
или снизу в узком. Прокручивается только панель. При изменении размера сохраняется тот же AndroidView.
В [TaskPreview.kt](../../apps/mobile/android/app/src/main/kotlin/io/github/returnaction/fitness/mobile/TaskPreview.kt)
масштаб ограничен обеими сторонами окна. Кадр 1280 × 720 вписывается с сохранением пропорций,
свободная область остаётся чёрной. Предел ожидания первого кадра остался равен 10 с.

**Проверки.** Windows, отдельная копия, локальный кеш зависимостей.

- Из `apps/mobile` прошли `flutter test --no-pub test/device_registration_test.dart --plain-name T009 -r expanded`
  (8/8), `flutter test --no-pub -r expanded` (302/302) и `flutter analyze --no-pub` без замечаний.
- Из `apps/mobile/android` Gradle 9.3.1 `--offline :app:testDebugUnitTest :app:assembleDebug`
  с локальным адресом API. 13/13 JVM-тестов, debug APK собран с обычной точкой входа.
  Сохранились предупреждения о совместимости инструментов Android SDK и Gradle.
- В дополнительном прогоне с Roboto и подменой AndroidView прошли 8 сочетаний окна и масштаба
  текста. Таблица показывает размер области Flutter в логических пикселях. Само изображение
  с телефона здесь не измерялось.

| Окно | Текст | До | После |
|---|---:|---:|---:|
| 640 × 320 | 100% | 640 × 108 | 426,7 × 224 |
| 440 × 240 | 130% | 440 × 15 | 293,3 × 144 |
| 800 × 220 | 200% | 800 × 0, выход за границу на 36 | 533,3 × 124 |
| 360 × 800 | 100% | 360 × 588 | 360 × 524 |

**Ревью.** Fast, основной агент самостоятельно перепроверил исходный diff и исправления.

1. В исходной компоновке текст и кнопка могли занять всю высоту, а масштабирование обрезало кадр.
   Новый [тест окна](../../apps/mobile/test/device_registration_test.dart) упал на старой реализации.
   После исправления проверены доступность кнопки при прокрутке, один запуск и одно освобождение
   при выходе. [TaskPreviewTest](../../apps/mobile/android/app/src/test/kotlin/io/github/returnaction/fitness/mobile/TaskPreviewTest.kt)
   проверяет масштаб в высоком и низком окне для обеих ориентаций. В отдельной копии вернул
   прежний расчёт через `maxOf` вместо `minOf`. Оба новых JVM-теста обнаружили обрезку.
2. Раньше все шесть тестов T009 проходили с ожиданием в 60 с. Теперь в 9 999 мс экран ещё открыт,
   в 10 000 мс начинается выход. Проверены поздний кадр и успешный ручной повтор без новой регистрации.
   В отдельных копиях намеренная замена предела на 1 с и 60 с привела к падению нового теста в обоих случаях.
3. По решению владельца обработку поворота на 180° пока не добавляли. При таком развороте без изменения
   размера ориентация может остаться прежней. Разделение причин ошибок в `withCamera` осталось рекомендацией
   по диагностике. Конкретный сбой в этом участке не воспроизведён.
4. ADB не обнаружил подключённых устройств. Повторно на Samsung проверить границы живого кадра,
   доступность управления при крупном тексте, Back, Home и повторный вход. Серверы не запускались.
   Исходный прогон ниже проводился с тестовой сессией, подготовкой и регистрацией.
   Второй телефон для T009 не нужен. P11 относится к T008.6.

## Исходная реализация и проверки до независимого ревью

**Задача.** [T009](tasks.md) выполнена в ветке `53-challenge-drafts-spec` от
`b8674d4ac48bfff942439d6833fa8928dabe37d4`. Исходное дерево чистое.
Исправления T008.6 приняты, P11 отложен до второго телефона. T006, T008 и T013 открыты.

**Изменения.** [MyTaskScreen](../../apps/mobile/lib/features/challenges/my_task_screen.dart)
после PREVIEW, разрешений и регистрации повторно сверяет сессию и выбранное задание.
[Экран Flutter](../../apps/mobile/lib/features/video_proof/task_preview_screen.dart)
передаёт maxDurationSeconds из GET через AndroidView. [Kotlin](../../apps/mobile/android/app/src/main/kotlin/io/github/returnaction/fitness/mobile/TaskPreview.kt)
проверяет устройство и открывает Camera2. Первый кадр завершает ожидание.
Кнопка записи отключена. Нет таймера записи, вызовов создания или отмены попытки.
Контракты, БД и серверы не менялись.

**Проверки.** 14 декабря 2026, Windows, Flutter 3.47.2, Dart 3.13.2, Temurin 25.0.5,
Gradle 9.3.1, Android SDK 37. Отдельная копия apps/mobile, зависимости из локального кеша.
`flutter analyze --no-pub` без замечаний, `flutter test --no-pub --reporter expanded`
300/300, из android `.\gradlew.bat --offline :app:testDebugUnitTest` 11/11.
`flutter build apk --debug --no-pub` с обычным applicationId и lib/main.dart прошла.
Есть предупреждения Gradle о доступе к native API и поддержке SDK 37.
На телефон ставился только [тестовый вариант](#samsung).

**Ревью.** Critical. architect отделил предпросмотр от T010.
Два flutter_developer реализовали Kotlin и Flutter с тестами. Главный агент подготовил
стенд, выполнил проверки и интеграцию. code_reviewer выявил риск вечного ожидания
при отсутствии первого кадра. Добавлен локальный предел 10 с с выходом и освобождением
вида. Проверены запоздалый ответ в widget-тесте, весь набор Flutter и повторная съёмка
в режиме предпросмотра на Samsung. test_engineer предложил дополнить проверку места
файлом-маркером и журналом камеры, результат ниже. security_reviewer замечаний
по безопасности не нашёл. IDEA использовалась для поиска каналов, при таймауте
анализа вызовов связи сверяли по исходникам. Общее время не измеряли.

## Критерии и доказательства

Команды и версии для [Flutter](../../apps/mobile/test/device_registration_test.dart)
и [JUnit](../../apps/mobile/android/app/src/test/kotlin/io/github/returnaction/fitness/mobile/CapturePreflightTest.kt)
приведены выше. Для Samsung команды и наблюдения приведены ниже.

| Критерий | Итог | Доказательство и граница проверки |
| --- | --- | --- |
| Задание, цель, срок и длительность | PASS | Flutter, T009 opens the selected duel twice. Два GET с тем же taskId, 300 с дважды, одна регистрация. Удалённое задание после регистрации не открывается. [Samsung](#samsung), данные из fixture |
| Разрешения и обязательный микрофон | PASS | Flutter, permission denial. JUnit, requiresMicrophoneAndSafeTemperatureEvenOnPower. [Samsung](#samsung), отказ и повтор. Проверяются разрешение, наличие микрофона и mute. Фактический поток звука проверяется при записи в T010 |
| Заряд, питание и температура | PASS | JUnit, acceptsThresholdOrExternalPower и проверка перегрева. 9% блокирует, 10% достаточно, питание разрешает 9%, изменённый порог 20%. Android читает EXTRA_PLUGGED и min_battery_percent из capture.xml. С API 29 выбран SEVERE по [анализу](camera-analysis.md). Телефон не перегревали, состояние батареи не подменяли |
| Место перед второй записью и пересчёт по настройкам | PASS | JUnit, secondRecording и changedCaptureSettings. 250 000 000 байт достаточно, на байт меньше блокирует. Изменены по отдельности длительность и оба битрейта. [Расчёт](../../apps/mobile/android/app/src/main/kotlin/io/github/returnaction/fitness/mobile/CapturePreflight.kt) округляет объём вверх и добавляет 92 800 000 байт. Для других профилей этот фиксированный запас ещё требует измерений |
| Отказ до открытия и сохранение файлов | PASS | [Samsung](#samsung), фактический StatFs, нет нового CONNECT, SHA-256 маркера сохранён. Предыдущую передачу моделирует файл |
| Фронтальная 720p, выход, повтор и фон | PASS | [Samsung](#samsung), Flutter, storage failure, background, missing first frame. Тест проверяет список запросов без start и abort. Отсутствие первого кадра имитировали в Flutter. Ориентацию визуально не оценивали |
| Создание AUTHORIZED, реальный ответ операции 4 и закрытие с INSUFFICIENT_STORAGE | N/A | [T010](tasks.md). В T009 проверен повторный расчёт с подставленными настройками. При подключении операции 4 повторить проверку по её ответу перед запуском и закрыть AUTHORIZED при отказе |

## Samsung

Samsung Galaxy S25 Ultra SM-S938B, Android 16, ADB 1.0.41 (37.0.1).
В копии только для стенда заменили applicationId на `io.github.returnaction.fitness.mobile.t009`.
[Точка входа](../../apps/mobile/tool/task_preview_smoke.dart) подставляет тестовую
сессию, ответ подготовки и готовую регистрацию. Реальные Gateway, Challenge, Video Proof,
Keystore и P12–P14 регистрации не прогоняли. На телефоне использованы настоящие
экраны списка, задания, разрешений и предпросмотра. Кадры и звук не сохранялись.

```powershell
flutter pub get --offline
$fixture = [Convert]::ToBase64String([IO.File]::ReadAllBytes("$PWD/test/fixtures/my_tasks_boris.json"))
flutter build apk --debug --no-pub -t tool/task_preview_smoke.dart "--dart-define=TASKS=$fixture"
# Для отказа повторить сборку с --dart-define=DURATION=10000000
$pkg = 'io.github.returnaction.fitness.mobile.t009'
adb -s $deviceId install -r build/app/outputs/flutter-apk/app-debug.apk
adb -s $deviceId shell am start -W -n "$pkg/io.github.returnaction.fitness.mobile.MainActivity"
adb -s $deviceId exec-out uiautomator dump /dev/tty
adb -s $deviceId shell dumpsys media.camera | Select-String 't009|Dims: 1280 x 720|Frames produced'
adb -s $deviceId shell run-as $pkg sha256sum files/pending-t009
```

1. В списке Evening group 10 reps, Duel with Anna 20 reps. В дуэли Day 2, срок
   Sat, Dec 12 · 19:05 по тестовому времени. CAMERA выдано через pm grant.
   Отказ RECORD_AUDIO в системном диалоге оставил экран задания с Open settings.
   В настройках выдано RECORD_AUDIO через pm grant. После возврата нажали Start task.
2. Push-ups · 20 reps, Start recording enabled=false. Камера 1, 1280 × 720.
   CONNECT 20:59:12, 130 кадров до Back, DISCONNECT 20:59:18.
   Повторный CONNECT 20:59:38, Home, DISCONNECT 20:59:43.
3. Через run-as записали строку previous-transfer с переводом строки в files/pending-t009.
   Установили поверх тестовый APK с 10 000 000 с. Free up storage and try again.
   Нового CONNECT нет. До и после SHA-256 равен
   `769bd7111021b5675e8065030f88a9bd18da1569e80c46e9be8911dd280e97ca`.
4. После изменения ожидания кадра повторили обычный профиль. CONNECT 21:01:49,
   129 кадров до Back, DISCONNECT 21:01:54. Удалён только созданный для прогона
   пакет .t009. Основное приложение, его данные и ключи не менялись.

## Передача

Во время работы ветка обновилась до `1ce9ae51b7df4643db85f2afbda638bc4ec73949`.
От исходного SHA до этой ревизии нет изменений apps/mobile, AGENTS.md и 029.
Хеши изменённых исходников и тестов совпали с проверенной копией.

Разрешены commit и push в текущую рабочую ветку. Отчёт и ссылка из точного пункта
входят в коммит T009. Его SHA и проверка публикации передаются отдельно.
Деплоя, merge и миграций не было. Следующие задачи не начаты.
