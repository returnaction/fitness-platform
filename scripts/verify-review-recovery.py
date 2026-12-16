"""032 T008. Реальные JAR и mTLS, тестовые ответы worker и хранилище из T007."""

import json
import runpy
import threading
import time
from http.server import HTTPServer
from uuid import UUID, uuid4

training = runpy.run_path("scripts/verify-counter-training.py")
review = training["review"]
fixture = review["fixture"]
wait_for = review["wait_for"]


def await_request(work, submission, previous=None, *, claim=True):
    """Дожидается новой попытки и проверяет привязку файла к отправке."""
    deadline = time.monotonic() + 40
    while time.monotonic() < deadline:
        try:
            request = json.loads((work / "in/request.json").read_bytes())
            if request["requestId"] != previous:
                if claim:
                    marker = work / "out/running.tmp"
                    marker.write_text(request["requestId"], encoding="ascii")
                    marker.replace(work / "out/running")
                    assert time.time_ns() // 1_000_000 < request["startBeforeMs"]
                assert UUID((work / "in/input.mp4").read_text()) == submission
                return request["requestId"]
        except FileNotFoundError:
            pass
        time.sleep(.025)
    raise TimeoutError("Не получен следующий запрос анализа")


def respond(work, request_id, **result):
    """Передаёт результат по протоколу worker без ожидания реальных 15 минут."""
    temporary = work / "out/result.tmp"
    temporary.write_text(json.dumps({"requestId": request_id, **result}), encoding="ascii")
    temporary.replace(work / "out/result.json")
    (work / "out/running").unlink()


def verify(catalog, container, ports, directory, start):
    def challenge(sql):
        return fixture["sql"](container, "challenge", sql)

    def moderation(sql):
        return fixture["sql"](container, "moderation", sql)

    def video(sql):
        return fixture["sql"](container, "video_proof", sql)

    def ready(submission):
        training["prepare_video"](video, proofs[submission])

    def card(submission):
        return moderation(f"SELECT * FROM moderation_review_cases WHERE submission_id='{submission}'")

    def completed(submission):
        wait_for(lambda: challenge(f"SELECT published_at IS NOT NULL FROM challenge_outbox "
                                   f"WHERE aggregate_id='{submission}'") == "t")

    def pending(submission, timeouts):
        event = UUID(challenge(f"SELECT event_id FROM challenge_outbox "
                               f"WHERE aggregate_id='{submission}' AND published_at IS NULL"))
        assert moderation(f"""
            SELECT analysis_timeouts,
                   (SELECT count(*) FROM moderation_inbox WHERE event_id='{event}'),
                   (SELECT count(*) FROM moderation_review_cases WHERE submission_id='{submission}')
              FROM moderation_admission_guards WHERE submission_id='{submission}'
        """) == f"{timeouts}|0|0"
        return event

    def restart(process, enabled):
        process.terminate()
        process.wait(timeout=20)
        return start("video-proof", VIDEO_PROOF_AI_ANALYSIS_ENABLED=enabled)

    start("challenge")
    start("moderation", MODERATION_CATALOG_BASE_URL=f"http://127.0.0.1:{catalog.server_port}")
    process = start("video-proof", VIDEO_PROOF_AI_ANALYSIS_ENABLED=None)

    submissions = [uuid4() for _ in range(5)]
    default, recovered, expired, healthy, disabled = submissions
    rows = training["prepare_challenge"](challenge, submissions, target=30)
    proofs = {UUID(row.split("|")[1]): row for row in rows.splitlines()}
    ready(default)
    completed(default)
    first = card(default)
    assert moderation("SELECT state,ai_status,task_snapshot #>> '{target,value}' FROM moderation_review_cases") \
        == "OPEN|DISABLED|30"

    work = directory / "processing/ai"
    for folder in ("in", "out"):
        (work / folder).mkdir(parents=True)
    process = restart(process, "true")
    ready(recovered)
    # На первую попытку worker не выходит. Повтор приходит с новым requestId.
    lost = await_request(work, recovered, claim=False)
    event = pending(recovered, 0)
    retry = await_request(work, recovered, lost)
    assert pending(recovered, 0) == event
    respond(work, retry, status="OK", version="test", counts=[0, 0, 0])
    completed(recovered)
    assert moderation(f"SELECT ai_status,ai_count FROM moderation_review_cases "
                      f"WHERE submission_id='{recovered}'") == "SUCCESS|0"
    assert moderation(f"SELECT count(*) FROM moderation_inbox WHERE event_id='{event}'") == "1"
    assert card(default) == first
    print("PASS: missing worker, no premature case or ACK, retry, SUCCESS with zero")

    ready(expired)
    attempt = await_request(work, expired)
    event = pending(expired, 0)
    # Новая запись попадёт в следующий проход очереди, вслед за первым повтором.
    ready(healthy)
    wait_for(lambda: challenge(f"SELECT count(*) FROM challenge_outbox WHERE aggregate_id='{healthy}'") == "1")
    respond(work, attempt, status="TIMEOUT")
    attempt = await_request(work, expired, attempt)
    assert pending(expired, 1) == event
    respond(work, attempt, status="TIMEOUT")
    other = await_request(work, healthy, attempt)
    assert pending(expired, 2) == event
    respond(work, other, status="OK", version="test", counts=[28, 27, 29])
    attempt = await_request(work, expired, other)
    completed(healthy)
    assert moderation(f"SELECT ai_status,ai_count FROM moderation_review_cases "
                      f"WHERE submission_id='{healthy}'") == "SUCCESS|28"
    respond(work, attempt, status="TIMEOUT")
    completed(expired)
    assert not card(expired)
    assert moderation(f"""
        SELECT g.analysis_timeouts, g.highest_version FROM moderation_admission_guards g
          JOIN moderation_audit a ON a.object_id=g.admission_id AND a.action='ANALYSIS_TIMED_OUT'
          JOIN moderation_inbox i ON i.event_id=a.request_id
         WHERE g.submission_id='{expired}' AND i.event_id='{event}'
    """) == "3|1"
    assert not any((work / "in").iterdir()) and not any((work / "out").iterdir())
    print("PASS: three TIMEOUT replies, one audit and Inbox, no case, another admission between retries")

    previous = card(healthy)
    restart(process, "false")
    ready(disabled)
    completed(disabled)
    assert moderation(f"SELECT ai_status FROM moderation_review_cases WHERE submission_id='{disabled}'") == "DISABLED"
    assert card(default) == first and card(healthy) == previous
    assert moderation("SELECT count(*) FROM moderation_review_cases") == "4"
    print("PASS: Video Proof alone restarted, unset -> true -> false, old cases unchanged")

    actor = review["test_identity"]("MODERATOR")
    base = f"http://127.0.0.1:{ports['moderation-http']}/api/v1/moderation/review-cases"
    observed = {"exerciseId": 2, "variationId": 2, "value": 28, "unit": "REP", "technique": "CORRECT"}
    for submission, verdict, reason in (
        (default, "DISAPPROVE_WRONG_EXERCISE_OR_REPS", "Мало повторений"),
        (recovered, "APPROVE", None),
        (healthy, "DISAPPROVE_TECHNIQUE", "Нарушена техника"),
        (disabled, "APPROVE", None),
    ):
        case = moderation(f"SELECT id FROM moderation_review_cases WHERE submission_id='{submission}'")
        command = {"caseVersion": 1, "verdict": verdict, "reason": reason, "observed": observed}
        status, _, receipt = fixture["request_json"](f"{base}/{case}/decisions", "POST", command, actor, str(uuid4()))
        assert status == 201 and receipt["verdict"] == verdict, status
    wait_for(lambda: moderation("SELECT count(*) FROM moderation_outbox WHERE published_at IS NOT NULL") == "4")
    assert moderation("SELECT count(*), count(DISTINCT observed) FROM moderation_review_decisions") == "4|1"
    assert challenge("""
        SELECT a.verdict,s.status,p.status FROM challenge_proof_authorizations a
          JOIN participant_task_states s USING (participant_id,task_id)
          JOIN challenge_participants p ON p.id=a.participant_id ORDER BY p.join_sequence
    """).splitlines() == [
        "DISAPPROVE_WRONG_EXERCISE_OR_REPS|FAILED|ELIMINATED",
        "APPROVE|COMPLETED|ACTIVE",
        "|UNDER_REVIEW|ACTIVE",
        "DISAPPROVE_TECHNIQUE|AWAITING_APPEAL|AWAITING_DECISION",
        "APPROVE|COMPLETED|ACTIVE",
    ]
    print("PASS: identical 28/30 and technique observation, three different outcomes, no loss on timeout")


if __name__ == "__main__":
    with review["stand"](training["Storage"]) as setup, HTTPServer(("127.0.0.1", 0), training["Catalog"]) as server:
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            verify(server, *setup)
        finally:
            server.shutdown()
