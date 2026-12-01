"""Exercise the 022 maximum request; optionally keep the disposable 021 stack for USB tests."""

import argparse
import runpy
import sys
import uuid
from pathlib import Path

publication = runpy.run_path(str(Path(__file__).with_name("verify-challenge-publication-e2e.py")))
start_services = publication["start_services"]
fixture = publication["fixture"]


def verify(gateway, container, stack):
    gate = stack["coins_gate"]
    try:
        owner, token = publication["funded_player"](gateway)
        program = publication["program"]("GROUP", 30)
        for day in program["days"]:
            task = day["tasks"][0]
            day["tasks"] = [dict(task, position=i) for i in range(1, 11)]
        key = str(uuid.uuid4())
        for _ in range(2):
            status, _, reply = publication["request"](
                gateway + "/api/v1/challenges", "POST", program, token, key
            )
            assert status == 201, status
        challenge = str(uuid.UUID(reply["challengeId"]))
        sql = publication["sql"]
        assert sql(container, "test_challenge", f"""
            SELECT count(*) FROM challenge_tasks t JOIN challenge_days d
            ON t.challenge_day_id=d.id WHERE d.challenge_id='{challenge}'""") == "300"
        assert sql(container, "test_coins", f"""
            SELECT count(*) FROM coin_holds WHERE user_id='{owner}'""") == "1"
        assert sql(container, "test_challenge", f"""
            SELECT count(*) FROM challenges WHERE creator_user_id='{owner}'""") == "1"
        print(f"PASS: 300 tasks, repeated publication, one hold. Test Gateway: {gateway}", flush=True)
        if args.keep_open:
            print("Device fixture ready. Commands: hold, resume, counts, stop.", flush=True)
            for line in sys.stdin:
                command = line.strip()
                if command == "stop":
                    break
                if command == "hold":
                    gate.block()
                elif command == "resume":
                    gate.release()
                elif command == "counts":
                    print("Challenges:", sql(container, "test_challenge", "SELECT count(*) FROM challenges"),
                          "holds:", sql(container, "test_coins", "SELECT count(*) FROM coin_holds"), flush=True)
    finally:
        gate.close()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--keep-open", action="store_true")
    args = parser.parse_args()
    fixture["main"](sys.modules[__name__])
