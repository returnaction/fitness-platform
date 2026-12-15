# Fitness App Mobile

Android Flutter client for the fitness platform. It calls the backend through Gateway Service.

## Challenges

Open **Challenges → Find** to browse challenges accepting players. **My challenges**
shows current public challenges you created or joined. A full duel stays in your
list. If you are eliminated while a challenge is running, its row and detail
screen show **You were eliminated**. Finished challenges disappear from the list
on refresh.

Open challenges show when they will start. A running challenge shows **In
progress**. Its detail screen uses the first day's opening time for the actual
start and displays each day's deadline in local time when available.

If too few players joined, the cancelled challenge stays in **My challenges**.
The list and detail screen show whether your stake is being returned or has
already been returned. The detail screen also shows how many players joined
and how many were needed.

Each list has its own **Load more** button while another page is available.
Opening a row shows the program and participants. See the [My challenges
specification](../../specs/026-my-challenges/spec.md) and [Android acceptance
results](../../specs/026-my-challenges/tasks.md#приёмка-10-декабря-2026).

## Backend prerequisites

Run commands below from the repository root unless stated otherwise.
Prepare PostgreSQL outside Docker using
[database setup](../../docs/database-setup.md),
[JWT keys](../../docs/local-jwt-keys.md), and the
[Gateway setup](../../services/gateway-service/README.md). Registration needs
Accounts and Coins as well as Identity. Gateway needs the configured Identity
JWKS and mTLS CheckSession endpoint.

Each service needs its ignored `services/<service>/.env` and the certificates
referenced by it. A new Git worktree does not inherit ignored files: copy the
approved local configuration and referenced secrets from the existing checkout,
preserving relative paths. Do not overwrite existing configuration or commit
secrets. Switching branches inside the same checkout normally keeps these files.

For challenge discovery, creation and participation, start Challenge and
Exercise Catalog alongside Accounts, Coins, Identity and Gateway. Follow the
[local setup guide](../../LOCAL-SETUP.md) for the build and startup commands.
Service startup can apply Liquibase migrations to the configured databases.
Use the agreed local test databases. The app uses the Gateway API port (8088
by default). Check Gateway health locally at `http://127.0.0.1:8088/actuator/health`.

## Local Android Emulator

Run Flutter commands from `apps/mobile`. Start an Android virtual device in
Android Studio Device Manager and wait for its unlocked home screen.
Use `flutter devices` to select its ID when several devices are connected.

Start Gateway and its documented Java-service dependencies on the host computer.
The Gateway API template address is `http://127.0.0.1:8088`. Android Emulator
reaches it as `http://10.0.2.2:8088`, which is the default API URL. The mobile
app never calls Identity directly and has no fallback address.

```powershell
C:\development\flutter\bin\flutter.bat run
```

Use another environment address only through a build-time setting:

```powershell
C:\development\flutter\bin\flutter.bat run --dart-define=API_BASE_URL=http://10.0.2.2:8088
```

## Physical phone over USB

Ask the owner to connect and unlock the phone and approve USB debugging before
device tests. The device must appear as `device`, not `unauthorized` or `offline`.
For one USB phone, follow the [Windows startup guide](../../LOCAL-SETUP.md#samsung-и-flutter).
Keep Wi-Fi or mobile data connected for WorkManager. The two USB ports reach
Gateway and the [local MinIO upload endpoint](../../local/minio/README.md#первый-запуск).
Keep both bound to host loopback.

If several devices are connected, select the phone explicitly. Run the following
from `apps/mobile` after each USB connection. Add only missing port mappings.
Check any conflict before changing an existing mapping.

```powershell
$adb = "$env:USERPROFILE\AppData\Local\Android\Sdk\platform-tools\adb.exe"
& $adb devices -l
$deviceId = '<device ID from the previous command>'
& $adb -s $deviceId reverse --list
& $adb -s $deviceId reverse --no-rebind tcp:8088 tcp:8088
& $adb -s $deviceId reverse --no-rebind tcp:19001 tcp:19001
flutter run -d $deviceId --dart-define=API_BASE_URL=http://127.0.0.1:8088
```

### Install the USB build

The API URL is set at build time. An emulator build uses `10.0.2.2`.
For a phone, use the [USB port mappings](../../LOCAL-SETUP.md#samsung-и-flutter)
and the debug APK from [camera setup](../../services/video-proof-service/README.md#настройка-камеры-для-local).
If the current USB build is already installed, open it directly.

To install or update that APK with app data intact, run the following in
`apps/mobile` for one USB phone. For multiple devices, replace `-d` with
`-s $deviceId`. Stop on build or installation failure. Preserve the app and its keys.

```powershell
$adb = "$env:USERPROFILE\AppData\Local\Android\Sdk\platform-tools\adb.exe"
& $adb -d install -r build/app/outputs/flutter-apk/app-debug.apk
```

## Failure behavior

Refresh runs once when restoring a stored session. Only confirmed
`503 identity_unavailable` keeps the pair and offers `Try again` or local logout.
Network errors, 502/504 and invalid refresh responses clear the pair and require
sign-in; the old one-use refresh token is not retried. Stopping Identity's HTTP
upstream normally gives Gateway 502, so it does not verify the 503 UI scenario.

Explicit logout clears local tokens even if the remote request fails. A secure
storage deletion failure shows a separate local-cleanup action and does not
claim successful logout. Registration retries keep the same idempotency key
while the submitted email and password remain unchanged in the open form.

HTTP is intentionally enabled for the first internal Android version. It must
only be used in a trusted network because it does not protect credentials or
tokens.

## Checks

Run the normal checks from `apps/mobile`:

```powershell
C:\development\flutter\bin\flutter.bat analyze
C:\development\flutter\bin\flutter.bat test
C:\development\flutter\bin\flutter.bat build apk --debug
```

The original 48 auth automated tests covered HTTP contracts with a substituted transport,
repository races, session failure policy, storage failures and UI transitions.
They do not prove real-device failure injection. See
[Spec 008 verification](../../specs/008-mobile-flutter-auth/verification.md) for
actual results and verification limits. Pixel_7 passed the five auth operations,
revoked-session rejection and local logout while Identity was stopped. The
phone also passed injected 503 and lost-refresh-response scenarios. A successful
APK install alone is not an application smoke-test pass. Build and emulator
startup should run sequentially on a memory-constrained host.

## JSON API

Имена полей запросов и ответов — camelCase: accessToken, refreshToken,
expiresIn, refreshExpiresIn, tokenType, requestId. Сервер и мобильный клиент
обновляются совместно. Заголовки и коды ошибок сохраняются.
Ранее сохранённые в secure storage пары access_token/refresh_token читаются
только локальным адаптером совместимости; новые записи используют camelCase.

## Own profile (Spec 015)

Implemented: Profile navigation, GET/PUT `/api/v1/accounts/me` through Gateway,
editing all profile fields, local encrypted cache, pull-to-refresh, version
conflicts and uncertain-save recovery. Android waits for disk acknowledgement
before sending PUT; an interrupted save is checked with GET after restart.

The latest recorded verification passed 119 Flutter tests, analyze and the debug
APK build, followed by physical SM-S938B / Android 16 scenarios. See
[Spec 015 verification](../../specs/015-mobile-profile/verification.md) for actual
results, injected failures and limitations. Automatic formatting is disabled
per AGENTS.md. The Gateway now serves local health checks on its API port.
Use USB reverse forwarding only with a trusted development device, since forwarded requests appear local.

Spec 015 was closed on 2026-11-14 at the user's request. Known issue outside its
closing scope: registration can display an error despite creating the account;
Gateway's 3-second deadline conflicts with Identity's longer preparation/wait.
This has not been fixed; the user will track it separately. Profile completion
does not claim successful registration verification.

## Home wallet (Spec 019)

After sign-in, Home is the active first tab. Its AppBar reads the current wallet
through Gateway endpoint `GET /api/v1/coins/me` and shows available and locked
virtual coins separately. Home uses a Riverpod `FutureProvider`, as did the
legacy client: it starts one request when observed and pull-to-refresh or the
reload icon invalidates it for a fresh request. Live updates, daily reward and
wallet operations are not part of this screen.

## Saved sign-in accounts (Spec 019)

After a successful registration or sign-in, the app stores the entered email
and password in Android secure storage. The Sign in form lists up to five saved
accounts; choosing one fills both fields, and the user can remove an individual
entry. Logout clears the active session but deliberately keeps this local list.
