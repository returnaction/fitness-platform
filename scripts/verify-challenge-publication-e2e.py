"""Run specification 021 against packaged services and fresh, disposable PostgreSQL databases."""

from concurrent.futures import ThreadPoolExecutor
import copy
import runpy
import shutil
import sys
import subprocess
import time
from datetime import datetime, timedelta, timezone
import uuid
from pathlib import Path

fixture = runpy.run_path(str(Path(__file__).with_name("verify-daily-reward-e2e.py")))
request = fixture["request_json"]
sql = fixture["sql"]


def start_services(container, directory, ports, environment, gateway_env, *, resume_cron="*/5 * * * * *",
                   refund_cron="-", start_cron="*/5 * * * * *"):
    gate_type = runpy.run_path(str(Path(__file__).with_name("verify-registration-e2e.py")))["ResponseGate"]
    proxy_port = fixture["free_port"]()
    stack = {"coins_gate": gate_type(proxy_port, ports["coins_grpc"])}
    gateway_env["GATEWAY_REQUEST_TIMEOUT"] = "20s"
    for service, database in (("exercise-catalog", "test_catalog"), ("challenge", "test_challenge")):
        fixture["run"]("docker", "exec", container, "createdb", "-U", "postgres", database)
        port = fixture["free_port"]()
        env = environment(database)
        env["SERVER_PORT"] = str(port)
        if service == "challenge":
            package = Path("io/github/returnaction/fitness/challenge")
            classes = fixture["ROOT"] / "services/challenge-service/target/test-classes" / package
            driver = directory / "test-driver" / package
            driver.mkdir(parents=True)
            for file in classes.glob("CommitFaultDriver*.class"):
                shutil.copy2(file, driver)
            assert (driver / "CommitFaultDriver.class").is_file(), "Compile Challenge tests before running acceptance"
            env.update({
                "FITNESS_TEST_COMMIT_FAULT_DIR": str(directory),
                "SPRING_DATASOURCE_DRIVER_CLASS_NAME": "io.github.returnaction.fitness.challenge.CommitFaultDriver",
                "DATABASE_URL": "jdbc:test-fault:" + env["DATABASE_URL"],
                "CHALLENGE_GRPC_ADDRESS": "127.0.0.1",
                "CHALLENGE_GRPC_PORT": str(fixture["free_port"]()),
                "CHALLENGE_GRPC_CERTIFICATE": str(directory / "server.crt"),
                "CHALLENGE_GRPC_PRIVATE_KEY": str(directory / "server.key"),
                "CHALLENGE_GRPC_TRUST_CERTIFICATE": str(directory / "ca.crt"),
                "CHALLENGE_CATALOG_BASE_URL": gateway_env["EXERCISE_CATALOG_HTTP_BASE_URL"],
                "CHALLENGE_COINS_GRPC_HOST": "localhost",
                "CHALLENGE_COINS_GRPC_PORT": str(proxy_port),
                "CHALLENGE_COINS_GRPC_DEADLINE_SECONDS": "2",
                "CHALLENGE_RESUME_PENDING_OPERATIONS_CRON": resume_cron,
                "CHALLENGE_REFUND_CRON": refund_cron,
                "CHALLENGE_START_CRON": start_cron,
                "CHALLENGE_TASK_DEADLINE_CRON": "-",
                "CHALLENGE_REVIEWDELIVERY_ENABLED": "false",
                "CHALLENGE_REFUND_BATCH_SIZE": "5",
                "CHALLENGE_COINS_GRPC_TRUST_CERTIFICATE": str(directory / "ca.crt"),
                "CHALLENGE_COINS_GRPC_CERTIFICATE": str(directory / "challenge.crt"),
                "CHALLENGE_COINS_GRPC_PRIVATE_KEY": str(directory / "challenge.key"),
                "CHALLENGE_ACCOUNTS_GRPC_HOST": "localhost",
                "CHALLENGE_ACCOUNTS_GRPC_PORT": str(ports["accounts_grpc"]),
                "CHALLENGE_ACCOUNTS_GRPC_CERTIFICATE": str(directory / "challenge.crt"),
                "CHALLENGE_ACCOUNTS_GRPC_PRIVATE_KEY": str(directory / "challenge.key"),
                "CHALLENGE_ACCOUNTS_GRPC_TRUST_CERTIFICATE": str(directory / "ca.crt"),
                "CHALLENGE_ACCOUNTS_GRPC_DEADLINE_SECONDS": "3",
            })
        app = service + "-service"
        process = fixture["start"](app, env, directory, directory / "test-driver" if service == "challenge" else None)
        fixture["await_health"](port, process, directory / (app + ".log"))
        gateway_env[service.upper().replace("-", "_") + "_HTTP_BASE_URL"] = f"http://127.0.0.1:{port}"
        stack[service] = (process, env, directory)
    return stack


def program(mode, days):
    places = 2 if mode == "HEAD_TO_HEAD" else 3
    return {
        "title": "Training", "mode": mode, "visibility": "PUBLIC", "stakeAmount": 10,
        "participants": {"min": places, "max": places},
        "start": {"mode": "WHEN_FULL", "extension": {"maxCount": 0, "intervalSeconds": None}},
        "days": [{"dayNumber": number, "tasks": [
            {"position": 1, "exerciseId": 3, "variationId": 7, "metric": "REPETITIONS", "targetValue": 10}
        ]} for number in range(1, days + 1)],
    }


def funded_player(gateway, email=None):
    player = fixture["register"](gateway, email or uuid.uuid4().hex + "@example.com")
    token = player["session"]["accessToken"]
    status, _, _ = request(gateway + "/api/v1/coins/daily-reward/claims", "POST", token=token,
                           idempotency_key=str(uuid.uuid4()))
    assert status == 200, status
    return player["user"]["id"], token


def restart_service(stack, name):
    process, env, directory = stack[name]
    if process.poll() is None:
        process.terminate()
        process.wait(timeout=20)
    app = name + "-service"
    process = fixture["start"](app, env, directory, directory / "test-driver" if name == "challenge" else None)
    stack[name] = (process, env, directory)
    fixture["await_health"](int(env["SERVER_PORT"]), process, directory / (app + ".log"))


def await_operation(gateway, token, operation, status):
    deadline = time.monotonic() + 80
    while time.monotonic() < deadline:
        code, _, result = request(gateway + "/api/v1/challenge-operations/" + operation, token=token)
        assert code == 200, code
        if result["status"] == status:
            return result
        time.sleep(0.5)
    raise AssertionError(f"Operation did not reach {status}")


def verify_refusals(gateway, container, stack):
    user, token = funded_player(gateway)
    path = gateway + "/api/v1/challenges"
    body = program("GROUP", 1)
    status, _, wallet = request(gateway + "/api/v1/coins/me", token=token)
    assert status == 200 and wallet["availableBalance"] == 10
    original = copy.deepcopy(body)
    start = datetime.now(timezone.utc) + timedelta(seconds=8)
    original["start"].update(mode="AT_SCHEDULE", scheduledAt=start.isoformat())
    original_key = str(uuid.uuid4())
    status, _, created = request(path, "POST", original, token, original_key)
    assert status == 201
    key = str(uuid.uuid4())
    status, _, result = request(path, "POST", body, token, key)
    assert status == 409 and result["error"]["code"] == "insufficient_coins"
    assert sql(container, "test_challenge", f"SELECT state FROM challenge_creation_operations WHERE idempotency_key='{key}'") == "FAILED"
    assert sql(container, "test_challenge", f"SELECT count(*) FROM challenges WHERE creator_user_id='{user}'") == "1"
    assert sql(container, "test_coins", f"SELECT count(*) FROM coin_holds WHERE user_id='{user}'") == "1"

    process, _, _ = stack["exercise-catalog"]
    process.terminate()
    process.wait(timeout=20)
    catalog_key = str(uuid.uuid4())
    try:
        time.sleep(max(0, (start - datetime.now(timezone.utc)).total_seconds()) + 0.1)
        status, _, replay = request(path, "POST", original, token, original_key)
        assert status == 201 and replay == created
        status, _, result = request(path, "POST", body, token, catalog_key)
        assert status == 503 and result["error"]["code"] == "catalog_unavailable"
        assert sql(container, "test_challenge", f"SELECT count(*) FROM challenge_creation_operations WHERE idempotency_key='{catalog_key}'") == "0"
        assert sql(container, "test_coins", f"SELECT count(*) FROM coin_holds WHERE user_id='{user}'") == "1"
    finally:
        restart_service(stack, "exercise-catalog")

    user, token = funded_player(gateway)
    gate = stack["coins_gate"]
    gate.block()
    try:
        start = datetime.now(timezone.utc) + timedelta(seconds=5)
        body["start"].update(mode="AT_SCHEDULE", scheduledAt=start.isoformat())
        status, _, pending = request(path, "POST", body, token, str(uuid.uuid4()))
        assert status == 202, (status, pending)
        operation = str(uuid.UUID(pending["operationId"]))
        assert gate.held.wait(5)
        time.sleep(max(0, (start - datetime.now(timezone.utc)).total_seconds()) + 0.1)
    finally:
        gate.release()
    result = await_operation(gateway, token, operation, "FAILED")
    assert result["error"]["code"] == "scheduled_start_passed"
    assert sql(container, "test_challenge", f"SELECT count(*) FROM challenges WHERE creator_user_id='{user}'") == "0"
    assert sql(container, "test_coins", f"SELECT status FROM coin_holds WHERE user_id='{user}'") == "RELEASED"
    assert sql(container, "test_coins", f"SELECT available_balance,locked_balance FROM coin_wallets WHERE user_id='{user}'") == "10|0"
    print("OK insufficient funds, unavailable Catalog and elapsed start; verified both databases", flush=True)


def verify_contract_edges(gateway, container):
    player = fixture["register"](gateway, uuid.uuid4().hex + "@example.com")
    token = player["session"]["accessToken"]
    path = gateway + "/api/v1/challenges"
    key = str(uuid.uuid4())
    body = program("GROUP", 2)
    for day in body["days"]:
        day["tasks"].append({"position": 2, "exerciseId": 6, "variationId": 12, "metric": "DURATION", "targetValue": 30})
    assert request(path, "POST", body, token, key)[2]["error"]["code"] == "insufficient_coins"
    assert request(gateway + "/api/v1/coins/daily-reward/claims", "POST", token=token,
                   idempotency_key=str(uuid.uuid4()))[0] == 200
    assert request(path, "POST", body, token, key)[2]["error"]["code"] == "insufficient_coins"
    key = str(uuid.uuid4())
    status, _, result = request(path, "POST", body, token, key)
    assert status == 201, (status, result)
    challenge = str(uuid.UUID(result["challengeId"]))
    sql(container, "test_catalog", "UPDATE catalog_variations SET instructions='Updated instructions' WHERE id=12")
    assert sql(container, "test_challenge", f"""
        SELECT count(*) FROM challenge_tasks t JOIN challenge_days d ON d.id=t.challenge_day_id
         WHERE d.challenge_id='{challenge}' AND target_value=30 AND target_snapshot->>'metric'='DURATION'
           AND target_snapshot->>'unit'='SECOND' AND target_snapshot->>'value'='30'
           AND exercise_snapshot->>'instructions'<>'Updated instructions'""") == "2"
    for change in ("stake", "exercise"):
        changed = copy.deepcopy(body)
        if change == "stake": changed["stakeAmount"] = 20
        else: changed["days"][0]["tasks"][0]["exerciseId"] = 2
        assert request(path, "POST", changed, token, key)[2]["error"]["code"] == "idempotency_key_conflict"
    # Both mutations must be rejected by the PostgreSQL append-only trigger.
    task = sql(container, "test_challenge", f"SELECT t.id FROM challenge_tasks t JOIN challenge_days d ON t.challenge_day_id=d.id WHERE d.challenge_id='{challenge}' LIMIT 1")
    for statement in (f"UPDATE challenge_tasks SET target_value=42 WHERE id='{task}'", f"DELETE FROM challenge_tasks WHERE id='{task}'"):
        try:
            sql(container, "test_challenge", statement)
        except subprocess.CalledProcessError as error:
            assert "append-only" in error.stderr
        else:
            raise AssertionError("Immutable task was modified")
    print("OK repeat after top-up, both metrics, immutable snapshots and changed-payload conflicts", flush=True)


def verify_recovery(gateway, container, stack):
    user, token = funded_player(gateway)
    key = str(uuid.uuid4())
    body = program("GROUP", 1)
    path = gateway + "/api/v1/challenges"
    gate = stack["coins_gate"]
    gate.block()
    try:
        with ThreadPoolExecutor(max_workers=2) as pool:
            replies = list(pool.map(lambda _: request(path, "POST", body, token, key), range(2)))
        assert all(status == 202 for status, _, _ in replies), replies
        operation = str(uuid.UUID(replies[0][2]["operationId"]))
        assert replies[1][2]["operationId"] == operation
        assert gate.held.wait(5)
        assert sql(container, "test_coins", f"SELECT count(*) FROM coin_holds WHERE join_operation_id='{operation}'") == "1"
        for field in ("stake", "exercise"):
            changed = copy.deepcopy(body)
            if field == "stake":
                changed["stakeAmount"] = 20
            else:
                changed["days"][0]["tasks"][0]["exerciseId"] = 2
            assert request(path, "POST", changed, token, key)[2]["error"]["code"] == "idempotency_key_conflict"
        process = stack["challenge"][0]
        process.terminate()
        process.wait(timeout=20)
        catalog = stack["exercise-catalog"][0]
        catalog.terminate()
        catalog.wait(timeout=20)
    finally:
        gate.release()
    restart_service(stack, "challenge")
    completed = await_operation(gateway, token, operation, "SUCCEEDED")
    challenge = str(uuid.UUID(completed["result"]["challengeId"]))
    # The client lost the original response and Catalog is still offline.
    status, _, replay = request(path, "POST", body, token, key)
    assert status == 201 and replay == completed["result"]
    assert sql(container, "test_coins", f"SELECT count(*) FROM coin_ledger_entries WHERE challenge_id='{challenge}'") == "1"
    assert sql(container, "test_challenge", f"SELECT count(*) FROM challenge_participants WHERE challenge_id='{challenge}'") == "1"
    restart_service(stack, "exercise-catalog")

    # Recreate a lost RELEASE acknowledgement on the disposable Challenge side. Coins retains its actual result.
    expired = sql(container, "test_challenge", "SELECT id FROM challenge_creation_operations WHERE failure_code='scheduled_start_passed' LIMIT 1")
    assert expired
    sql(container, "test_challenge", f"UPDATE challenge_creation_operations SET state='RELEASING',next_attempt_at=now() WHERE id='{expired}'")
    deadline = time.monotonic() + 30
    while sql(container, "test_challenge", f"SELECT state FROM challenge_creation_operations WHERE id='{expired}'") != "FAILED":
        assert time.monotonic() < deadline
        time.sleep(0.5)
    expired_challenge = sql(container, "test_challenge", f"SELECT challenge_id FROM challenge_creation_operations WHERE id='{expired}'")
    assert sql(container, "test_coins", f"SELECT count(*) FROM coin_ledger_entries WHERE challenge_id='{expired_challenge}' AND entry_type='CHALLENGE_STAKE_RELEASE'") == "1"

    # A fixture with a reference to another challenge's hold must stay pending across process restart.
    foreign_hold = sql(container, "test_coins", f"SELECT id FROM coin_holds WHERE challenge_id='{challenge}'")
    sql(container, "test_challenge", f"""
        INSERT INTO challenge_creation_operations(id,creator_user_id,idempotency_key,request_fingerprint,challenge_id,
         publication_payload,state,hold_id,release_operation_id,failure_code,next_attempt_at)
        SELECT gen_random_uuid(), creator_user_id,gen_random_uuid(),request_fingerprint,gen_random_uuid(),publication_payload,
         'RELEASING',gen_random_uuid(),gen_random_uuid(),'scheduled_start_passed',now()+interval '1 hour'
         FROM challenge_creation_operations WHERE id='{operation}'""")
    # Keep the original reservation intact; only test data in Coins can provide an unrelated hold.
    foreign_op = sql(container, "test_challenge", f"SELECT id FROM challenge_creation_operations WHERE creator_user_id='{user}' AND state='RELEASING'")
    fixture_hold = sql(container, "test_challenge", f"SELECT hold_id FROM challenge_creation_operations WHERE id='{foreign_op}'")
    sql(container, "test_coins", f"""
        INSERT INTO coin_holds(id,user_id,challenge_id,join_operation_id,amount,status)
        SELECT '{fixture_hold}',user_id,gen_random_uuid(),gen_random_uuid(),amount,status FROM coin_holds WHERE id='{foreign_hold}'""")
    sql(container, "test_challenge", f"UPDATE challenge_creation_operations SET next_attempt_at=now() WHERE id='{foreign_op}'")
    deadline = time.monotonic() + 30
    while sql(container, "test_challenge", f"SELECT coalesce(review_reason,'') FROM challenge_creation_operations WHERE id='{foreign_op}'") != "hold_challenge_mismatch":
        assert time.monotonic() < deadline
        time.sleep(0.5)
    restart_service(stack, "challenge")
    assert request(gateway + "/api/v1/challenge-operations/" + foreign_op, token=token)[2]["status"] == "PENDING"
    foreign_key = sql(container, "test_challenge", f"SELECT idempotency_key FROM challenge_creation_operations WHERE id='{foreign_op}'")
    assert request(path, "POST", body, token, foreign_key)[0] == 202
    assert sql(container, "test_challenge", f"SELECT attempt_count,next_attempt_at IS NULL FROM challenge_creation_operations WHERE id='{foreign_op}'") == "1|t"
    print("OK concurrent publication, lost gRPC response, process restart, release replay and persistent manual review", flush=True)


def verify_finalization_commit(gateway, container, stack, fault, expire):
    _, token = funded_player(gateway)
    key = str(uuid.uuid4())
    body = program("GROUP", 1)
    start = datetime.now(timezone.utc) + timedelta(seconds=8 if expire else 120)
    body["start"].update(mode="AT_SCHEDULE", scheduledAt=start.isoformat())
    directory = stack["challenge"][2]
    signal = directory / fault
    offline = directory / "OFFLINE"
    path = gateway + "/api/v1/challenges"
    signal.touch()
    try:
        status, _, pending = request(path, "POST", body, token, key)
        assert status == 202 and offline.exists(), (status, pending, fault)
        operation = str(uuid.UUID(pending["operationId"]))
        stored = sql(container, "test_challenge",
                     f"SELECT challenge_id,state FROM challenge_creation_operations WHERE id='{operation}'")
        challenge, state = stored.split("|")
        challenge = str(uuid.UUID(challenge))
        committed = fault == "AFTER_COMMIT"
        assert state == ("SUCCEEDED" if committed else "RESERVED")
        def program_rows():
            return tuple(sql(container, "test_challenge", query) for query in (
                f"SELECT count(*) FROM challenges WHERE id='{challenge}'",
                f"SELECT count(*) FROM challenge_days WHERE challenge_id='{challenge}'",
                f"SELECT count(*) FROM challenge_tasks t JOIN challenge_days d ON d.id=t.challenge_day_id WHERE d.challenge_id='{challenge}'",
                f"SELECT count(*) FROM challenge_participants WHERE challenge_id='{challenge}'"))
        assert program_rows() == (str(int(committed)),) * 4
        if expire:
            time.sleep(max(0, (start - datetime.now(timezone.utc)).total_seconds()) + 0.1)
        def holds():
            return sql(container, "test_coins", f"SELECT status FROM coin_holds WHERE challenge_id='{challenge}'")
        def entries():
            return sql(container, "test_coins", f"SELECT entry_type FROM coin_ledger_entries WHERE challenge_id='{challenge}' ORDER BY entry_type")
        assert holds() == "ACTIVE" and entries() == "CHALLENGE_STAKE_LOCK"
    finally:
        signal.unlink(missing_ok=True)
        offline.unlink(missing_ok=True)
    result = await_operation(gateway, token, operation, "FAILED" if expire else "SUCCEEDED")
    status, _, replay = request(path, "POST", body, token, key)
    if expire:
        assert status == 409 and replay["error"]["code"] == result["error"]["code"] == "scheduled_start_passed"
        assert holds() == "RELEASED" and entries().splitlines() == ["CHALLENGE_STAKE_LOCK", "CHALLENGE_STAKE_RELEASE"]
    else:
        assert status == 201 and replay == result["result"] and replay["challengeId"] == challenge
        assert holds() == "ACTIVE" and entries() == "CHALLENGE_STAKE_LOCK"
    assert program_rows() == (str(int(not expire)),) * 4
    print(f"OK {fault}, expired={expire}: finalization, replay, hold and ledger", flush=True)


def verify(gateway, container, stack):
    for mode, days in (("HEAD_TO_HEAD", 1), ("GROUP", 7)):
        user, token = funded_player(gateway)
        key = str(uuid.uuid4())
        body = program(mode, days)
        status, _, result = request(gateway + "/api/v1/challenges", "POST", body, token, key)
        assert status == 201, (status, result)
        challenge = str(uuid.UUID(result["challengeId"]))
        assert result == {"challengeId": challenge, "status": "OPEN", "participationStatus": "JOINED"}
        operation = sql(container, "test_challenge", f"""
            SELECT id FROM challenge_creation_operations WHERE challenge_id='{challenge}' AND creator_user_id='{user}'
             AND state='SUCCEEDED' AND hold_id IS NOT NULL AND publication_payload->>'schemaVersion'='1'""")
        status, _, stored = request(gateway + "/api/v1/challenge-operations/" + operation, token=token)
        assert status == 200 and stored["result"] == result
        assert sql(container, "test_challenge", f"""
            SELECT count(*) FROM challenge_days d JOIN challenge_tasks t ON t.challenge_day_id=d.id
             WHERE challenge_id='{challenge}' AND exercise_id=3 AND variation_id=7 AND target_value=10
               AND target_snapshot->>'unit'='REP' AND length(exercise_snapshot->>'instructions')>0""") == str(days)
        assert sql(container, "test_challenge", f"""
            SELECT count(*) FROM challenge_participants WHERE challenge_id='{challenge}'
             AND user_id='{user}' AND status='JOINED' AND join_sequence=1""") == "1"
        assert sql(container, "test_coins", f"""
            SELECT count(*) FROM coin_holds WHERE challenge_id='{challenge}' AND user_id='{user}'
             AND join_operation_id='{operation}' AND status='ACTIVE' AND amount=10""") == "1"
        assert sql(container, "test_coins", f"""
            SELECT count(*) FROM coin_ledger_entries WHERE challenge_id='{challenge}' AND entry_type='CHALLENGE_STAKE_LOCK'
             AND available_delta=-10 AND locked_delta=10""") == "1"
        print(f"OK {mode}: {days} days, one author, one reservation and one ledger entry", flush=True)


    try:
        verify_contract_edges(gateway, container)
        verify_refusals(gateway, container, stack)
        verify_recovery(gateway, container, stack)
        for fault, expire in (("AFTER_COMMIT", False), ("BEFORE_COMMIT", False), ("BEFORE_COMMIT", True)):
            verify_finalization_commit(gateway, container, stack, fault, expire)
    finally:
        stack["coins_gate"].close()


if __name__ == "__main__":
    fixture["main"](sys.modules[__name__])
