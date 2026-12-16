"""032 T003 и T005. Три JAR и три изолированные БД. Синтетические события без медиафайлов."""
import base64
import hmac
import json
import os
import ssl
import threading
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, HTTPServer
from urllib.parse import parse_qs, urlsplit
import runpy
import subprocess
import tempfile
import time
import uuid
from pathlib import Path
from zipfile import ZipFile

fixture = runpy.run_path("scripts/verify-daily-reward-e2e.py")
run = fixture["run"]
root = fixture["ROOT"]


def start_service(name, database_port, password, ports, directory, **overrides):
    service = name + "-service"
    settings = directory / (service + ".yaml")
    with ZipFile(fixture["service_jar"](service)) as jar:
        settings.write_bytes(jar.read("BOOT-INF/classes/application.yaml"))
    # Не наследуем переопределения Spring, Liquibase и параметров JVM от рабочей станции.
    system_keys = {"PATH", "JAVA_HOME", "SYSTEMROOT", "WINDIR", "TEMP", "TMP", "TMPDIR", "LANG", "LC_ALL"}
    env = {key: value for key, value in os.environ.items() if key.upper() in system_keys}
    properties = root / "services" / service / "src/test/resources/test-environment.properties"
    env.update(line.split("=", 1) for line in properties.read_text(encoding="utf-8").splitlines()
               if line and not line.startswith("#"))
    port = ports[name + "-http"]
    database = name.replace("-", "_")
    env.update(SPRING_CONFIG_LOCATION=settings.as_uri(), SPRING_PROFILES_ACTIVE="local",
               SERVER_PORT=str(port), SERVER_ADDRESS="127.0.0.1",
               DATABASE_URL=f"jdbc:postgresql://127.0.0.1:{database_port}/{database}",
               DATABASE_USERNAME="postgres", DATABASE_PASSWORD=password)

    def tls(prefix, key):
        env[prefix + "_CERTIFICATE"] = str(directory / (key + ".crt"))
        env[prefix + "_PRIVATE_KEY"] = str(directory / (key + ".key"))
        env[prefix + "_TRUST_CERTIFICATE"] = str(directory / "ca.crt")

    if name == "challenge":
        tls("CHALLENGE_GRPC", "server")
        env.update(CHALLENGE_GRPC_PORT=str(ports["challenge"]), CHALLENGE_RESUME_PENDING_OPERATIONS_CRON="-",
                   CHALLENGE_TASK_DEADLINE_CRON="*/1 * * * * *")
        tls("CHALLENGE_MODERATION_GRPC", "challenge")
        env.update(CHALLENGE_MODERATION_GRPC_PORT=str(ports["moderation"]),
                   CHALLENGE_REVIEW_DELIVERY_FIXED_DELAY="1s")
        for peer in ("ACCOUNTS", "COINS"):
            prefix = f"CHALLENGE_{peer}_GRPC"
            tls(prefix, "challenge")
            env[prefix + "_HOST"] = "localhost"
            env[prefix + "_PORT"] = "1"
    elif name == "moderation":
        tls("MODERATION_GRPC", "server")
        tls("MODERATION_CLIENT", "moderation")
        env.update(MODERATION_GRPC_PORT=str(ports["moderation"]),
                   MODERATION_CHALLENGE_GRPC_PORT=str(ports["challenge"]),
                   MODERATION_VIDEO_PROOF_GRPC_PORT=str(ports["video-proof"]),
                   MODERATION_CATALOG_BASE_URL="http://127.0.0.1:1",
                   MODERATION_REVIEW_DELIVERY_FIXED_DELAY="1s")
    else:
        tls("VIDEO_PROOF_MODERATION_GRPC", "video-proof")
        for kind in ("access", "secret"):
            (directory / kind).write_text(uuid.uuid4().hex, encoding="ascii")
        env.update(VIDEO_PROOF_PROCESSING_ACCESS_KEY_FILE=str(directory / "access"),
                   VIDEO_PROOF_PROCESSING_SECRET_KEY_FILE=str(directory / "secret"),
                   JAVA_TOOL_OPTIONS=f'-Djavax.net.ssl.trustStore="{directory / "trust.jks"}"',
                   VIDEO_PROOF_MODERATION_GRPC_PORT=str(ports["moderation"]),
                   VIDEO_PROOF_S3_ENDPOINT=f"https://127.0.0.1:{ports['storage']}",
                   VIDEO_PROOF_S3_PRESIGN_ENDPOINT=f"https://127.0.0.1:{ports['storage']}",
                   VIDEO_PROOF_AI_ANALYSIS_ENABLED="false")
        tls("VIDEO_PROOF_GRPC", "server")
        env["VIDEO_PROOF_GRPC_PORT"] = str(ports["video-proof"])
        tls("VIDEO_PROOF_CHALLENGE_GRPC", "video-proof")
        env.update(VIDEO_PROOF_CHALLENGE_GRPC_PORT=str(ports["challenge"]),
                   VIDEO_PROOF_PROCESSING_WORK_DIR=str(directory / "processing"),
                   VIDEO_PROOF_REVIEW_DELIVERY_FIXED_DELAY="1s",
                   VIDEO_PROOF_ATTESTATION_MODE="LOCAL", VIDEO_PROOF_ATTESTATION_ISOLATED="true",
                   VIDEO_PROOF_ATTESTATION_REVOCATION_ENABLED="false",
                   VIDEO_PROOF_ATTESTATION_LOCAL_ROOT=str(directory / "ca.crt"))
    env.update(overrides)
    if env.get("VIDEO_PROOF_AI_ANALYSIS_ENABLED") is None:
        env.pop("VIDEO_PROOF_AI_ANALYSIS_ENABLED", None)
    env["JAVA_TOOL_OPTIONS"] = env.get("JAVA_TOOL_OPTIONS", "") + (
        " -Xmx224m -XX:ActiveProcessorCount=2 -XX:TieredStopAtLevel=1")
    process = fixture["start"](service, env, directory)
    fixture["await_health"](port, process)
    return process


def wait_for(check):
    for _ in range(60):
        if check():
            return
        time.sleep(0.5)
    raise AssertionError("Стенд не достиг ожидаемого состояния")


class Storage(BaseHTTPRequestHandler):
    """Только HEAD версии синтетического объекта, без содержимого файла."""
    submission = None

    def log_message(self, *args):
        pass

    def do_HEAD(self):
        if parse_qs(urlsplit(self.path).query).get("versionId") != ["test-version"]:
            self.send_error(404)
            return
        self.send_response(200)
        for key, value in {
            "Content-Type": "video/mp4", "Content-Length": "10",
            "x-amz-version-id": "test-version", "x-amz-server-side-encryption": "AES256",
            "x-amz-meta-submission-id": str(self.submission), "x-amz-meta-sha256": "61" * 32,
        }.items():
            self.send_header(key, value)
        self.end_headers()


def test_identity(role):
    # На внутреннем HTTP входе имитируем уже проверенный Gateway токен. Только одноразовый стенд.
    def encode(data):
        return base64.urlsafe_b64encode(data).rstrip(b"=")
    claims = {"sub": str(uuid.uuid4()), "sid": str(uuid.uuid4()), "roles": [role]}
    data = encode(b'{"alg":"HS256"}') + b"." + encode(json.dumps(claims).encode())
    return (data + b"." + encode(hmac.digest(os.urandom(32), data, "sha256"))).decode()


def accept_review(container, challenge, ports):
    def moderation(sql):
        return fixture["sql"](container, "moderation", sql)

    wait_for(lambda: challenge("SELECT count(*) FROM challenge_outbox WHERE published_at IS NOT NULL") == "1")
    assert moderation("SELECT state,ai_status FROM moderation_review_cases") == "OPEN|DISABLED"
    request = fixture["request_json"]
    cases = f"http://127.0.0.1:{ports['moderation-http']}/api/v1/moderation/review-cases"
    moderator, player = test_identity("MODERATOR"), test_identity("USER")
    assert request(cases, token=player)[0] == 403
    item, = request(cases, token=moderator)[2]["items"]
    case = cases + "/" + item["caseId"]
    detail = request(case, token=moderator)[2]
    assert item["aiStatus"] == detail["aiStatus"] == "DISABLED" and detail["ai"] is None
    assert item["target"]["value"] == detail["task"]["target"]["value"] == 10
    assert request(cases, token=moderator)[2]["items"] == [item]
    video = f"http://127.0.0.1:{ports['video-proof-http']}/api/v1/video-proof/assets/"
    playback = video + detail["asset"]["id"] + "/playback?caseId=" + item["caseId"]
    assert request(playback, token=player)[0] == 403
    assert request(playback.replace(detail["asset"]["id"], str(uuid.uuid4())), token=moderator)[0] == 404
    status, _, grant = request(playback, token=moderator)
    assert status == 200, status
    query = parse_qs(urlsplit(grant["url"]).query)
    assert query["versionId"] == ["test-version"] and query["X-Amz-Expires"] == ["900"]
    command = {"caseVersion": 1, "verdict": "APPROVE", "reason": None, "observed": None}
    key = str(uuid.uuid4())
    status, _, receipt = request(case + "/decisions", "POST", command, moderator, key)
    assert status == 201 and receipt["decisionStatus"] == "RECORDED", status
    assert request(playback, token=moderator)[0] == 404
    wait_for(lambda: moderation("SELECT count(*) FROM moderation_outbox WHERE published_at IS NOT NULL") == "1")
    assert challenge("SELECT decision_id FROM challenge_proof_authorizations WHERE verdict='APPROVE'") == receipt["decisionId"]
    assert challenge("""
        SELECT s.status,p.status FROM participant_task_states s JOIN challenge_participants p ON p.id=s.participant_id
        WHERE s.status='COMPLETED'
    """) == "COMPLETED|ACTIVE"
    assert request(case + "/decisions", "POST", command, moderator, key)[2] == receipt
    assert moderation("SELECT count(*) FROM moderation_review_decisions") == "1"
    print("PASS: mTLS admission, disabled analysis, playback authorization, decision, replay and application")


def verify(container, ports):
    def challenge(sql):
        return fixture["sql"](container, "challenge", sql)

    def video(sql):
        return fixture["sql"](container, "video_proof", sql)

    challenge((root / "services/challenge-service/src/test/resources/migration/proof-task.sql").read_text(
        encoding="utf-8"))
    # Прошло 26 часов с начала дня. Два игрока начали передачу вовремя, третий пропустил срок.
    challenge("""
        UPDATE challenges SET started_at = now() - interval '26 hours', next_join_sequence = 4;
        UPDATE challenge_days SET opens_at = now() - interval '26 hours', deadline_at = now() - interval '2 hours';
        UPDATE challenge_participants SET joined_at = now() - interval '27 hours';
        INSERT INTO challenge_participants (id,challenge_id,user_id,status,joined_at,join_sequence)
            SELECT gen_random_uuid(), id, gen_random_uuid(), 'ACTIVE', started_at, 3 FROM challenges;
        INSERT INTO participant_task_states
            SELECT p.id,t.id,CASE WHEN p.join_sequence = 3 THEN 'NOT_STARTED' ELSE 'UNDER_REVIEW' END
            FROM challenge_participants p CROSS JOIN challenge_tasks t;
        INSERT INTO challenge_proof_authorizations
            (id, operation_id, submission_id, participant_id, task_id,
             upload_started_at, task_deadline_at, upload_deadline_at)
        SELECT gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), p.id, t.id,
               d.opens_at, d.deadline_at, d.deadline_at + interval '1 hour'
          FROM challenge_participants p JOIN challenge_days d ON d.challenge_id=p.challenge_id
          JOIN challenge_tasks t ON t.challenge_day_id=d.id
         WHERE p.join_sequence < 3
    """)
    proofs = challenge("SELECT id,submission_id,task_id FROM challenge_proof_authorizations ORDER BY id").splitlines()
    # Запрещаем отправителю фиксировать ACK. Повтор после commit получателя обязан сохранить event_id.
    video("""
        CREATE SEQUENCE ack_attempt;
        ALTER TABLE video_proof_outbox ADD CONSTRAINT lost_ack
          CHECK (published_at IS NULL OR nextval('ack_attempt') < 0)
    """)
    event_ids = []
    for proof, kind in zip(proofs, ("video.ready", "video.upload_failed"), strict=True):
        authorization, submission, task = map(uuid.UUID, proof.split("|"))
        event_id = uuid.uuid4()
        event_ids.append(str(event_id))
        ready = kind == "video.ready"
        if ready:
            asset = uuid.uuid4()
            Storage.submission = submission
            video(f"""
                INSERT INTO trusted_capture_devices
                    (id,user_id,public_key,key_fingerprint,status,attestation_mode,created_at)
                VALUES (gen_random_uuid(),gen_random_uuid(),'fixture',repeat('a',32)::bytea,'ACTIVE','LOCAL',now());
                INSERT INTO video_capture_attempts
                    (id,user_id,challenge_id,task_id,device_id,start_operation_id,state,max_duration_seconds,
                     fragment_duration_seconds,capture_settings,task_deadline_at,last_activity_at,version,created_at,
                     updated_at,started_at,sealed_at,finished_at,finish_operation_id,signed_manifest,
                     pending_submission_id,begin_operation_id)
                SELECT gen_random_uuid(),user_id,gen_random_uuid(),'{task}',id,gen_random_uuid(),'COMPLETED',600,
                       10,'{{}}',now(),now(),1,now(),now(),now(),now(),now(),gen_random_uuid(),'fixture',
                       '{submission}',gen_random_uuid() FROM trusted_capture_devices;
                INSERT INTO video_submissions
                    (id,capture_attempt_id,authorization_id,user_id,challenge_id,participant_id,task_id,task_snapshot,
                     task_snapshot_version,state,task_deadline_at,upload_started_at,upload_deadline_at,
                     uploaded_at,version,created_at,updated_at)
                SELECT pending_submission_id,id,'{authorization}',user_id,challenge_id,gen_random_uuid(),task_id,
                       '{{"exerciseId":2,"variationId":2}}',1,'UPLOADED',now(),now()-interval '1 minute',
                       now()+interval '1 hour',now(),1,now(),now() FROM video_capture_attempts;
                INSERT INTO video_assets
                    (id,submission_id,object_key,object_version,size_bytes,sha256,duration_ms,created_at)
                VALUES ('{asset}','{submission}','synthetic.mp4','test-version',10,repeat('a',32)::bytea,1000,now())
            """)
        detail = (f"'assetId','{asset}','assetGeneration',1" if ready
                  else "'failureCode','UPLOAD_DEADLINE_PASSED'")
        video(f"""
            INSERT INTO video_proof_outbox (event_id,event_type,schema_version,aggregate_id,payload,
                                            created_at,submission_id,generation)
            VALUES ('{event_id}','{kind}',1,'{submission}',
                    jsonb_build_object('submissionId','{submission}','taskId','{task}',
                                       'authorizationId','{authorization}',{detail}),
                    now(),'{submission}',{1 if ready else "NULL"})
        """)
    wait_for(lambda: challenge("SELECT count(*) FROM challenge_inbox") == "2")
    wait_for(lambda: video("SELECT is_called FROM ack_attempt") == "t")
    assert video("SELECT count(*) FROM video_proof_outbox WHERE published_at IS NULL") == "2"
    assert challenge("""
        SELECT payload #>> '{taskSnapshot,exerciseId}', payload #>> '{taskSnapshot,variationId}'
          FROM challenge_outbox WHERE event_type='proof.review_admitted'
    """) == "2|2"
    assert challenge("""
        SELECT s.status || '/' || p.status FROM participant_task_states s
        JOIN challenge_participants p ON p.id=s.participant_id WHERE p.join_sequence < 3 ORDER BY 1
    """).splitlines() == ["FAILED/ELIMINATED", "UNDER_REVIEW/ACTIVE"]
    video("ALTER TABLE video_proof_outbox DROP CONSTRAINT lost_ack")
    wait_for(lambda: video("SELECT count(*) FROM video_proof_outbox WHERE published_at IS NOT NULL") == "2")
    assert sorted(event_ids) == challenge("SELECT event_id FROM challenge_inbox ORDER BY event_id").splitlines()
    assert challenge("SELECT count(*) FROM challenge_outbox") == "1"
    # Третий игрок пропустил срок без выдачи разрешения. Исход записывает только планировщик.
    wait_for(lambda: challenge("""
        SELECT s.status || '/' || p.status FROM participant_task_states s
        JOIN challenge_participants p ON p.id=s.participant_id WHERE p.join_sequence=3
    """) == "FAILED/ELIMINATED")
    accept_review(container, challenge, ports)
    print("PASS: mTLS, two committed events, one admission, one late upload, lost ACK and scheduled deadline")


@contextmanager
def stand(storage_handler=Storage):
    if not __debug__:
        raise RuntimeError("Run without -O")
    with tempfile.TemporaryDirectory(prefix="fitness-review-") as tmp:
        directory = Path(tmp)
        fixture["certificates"](directory, ("challenge", "video-proof", "moderation"))
        password = uuid.uuid4().hex
        container = run("docker", "run", "--rm", "-d", "-e", "POSTGRES_PASSWORD=" + password,
                        "-p", "127.0.0.1::5432", "postgres:17-alpine")
        try:
            wait_for(lambda: subprocess.run(["docker", "exec", container, "pg_isready", "-h", "127.0.0.1",
                                             "-U", "postgres"], capture_output=True).returncode == 0)
            database_port = run("docker", "port", container, "5432/tcp").rsplit(":", 1)[1]
            services = ("challenge", "video-proof", "moderation")
            ports = {key: fixture["free_port"]() for name in services for key in (name, name + "-http")}
            run("keytool", "-importcert", "-noprompt", "-file", str(directory / "ca.crt"),
                "-keystore", str(directory / "trust.jks"), "-storetype", "JKS", "-storepass", uuid.uuid4().hex)
            tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            tls.load_cert_chain(directory / "server.crt", directory / "server.key")
            storage = HTTPServer(("127.0.0.1", 0), storage_handler)
            storage.socket = tls.wrap_socket(storage.socket, server_side=True)
            ports["storage"] = storage.server_port
            threading.Thread(target=storage.serve_forever, daemon=True).start()
            for service in services:
                run("docker", "exec", container, "createdb", "-U", "postgres", service.replace("-", "_"))

            def start(name, **overrides):
                return start_service(name, database_port, password, ports, directory, **overrides)

            yield container, ports, directory, start
        finally:
            if "storage" in locals():
                storage.shutdown()
                storage.server_close()
            for process, log in reversed(fixture["PROCESSES"]):
                process.terminate()
                try:
                    process.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait()
                log.close()
            run("docker", "rm", "-f", container)


if __name__ == "__main__":
    with stand() as (container, ports, directory, start):
        for service in ("challenge", "video-proof", "moderation"):
            start(service)
        verify(container, ports)
