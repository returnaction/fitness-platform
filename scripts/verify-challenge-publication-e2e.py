"""Run specification 021 against packaged services and fresh, disposable PostgreSQL databases."""

import runpy
import sys
import time
from datetime import datetime, timedelta, timezone
import uuid
from pathlib import Path

fixture = runpy.run_path(str(Path(__file__).with_name("verify-daily-reward-e2e.py")))
request = fixture["request_json"]
sql = fixture["sql"]


def start_services(container, directory, ports, environment, gateway_env):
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
            env.update({
                "CHALLENGE_CATALOG_BASE_URL": gateway_env["EXERCISE_CATALOG_HTTP_BASE_URL"],
                "CHALLENGE_COINS_GRPC_HOST": "localhost",
                "CHALLENGE_COINS_GRPC_PORT": str(proxy_port),
                "CHALLENGE_COINS_GRPC_DEADLINE_SECONDS": "2",
                "CHALLENGE_COINS_GRPC_TRUST_CERTIFICATE": str(directory / "ca.crt"),
                "CHALLENGE_COINS_GRPC_CERTIFICATE": str(directory / "challenge.crt"),
                "CHALLENGE_COINS_GRPC_PRIVATE_KEY": str(directory / "challenge.key"),
            })
        app = service + "-service"
        process = fixture["start"](app, env, directory)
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


def funded_player(gateway):
    player = fixture["register"](gateway, uuid.uuid4().hex + "@example.com")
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
    process = fixture["start"](app, env, directory)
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
    assert request(path, "POST", body, token, str(uuid.uuid4()))[0] == 201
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
        verify_refusals(gateway, container, stack)
    finally:
        stack["coins_gate"].close()


if __name__ == "__main__":
    fixture["main"](sys.modules[__name__])
