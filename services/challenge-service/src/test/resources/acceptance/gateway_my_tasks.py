"""Run after Maven verify. Uses packaged services, a shared test clock and disposable PostgreSQL."""
import argparse
import json
import runpy
import shutil
import sys
import time
import uuid
import urllib.request
from pathlib import Path

publication = runpy.run_path("scripts/verify-challenge-publication-e2e.py")
fixture = publication["fixture"]
request = fixture["request_json"]
TASKS = "/api/v1/challenges/me/tasks"
DUEL_START = "2026-12-10T16:05:00Z"
GROUP_START = "2026-12-11T16:05:00Z"
DEADLINE = "2026-12-12T16:05:00Z"


def set_time(directory, instant, container=None):
    if container:
        fixture["sql"](container, "test_challenge", f"update acceptance_clock set instant='{instant}'::timestamptz")
    pending = directory / "next-time"
    pending.write_text(instant, encoding="ascii")
    pending.replace(directory / "time")


def start_services(container, directory, ports, environment, gateway_env):
    set_time(directory, "2026-12-10T12:00:00Z")
    package = Path("io/github/returnaction/fitness/acceptance")
    driver = directory / "test-driver" / package
    driver.mkdir(parents=True)
    for probe in (Path("services/challenge-service/target/test-classes") / package).glob("MyTasksClockApplication*.class"):
        shutil.copy2(probe, driver)
    assert (driver / "MyTasksClockApplication.class").is_file()

    def test_environment(database):
        env = environment(database)
        if database == "test_challenge":
            # Challenge inserts the first retry time using SQL now(). PostgreSQL and Java
            # must share the fixture timeline, including for the initial reservation.
            fixture["sql"](container, database, """
                create table public.acceptance_clock (instant timestamptz not null);
                insert into public.acceptance_clock values ('2026-12-10T12:00:00Z');
                create function public.now() returns timestamptz stable language sql
                    as 'select instant from public.acceptance_clock';
                alter database test_challenge set search_path = public, pg_catalog;
                """)
            env.update(LOADER_MAIN="io.github.returnaction.fitness.acceptance.MyTasksClockApplication",
                       MY_TASKS_TEST_TIME=str(directory / "time"), SPRING_JPA_SHOW_SQL="true")
        return env

    return publication["start_services"](container, directory, ports, test_environment, gateway_env,
                                         resume_cron="-", refund_cron="-", start_cron="-")


def task(position, count, plank=False):
    return dict(position=position, exerciseId=6 if plank else 2, variationId=12 if plank else 4,
                metric="DURATION" if plank else "REPETITIONS", targetValue=count)


def program(title, duel):
    body = publication["program"]("HEAD_TO_HEAD" if duel else "GROUP", 2)
    body.update(title=title, stakeAmount=100)
    if not duel:
        body["start"].update(mode="AT_SCHEDULE", scheduledAt="2026-12-11T16:00:00Z")
        body["participants"].update(min=3, max=6)
    body["days"][0]["tasks"] = [task(1, 30, True)] if duel else [task(2, 60, True), task(1, 10)]
    body["days"][1]["tasks"] = [task(1, 20 if duel else 15)]
    return body


def capture(label, body):
    if args.capture:
        args.capture.mkdir(parents=True, exist_ok=True)
        (args.capture / f"my_tasks_{label}.json").write_text(
            json.dumps(body, indent=2, ensure_ascii=False) + "\n", encoding="utf8")


def verify(gateway, container, stack):
    _, env, directory = stack["challenge"]
    url = gateway + "/api/v1/challenges"
    direct = "http://127.0.0.1:" + env["SERVER_PORT"]
    sql = lambda query: fixture["sql"](container, "test_challenge", query)

    def get(path, token, host=gateway):
        code, _, body = request(host + path, token=token)
        assert code == 200, (code, body)
        return body

    def publish(body, token):
        code, _, reply = request(url, "POST", body, token, str(uuid.uuid4()))
        assert code == 201, (code, reply)
        return str(uuid.UUID(reply["challengeId"]))

    def join(group, token, key=None):
        code, _, reply = request(f"{url}/{group}/joins", "POST", token=token, idempotency_key=key or str(uuid.uuid4()))
        assert code == 200 and reply["participationStatus"] == "JOINED", (code, reply)
        return reply

    def assignments(token):
        page = get(TASKS, token)
        assert page["serverTime"] == (directory / "time").read_text()
        return {row["challengeId"]: row["currentDay"] for row in page["items"]}

    def personal(token):
        return {row["challengeId"]: row for row in get("/api/v1/challenges/me", token)["items"]}

    def card(group, token):
        return get("/api/v1/challenges/" + group, token)

    def start_day_one_uploads(challenge):
        # 032 requires an on-time authorization for every earlier task. The read-only
        # 028 fixture has no Video Proof, so prepare the committed pair of writes.
        sql(f"""
            with authorized as (
                insert into challenge_proof_authorizations
                    (id, operation_id, submission_id, participant_id, task_id,
                     upload_started_at, task_deadline_at, upload_deadline_at)
                select gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), p.id, t.id,
                       d.opens_at, d.deadline_at, d.deadline_at + interval '1 hour'
                from challenge_participants p
                join challenge_days d on d.challenge_id = p.challenge_id
                join challenge_tasks t on t.challenge_day_id = d.id
                where p.challenge_id = '{challenge}' and d.day_number = 1
                returning participant_id, task_id
            )
            update participant_task_states s set status = 'UNDER_REVIEW'
            from authorized a where s.participant_id = a.participant_id and s.task_id = a.task_id
            """)

    def catalog_reads():
        port = stack["exercise-catalog"][1]["SERVER_PORT"]
        with urllib.request.urlopen(f"http://127.0.0.1:{port}/actuator/prometheus", timeout=5) as response:
            return sum(float(line.split()[-1]) for line in response.read().decode().splitlines()
                       if line.startswith("http_server_requests_seconds_count{")
                       and 'uri="/api/v1/exercise-catalog"' in line)

    def state():
        return [sql(f"select row_to_json(t) from {table} t order by id") for table in
                ("challenges", "challenge_days", "challenge_tasks", "challenge_participants")]

    try:
        emails = [uuid.uuid4().hex + "@example.com" for _ in range(5)]
        users = [publication["funded_player"](gateway, email) for email in emails]
        (_, anna), (boris_id, boris), (vera_id, vera), (_, ilya), (_, earlier_author) = users
        fixture["sql"](container, "test_coins", "update coin_wallets set available_balance=1000")
        assert assignments(boris) == {}
        assert request(gateway + TASKS)[0] == request(direct + TASKS)[0] == 401
        for param in ("userId=" + vera_id, "limit=20", "cursor=" + str(uuid.uuid4())):
            code, _, error = request(gateway + TASKS + "?" + param, token=boris)
            assert code == 400 and error["error"]["code"] == "invalid_request"

        duel = publish(program("Duel with Anna", True), anna)
        assert personal(anna)[duel]["status"] == "OPEN" and personal(anna)[duel]["participationStatus"] == "JOINED"
        assert not assignments(anna)
        early = publish(program("Earlier duel", True), earlier_author)
        set_time(directory, "2026-12-10T15:05:00Z", container)
        join(early, ilya)
        set_time(directory, DUEL_START, container)
        key = str(uuid.uuid4())
        joined = join(duel, boris, key)
        assert join(duel, boris, key) == joined
        assert personal(boris)[duel]["participationStatus"] == "ACTIVE"
        assert list(assignments(boris)) == [duel] and len(assignments(boris)[duel]["tasks"]) == 1
        start_day_one_uploads(early)
        start_day_one_uploads(duel)
        group = publish(program("Evening group", False), boris)
        cancelled = publish(program("Under minimum", False), boris)
        join(group, vera)
        join(group, ilya)
        join(cancelled, vera)
        publication_reads = catalog_reads()
        assert publication_reads >= 4
        set_time(directory, "2026-12-11T16:02:00Z", container)
        assert list(assignments(boris)) == [duel]
        set_time(directory, GROUP_START, container)
        worker = directory / "second"
        worker.mkdir()
        port = fixture["free_port"]()
        env2 = dict(env, SERVER_PORT=str(port), CHALLENGE_GRPC_PORT=str(fixture["free_port"]()),
                    CHALLENGE_START_CRON="*/2 * * * * *")
        process = fixture["start"]("challenge-service", env2, worker, directory / "test-driver")
        fixture["await_health"](port, process, worker / "challenge-service.log")
        for _ in range(60):
            if sql(f"select status from challenges where id='{cancelled}'") == "CANCELLED" and group in assignments(vera):
                break
            time.sleep(0.5)
        assert personal(boris)[cancelled]["status"] == "CANCELLED" and cancelled not in assignments(boris)
        vera_page = get(TASKS, vera)
        capture("vera", vera_page)
        set_time(directory, "2026-12-11T17:00:00Z", container)
        before = state()
        log = directory / "challenge-service.log"
        with log.open("rb") as stream:
            offset = stream.seek(0, 2)
        page = get(TASKS, boris)
        capture("boris", page)
        with log.open("rb") as stream:
            stream.seek(offset)
            selects = [line for line in stream if b"Hibernate:" in line]
        assert len(selects) == 1 and b"select " in selects[0] and b"challenge_tasks" in selects[0], selects
        # Run the emitted SQL with its original bind values in this disposable database.
        query = selects[0].decode().split("Hibernate:", 1)[1].strip()
        for value in (str(uuid.UUID(boris_id)), page["serverTime"], page["serverTime"]):
            query = query.replace("?", f"'{value}'", 1)
        plan, = json.loads(sql("explain (analyze, format json) " + query))
        size = len(json.dumps(page, separators=(",", ":"), ensure_ascii=False).encode())
        print(f"My Tasks: 3 rows, JSON {size} bytes, PostgreSQL {plan['Execution Time']} ms", flush=True)
        assert get(TASKS, boris) == get(TASKS, boris, f"http://127.0.0.1:{port}") == page
        assert before == state()
        groups = assignments(boris)
        assert list(groups) == sorted([duel, group]) and list(assignments(ilya)) == [early, group]
        assert groups[duel]["dayNumber"] == 2 and groups[group]["dayNumber"] == 1
        assert groups[group]["opensAt"] == GROUP_START and all(day["deadlineAt"] == DEADLINE for day in groups.values())
        assert [x["position"] for x in groups[group]["tasks"]] == [1, 2]
        assert [x["target"]["value"] for x in groups[group]["tasks"]] == [10, 60]
        grip, plank = groups[group]["tasks"]
        other_grip, = groups[duel]["tasks"]
        assert other_grip["target"]["value"] == 20 and other_grip["taskId"] != grip["taskId"]
        assert grip["exerciseId"] == other_grip["exerciseId"] == 2 and grip["variationId"] == other_grip["variationId"] == 4
        assert plank["target"] == dict(metric="DURATION", value=60, unit="SECOND")
        assert assignments(anna) == {duel: groups[duel]} and list(assignments(vera)) == [group]
        # Compare actual published snapshots with both public and personal representations.
        for challenge, day in groups.items():
            published = card(challenge, vera)["days"][day["dayNumber"]-1]
            assert published == day
            for item in day["tasks"]:
                ident = str(uuid.UUID(item["taskId"]))
                snapshot, target = json.loads(sql(f"select json_build_array(exercise_snapshot,target_snapshot) "
                                                  f"from challenge_tasks where id='{ident}'"))
                assert item["instructions"] == snapshot["instructions"] and item["target"] == target
        group_card = card(group, boris)
        capture("program", group_card)
        day_two = group_card["days"][1]
        offline = directory / "OFFLINE"
        offline.touch()
        try:
            code, _, error = request(gateway + TASKS, token=boris)
            assert code == 503 and error["error"]["code"] == "service_unavailable"
        finally:
            offline.unlink()
        assert assignments(boris) == groups
        start_day_one_uploads(group)
        for instant in ["2026-12-12T07:00:00Z", "2026-12-12T16:04:59.999999Z", "2026-12-12T16:04:59.999999900Z"]:
            set_time(directory, instant, container)
            assert assignments(boris) == groups
        set_time(directory, DEADLINE, container)
        assert assignments(boris) == {group: day_two}
        capture("next_day", get(TASKS, boris))
        assert day_two["tasks"][0]["target"]["value"] == 15 and day_two["tasks"][0]["taskId"] != grip["taskId"]
        set_time(directory, "2026-12-13T16:05:00Z", container)
        assert assignments(boris) == {}
        assert catalog_reads() == publication_reads
        print("PASS B01-B20 HTTP, one SQL SELECT, persisted snapshots and two Challenge instances", flush=True)
        if args.device:
            set_time(directory, "2026-12-12T16:04:00Z", container)
            # Disposable test accounts only. The device harness reads from the private temporary directory.
            meta = directory / "device.json"
            meta.write_text(json.dumps(dict(gateway=gateway, boris=emails[1], vera=emails[2],
                                              password=fixture["TEST_PASSWORD"])), encoding="utf8")
            print("Device fixture ready:", directory, flush=True)
            while not (directory / "device-done").exists():
                time.sleep(1)
    finally:
        stack["coins_gate"].close()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--capture", type=Path, help="Save the test player's successful B07 response for Flutter")
    parser.add_argument("--device", action="store_true", help="Keep the disposable stack for Android acceptance")
    args = parser.parse_args()
    fixture["main"](sys.modules[__name__])
