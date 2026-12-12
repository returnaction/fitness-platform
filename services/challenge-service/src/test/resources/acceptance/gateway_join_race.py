"""After Maven verify, run this file with Python from the repository root."""

import json
import runpy
import subprocess
import sys
import time
import uuid
from collections import Counter
from concurrent.futures import FIRST_COMPLETED, ThreadPoolExecutor, wait
from pathlib import Path

publication = runpy.run_path("scripts/verify-challenge-publication-e2e.py")
fixture = publication["fixture"]


def start_services(container, directory, ports, environment, gateway_env):
    def test_environment(database):
        env = environment(database)
        if database == "test_challenge":
            # Resume the worker explicitly after observing the pending operation.
            env["SPRING_APPLICATION_JSON"] = json.dumps({
                "challenge.resume-pending-operations.cron": "-", "challenge.coins-grpc.deadline-seconds": 7,
            })
        return env

    return publication["start_services"](container, directory, ports, test_environment, gateway_env)


def verify(gateway, container, stack):
    gate = stack["coins_gate"]
    try:
        race(gateway, container, stack)
    finally:
        gate.close()


def race(gateway, container, stack):
    def query(database, statement):
        return publication["sql"](container, database, statement)

    def coins(statement):
        return query("test_coins", statement)

    def challenge(statement):
        return query("test_challenge", statement)

    def request(path, token, method="GET", body=None, key=None):
        status, _, result = fixture["request_json"](gateway + "/api/v1/" + path, method, body, token, key)
        print(method, path, key or "", status, json.dumps(result), flush=True)
        return status, result

    def player():
        account = fixture["register"](gateway, uuid.uuid4().hex + "@example.com")
        user = account["user"]["id"]
        coins(f"update coin_wallets set available_balance=130 where user_id='{user}'")
        assert wallet(user) == "130|0"
        return user, account["session"]["accessToken"]

    def wallet(user):
        return coins(f"select available_balance,locked_balance from coin_wallets where user_id='{user}'")

    author, author_token = player()
    tokens = dict([player(), player()])
    late_user, late_token = player()
    keys = {user: str(uuid.uuid4()) for user in tokens}
    duel = publication["program"]("HEAD_TO_HEAD", 1)
    duel["stakeAmount"] = 100
    status, created = request("challenges", author_token, "POST", duel, str(uuid.uuid4()))
    assert status == 201
    group = created["challengeId"]
    scope = f"where challenge_id='{group}'"

    def join(user):
        return request(f"challenges/{group}/joins", tokens[user], "POST", key=keys[user])

    # Keep the release transaction open until the test has blocked downstream replies.
    coins("""create table allow_release (ready boolean);
        create function wait_for_release() returns trigger language plpgsql as $$
        declare deadline timestamptz := clock_timestamp() + interval '15 seconds';
        begin
          while not exists(select 1 from allow_release) loop
            if clock_timestamp() >= deadline then raise exception 'test release gate timed out'; end if;
            perform pg_sleep(0.03);
          end loop;
          return new;
        end $$;
        create trigger wait_for_release before update on coin_holds
        for each row when (new.status='RELEASED') execute function wait_for_release()""")

    coins_pid = next(proc.pid for proc, log in fixture["PROCESSES"] if Path(log.name).name == "coins-service.log")
    handler = "io.github.returnaction.fitness.coins.stake.grpc.ChallengeCoinReservationGrpcService"
    subprocess.run(["jcmd", str(coins_pid), "JFR.start", "name=joinRace", "settings=none",
                    "+jdk.MethodTrace#enabled=true", "+jdk.MethodTrace#filter=" + handler +
                    "::reserveCoinsForParticipation;" + handler + "::releaseReservedCoins"], check=True)
    gate = stack["coins_gate"]
    with ThreadPoolExecutor(2) as pool:
        gate.block()
        try:
            requests = {pool.submit(join, user): user for user in tokens}
            deadline = time.monotonic() + 6
            while coins(f"select count(*) from coin_holds {scope} and status='ACTIVE'") != "3":
                assert time.monotonic() < deadline, "Both players must reserve before the seat decision"
                time.sleep(0.05)
            gate.release()
            done, pending = wait(requests, timeout=6, return_when=FIRST_COMPLETED)
            assert len(done) == len(pending) == 1
            success, deferred = done.pop(), pending.pop()
            winner, loser = requests[success], requests[deferred]
            assert success.result() == (200, {"challengeId": group, "participationStatus": "JOINED"})
            gate.block()
            coins("insert into allow_release values(true)")
            status, operation = deferred.result(timeout=12)
            assert status == 202 and operation["status"] == "PENDING"
            path = "challenge-operations/" + operation["operationId"]
            assert request(path, tokens[loser]) == (200, {"operationId": operation["operationId"], "status": "PENDING"})
            assert coins(f"select status from coin_holds {scope} and user_id='{loser}'") == "RELEASED"
            for token in [author_token, tokens[winner]]:
                status, personal = request("challenges/me", token)
                assert status == 200 and [(item["challengeId"], item["status"]) for item in personal["items"]] == [(group, "ACTIVE")]
                status, card = request(f"challenges/{group}", token)
                assert status == 200 and card["status"] == "ACTIVE" and card["stakeAmount"] * card["joined"] == 200
                assert card["days"][0]["opensAt"] and card["days"][0]["deadlineAt"]
            status, refused = request(f"challenges/{group}/joins", late_token, "POST", key=str(uuid.uuid4()))
            assert status == 409 and refused["error"]["code"] == "recruitment_closed" and wallet(late_user) == "130|0"
        finally:
            gate.release()

    stack["challenge"][1].pop("SPRING_APPLICATION_JSON")
    publication["restart_service"](stack, "challenge")
    publication["await_operation"](gateway, tokens[loser], operation["operationId"], "FAILED")
    status, failed = request(path, tokens[loser])
    assert status == 200 and failed["error"]["code"] == "challenge_full"
    columns = "id,operation_id,user_id,entry_type,available_delta,locked_delta"
    statement = f"select {columns} from coin_ledger_entries {scope} order by id"
    ledger = coins(statement)
    print("ledger before replay", ledger, sep="\n")
    assert sorted(row.split("|")[2:] for row in ledger.splitlines()) == sorted([
        [author, "CHALLENGE_STAKE_LOCK", "-100", "100"], [winner, "CHALLENGE_STAKE_LOCK", "-100", "100"],
        [loser, "CHALLENGE_STAKE_LOCK", "-100", "100"], [loser, "CHALLENGE_STAKE_RELEASE", "100", "-100"],
    ])
    assert join(winner) == success.result()
    status, refusal = join(loser)
    assert status == 409 and refusal["error"]["code"] == "challenge_full"
    replayed = coins(statement)
    print("ledger after replay", replayed, sep="\n")
    assert replayed == ledger
    members = challenge(f"select user_id from challenge_participants {scope} order by join_sequence").splitlines()
    print("members", members, "winner", winner, wallet(winner), "loser", loser, wallet(loser))
    assert members == [author, winner] and wallet(winner) == "30|100" and wallet(loser) == "130|0"
    print("operations", challenge(f"select user_id,id,release_operation_id,status from challenge_join_operations {scope}"))
    holds = coins(f"select user_id,status,amount from coin_holds {scope}").splitlines()
    assert sorted(holds) == sorted([f"{author}|ACTIVE|100", f"{winner}|ACTIVE|100", f"{loser}|RELEASED|100"])
    recording = stack["challenge"][2] / "race.jfr"
    subprocess.run(["jcmd", str(coins_pid), "JFR.stop", "name=joinRace", f"filename={recording}"], check=True)
    events = subprocess.check_output(["jfr", "print", "--json", "--events", "jdk.MethodTrace", str(recording)])
    calls = Counter(e["values"]["method"]["name"] for e in json.loads(events)["recording"]["events"])
    print("Coins RPC", calls)
    assert calls == {"reserveCoinsForParticipation": 2, "releaseReservedCoins": 2}


if __name__ == "__main__":
    fixture["main"](sys.modules[__name__])
