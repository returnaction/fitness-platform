# Video Proof Service

В [T006.1 спецификации 029](../../specs/029-task-camera/tasks.md) подготовлена
[схема из семи таблиц](../../specs/029-task-camera/spec.md#модель-данных-video-proof).
В T006.2 настроен доступ к [14 операциям](../../specs/029-task-camera/spec.md#rest-api-video-proof).
В T006.3 реализована первая прикладная операция [getTaskPreparation](../../contracts/openapi/video-proof-v1.yaml).
В T008.1 реализована [выдача значения для Android](../../specs/029-task-camera/registration-challenge-verification.md).
Остальные 12 маршрутов пока проверяются с тестовыми обработчиками.

## Получение значения для регистрации Android

После PREVIEW клиент вызывает `POST /api/v1/video-proof/devices/registration-challenges`
через Gateway без тела, с Bearer и UUID в `Idempotency-Key`. Сервис возвращает 201
с идентификатором, 32 случайными байтами в Base64URL без дополнения и сроком в UTC.
При таймауте или 503 повторите тот же ключ. До истечения срока повтор даёт 200
с теми же данными. Для погашенного значения действует 409, для истёкшего — 410.
При 429 дождитесь указанного в `Retry-After` числа секунд. Операция не регистрирует
устройство и не создаёт попытку записи.

В [.env.example](.env.example) раздел `VIDEO_PROOF_DEVICE_REGISTRATION_` задаёт срок
действия (5 минут), число новых выдач за скользящий час на аккаунт (10), хранение
после истечения срока (24 часа), период очистки (1 час) и размер партии (100).
Срок действия задавайте с точностью до микросекунды, хранение — от часа.
После удаления строки тот же ключ может создать новую выдачу.
Для существующего окружения выполните шаг 2 из [локального запуска](#локальный-запуск).

## Подготовка задания

`GET /api/v1/video-proof/tasks/{taskId}/preparation` принимает UUID задания из My Tasks.
Один SELECT по игроку и заданию читает попытку и связанную передачу. Приоритет имеет
передача, затем зафиксированная запись, затем активная съёмка.
До сохранённого срока передачи разрешено `RESUME_UPLOAD`, даже если день уже закончился.
На границе срока и позже неподтверждённая загрузка даёт `VERIFYING`. Подтверждённая доставка
даёт `UPLOADED`, запись в SEALED без передачи — `WAIT_FOR_AUTHORIZATION`.
Активная съёмка и окончательные отказы дают 409 по [матрице](../../specs/029-task-camera/plan.md#чтение-для-подготовки).

Если локального решения нет, после закрытия транзакции Video Proof один раз вызывает
[CheckTaskAccess](../../contracts/proto/challenge-task-access-v1.proto). Только ALLOWED
даёт `PREVIEW` с временем и дедлайном Challenge и настроенным лимитом записи.
Технический сбой возвращает 503 `service_unavailable`. Повтор GET заново читает состояние.
Запрос не создаёт попытку, не запускает восстановление и не выдаёт ссылки S3.

### Настройки подготовки

В [.env.example](.env.example) параметры соединения с Challenge и лимит записи
находятся в отдельных разделах. Для [обновления окружения](../../docs/environment-configuration.md)
используйте скрипт из раздела локального запуска.
Лимит записи по умолчанию в шаблоне равен 600 с. Таймаут gRPC в шаблоне равен 3 с,
его дополнительно ограничивает остаток бюджета Gateway. Оба значения должны быть положительными.

Для `VIDEO_PROOF_CHALLENGE_GRPC_HOST` укажите имя из SAN сертификата сервера.
Клиент обращается на порт Challenge 9093. Сервер [Challenge](../challenge-service/README.md#проверка-доступа-к-заданию) проверяет право на CheckTaskAccess. Для запуска нужны
сертификат клиента с URI SAN `spiffe://fitness.local/video-proof-service`,
его закрытый ключ PKCS#8 и доверенный CA сервера в PEM. Пути считаются от рабочего
каталога процесса. При запуске из корня шаблонные пути ведут в `secrets/`.
Для другого рабочего каталога укажите абсолютные пути с прямыми слешами.
Канал загружает файлы при старте. При недоступном Challenge локальные результаты
остаются доступны, предпросмотр новой записи требует работающего Challenge.

## Граница доверия при локальном запуске

Клиент обращается в [Gateway](../gateway-service/README.md#управление-записью).
Gateway проверяет подпись ES256, claims и срок JWT, затем запрашивает CheckSession у Identity.
Только при ACTIVE запрос попадает в Video Proof. Spring Security получает UUID игрока
из `sub` переданного Bearer на время одного запроса. Клиентские заголовки ролей
и идентификаторов игрока полномочий не дают. Video Proof сохраняет X-Request-Id от Gateway.

Gateway отклоняет параметры URL и задаёт
`Cache-Control: no-store` для клиента. Прямой запрос к порту Video Proof обходит
проверки Gateway. В `ServletFiltersConfiguration` регистрируется только `RequestIdFilter`.
Spring Security подключает фильтр аутентификации независимо от адреса и профиля.
В профиле `local` HTTP слушает `127.0.0.1`. Не переопределяйте этот адрес и не публикуйте
порт 8084 через прокси или туннель. По [локальной модели](../../system-design/architecture/access/15-auth-gateway-draft.md)
процессы на компьютере доверенные. Разбор JWT в Video Proof не проверяет подпись,
а loopback не подтверждает, какой процесс вызвал сервис. Вредоносный локальный процесс
может обойти Gateway. Для внешнего запуска нужна отдельная защита межсервисного доступа.

## Локальный запуск

1. [Создайте отдельную базу и роль](../../docs/database-setup.md#video-proof-service) в PostgreSQL 17 вне Docker.
2. Выполните `.\scripts\initialize-local-env.ps1` из корня проекта в PowerShell.
   Скрипт дополнит `.env` и выпустит недостающий клиентский сертификат Video Proof.
   Укажите пароль своей роли в `DATABASE_PASSWORD`.
   Проверьте `DATABASE_URL` и `DATABASE_USERNAME`. При старте Liquibase изменяет указанную базу.
   Не указывайте базы других сервисов. Проверьте также значения переменных процесса, они имеют приоритет.
3. Откройте корневой POM в IntelliJ IDEA и запустите `VideoProofServiceApplication` с профилем `local`.
   При запуске из корня или каталога сервиса профиль читает локальный `.env`. Вариант запуска через PowerShell из корня проекта приведён ниже.

```powershell
.\mvnw.cmd -pl services/video-proof-service -am package -DskipTests
java -jar services/video-proof-service/target/video-proof-service-0.1.1.jar --spring.profiles.active=local
```

Проверьте [health](http://localhost:8084/actuator/health) на порту из `SERVER_PORT`.
Ожидается `UP`. Не открывайте локальный сервис в интернет. В DBeaver проверьте
историю [Liquibase](src/main/resources/db/changelog/db.changelog-master.yaml).

```sql
SELECT id, author, dateexecuted FROM databasechangelog ORDER BY orderexecuted;
```

После первого и повторного запуска в истории должна быть одна запись
`001-create-video-proof`.
Для Hibernate задано `ddl-auto: validate`. Репозиторий использует сущность с первичным
ключом попытки и скалярную проекцию. Полную схему проверяют интеграционные тесты.

## Проверка

```powershell
.\mvnw.cmd -pl services/video-proof-service -am verify
```

Нужен Docker Desktop для временных PostgreSQL 17 Testcontainers.
Профиль test не загружает личный `.env`. Проверки используют синтетические данные.
В [ожидаемых столбцах](src/test/resources/migration/columns.txt) знак `?` означает допустимый NULL.

## Docker

Для T006.3 и T008.1 используйте локальную сборку Maven выше. Текущий Dockerfile копирует
только POM модуля gRPC без `contracts/proto`. Для сборки образа с новым клиентом
потребуется отдельное изменение deployment.
При запуске контейнера передайте переменные из шаблона через окружение.
Адрес PostgreSQL должен быть доступен из контейнера. В Docker Desktop на Windows
для локального хоста используется `host.docker.internal`. Не копируйте секреты в образ.
