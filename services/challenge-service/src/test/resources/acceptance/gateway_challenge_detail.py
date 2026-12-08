"""After Maven verify, run from the repo root against disposable PostgreSQL and packaged services."""

import json
import os
import re
import runpy
import shutil
import socket
import subprocess
import time
import urllib.error
import urllib.request
import uuid
from functools import partial
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from threading import Thread
from types import SimpleNamespace
from unittest.mock import patch

publication = runpy.run_path("scripts/verify-challenge-publication-e2e.py")
fixture = publication["fixture"]
request = fixture["request_json"]


def start_with_accounts_probe(service, env, directory, loader_path=None, *, profiles_socket):
    if service == "accounts-service":
        package = Path("io/github/returnaction/fitness/accounts/profile/grpc")
        source = fixture["ROOT"] / "services/accounts-service/target/test-classes" / package
        loader_path = directory / "probe-classes"
        classes = loader_path / package
        classes.mkdir(parents=True)
        for file in source.glob("ProfileBatchProbe*.class"):
            shutil.copyfile(file, classes / file.name)
        assert (classes / "ProfileBatchProbe.class").exists(), "Compile Accounts tests first"
        env.update(PROFILE_PROBE_DIR=str(directory), LOADER_MAIN=".".join(package.parts) + ".ProfileBatchProbe")
        (directory / "fault").write_text("", encoding="ascii")
        (directory / "observations").touch()
        env["ACCOUNTS_PUBLIC_PROFILES_GRPC_PORT"] = str(profiles_socket.getsockname()[1])
        profiles_socket.close()
    return fixture["start"](service, env, directory, loader_path)


class PublicationCatalog(BaseHTTPRequestHandler):
    """Supply the two exercise snapshots needed to publish the fixture through Challenge."""

    def do_GET(self):
        self.server.requests += 1
        if self.path != "/api/v1/exercise-catalog":
            self.send_error(404)
            return
        exercises = []
        for exercise, variation, name, metric in ((3, 7, "Squat", "REPETITIONS"), (6, 12, "Plank", "DURATION")):
            exercises.append({
                "id": exercise, "code": name.lower(), "name": name, "description": name, "metric": metric,
                "defaultVariationId": variation, "variations": [{
                    "id": variation, "code": "standard", "name": "Standard " + name, "description": name,
                    "instructions": "Perform " + name, "minTarget": 1, "maxTarget": 100, "targetStep": 1,
                }],
            })
        body = json.dumps({"categories": [{"id": 1, "code": "strength", "name": "Strength",
                                           "exercises": exercises}]}).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


def start_challenge(env, directory):
    classpath_file = os.environ.get("T007_CHALLENGE_CLASSPATH_FILE")
    if not classpath_file:
        return fixture["start"]("challenge-service", env, directory)

    # Surefire runs before the current Challenge JAR is packaged. Use this reactor's classes.
    classpath = Path(classpath_file).read_text(encoding="utf-8")
    entries = [entry for entry in classpath.split(os.pathsep) if Path(entry).name != "test-classes"]
    argument_file = directory / "challenge-java.args"
    classpath = os.pathsep.join(entries).replace("\\", "/")
    argument_file.write_text(f'-cp\n"{classpath}"\nio.github.returnaction.fitness.challenge.ChallengeServiceApplication\n',
                             encoding="utf-8")
    log = (directory / "challenge-service.log").open("a", encoding="utf-8")
    try:
        process = subprocess.Popen(["java", "@" + str(argument_file)], env=env, cwd=fixture["ROOT"],
                                   stdout=log, stderr=subprocess.STDOUT)
    except OSError:
        log.close()
        raise
    fixture["PROCESSES"].append((process, log))
    return process


def start_services(container, directory, ports, environment, gateway_env, *, catalog, profiles_port):
    fixture["run"]("docker", "exec", container, "createdb", "-U", "postgres", "test_challenge")
    port = fixture["free_port"]()
    env = environment("test_challenge")
    env.update(SERVER_PORT=str(port),
               CHALLENGE_CATALOG_BASE_URL=f"http://127.0.0.1:{catalog.server_port}",
               CHALLENGE_COINS_GRPC_HOST="localhost", CHALLENGE_COINS_GRPC_PORT=str(ports["coins_grpc"]),
               CHALLENGE_COINS_GRPC_CERTIFICATE=str(directory / "challenge.crt"),
               CHALLENGE_COINS_GRPC_PRIVATE_KEY=str(directory / "challenge.key"),
               CHALLENGE_COINS_GRPC_TRUST_CERTIFICATE=str(directory / "ca.crt"),
               CHALLENGE_COINS_GRPC_DEADLINE_SECONDS="4",
               CHALLENGE_ACCOUNTS_GRPC_HOST="localhost", CHALLENGE_ACCOUNTS_GRPC_PORT=str(profiles_port),
               CHALLENGE_ACCOUNTS_GRPC_CERTIFICATE=str(directory / "profile-client.crt"),
               CHALLENGE_ACCOUNTS_GRPC_PRIVATE_KEY=str(directory / "challenge.key"),
               CHALLENGE_ACCOUNTS_GRPC_TRUST_CERTIFICATE=str(directory / "ca.crt"),
               CHALLENGE_ACCOUNTS_GRPC_DEADLINE_SECONDS="30")
    process = start_challenge(env, directory)
    fixture["await_health"](port, process, directory / "challenge-service.log")
    gateway_env.update(CHALLENGE_HTTP_BASE_URL=f"http://127.0.0.1:{port}", GATEWAY_REQUEST_TIMEOUT="60s")
    return directory


def verify_detail(gateway, container, directory, *, catalog):
    base = gateway + "/api/v1/challenges"
    author, author_token = publication["funded_player"](gateway)
    viewer, token = publication["funded_player"](gateway)

    def sql(database, statement):
        return fixture["sql"](container, "test_" + database, statement)

    program = publication["program"]("GROUP", 3)
    program.update(description="Published detail fixture", participants={"min": 2, "max": 201})
    for day in program["days"]:
        day["tasks"].append({"position": 2, "exerciseId": 6, "variationId": 12,
                             "metric": "DURATION", "targetValue": 30})
    status, _, created = request(base, "POST", program, author_token, str(uuid.uuid4()))
    assert status == 201, f"Publication returned {status}"
    publication_reads = catalog.requests
    assert publication_reads > 0, "Publication did not load the catalog"
    group = str(uuid.UUID(created["challengeId"]))
    url = base + "/" + group
    scope = f"where challenge_id='{group}'"
    author_profile, author_name = sql("accounts", f"""
        select public_profile_id,nickname from user_profiles where user_id='{author}'""").split("|")
    users = [author] + [str(uuid.uuid4()) for _ in range(200)]
    assert viewer not in users and len(set(users)) == 201
    profiles = [{"publicProfileId": author_profile, "nickname": author_name, "isCreator": True}]
    for index in range(1, 201):
        profiles.append({"publicProfileId": str(uuid.uuid4()), "nickname": f"Roster_{index:03}", "isCreator": False})

    for first in range(1, 201, 25):
        rows = [f"('{users[i]}','{profiles[i]['publicProfileId']}','{profiles[i]['nickname']}')"
                for i in range(first, min(first + 25, 201))]
        sql("accounts", "insert into user_profiles (user_id,public_profile_id,nickname) values " + ",".join(rows))

    expected_days = []
    for line in sql("challenge", f"""
        select d.day_number,t.position,t.id,
               encode(convert_to(t.exercise_snapshot::text,'UTF8'),'hex'),
               encode(convert_to(t.target_snapshot::text,'UTF8'),'hex')
          from challenge_days d join challenge_tasks t on d.id=t.challenge_day_id
         where d.challenge_id='{group}' order by d.day_number,t.position""").splitlines():
        day, position, task_id, exercise, target = line.split("|")
        if len(expected_days) < int(day):
            expected_days.append({"dayNumber": int(day), "opensAt": None, "deadlineAt": None, "tasks": []})
        snapshot = json.loads(bytes.fromhex(exercise))
        task = {key: snapshot[key] for key in ("exerciseId", "variationId", "exerciseName", "variationName",
                                               "description", "instructions")}
        task.update(taskId=task_id, position=int(position), target=json.loads(bytes.fromhex(target)))
        expected_days[-1]["tasks"].append(task)
    assert [len(day["tasks"]) for day in expected_days] == [2, 2, 2]

    def side_effects():
        return (sql("challenge", f"select count(*) from challenge_join_operations {scope}"),
                sql("coins", f"select count(*) from coin_holds {scope}"),
                sql("coins", f"select count(*) from coin_ledger_entries {scope}"),
                sql("coins", "select user_id,available_balance,locked_balance from coin_wallets order by user_id"))

    baseline = side_effects()
    observations = directory / "observations"

    # The first authorized GET constructs the lazy Accounts client with a missing certificate.
    before_configuration_error = observations.read_text()
    status, _, failure = request(url, token=token)
    assert status == 503 and failure["error"]["code"] == "profile_unavailable"
    correlation = str(uuid.UUID(failure["error"]["requestId"]))
    challenge_log = (directory / "challenge-service.log").read_text(encoding="utf-8", errors="replace")
    assert re.search(rf"resolve_profiles request_id={re.escape(correlation)} count=1 duration_ms=\d+ "
                     r"outcome=failure reason=CLIENT_CONFIGURATION\b", challenge_log)
    assert observations.read_text() == before_configuration_error
    shutil.copyfile(directory / "challenge.crt", directory / "profile-client.crt")

    def read(count, state="OPEN", fault="", error=None, body=None, scheduled_at=None):
        (directory / "expected").write_text("\n".join(users[:count]), encoding="ascii")
        (directory / "fault").write_text(fault, encoding="ascii")
        before = observations.read_text().splitlines()
        started = time.monotonic()
        headers = {"Authorization": "Bearer " + token}
        if body is not None:
            headers["Content-Type"] = "application/json"
        outgoing = urllib.request.Request(url, method="GET", headers=headers,
                                          data=None if body is None else json.dumps(body).encode())
        try:
            response = urllib.request.urlopen(outgoing, timeout=65)
        except urllib.error.HTTPError as error_response:
            response = error_response
        with response:
            raw = response.read()
            status, card = response.status, json.loads(raw)
        elapsed = time.monotonic() - started
        assert observations.read_text().splitlines() == before + [f"{count} true"], "Unexpected RPC count or UUID order"
        if error:
            assert status == 503 and card["error"]["code"] == error and "participants" not in card
            assert all(user.encode("ascii") not in raw for user in users[:count]), "Internal UUID in error body"
            return
        assert status == 200, f"Card returned {status}"
        assert card == {"challengeId": group, "title": program["title"], "description": program["description"],
                        "mode": "GROUP", "status": state, "stakeAmount": 10, "minParticipants": 2,
                        "maxParticipants": 201 if scheduled_at is None else None, "joined": count,
                        "startMode": "WHEN_FULL" if scheduled_at is None else "AT_SCHEDULE", "scheduledAt": scheduled_at,
                        "days": expected_days, "participants": profiles[:count]}
        print(f"GET 200; RPC=1 IDs={count} order=matched profiles={count} state={state} "
              f"bytes={len(raw)} elapsed={elapsed:.3f}s",
              flush=True)

    previous = 1
    for count in (1, 100, 101, 199, 200, 201):
        for first in range(previous, count, 25):
            rows = [f"(gen_random_uuid(),'{group}','{users[i]}',now(),{i + 1})"
                    for i in reversed(range(first, min(count, first + 25)))]
            sql("challenge", "insert into challenge_participants "
                "(id,challenge_id,user_id,joined_at,join_sequence) values " + ",".join(rows))
        sql("challenge", f"update challenges set next_join_sequence={count + 1} where id='{group}'")
        read(count)
        previous = count

    read(201, body={"ignored": True})
    for fault in ("unavailable", "deadline", "missing-row", "extra-row", "wrong-id",
                  "unknown-status", "contradictory-fields", "own-internal-id", "other-internal-id"):
        read(201, fault=fault, error="profile_unavailable")

    # Temporarily detach just the profile from its internal user ID on the disposable Accounts DB.
    spare = uuid.uuid4()
    sql("accounts", f"update user_profiles set user_id='{spare}' where user_id='{users[-1]}'")
    read(201, error="profile_unavailable")
    sql("accounts", f"update user_profiles set user_id='{users[-1]}' where user_id='{spare}'")
    read(201)

    scheduled_at = "2020-03-01T12:30:00Z"
    sql("challenge", f"""update challenges set start_mode='AT_SCHEDULE',max_participants=null,
                         scheduled_start_at='{scheduled_at}' where id='{group}'""")
    read(201, scheduled_at=scheduled_at)
    for day in expected_days:
        number = day["dayNumber"]
        day["opensAt"] = f"2020-03-{number:02}T12:30:00Z"
        day["deadlineAt"] = f"2020-03-{number + 1:02}T12:29:59Z"
        sql("challenge", f"""update challenge_days
               set opens_at='{day["opensAt"]}', deadline_at='{day["deadlineAt"]}'
             where challenge_id='{group}' and day_number={number}""")
    sql("challenge", f"update challenges set status='ACTIVE',started_at='{scheduled_at}' where id='{group}'")
    read(201, state="ACTIVE", scheduled_at=scheduled_at)
    status, _, page = request(base, token=token)
    assert status == 200 and group not in [item["challengeId"] for item in page["items"]]
    status, _, refused = request(url + "/joins", "POST", token=token, idempotency_key=str(uuid.uuid4()))
    assert status == 409 and refused["error"]["code"] == "recruitment_closed"
    assert side_effects() == baseline
    assert catalog.requests == publication_reads, "Challenge consulted Catalog after publication"
    assert sql("challenge", f"select count(*) from challenge_participants {scope}") == "201"
    for service in ("accounts", "challenge", "gateway"):
        diagnostics = (directory / (service + "-service.log")).read_text(encoding="utf-8", errors="replace")
        assert all(secret not in diagnostics for secret in [token, author_token] + users[1:] +
                   [profile["nickname"] for profile in profiles[1:]])
        if service == "challenge":
            assert "PROFILE_REPAIR_REQUIRED" in diagnostics

    # Each UUID alone contributes 36 bytes plus its protobuf tag and length.
    # At 111,000 members both the request and its full FOUND response exceed 4 MiB.
    count = 111_000
    first = len(users) + 1
    user_prefix = "10000000-0000-4000-8000-"
    public_prefix = "20000000-0000-4000-8000-"
    suffix = "lpad(i::text, 12, '0')"
    sql("accounts", f"""insert into user_profiles (user_id, public_profile_id, nickname)
        select ('{user_prefix}' || {suffix})::uuid, ('{public_prefix}' || {suffix})::uuid, 'Large_' || i
        from generate_series({first}, {count}) as members(i)""")
    sql("challenge", f"""insert into challenge_participants (id,challenge_id,user_id,joined_at,join_sequence)
        select gen_random_uuid(), '{group}', ('{user_prefix}' || {suffix})::uuid, now(), i
        from generate_series({first}, {count}) as members(i)""")
    sql("challenge", f"update challenges set next_join_sequence={count + 1} where id='{group}'")
    for sequence in range(first, count + 1):
        users.append(f"{user_prefix}{sequence:012d}")
        profiles.append({"publicProfileId": f"{public_prefix}{sequence:012d}",
                         "nickname": f"Large_{sequence}", "isCreator": False})
    read(count, state="ACTIVE", scheduled_at=scheduled_at)
    assert side_effects() == baseline and catalog.requests == publication_reads


if __name__ == "__main__":
    with HTTPServer(("127.0.0.1", 0), PublicationCatalog) as catalog:
        catalog.requests = 0
        thread = Thread(target=catalog.serve_forever)
        thread.start()
        try:
            # Reserve the second Accounts port while the shared fixture allocates ports for Identity and its peers.
            with socket.socket() as profiles_socket:
                profiles_socket.bind(("127.0.0.1", 0))
                profiles_port = profiles_socket.getsockname()[1]
                suite = SimpleNamespace(start_services=partial(start_services, catalog=catalog, profiles_port=profiles_port),
                                        verify=partial(verify_detail, catalog=catalog))
                start = partial(start_with_accounts_probe, profiles_socket=profiles_socket)
                with patch.dict(fixture["main"].__globals__, start=start):
                    fixture["main"](suite)
        finally:
            catalog.shutdown()
            thread.join()
