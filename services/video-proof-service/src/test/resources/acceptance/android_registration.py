"""T008.6. Wait for Maven package on all seven services before starting from repository root."""

import json
import os
import re
import runpy
import shutil
import socket
import subprocess
import time
import urllib.request
import uuid
from contextlib import ExitStack
from pathlib import Path
from zipfile import ZipFile

tasks = runpy.run_path("services/challenge-service/src/test/resources/acceptance/gateway_my_tasks.py")
fixture = tasks["fixture"]
run = fixture["run"]
root = fixture["ROOT"]
target = root / "services/video-proof-service/target"
work = target / "t0086"
gateway = "http://127.0.0.1:8088"
players = {}


def postgres():
    for key in list(os.environ):
        if key.startswith("PG"):
            del os.environ[key]
    port = fixture["free_port"]()
    password = uuid.uuid4().hex
    passwd = work / "pg-password"
    passwd.write_text(password, encoding="ascii")
    run("initdb", "-D", work / "pg", "-U", "postgres", "-A", "scram-sha-256",
        "--pwfile", passwd, "--no-locale", "-E", "UTF8")
    passwd.unlink()
    # On Windows postgres inherits the pg_ctl pipes. Capturing them would wait until shutdown.
    subprocess.run(["pg_ctl", "-D", work / "pg", "-l", work / "pg.log",
                    "-o", f"-h 127.0.0.1 -p {port}", "-w", "start"],
                   check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    os.environ.update(PGHOST="127.0.0.1", PGPORT=str(port), PGUSER="postgres", PGPASSWORD=password)


def sql(database, statement):
    return run("psql", "-XAtq", "-v", "ON_ERROR_STOP=1", "-d", database, "-c", statement)


def environment(service):
    # Read only checked-in templates and the packaged YAML. Never import application-local.yaml.
    template = root / "services" / service / ".env.example"
    settings = work / (service + ".yaml")
    with ZipFile(fixture["service_jar"](service)) as jar:
        settings.write_bytes(jar.read("BOOT-INF/classes/application.yaml"))
    env = {k: v for k, v in os.environ.items() if k.upper() in {
        "PATH", "JAVA_HOME", "SYSTEMROOT", "TEMP", "TMP", "USERPROFILE", "APPDATA", "LOCALAPPDATA", "WINDIR"}}
    for line in template.read_text(encoding="utf-8").splitlines():
        if not re.match("[A-Z_]+=", line):
            continue
        key, value = line.split("=", 1)
        if value.startswith("secrets/"):
            name = Path(value).name
            name = re.sub(r"^.*-server", "server", name).replace("-pkcs8", "")
            name = name.replace("identity-client", "client").replace("-client", "")
            name = name.replace("identity-jwt-private.pem", "jwt.key").replace("identity-jwt-public.pem", "jwt.pub")
            value = str(work / name)
        env[key] = value
    env.update(SPRING_CONFIG_LOCATION=settings.as_uri(), SPRING_PROFILES_ACTIVE="e2e",
               SERVER_ADDRESS="127.0.0.1", JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=2 -Xmx320m")
    if service != "gateway-service":
        db = "test_" + service.removesuffix("-service").replace("-", "_")
        run("createdb", db)
        env.update(DATABASE_URL=f"jdbc:postgresql://127.0.0.1:{os.environ['PGPORT']}/{db}",
                   DATABASE_USERNAME="postgres", DATABASE_PASSWORD=os.environ["PGPASSWORD"])
    return env


def start(service, env):
    print("Starting", service, flush=True)
    process = fixture["start"](service, env, work)
    fixture["await_health"](int(env["SERVER_PORT"]), process)
    return process


def call(path, token, body=None, post=False, expected=200):
    status, _, reply = fixture["request_json"](
        gateway + path, "POST" if post else "GET", body, token, str(uuid.uuid4()) if post else None)
    if status != expected:
        raise RuntimeError(f"HTTP {status}, expected {expected}")
    return reply


def prepare():
    tokens = {}
    for alias in ("boris", "anna", "p12", "p13", "p14", "p15", "strict", "partner"):
        email = alias + "@example.com"
        user, token = tasks["publication"]["funded_player"](gateway, email)
        players[alias] = dict(email=email, password=fixture["TEST_PASSWORD"], id=str(uuid.UUID(user)))
        tokens[alias] = token
    sql("test_coins", "update coin_wallets set available_balance=1000")

    def publish(members, title, exercises):
        body = tasks["publication"]["program"]("HEAD_TO_HEAD" if len(members) == 2 else "GROUP", 1)
        body.update(title=title, participants=dict(min=len(members), max=len(members)))
        body["days"][0]["tasks"] = exercises
        path = "/api/v1/challenges"
        created = call(path, tokens[members[0]], body, post=True, expected=201)
        for alias in members[1:]:
            joined = call(path + "/" + created["challengeId"] + "/joins", tokens[alias], post=True)
            assert joined["participationStatus"] == "JOINED"

    task = tasks["task"]
    publish(["boris", "partner"], "Duel 20", [task(1, 20)])
    publish(["boris", "anna", "partner"], "Group 10", [task(1, 10), task(2, 60, True)])
    publish(["p12", "p13", "p14", "p15", "strict"], "Recovery", [task(1, 20)])
    for alias, token in tokens.items():
        items = call(tasks["TASKS"], token)["items"]
        rows = [t for item in items for t in item["currentDay"]["tasks"]]
        assert len(rows) == {"boris": 3, "partner": 3, "anna": 2}.get(alias, 1)
        for row in rows:
            response = call("/api/v1/video-proof/tasks/" + row["taskId"] + "/preparation", token)
            assert response["nextAction"] == "PREVIEW" and response["taskId"] == row["taskId"]
        players[alias]["tasks"] = {str(r["target"]["value"]): r["taskId"] for r in rows}
    assert fixture["request_json"](gateway + tasks["TASKS"])[0] == 401
    (work / "players.json").write_text(json.dumps(players), encoding="utf-8")


def snapshot():
    owners = ",".join(f"('{alias}', '{p['id']}'::uuid)" for alias, p in players.items())
    state = sql("test_video_proof", f"""
        WITH owners(alias, id) AS (VALUES {owners})
        SELECT json_object_agg(alias, row_to_json(summary)) FROM owners o,
        LATERAL (SELECT
            (SELECT count(*) FROM trusted_capture_devices WHERE user_id=o.id) AS devices,
            (SELECT count(DISTINCT key_fingerprint) FROM trusted_capture_devices WHERE user_id=o.id) AS keys,
            (SELECT count(*) FROM video_capture_attempts WHERE user_id=o.id) AS attempts,
            (SELECT array_agg(status || ':' || attestation_mode ORDER BY created_at)
               FROM trusted_capture_devices WHERE user_id=o.id) AS modes,
            count(c.consumed_at) AS consumed,
            count(*) - count(c.consumed_at) AS pending,
            count(*) FILTER (WHERE c.expires_at <= now()) AS expired,
            count(d.id) AS matched,
            array_agg(encode(sha256(convert_to(
                c.id::text || ':' || d.id::text || ':' || encode(d.key_fingerprint, 'hex'),
                'UTF8')), 'hex')) FILTER (WHERE d.status='ACTIVE' AND c.consumed_at IS NOT NULL)
                AS active_bindings
          FROM device_registration_challenges c
          LEFT JOIN trusted_capture_devices d ON d.id=c.device_id AND d.user_id=c.user_id
          WHERE c.user_id=o.id) summary
    """)
    (work / "next.json").write_text(state, encoding="utf-8")
    (work / "next.json").replace(work / "state.json")


def remove_consumed():
    user = players["p14"]["id"]
    # Scalar subquery fails closed when there is more than one candidate.
    result = sql("test_video_proof", f"""
        DELETE FROM device_registration_challenges WHERE id=(
            SELECT c.id FROM device_registration_challenges c
            JOIN trusted_capture_devices d ON c.device_id=d.id AND c.user_id=d.user_id
            WHERE c.user_id='{user}' AND c.consumed_at IS NOT NULL
            AND (SELECT count(*) FROM trusted_capture_devices WHERE user_id='{user}')=1
        ) RETURNING 1
    """)
    if result != "1":
        raise RuntimeError("P14 requires exactly one consumed challenge")


def stand():
    # Keep loopback health probes and test credentials off system HTTP proxies.
    urllib.request.install_opener(urllib.request.build_opener(urllib.request.ProxyHandler({})))
    # Optional P11 only. Use a test CA extracted independently from the trusted SDK image.
    avd_root = os.getenv("T0086_AVD_ROOT")
    local_root = str(Path(avd_root).resolve(strict=True)) if avd_root else ""
    for port in (8080, 8081, 8082, 8083, 8084, 8086, 8088, 9090, 9091, 9092, 9093, 9094):
        with socket.socket() as probe:
            probe.bind(("127.0.0.1", port))
    fixture["certificates"](work, ("challenge", "video-proof"))
    postgres()
    for name in ("accounts", "coins", "identity", "exercise-catalog", "challenge", "video-proof", "gateway"):
        service = name + "-service"
        env = environment(service)
        if name == "video-proof":
            signer_path = target / "t0086-signer.txt"
            print("Waiting for APK signer", flush=True)
            while not signer_path.exists():
                if (work / "stop").exists():
                    return
                time.sleep(1)
            signer = signer_path.read_text(encoding="utf-8-sig").strip().lower()
            if not re.fullmatch("[0-9a-f]{64}", signer):
                raise ValueError("Expected SHA-256 of the test APK signer")
            video_env = env
            env.update(SPRING_PROFILES_ACTIVE="local",
                       VIDEO_PROOF_DEVICE_REGISTRATION_CHALLENGE_TTL="60s",
                       VIDEO_PROOF_ATTESTATION_MODE="LOCAL", VIDEO_PROOF_ATTESTATION_ISOLATED="true",
                       VIDEO_PROOF_ATTESTATION_PACKAGE_NAME="io.github.returnaction.fitness.mobile.t0086",
                       VIDEO_PROOF_ATTESTATION_DEBUG_SIGNERS=signer, VIDEO_PROOF_ATTESTATION_RELEASE_SIGNERS="",
                       VIDEO_PROOF_ATTESTATION_LOCAL_ROOT=local_root, VIDEO_PROOF_ATTESTATION_REVOCATION_ENABLED="false")
        process = start(service, env)
        if name == "video-proof":
            video = process
        if name != "gateway":
            print(name, "migrations", sql("test_" + name.replace("-", "_"), "select count(*) from databasechangelog"))
    prepare()
    snapshot()
    print("LOCAL ready", flush=True)
    while not (work / "stop").exists():
        for action in ("state", "p14", "strict"):
            flag = work / action
            if not flag.exists():
                continue
            if action == "p14":
                remove_consumed()
            if action == "strict":
                stop_service(video)
                video_env.update(VIDEO_PROOF_ATTESTATION_MODE="STRICT", VIDEO_PROOF_ATTESTATION_LOCAL_ROOT="",
                                 VIDEO_PROOF_ATTESTATION_REVOCATION_ENABLED="true")
                video = start("video-proof-service", video_env)
                print("STRICT ready", flush=True)
            snapshot()
            flag.unlink()
        time.sleep(0.25)


def stop_service(process):
    if process.poll() is not None:
        return
    process.terminate()
    try:
        process.wait(timeout=20)
    except subprocess.TimeoutExpired:
        process.kill()
        process.wait(timeout=20)


def remove_stand():
    # Keep the cluster intact if pg_ctl cannot confirm shutdown.
    if (work / "pg/postmaster.pid").exists():
        run("pg_ctl", "-D", work / "pg", "-m", "fast", "-w", "stop")
    shutil.rmtree(work)


def cleanup():
    # LIFO: stop each child before closing its log. Continue even if a child fails.
    with ExitStack() as stack:
        stack.callback(remove_stand)
        for process, log in fixture["PROCESSES"]:
            stack.callback(log.close)
            stack.callback(stop_service, process)


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Assertions must be enabled")
    work.mkdir(mode=0o700)
    try:
        stand()
    finally:
        cleanup()
