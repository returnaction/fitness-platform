"""032 T003. Два JAR и две изолированные БД. Синтетические события без медиафайлов."""
import os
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


def start_service(name, database_port, password, grpc_port, directory):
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
    port = fixture["free_port"]()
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
        env.update(CHALLENGE_GRPC_PORT=str(grpc_port), CHALLENGE_RESUME_PENDING_OPERATIONS_CRON="-",
                   CHALLENGE_TASK_DEADLINE_CRON="*/1 * * * * *")
        for peer in ("ACCOUNTS", "COINS"):
            prefix = f"CHALLENGE_{peer}_GRPC"
            tls(prefix, "challenge")
            env[prefix + "_HOST"] = "localhost"
            env[prefix + "_PORT"] = "1"
    else:
        tls("VIDEO_PROOF_GRPC", "server")
        env["VIDEO_PROOF_GRPC_PORT"] = str(fixture["free_port"]())
        tls("VIDEO_PROOF_CHALLENGE_GRPC", "video-proof")
        env.update(VIDEO_PROOF_CHALLENGE_GRPC_PORT=str(grpc_port),
                   VIDEO_PROOF_PROCESSING_WORK_DIR=str(directory / "processing"),
                   VIDEO_PROOF_REVIEW_DELIVERY_FIXED_DELAY="1s",
                   VIDEO_PROOF_ATTESTATION_MODE="LOCAL", VIDEO_PROOF_ATTESTATION_ISOLATED="true",
                   VIDEO_PROOF_ATTESTATION_REVOCATION_ENABLED="false",
                   VIDEO_PROOF_ATTESTATION_LOCAL_ROOT=str(directory / "ca.crt"))
    process = fixture["start"](service, env, directory)
    fixture["await_health"](port, process)


def wait_for(check):
    for _ in range(60):
        if check():
            return
        time.sleep(0.5)
    raise AssertionError("Стенд не достиг ожидаемого состояния")


def verify(container):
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
        detail = ("'assetId',gen_random_uuid(),'assetGeneration',1" if ready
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
    print("PASS: mTLS, two committed events, one admission, one late upload, lost ACK and scheduled deadline")


def main():
    if not __debug__:
        raise RuntimeError("Run without -O")
    with tempfile.TemporaryDirectory(prefix="fitness-review-") as tmp:
        directory = Path(tmp)
        fixture["certificates"](directory, ("challenge", "video-proof"))
        password = uuid.uuid4().hex
        container = run("docker", "run", "--rm", "-d", "-e", "POSTGRES_PASSWORD=" + password,
                        "-p", "127.0.0.1::5432", "postgres:17-alpine")
        try:
            wait_for(lambda: subprocess.run(["docker", "exec", container, "pg_isready", "-h", "127.0.0.1",
                                             "-U", "postgres"], capture_output=True).returncode == 0)
            database_port = run("docker", "port", container, "5432/tcp").rsplit(":", 1)[1]
            grpc_port = fixture["free_port"]()
            for service in ("challenge", "video-proof"):
                run("docker", "exec", container, "createdb", "-U", "postgres", service.replace("-", "_"))
                start_service(service, database_port, password, grpc_port, directory)
            verify(container)
        finally:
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
    main()
