"""Run specification 021 against packaged services and fresh, disposable PostgreSQL databases."""

import runpy
import sys
import uuid
from pathlib import Path

fixture = runpy.run_path(str(Path(__file__).with_name("verify-daily-reward-e2e.py")))
request = fixture["request_json"]
sql = fixture["sql"]


def start_services(container, directory, ports, environment, gateway_env):
    stack = {}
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
                "CHALLENGE_COINS_GRPC_PORT": str(ports["coins_grpc"]),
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


if __name__ == "__main__":
    fixture["main"](sys.modules[__name__])
