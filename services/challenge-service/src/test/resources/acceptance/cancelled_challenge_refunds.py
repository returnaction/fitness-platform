"""Exercise scheduled start, cancellation and stake refunds through the packaged services."""

import runpy
import sys
import time
import uuid
from datetime import datetime, timedelta, timezone
from functools import partial

publication = runpy.run_path("scripts/verify-challenge-publication-e2e.py")
fixture = publication["fixture"]
start_services = partial(publication["start_services"], resume_cron="-", refund_cron="*/5 * * * * *")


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
        author, author_token = publication["funded_player"](gateway)
        player_email = uuid.uuid4().hex + "@example.com"
        player, player_token = publication["funded_player"](gateway, player_email)
        observer = fixture["register"](gateway, uuid.uuid4().hex + "@example.com")["session"]["accessToken"]
        # Set the two starting balances before either user has a hold in this disposable database.
        sql(container, "test_coins", f"""UPDATE coin_wallets SET available_balance=CASE
            WHEN user_id='{author}' THEN 200 ELSE 130 END WHERE user_id IN ('{author}', '{player}')""")
        url = gateway + "/api/v1/challenges"
        other = publication["program"]("GROUP", 1)
        other["stakeAmount"] = 40
        other["participants"]["min"] = 2
        other["start"].update(mode="AT_SCHEDULE", scheduledAt=(datetime.now(timezone.utc) + timedelta(minutes=10)).isoformat())
        code, _, other_created = request(url, "POST", other, author_token, str(uuid.uuid4()))
        assert code == 201, other_created
        other_group = str(uuid.UUID(other_created["challengeId"]))
        program = publication["program"]("GROUP", 1)
        program["stakeAmount"] = 100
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
        gate.block()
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

        wait_for(movements, "2")
        assert gate.held.is_set()
        time.sleep(2.5)  # The Challenge client in this fixture has a two-second RPC deadline.
        assert refunds("PENDING") == "2"
        check_cancelled(author_token, "PENDING", True)
        check_cancelled(player_token, "PENDING", False)
        assert group not in page("/me", observer) and group not in page("", observer)
        code, _, denied = request(f"{url}/{group}", token=observer)
        assert code == 409 and denied["error"]["code"] == "recruitment_closed"
        assert (balances(author), balances(player)) == ("160|40", "130|0")
        first_worker = stack["challenge"][0]
        first_worker.terminate()
        first_worker.wait(timeout=20)
        # Delay just the player's retry in the disposable DB so both GETs see a stable mixed state.
        sql(container, "test_challenge", f"""UPDATE challenge_participants SET refund_next_attempt_at=now()+interval '10 minutes'
            {scope} AND user_id='{player}'""")
        gate.release()
        publication["restart_service"](stack, "challenge")
        wait_for(lambda: refunds("REFUNDED"), "1")
        check_cancelled(author_token, "REFUNDED", True)
        check_cancelled(player_token, "PENDING", False)
        sql(container, "test_challenge", f"UPDATE challenge_participants SET refund_next_attempt_at=now() {scope} AND user_id='{player}'")
        wait_for(lambda: refunds("REFUNDED"), "2")
        code, _, session = request(gateway + "/api/v1/auth/login", "POST",
                                   {"email": player_email, "password": fixture["TEST_PASSWORD"]})
        assert code == 200
        player_token = session["accessToken"]
        check_cancelled(player_token, "REFUNDED", False)
        print("OK Gateway: personal refunds in /me and detail, observer denied, access preserved after login", flush=True)
        assert movements() == "2"
        assert (balances(author), balances(player)) == ("160|40", "130|0")
        assert sql(container, "test_coins", f"SELECT status,amount FROM coin_holds WHERE challenge_id='{other_group}'") == "ACTIVE|40"
        commands = sql(container, "test_challenge", f"SELECT refund_operation_id FROM challenge_participants {scope} ORDER BY 1")
        assert sql(container, "test_coins", f"SELECT id FROM coin_stake_operations {scope} AND kind='RELEASE' ORDER BY 1") == commands
        assert request(url, "POST", program, author_token, author_key)[2] == published
        assert request(join_url, "POST", token=player_token, idempotency_key=player_key)[2] == participation
        print("OK lost Coins replies: two wallets credited, both refunds confirmed on retry, two ledger entries", flush=True)

        joined, _, _ = request(f"{url}/{other_group}/joins", "POST", token=player_token, idempotency_key=str(uuid.uuid4()))
        assert joined == 200
        before_start = balances(author), balances(player)
        sql(container, "test_challenge", f"UPDATE challenges SET scheduled_start_at=now() WHERE id='{other_group}'")
        wait_for(lambda: sql(container, "test_challenge", f"SELECT status FROM challenges WHERE id='{other_group}'"), "ACTIVE")
        active = page("/me", player_token)[other_group]
        code, _, card = request(f"{url}/{other_group}", token=player_token)
        assert code == 200 and active["participationStatus"] == "ACTIVE"
        for view in (active, card):
            assert view["status"] == "ACTIVE" and "myRefundStatus" not in view
            assert not view.get("insufficientParticipantsAtStart", False)
        first_day = card["days"][0]
        started = datetime.fromisoformat(sql(container, "test_challenge", f"SELECT started_at FROM challenges WHERE id='{other_group}'"))
        assert datetime.fromisoformat(first_day["opensAt"]) == started
        assert datetime.fromisoformat(first_day["deadlineAt"]) == started + timedelta(hours=24)
        assert (balances(author), balances(player)) == before_start
        assert sql(container, "test_challenge", f"""SELECT count(*) FROM challenge_days d JOIN challenges c ON c.id=d.challenge_id
            WHERE c.id='{other_group}' AND d.opens_at=c.started_at AND d.deadline_at=d.opens_at + interval '24 hours'""") == "1"
        print("OK scheduled start: first day opened and both stakes stayed reserved", flush=True)
    finally:
        gate.close()


if __name__ == "__main__":
    fixture["main"](sys.modules[__name__])
