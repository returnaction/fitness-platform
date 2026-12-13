# Video Proof Service

В [T006.1 спецификации 029](../../specs/029-task-camera/tasks.md) подготовлена
[схема из семи таблиц](../../specs/029-task-camera/spec.md#модель-данных-video-proof).
В T006.2 настроен доступ к [14 операциям](../../specs/029-task-camera/spec.md#rest-api-video-proof).
Прикладные контроллеры есть только в тестах. Рабочий сервис пока публикует только Actuator.

## Граница доверия при локальном запуске

Клиент обращается в [Gateway](../gateway-service/README.md#управление-записью).
Gateway проверяет подпись ES256, claims и срок JWT, затем запрашивает CheckSession у Identity.
Только при ACTIVE запрос попадает в Video Proof. Spring Security получает UUID игрока
из `sub` переданного Bearer на время одного запроса. Клиентские заголовки ролей
и идентификаторов игрока полномочий не дают. Video Proof сохраняет X-Request-Id от Gateway.

Gateway ограничивает размер тела запроса, отклоняет параметры URL и задаёт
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
2. Если в каталоге сервиса ещё нет `.env`, скопируйте [.env.example](.env.example).
   Если файл уже есть, добавьте только недостающие переменные. Укажите пароль своей роли в `DATABASE_PASSWORD`.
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
Для Hibernate задано `ddl-auto: validate`. Сущностей пока нет, физическая
схема проверяется интеграционными тестами.

## Проверка

```powershell
.\mvnw.cmd -pl services/video-proof-service -am verify
```

Нужен Docker Desktop для временных PostgreSQL 17 Testcontainers.
Профиль test не загружает личный `.env`. Проверки используют синтетические данные.
В [ожидаемых столбцах](src/test/resources/migration/columns.txt) знак `?` означает допустимый NULL.

## Docker

Сборка образа из корня проекта выполняется командой
`docker build -f services/video-proof-service/Dockerfile -t fitness-template-video-proof:local .`.
При запуске контейнера передайте переменные из шаблона через окружение.
Адрес PostgreSQL должен быть доступен из контейнера. В Docker Desktop на Windows
для локального хоста используется `host.docker.internal`. Не копируйте секреты в образ.
