"""T008.1 и T008.3 (Python cryptography). Запуск из корня после сборки JAR. Стенд создаёт одноразовую PostgreSQL и сертификаты."""

import os
import runpy
import uuid
from zipfile import ZipFile

import device_registration
from concurrent.futures import ThreadPoolExecutor
from threading import Barrier
from types import SimpleNamespace

fixture = runpy.run_path("scripts/verify-daily-reward-e2e.py")
DATABASE = "test_video_proof"
PATH = "/api/v1/video-proof/devices/registration-challenges"


def start_services(container, directory, ports, environment, gateway_env):
    fixture["run"]("docker", "exec", container, "createdb", "-U", "postgres", DATABASE)
    env = environment(DATABASE)
    authority = device_registration.authority(directory)
    # Не загружаем application-local.yaml с импортом пользовательских .env.
    settings = directory / "stand.yaml"
    with ZipFile(fixture["service_jar"]("video-proof-service")) as jar:
        settings.write_bytes(jar.read("BOOT-INF/classes/application.yaml"))
    env.update(
        SPRING_CONFIG_LOCATION=settings.as_uri(),
        SPRING_PROFILES_ACTIVE="local",
        SERVER_ADDRESS="127.0.0.1",
        SPRING_JPA_SHOW_SQL="true",
        RABBITMQ_HOST="127.0.0.1",
        RABBITMQ_PORT="1",
        RABBITMQ_USERNAME="video-proof",
        RABBITMQ_PASSWORD="test_only_password",
        VIDEO_PROOF_MAX_DURATION_SECONDS="600",
        VIDEO_PROOF_FINISH_GRACE_PERIOD_SECONDS="30",
        VIDEO_PROOF_FRAGMENT_DURATION_SECONDS="10",
        VIDEO_PROOF_MAX_COMMITMENT_AGE_SECONDS="10",
        VIDEO_PROOF_MAX_INIT_SIZE_BYTES="1000000",
        VIDEO_PROOF_MAX_MEDIA_PART_SIZE_BYTES="10000000",
        VIDEO_PROOF_CAMERA_START_TIMEOUT_SECONDS="30",
        VIDEO_PROOF_INITIAL_PROMPT_TIMEOUT_SECONDS="10",
        VIDEO_PROOF_COUNTDOWN_SECONDS="3",
        VIDEO_PROOF_NETWORK_TIMEOUT_SECONDS="30",
        VIDEO_PROOF_WARNING_BEFORE_END_SECONDS="60",
        VIDEO_PROOF_VIDEO_WIDTH="1280",
        VIDEO_PROOF_VIDEO_HEIGHT="720",
        VIDEO_PROOF_VIDEO_BITRATE="2000000",
        VIDEO_PROOF_AUDIO_BITRATE="96000",
        VIDEO_PROOF_FRAME_RATE="30",
        VIDEO_PROOF_CAPTURE_CLEANUP_INTERVAL="15s",
        VIDEO_PROOF_CAPTURE_CLEANUP_BATCH_SIZE="100",
        VIDEO_PROOF_GRPC_ADDRESS="127.0.0.1",
        VIDEO_PROOF_GRPC_CERTIFICATE=str(directory / "server.crt"),
        VIDEO_PROOF_GRPC_PRIVATE_KEY=str(directory / "server.key"),
        VIDEO_PROOF_GRPC_TRUST_CERTIFICATE=str(directory / "ca.crt"),
        VIDEO_PROOF_CHALLENGE_GRPC_HOST="localhost",
        VIDEO_PROOF_CHALLENGE_GRPC_PORT="1",
        VIDEO_PROOF_CHALLENGE_GRPC_CERTIFICATE=str(directory / "client.crt"),
        VIDEO_PROOF_CHALLENGE_GRPC_PRIVATE_KEY=str(directory / "client.key"),
        VIDEO_PROOF_CHALLENGE_GRPC_TRUST_CERTIFICATE=str(directory / "ca.crt"),
        VIDEO_PROOF_CHALLENGE_GRPC_DEADLINE_SECONDS="3",
        VIDEO_PROOF_MODERATION_GRPC_HOST="localhost",
        VIDEO_PROOF_MODERATION_GRPC_PORT="1",
        VIDEO_PROOF_MODERATION_GRPC_CERTIFICATE=str(directory / "client.crt"),
        VIDEO_PROOF_MODERATION_GRPC_PRIVATE_KEY=str(directory / "client.key"),
        VIDEO_PROOF_MODERATION_GRPC_TRUST_CERTIFICATE=str(directory / "ca.crt"),
        VIDEO_PROOF_MODERATION_GRPC_DEADLINE_SECONDS="5",
        VIDEO_PROOF_AUTHORIZATION_RECOVERY_FIXED_DELAY="15s",
        VIDEO_PROOF_AUTHORIZATION_RECOVERY_BATCH_SIZE="20",
        VIDEO_PROOF_REVIEW_DELIVERY_FIXED_DELAY="1h",
        VIDEO_PROOF_REVIEW_DELIVERY_BATCH_SIZE="20",
        VIDEO_PROOF_MAX_PARTS_PER_REQUEST="5",
        VIDEO_PROOF_UPLOAD_DEADLINE_DELAY="30s",
        VIDEO_PROOF_UPLOAD_DEADLINE_BATCH_SIZE="100",
        VIDEO_PROOF_UPLOAD_VERIFICATION_DELAY="30s",
        VIDEO_PROOF_UPLOAD_VERIFICATION_BATCH_SIZE="2",
        VIDEO_PROOF_UPLOAD_MAX_RETRY_DELAY="15m",
        VIDEO_PROOF_S3_ENDPOINT="http://127.0.0.1:19000",
        VIDEO_PROOF_S3_CLOCK_ERROR_MILLIS="100",
        VIDEO_PROOF_S3_TIMEOUT_MILLIS="3000",
        VIDEO_PROOF_S3_PRESIGN_ENDPOINT="http://127.0.0.1:19001",
        VIDEO_PROOF_S3_REGION="us-east-1",
        VIDEO_PROOF_S3_BUCKET="fitness-video",
        VIDEO_PROOF_S3_PATH_STYLE="true",
        VIDEO_PROOF_S3_PRESIGN_TTL_SECONDS="300",
        VIDEO_PROOF_S3_ACCESS_KEY_FILE="",
        VIDEO_PROOF_S3_SECRET_KEY_FILE="",
        VIDEO_PROOF_PROCESSING_WORK_DIR=str(directory / "processing"),
        # measured() считает SQL всех потоков JVM. После стартового прохода не мешаем замеру регистрации.
        VIDEO_PROOF_PROCESSING_DISPATCH_DELAY="1h",
        VIDEO_PROOF_PROCESSING_RECOVERY_DELAY="1h",
        VIDEO_PROOF_PROCESSING_JOB_TIMEOUT="15m",
        VIDEO_PROOF_PROCESSING_ACCESS_KEY_FILE="test-only/processing-access",
        VIDEO_PROOF_PROCESSING_SECRET_KEY_FILE="test-only/processing-secret",
        VIDEO_PROOF_DEVICE_REGISTRATION_CHALLENGE_TTL="5m",
        VIDEO_PROOF_DEVICE_REGISTRATION_MAX_REQUESTS_PER_HOUR="10",
        VIDEO_PROOF_DEVICE_REGISTRATION_MAX_REGISTRATIONS_PER_MINUTE="5",
        VIDEO_PROOF_DEVICE_REGISTRATION_RETENTION="24h",
        VIDEO_PROOF_DEVICE_REGISTRATION_CLEANUP_INTERVAL="1h",
        VIDEO_PROOF_DEVICE_REGISTRATION_CLEANUP_BATCH_SIZE="100",
        VIDEO_PROOF_ATTESTATION_MODE="LOCAL",
        VIDEO_PROOF_ATTESTATION_ISOLATED="true",
        VIDEO_PROOF_ATTESTATION_PACKAGE_NAME="io.github.returnaction.fitness.mobile",
        VIDEO_PROOF_ATTESTATION_RELEASE_SIGNERS="ab" * 32,
        VIDEO_PROOF_ATTESTATION_DEBUG_SIGNERS="",
        VIDEO_PROOF_ATTESTATION_LOCAL_ROOT=str(directory / "android.pem"),
        VIDEO_PROOF_ATTESTATION_REVOCATION_ENABLED="false",
        VIDEO_PROOF_ATTESTATION_TIMEOUT="3s",
    )
    urls = []
    # У каждой JVM свой журнал. SQL считаем на экземпляре, к которому обращается Gateway.
    for number in range(2):
        instance = directory / f"video-{number}"
        instance.mkdir()
        port = fixture["free_port"]()
        env["SERVER_PORT"] = str(port)
        env["VIDEO_PROOF_GRPC_PORT"] = str(fixture["free_port"]())
        process = fixture["start"]("video-proof-service", env, instance)
        fixture["await_health"](port, process, instance / "video-proof-service.log")
        urls.append(f"http://127.0.0.1:{port}")
    gateway_env["VIDEO_PROOF_HTTP_BASE_URL"] = urls[0]
    return urls, directory, authority


def verify(gateway, container, stack):
    urls, directory, authority = stack
    log = directory / "video-0/video-proof-service.log"
    player = fixture["register"](gateway, f"registration-{uuid.uuid4()}@example.com")
    token = player["session"]["accessToken"]
    user = uuid.UUID(player["user"]["id"])

    def sql(statement):
        return fixture["sql"](container, DATABASE, statement)

    def issue(url, key):
        return fixture["request_json"](url + PATH, "POST", token=token, idempotency_key=str(key))

    def measured(key, status, expected_sql):
        before = log.read_bytes().count(b"Hibernate:")
        actual, headers, body = issue(gateway, key)
        assert actual == status, (actual, status)
        assert {k.lower(): v for k, v in headers.items()}["cache-control"] == "no-store"
        count = log.read_bytes().count(b"Hibernate:") - before
        assert count == expected_sql, (status, count)
        print(f"HTTP {status}, SQL {count}")
        return headers, body

    def race(keys, expected):
        ready = Barrier(2)

        def send(url, key):
            ready.wait(timeout=10)
            return issue(url, key)

        with ThreadPoolExecutor(2) as pool:
            results = list(pool.map(send, urls, keys))
        statuses = sorted(result[0] for result in results)
        assert statuses == expected, statuses
        print("Two JVMs:", statuses)
        return results

    def assert_throttled(headers, error):
        assert error["error"]["code"] == "registration_rate_limit_exceeded"
        assert 1 <= int({k.lower(): v for k, v in headers.items()}["retry-after"]) <= 3600

    key = uuid.uuid4()
    _, first = measured(key, 201, 3)
    assert set(first) == {"registrationChallengeId", "challenge", "expiresAt"}
    assert measured(key, 200, 2)[1] == first
    assert sql(f"select count(*) from device_registration_challenges where user_id='{user}' "
               f"and idempotency_key='{key}' and expires_at-created_at=interval '5 min'") == "1"
    assert fixture["request_json"](gateway + PATH + "?userId=1", "POST", token=token,
                                   idempotency_key=str(uuid.uuid4()))[0] == 400
    same = uuid.uuid4()
    a, b = race([same, same], [200, 201])
    assert a[2] == b[2]
    assert sql("select count(*) from device_registration_challenges") == "2"
    for _ in range(7):
        assert issue(gateway, uuid.uuid4())[0] == 201
    results = race([uuid.uuid4(), uuid.uuid4()], [201, 429])
    _, headers, error = next(result for result in results if result[0] == 429)
    assert_throttled(headers, error)
    assert_throttled(*measured(uuid.uuid4(), 429, 2))
    assert measured(key, 200, 2)[1] == first
    assert sql("select count(*) from device_registration_challenges") == "10"
    for table in ("trusted_capture_devices", "video_capture_attempts", "capture_prompts",
                  "capture_commitments", "video_submissions", "video_parts"):
        assert sql(f"select count(*) from {table}") == "0"

    # Подготовка истёкшего и затем погашенного значения только в одноразовой БД.
    sql(f"update device_registration_challenges set created_at=now()-interval '6 min', "
        f"expires_at=now()-interval '1 min' where idempotency_key='{key}'")
    assert measured(key, 410, 2)[1]["error"]["code"] == "registration_challenge_expired"
    device = uuid.uuid4()
    sql(f"insert into trusted_capture_devices values ('{device}', '{user}', 'pk', 'fp', "
        f"'ACTIVE', 'LOCAL', now()-interval '5 min', null); "
        f"update device_registration_challenges set consumed_at=now()-interval '5 min', "
        f"device_id='{device}' where idempotency_key='{key}'")
    assert measured(key, 409, 2)[1]["error"]["code"] == "registration_challenge_consumed"
    device_registration.verify(fixture, gateway, urls, sql, authority, directory)
    for path in directory.rglob("*.log"):
        content = path.read_text(encoding="utf-8", errors="replace")
        for secret in (token, str(key), first["challenge"], first["registrationChallengeId"]):
            assert secret not in content, path.name
    print("PASS T008.1 Gateway / Identity / Video Proof / PostgreSQL")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run without -O")
    # Сервисы стенда должны использовать только настройки его одноразовых БД.
    for name in list(os.environ):
        if name.upper().startswith("SPRING_") or name.upper() in {
            "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS"
        }:
            del os.environ[name]
    fixture["main"](SimpleNamespace(start_services=start_services, verify=verify))
