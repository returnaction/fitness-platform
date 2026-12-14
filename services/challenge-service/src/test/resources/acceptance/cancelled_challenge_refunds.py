"""Exercise scheduled start, cancellation and stake refunds through the packaged services."""

import runpy
import socket
import sys
import time
import uuid
from datetime import datetime, timedelta, timezone
from functools import partial

publication = runpy.run_path("scripts/verify-challenge-publication-e2e.py")
fixture = publication["fixture"]
start_services = partial(publication["start_services"], resume_cron="-", refund_cron="-")


def start_refund_worker(stack, coins_port=None):
    _, primary_env, directory = stack["challenge"]
    port = fixture["free_port"]()
    env = dict(primary_env, SERVER_PORT=str(port), CHALLENGE_GRPC_PORT=str(fixture["free_port"]()),
               CHALLENGE_REFUND_CRON="*/2 * * * * *")
    if coins_port is not None:
        env["CHALLENGE_COINS_GRPC_PORT"] = str(coins_port)
    worker_logs = directory / "refund-worker"
    worker_logs.mkdir(exist_ok=True)
    process = fixture["start"]("challenge-service", env, worker_logs, directory / "test-driver")
    fixture["await_health"](port, process, worker_logs / "challenge-service.log")
    return process


def wait_for(read, expected):
    deadline = time.monotonic() + 60
    while time.monotonic() < deadline:
        actual = read()
        if actual == expected:
            return
        time.sleep(0.25)
    raise AssertionError(f"Expected {expected}, got {actual}")


def verify(gateway, container, stack):
    sql = fixture["sql"]
    request = fixture["request_json"]
    gate = stack["coins_gate"]
    try:
        author_email = uuid.uuid4().hex + "@example.com"
        author, author_token = publication["funded_player"](gateway, author_email)
        player_email = uuid.uuid4().hex + "@example.com"
        player, player_token = publication["funded_player"](gateway, player_email)
        third, observer = publication["funded_player"](gateway)
        # Set the two starting balances before either user has a hold in this disposable database.
        sql(container, "test_coins", f"""UPDATE coin_wallets SET available_balance=CASE
            WHEN user_id='{author}' THEN 200 ELSE 130 END WHERE user_id IN ('{author}', '{player}')""")
        url = gateway + "/api/v1/challenges"
        other = publication["program"]("GROUP", 7)
        other["stakeAmount"] = 40
        other["participants"].update(min=3, max=6)
        other["start"].update(mode="AT_SCHEDULE", scheduledAt=(datetime.now(timezone.utc) + timedelta(minutes=10)).isoformat())
        code, _, other_created = request(url, "POST", other, author_token, str(uuid.uuid4()))
        assert code == 201, other_created
        other_group = str(uuid.UUID(other_created["challengeId"]))
        program = publication["program"]("GROUP", 1)
        program["stakeAmount"] = 100
        program["participants"]["max"] = 10
        program["start"].update(mode="AT_SCHEDULE", scheduledAt=(datetime.now(timezone.utc) + timedelta(minutes=5)).isoformat())
        author_key, player_key = str(uuid.uuid4()), str(uuid.uuid4())
        created, _, published = request(url, "POST", program, author_token, author_key)
        assert created == 201, published
        group = str(uuid.UUID(published["challengeId"]))
        join_url = f"{url}/{group}/joins"
        joined, _, participation = request(join_url, "POST", token=player_token, idempotency_key=player_key)
        assert joined == 200 and participation["participationStatus"] == "JOINED"

        def balances(user):
            return sql(container, "test_coins", f"SELECT available_balance,locked_balance FROM coin_wallets WHERE user_id='{user}'")

        assert (balances(author), balances(player)) == ("60|140", "30|100")
        # Move the cutoff to the present. Challenge makes the decision on its next scheduled check.
        sql(container, "test_challenge", f"UPDATE challenges SET scheduled_start_at=now() WHERE id='{group}'")
        wait_for(lambda: sql(container, "test_challenge", f"SELECT status,cancellation_reason FROM challenges WHERE id='{group}'"),
                 "CANCELLED|INSUFFICIENT_PARTICIPANTS")
        scope = f"WHERE challenge_id='{group}'"
        def refunds(status):
            return sql(container, "test_challenge", f"SELECT count(*) FROM challenge_participants {scope} AND refund_status='{status}'")
        def movements():
            return sql(container, "test_coins", f"SELECT count(*) FROM coin_ledger_entries {scope} AND entry_type='CHALLENGE_STAKE_RELEASE'")

        def page(path, token):
            code, _, result = request(url + path, token=token)
            assert code == 200 and result["nextCursor"] is None
            return {row["challengeId"]: row for row in result["items"]}

        def check_cancelled(token, expected_refund, is_creator):
            row = page("/me", token)[group]
            code, _, card = request(f"{url}/{group}", token=token)
            assert code == 200
            for view in (row, card):
                assert view["status"] == "CANCELLED" and view["insufficientParticipantsAtStart"] is True
                assert view["myRefundStatus"] == expected_refund and view["stakeAmount"] == 100
                assert view["joined"] == 2 and view["startMode"] == "AT_SCHEDULE"
            assert row["isCreator"] is is_creator and row["participationStatus"] == "JOINED"
            assert card["minParticipants"] == 3 and [p["isCreator"] for p in card["participants"]] == [True, False]
            assert all(day["opensAt"] is None and day["deadlineAt"] is None for day in card["days"])

        assert refunds("PENDING") == "2" and movements() == "0"
        check_cancelled(author_token, "PENDING", True)
        check_cancelled(player_token, "PENDING", False)
        assert group not in page("/me", observer) and group not in page("", observer)
        code, _, denied = request(f"{url}/{group}", token=observer)
        assert code == 409 and denied["error"]["code"] == "recruitment_closed"
        publication["restart_service"](stack, "challenge")
        assert refunds("PENDING") == "2" and movements() == "0"
        # This port accepts TCP but cannot forward an RPC to Coins.
        with socket.socket() as disconnected:
            disconnected.bind(("127.0.0.1", 0))
            disconnected.listen()
            worker = start_refund_worker(stack, disconnected.getsockname()[1])
            wait_for(lambda: sql(container, "test_challenge", f"""SELECT count(*) FROM challenge_participants
                {scope} AND refund_status='PENDING' AND refund_next_attempt_at > updated_at"""), "2")
            worker.kill()
            worker.wait(timeout=20)
        assert movements() == "0" and (balances(author), balances(player)) == ("60|140", "30|100")
        # Let the author finish first. Lose the reply only for the player's actual Coins call.
        sql(container, "test_challenge", f"""UPDATE challenge_participants SET refund_next_attempt_at=now()+interval '10 minutes'
            {scope} AND user_id='{player}'""")
        worker = start_refund_worker(stack)
        wait_for(lambda: refunds("REFUNDED"), "1")
        assert movements() == "1" and (balances(author), balances(player)) == ("160|40", "30|100")
        gate.block()
        sql(container, "test_challenge", f"UPDATE challenge_participants SET refund_next_attempt_at=now() {scope} AND user_id='{player}'")
        wait_for(movements, "2")
        assert gate.held.wait(5)
        check_cancelled(author_token, "REFUNDED", True)
        check_cancelled(player_token, "PENDING", False)
        assert (balances(author), balances(player)) == ("160|40", "130|0")
        worker.kill()
        worker.wait(timeout=20)
        gate.release()
        stack["challenge"][1]["CHALLENGE_REFUND_CRON"] = "*/2 * * * * *"
        publication["restart_service"](stack, "challenge")
        wait_for(lambda: refunds("REFUNDED"), "2")
        for email, creator in [(author_email, True), (player_email, False)]:
            code, _, session = request(gateway + "/api/v1/auth/login", "POST",
                                       {"email": email, "password": fixture["TEST_PASSWORD"]})
            assert code == 200
            check_cancelled(session["accessToken"], "REFUNDED", creator)
            if creator:
                author_token = session["accessToken"]
            else:
                player_token = session["accessToken"]
        print("OK Gateway: personal refunds in /me and detail, observer denied, access preserved after login", flush=True)
        assert movements() == "2"
        assert (balances(author), balances(player)) == ("160|40", "130|0")
        assert sql(container, "test_coins", f"SELECT status,amount FROM coin_holds WHERE challenge_id='{other_group}'") == "ACTIVE|40"
        commands = sql(container, "test_challenge", f"SELECT refund_operation_id FROM challenge_participants {scope} ORDER BY 1")
        assert sql(container, "test_coins", f"SELECT id FROM coin_stake_operations {scope} AND kind='RELEASE' ORDER BY 1") == commands
        for user in [author, player]:
            assert sql(container, "test_coins", f"""SELECT count(*),sum(available_delta),sum(locked_delta)
                FROM coin_ledger_entries {scope} AND user_id='{user}' AND entry_type='CHALLENGE_STAKE_RELEASE'""") == "1|100|-100"
        assert request(url, "POST", program, author_token, author_key)[2] == published
        assert request(join_url, "POST", token=player_token, idempotency_key=player_key)[2] == participation
        print("OK lost Coins replies: two wallets credited, both refunds confirmed on retry, two ledger entries", flush=True)

        sql(container, "test_coins", f"UPDATE coin_wallets SET available_balance=40 WHERE user_id='{third}'")
        for token in [player_token, observer]:
            joined, _, _ = request(f"{url}/{other_group}/joins", "POST", token=token, idempotency_key=str(uuid.uuid4()))
            assert joined == 200
        before_start = balances(author), balances(player)
        start_refund_worker(stack)
        sql(container, "test_challenge", f"UPDATE challenges SET scheduled_start_at=now()-interval '5 minutes' WHERE id='{other_group}'")
        wait_for(lambda: sql(container, "test_challenge", f"SELECT status FROM challenges WHERE id='{other_group}'"), "ACTIVE")
        active = page("/me", player_token)[other_group]
        code, _, card = request(f"{url}/{other_group}", token=player_token)
        assert code == 200 and active["participationStatus"] == "ACTIVE"
        for view in (active, card):
            assert view["status"] == "ACTIVE" and "myRefundStatus" not in view
            assert not view.get("insufficientParticipantsAtStart", False)
        started = datetime.fromisoformat(sql(container, "test_challenge", f"SELECT started_at FROM challenges WHERE id='{other_group}'"))
        assert started >= datetime.fromisoformat(card["scheduledAt"]) + timedelta(minutes=5)
        assert card["joined"] == 3 and card["maxParticipants"] == 6 and len(card["days"]) == 7
        for number, day in enumerate(card["days"], 1):
            assert day["dayNumber"] == number
            assert datetime.fromisoformat(day["opensAt"]) == started + timedelta(days=number-1)
            assert datetime.fromisoformat(day["deadlineAt"]) == started + timedelta(days=number)
        publication["restart_service"](stack, "challenge")
        assert request(f"{url}/{other_group}", token=player_token)[2] == card
        assert (balances(author), balances(player)) == before_start
        assert sql(container, "test_coins", f"SELECT count(*) FROM coin_holds WHERE challenge_id='{other_group}' AND status='ACTIVE' AND amount=40") == "3"
        print("OK two Challenge processes: late start with 3 of 6, seven deadlines and three holds preserved after restart", flush=True)
    finally:
        gate.close()


if __name__ == "__main__":
    fixture["main"](sys.modules[__name__])
