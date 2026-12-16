"""032 T007. Три JAR, синтетические углы вместо MP4 и локальный каталог."""

import json
import runpy
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, HTTPServer
from urllib.parse import urlsplit
from uuid import UUID, uuid4

from counter_training import compare

review = runpy.run_path("scripts/verify-video-review-handoff.py")
fixture = review["fixture"]
ai = review["root"] / "local/video-processing/ai"
sys.path.insert(0, str(ai))
from counter import Counter, Settings
from test_counter import pose


class Storage(review["Storage"]):
    """Вместо видео — 36 байт с идентификатором синтетической последовательности."""

    def do_GET(self):
        data = str(UUID(urlsplit(self.path).path.split("/")[-1])).encode()
        self.send_response(200)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("x-amz-version-id", "test-version")
        self.send_header("x-amz-server-side-encryption", "AES256")
        self.end_headers()
        self.wfile.write(data)


class Catalog(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.end_headers()
        self.wfile.write(b'{"categories":[{"exercises":['
                         b'{"id":2,"metric":"REPETITIONS","variations":[{"id":2},{"id":3}]}]}]}')


def analyze(work, examples, alternate):
    """Тот же Counter на синтетических позах. До ответа Java ждёт requestId."""
    previous = None
    for _ in examples:
        deadline = time.monotonic() + 40
        while time.monotonic() < deadline:
            try:
                request = json.loads((work / "in/request.json").read_bytes())
                if request["requestId"] != previous:
                    break
            except FileNotFoundError:
                pass
            time.sleep(.025)
        else:
            raise TimeoutError("Не получен следующий запрос анализа")
        previous = request["requestId"]
        submission = UUID((work / "in/input.mp4").read_text())
        settings = Settings("test-only", 160, [95, 85, 105]) if submission == alternate else Settings.load()
        counter = Counter(settings)
        for angle in examples[submission]:
            for frame in (170, angle, angle, 170):
                counter.observe(pose(frame), 800, 400)
        result = counter.result()
        if result["status"] == "NO_ESTIMATE":
            result["status"] = "NOT_RECOGNIZED"
        temp = work / "out/result.tmp"
        temp.write_text(json.dumps({"requestId": previous, **result}), encoding="ascii")
        temp.replace(work / "out/result.json")


def prepare_challenge(challenge, examples, *, first_player=None, target=10):
    """Создаёт по одному своевременному разрешению на участника."""
    seed = (review["root"] / "services/challenge-service/src/test/resources/migration/proof-task.sql")
    sql = seed.read_text(encoding="utf-8")
    if first_player:
        sql = sql.replace("11111111-1111-4111-8111-111111111111", str(UUID(str(first_player))))
    # Published tasks are immutable. Change both target snapshots before insertion.
    if target != 10:
        sql = sql.replace("1, 2, 2, 10,", f"1, 2, 2, {target:d},").replace('"value":10', f'"value":{target:d}')
    challenge(sql)
    pairs = ",".join(f"({i},'{item}'::uuid)" for i, item in enumerate(examples, 1))
    challenge(f"""
        UPDATE challenges SET max_participants={len(examples)}, next_join_sequence={len(examples)+1};
        INSERT INTO challenge_participants (id,challenge_id,user_id,status,joined_at,join_sequence)
            SELECT gen_random_uuid(), id, gen_random_uuid(), 'ACTIVE', started_at, n
            FROM challenges CROSS JOIN generate_series(3,{len(examples)}) n;
        INSERT INTO participant_task_states
            SELECT p.id,t.id,'UNDER_REVIEW' FROM challenge_participants p CROSS JOIN challenge_tasks t;
        INSERT INTO challenge_proof_authorizations
            (id,operation_id,submission_id,participant_id,task_id,upload_started_at,task_deadline_at,upload_deadline_at)
            SELECT gen_random_uuid(),gen_random_uuid(),x.submission,p.id,t.id,d.opens_at,
                   d.deadline_at,d.deadline_at + interval '1 hour'
              FROM challenge_participants p JOIN (VALUES {pairs}) x(n,submission) ON p.join_sequence=x.n
              JOIN challenge_days d ON d.challenge_id=p.challenge_id JOIN challenge_tasks t ON t.challenge_day_id=d.id
    """)
    return challenge("""
        SELECT a.id,a.submission_id,a.task_id,p.id,p.user_id,p.challenge_id
          FROM challenge_proof_authorizations a JOIN challenge_participants p ON p.id=a.participant_id
    """)


def prepare_uploaded(video, proofs):
    """Создаёт для разрешений передачи UPLOADED и возвращает список их ID для SQL."""
    data = [tuple(map(UUID, row.split("|"))) for row in proofs.splitlines()]
    rows = ",".join("(" + ",".join(f"'{v}'::uuid" for v in row) + ")" for row in data)
    submissions = ",".join(f"'{row[1]}'" for row in data)
    video(f"""
        INSERT INTO trusted_capture_devices
            (id,user_id,public_key,key_fingerprint,status,attestation_mode,created_at)
            SELECT gen_random_uuid(),player,'fixture',sha256(uuid_send(submission)),'ACTIVE','LOCAL',now()
              FROM (VALUES {rows}) x(auth,submission,task,participant,player,challenge);
        INSERT INTO video_capture_attempts
            (id,user_id,challenge_id,task_id,device_id,start_operation_id,state,max_duration_seconds,
             fragment_duration_seconds,capture_settings,task_deadline_at,last_activity_at,version,created_at,
             updated_at,started_at,sealed_at,finished_at,finish_operation_id,signed_manifest,
             pending_submission_id,begin_operation_id)
            SELECT gen_random_uuid(),d.user_id,challenge,task,d.id,gen_random_uuid(),'COMPLETED',600,
                   10,'{{}}',now(),now(),1,now(),now(),now(),now(),now(),gen_random_uuid(),'fixture',
                   submission,auth FROM (VALUES {rows}) x(auth,submission,task,participant,player,challenge)
              JOIN trusted_capture_devices d ON d.user_id=player;
        INSERT INTO video_submissions
            (id,capture_attempt_id,authorization_id,user_id,challenge_id,participant_id,task_id,task_snapshot,
             task_snapshot_version,state,task_deadline_at,upload_started_at,upload_deadline_at,
             uploaded_at,version,created_at,updated_at)
            SELECT pending_submission_id,id,begin_operation_id,user_id,challenge_id,participant,task_id,
                   '{{"exerciseId":2,"variationId":2}}',1,'UPLOADED',now(),now()-interval '1 minute',
                   now()+interval '1 hour',now(),1,now(),now() FROM video_capture_attempts
              JOIN (VALUES {rows}) x(auth,submission,task,participant,player,challenge)
                ON pending_submission_id=submission
    """)
    return submissions


def prepare_video(video, proofs):
    """Имитирует готовность только переданной группы файлов 031."""
    submissions = prepare_uploaded(video, proofs)
    video(f"""
        INSERT INTO video_assets
            (id,submission_id,object_key,object_version,size_bytes,sha256,duration_ms,created_at)
            SELECT gen_random_uuid(),id,id::text,'test-version',36,sha256(convert_to(id::text,'UTF8')),1000,now()
              FROM video_submissions WHERE id IN ({submissions});
        INSERT INTO video_proof_outbox (event_id,event_type,schema_version,aggregate_id,payload,
                                        created_at,submission_id,generation)
            SELECT gen_random_uuid(),'video.ready',1,s.id,
                   jsonb_build_object('submissionId',s.id,'taskId',s.task_id,'authorizationId',s.authorization_id,
                                      'assetId',a.id,'assetGeneration',1),now(),s.id,1
              FROM video_submissions s JOIN video_assets a ON a.submission_id=s.id WHERE s.id IN ({submissions})
    """)


def verify(catalog, container, ports, directory, start):
    def challenge(sql):
        return fixture["sql"](container, "challenge", sql)

    def moderation(sql):
        return fixture["sql"](container, "moderation", sql)

    def launch():
        return start("moderation", MODERATION_TRAINING_SUBMISSIONS=",".join(map(str, train | holdout)),
                     MODERATION_CATALOG_BASE_URL=f"http://127.0.0.1:{catalog.server_port}")

    def report():
        return compare(challenge, moderation, train=train, holdout=holdout)

    confirmed, corrected, miss, check, second_check, denied = [uuid4() for _ in range(6)]
    reject, wrong, disputed, incomplete, alternate, rejected_miss = [uuid4() for _ in range(6)]
    examples = {
        confirmed: [80] * 5 + [95], corrected: [80] * 17 + [95] + [105] * 2,
        miss: [], check: [80] * 7 + [105] * 3, second_check: [80] * 8 + [95, 105],
        denied: [80] * 5, reject: [80] * 4,
        wrong: [95] * 7, disputed: [105] * 6, incomplete: [80] * 3,
        alternate: [], rejected_miss: [],
    }
    holdout = {check, second_check}
    train = set(examples) - holdout - {denied}
    work = directory / "processing/ai"
    for folder in ("in", "out"):
        (work / folder).mkdir(parents=True)
    start("challenge")
    start("video-proof", VIDEO_PROOF_AI_ANALYSIS_ENABLED="true")
    process = launch()
    proofs = prepare_challenge(challenge, examples)
    prepare_video(lambda sql: fixture["sql"](container, "video_proof", sql), proofs)
    analyze(work, examples, alternate)
    wait_for = review["wait_for"]
    wait_for(lambda: moderation("SELECT count(*) FROM moderation_review_cases") == str(len(examples)))
    assert not list((work / "in").iterdir()) and not list((work / "out").iterdir())
    assert moderation(f"SELECT candidate_counts IS NULL AND ai_count=5 FROM moderation_review_cases "
                      f"WHERE submission_id='{denied}'") == "t"
    assert moderation("SELECT count(*) FROM moderation_review_cases WHERE candidate_counts IS NOT NULL") == "8"
    assert report() == {}
    try:
        compare(challenge, moderation, train=train, holdout=[confirmed])
        raise AssertionError("Проверочная запись попала в обучение")
    except ValueError:
        pass

    actor = review["test_identity"]("MODERATOR")
    base = f"http://127.0.0.1:{ports['moderation-http']}/api/v1/moderation/review-cases"
    cases = {UUID(k): v for k, v in (row.split("|") for row in moderation(
        "SELECT submission_id,id FROM moderation_review_cases").splitlines())}

    def decide(item, value, verdict="APPROVE", reason=None, variation=2):
        observed = None if value is None else {
            "exerciseId": 2, "variationId": variation, "value": value, "unit": "REP", "technique": None,
        }
        command = {"caseVersion": 1, "verdict": verdict, "reason": reason, "observed": observed}
        args = (base + "/" + cases[item] + "/decisions", "POST", command, actor, str(uuid4()))
        status, _, receipt = fixture["request_json"](*args)
        assert status == 201, status
        assert fixture["request_json"](*args)[2] == receipt

    # Имитируем отказ записи в Challenge после фиксации решения у модератора.
    challenge("""
        CREATE SEQUENCE attempted;
        ALTER TABLE challenge_proof_authorizations ADD CONSTRAINT delayed
          CHECK (decision_id IS NULL OR nextval('attempted') < 0)
    """)
    decide(confirmed, 6)
    wait_for(lambda: challenge("SELECT is_called FROM attempted") == "t")
    assert moderation("SELECT count(*) FROM moderation_review_decisions") == "1"
    assert report() == {}
    challenge("ALTER TABLE challenge_proof_authorizations DROP CONSTRAINT delayed")
    decide(corrected, 20)
    decide(miss, 30)
    decide(check, 9, "DISAPPROVE_WRONG_EXERCISE_OR_REPS", "Мало повторений")
    decide(second_check, 10)
    decide(denied, 50)
    decide(reject, None, "REJECT_UNSUITABLE_CONTENT", "Неподходящее видео")
    decide(rejected_miss, None, "REJECT_UNSUITABLE_CONTENT", "Неподходящее видео")
    decide(alternate, 12)
    decide(wrong, 30, variation=3)
    decide(disputed, 10, "DISAPPROVE_TECHNIQUE", "Нарушена техника")
    decide(incomplete, None)
    wait_for(lambda: moderation("SELECT count(*) FROM moderation_outbox WHERE published_at IS NOT NULL")
             == str(len(examples)))
    assert challenge("SELECT count(decision_id) FROM challenge_proof_authorizations") == str(len(examples))
    assert moderation(f"""
        SELECT count(*) FROM moderation_review_cases c JOIN moderation_review_decisions d ON d.case_id=c.id
         WHERE c.submission_id='{miss}' AND ai_status='NOT_RECOGNIZED' AND ai_count IS NULL
           AND candidate_counts IS NULL AND d.observed @> '{{"value":30,"unit":"REP"}}'
    """) == "1"
    assert moderation(f"""SELECT count(*) FROM moderation_review_cases WHERE candidate_counts IS NOT NULL
                            AND submission_id IN ('{reject}','{wrong}','{incomplete}')""") == "0"
    version = Settings.load().version
    expected = {
        version: {
            "train": {"total": 3, "misses": 1, "scored": 2, "errors": [2, 4, 0]},
            "holdout": {"total": 2, "misses": 0, "scored": 2, "errors": [3, 4, 1]},
            "missRate": .2, "bestPosition": 3, "improvedOnHoldout": True,
        },
        "test-only": {
            "train": {"total": 1, "misses": 1, "scored": 0, "errors": None},
            "missRate": 1, "bestPosition": None, "improvedOnHoldout": None,
        },
    }
    assert report() == expected and report() == expected
    assert compare(challenge, moderation, train=[*train, miss, corrected], holdout=holdout) == expected
    assert compare(challenge, moderation, train=[], holdout=[]) == {}
    # Независимая сверка привязки при устаревшем подтверждении стенда.
    applied = challenge(f"""SELECT submission_id,decision_id,admission_id,admission_version
                             FROM challenge_proof_authorizations WHERE submission_id='{confirmed}'""")
    for field in (1, 2, 3):
        stale = applied.split("|")
        stale[field] = "2" if field == 3 else str(uuid4())
        assert compare(lambda sql: "|".join(stale), moderation, train=train, holdout=holdout) == {}
    print("PASS: confirmed, corrected, miss, exclusions and replay", expected)

    process.terminate()
    process.wait(timeout=20)
    train -= {corrected, miss}
    launch()
    assert moderation(f"SELECT ai_count=18 AND candidate_counts IS NULL FROM moderation_review_cases "
                      f"WHERE submission_id='{corrected}'") == "t"
    after = report()[version]
    assert after["train"] == {"total": 1, "misses": 0, "scored": 1, "errors": [0, 1, 0]}
    assert after["holdout"] == expected[version]["holdout"]
    assert after["missRate"] == 0 and after["bestPosition"] == 1 and after["improvedOnHoldout"] is False
    print("PASS: restart, revoked success and miss, tie keeps current", after)


if __name__ == "__main__":
    original = (ai / "counter.json").read_bytes()
    with review["stand"](Storage) as setup, HTTPServer(("127.0.0.1", 0), Catalog) as catalog:
        threading.Thread(target=catalog.serve_forever, daemon=True).start()
        try:
            verify(catalog, *setup)
        finally:
            catalog.shutdown()
    assert original == (ai / "counter.json").read_bytes()
