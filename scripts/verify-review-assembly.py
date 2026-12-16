"""032 T008. Real 031 assembly, local analysis and review through Gateway on disposable services."""

import argparse
import base64
import hashlib
import json
import os
import runpy
import secrets
import socket
import socketserver
import ssl
import subprocess
import sys
import threading
import time
from contextlib import closing, contextmanager
from urllib.error import HTTPError
from urllib.parse import parse_qs, urlsplit
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener, install_opener, urlopen
from uuid import UUID, uuid4

training = runpy.run_path("scripts/verify-counter-training.py")
review = training["review"]
fixture = review["fixture"]
run = fixture["run"]
root = fixture["ROOT"]
media = root / "local/video-processing"
sys.path.insert(0, str(root / "local/minio"))
import settings
import start as minio

BUCKET = settings.BUCKET
CASES = "/api/v1/moderation/review-cases"
EMAIL = "moderator@mail.ru"


class LoopbackRelay(socketserver.BaseRequestHandler):
    """Terminate test TLS, leaving the signed Host and request bytes unchanged for MinIO."""

    def handle(self):
        def copy(source, destination):
            try:
                while data := source.recv(65536):
                    destination.sendall(data)
            except OSError:
                pass
            finally:
                try:
                    destination.shutdown(socket.SHUT_WR)
                except OSError:
                    pass

        with socket.create_connection(("127.0.0.1", self.server.port), timeout=30) as upstream:
            with self.server.tls.wrap_socket(self.request, server_side=True) as client:
                client.settimeout(30)
                reader = threading.Thread(target=copy, args=(upstream, client), daemon=True)
                reader.start()
                copy(client, upstream)
                reader.join(timeout=1)


@contextmanager
def processing_endpoint(directory, port):
    # Plain HTTP for processing is reserved for 19000, which belongs to the persistent stand.
    with socketserver.ThreadingTCPServer(("127.0.0.1", 0), LoopbackRelay) as server:
        server.daemon_threads = True
        server.port = port
        server.tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        server.tls.load_cert_chain(directory / "server.crt", directory / "server.key")
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            yield f"https://127.0.0.1:{server.server_address[1]}"
        finally:
            server.shutdown()


@contextmanager
def infrastructure(directory):
    """Use neither the developer's ports nor the persistent bucket, queues or key files."""
    project = "review-" + uuid4().hex[:12]
    work = directory / "processing"
    for folder in ("in", "out", "ai/in", "ai/out"):
        (work / folder).mkdir(parents=True)
    keys = directory / "keys"
    keys.mkdir()
    settings.SECRETS = minio.SECRETS = keys
    (keys / "root_user").write_text(secrets.token_hex(10))
    (keys / "root_password").write_text(secrets.token_urlsafe(36))
    (keys / "kms").write_text("test:" + base64.b64encode(secrets.token_bytes(32)).decode())
    password = secrets.token_urlsafe(32)
    env = dict(os.environ, VIDEO_PROOF_PROCESSING_WORK_DIR=work.as_posix(),
               RABBITMQ_USERNAME="video-proof", RABBITMQ_PASSWORD=password)

    def compose(*args):
        subprocess.run(["docker", "compose", "-p", project, "-f", str(media / "compose.yaml"),
                        "--profile", "ai", *args], env=env, check=True, stdout=subprocess.DEVNULL)

    def port(container, internal):
        return int(run("docker", "port", container, internal + "/tcp").rsplit(":", 1)[1])

    storage = run("docker", "run", "-d", "--rm", "--tmpfs", "/data", "-p", "127.0.0.1::9000",
                  "--mount", f"type=bind,src={keys},dst=/run/secrets,readonly",
                  "-e", "MINIO_ROOT_USER_FILE=/run/secrets/root_user",
                  "-e", "MINIO_ROOT_PASSWORD_FILE=/run/secrets/root_password",
                  "-e", "MINIO_KMS_SECRET_KEY_FILE=/run/secrets/kms",
                  "fitness-local-minio:2025-10-15", "server", "/data", "--quiet")
    try:
        broker = subprocess.check_output([
            "docker", "run", "-d", "--rm", "-p", "127.0.0.1::5672",
            "--mount", f"type=bind,src={media / 'advanced.config'},dst=/etc/rabbitmq/advanced.config,readonly",
            "-e", "RABBITMQ_DEFAULT_USER=video-proof", "-e", "RABBITMQ_DEFAULT_PASS",
            "rabbitmq:4.2.5-alpine"], env=dict(os.environ, RABBITMQ_DEFAULT_PASS=password), text=True).strip()
        try:
            compose("up", "-d", "--no-build", "media", "ai")
            s3_port = port(storage, "9000")
            endpoint = f"http://127.0.0.1:{s3_port}"
            with closing(settings.client(endpoint)) as admin, processing_endpoint(directory, s3_port) as processing_url:
                minio.configure_bucket(admin)
                for processing in (False, True):
                    minio.provision_video_proof(processing=processing, directory=directory, port=s3_port)
                yield admin, dict(
                    RABBITMQ_PORT=str(port(broker, "5672")), RABBITMQ_PASSWORD=password,
                    VIDEO_PROOF_S3_ENDPOINT=processing_url, VIDEO_PROOF_S3_PRESIGN_ENDPOINT=endpoint,
                    VIDEO_PROOF_S3_ACCESS_KEY_FILE=str(directory / "video-proof-s3-access-key"),
                    VIDEO_PROOF_S3_SECRET_KEY_FILE=str(directory / "video-proof-s3-secret-key"),
                    VIDEO_PROOF_PROCESSING_ACCESS_KEY_FILE=str(directory / "video-processing-access-key"),
                    VIDEO_PROOF_PROCESSING_SECRET_KEY_FILE=str(directory / "video-processing-secret-key"),
                    VIDEO_PROOF_PROCESSING_DISPATCH_DELAY="1s", VIDEO_PROOF_AI_ANALYSIS_ENABLED="true")
        finally:
            run("docker", "stop", "-t", "2", broker)
            compose("down", "-t", "2")
    finally:
        run("docker", "stop", storage)


def source_parts(directory, submission, endpoint, seconds):
    """Synthetic pattern without people or audio from the device. Same fragmented input as 031."""
    pattern = directory / "pattern"
    pattern.mkdir(exist_ok=True)
    source = pattern / "source.mp4"
    run("docker", "run", "--rm", "--network", "none",
        "--mount", f"type=bind,src={pattern},dst=/work",
        "fitness-local-media:8.0.1-r1-031", "ffmpeg", "-v", "error", "-f", "lavfi", "-i",
        "testsrc2=size=480x270:rate=30", "-f", "lavfi", "-i", "anullsrc=r=48000:cl=mono",
        "-t", str(seconds), "-c:v", "libx264", "-bf", "0", "-g", "30", "-c:a", "aac",
        "-movflags", "+empty_moov+frag_keyframe+default_base_moof", "source.mp4")
    data = source.read_bytes()
    source.unlink()
    split = data.index(b"moof") - 4
    credentials = (directory / "video-proof-s3-access-key", directory / "video-proof-s3-secret-key")
    with closing(settings.client(endpoint, credentials=credentials)) as upload:
        for index, suffix, part in [(-1, "init.mp4", data[:split]), (0, "parts/00000.m4s", data[split:])]:
            key = f"v1/submissions/{submission}/{suffix}"
            response = upload.put_object(Bucket=BUCKET, Key=key, IfNoneMatch="*", Body=part)
            yield index, key, UUID(response["VersionId"]), len(part), hashlib.sha256(part).hexdigest()


def assemble(video, directory, endpoint, proofs, submission, seconds):
    proof, = [line for line in proofs.splitlines() if line.split("|")[1] == str(submission)]
    training["prepare_uploaded"](video, proof)
    # As in ProcessingFixtures.confirmParts, the boundary is UPLOADED. Capture signatures are synthetic.
    attempt, device = video(f"SELECT id,device_id FROM video_capture_attempts "
                            f"WHERE pending_submission_id='{submission}'").split("|")
    previous, parts, total = "NULL", [], 0
    duration = seconds * 1000 + 21
    for index, key, version, size, digest in source_parts(directory, submission, endpoint, seconds):
        total += size
        parts.append({"partNumber": index,
                      "commitmentHash": base64.urlsafe_b64encode(bytes.fromhex(digest)).decode().rstrip("=")})
        video(f"""
            INSERT INTO capture_commitments
            SELECT capture_attempt_id,{index},{size},{0 if index == -1 else duration},decode('{digest}','hex'),
                   {previous},decode('{digest}','hex'),'fixture',now()
              FROM video_submissions WHERE id='{submission}';
            INSERT INTO video_parts VALUES
              ('{submission}',{index},'{BUCKET}','{key}','{version}',{size},decode('{digest}','hex'),now(),now(),now())
        """)
        previous = f"decode('{digest}','hex')"
    manifest = dict(attemptId=attempt, deviceId=device, finalPromptId=str(uuid4()), mediaPartCount=1,
                    totalDurationMs=duration, totalBytes=total, lastCommitmentHash=parts[-1]["commitmentHash"],
                    parts=parts)
    signed = json.dumps(dict(manifest=manifest, signature="test"))
    video(f"""UPDATE video_capture_attempts SET signed_manifest=convert_to('{signed}','UTF8') WHERE id='{attempt}';
              INSERT INTO video_processing_jobs (id,submission_id,next_dispatch_at,created_at,updated_at)
              VALUES (gen_random_uuid(),'{submission}',now(),now(),now())""")
    where = f" WHERE submission_id='{submission}'"
    review["wait_for"](lambda: video("SELECT state FROM video_processing_jobs" + where)
                       in ("SUCCEEDED", "BLOCKED", "RETRY_WAIT"))
    result = video("SELECT state,last_error_code FROM video_processing_jobs" + where)
    assert result == "SUCCEEDED|", result
    assert video("SELECT event_type,generation FROM video_proof_outbox" + where) == "video.ready|1"
    print("PASS 031: two confirmed parts, RabbitMQ, FFmpeg, SUCCEEDED and one video.ready")


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


def denied(response, expected):
    status, headers, body = response
    assert status == expected, status
    assert set(body) == {"error"}
    error = body["error"]
    assert set(error) - {"details"} == {"code", "message", "requestId"}
    assert error["code"] in ({"forbidden", "access_denied"} if expected == 403 else {"not_found"})
    assert not error.get("details") and isinstance(error["message"], str)
    assert str(UUID(error["requestId"])) == error["requestId"]
    assert {k.lower(): v for k, v in headers.items()}["cache-control"] == "no-store"
    content = json.dumps([body, headers]).lower()
    assert "://" not in content and "x-amz-" not in content


def check_storage(admin, video, url):
    key, version, digest = video("SELECT object_key,object_version,encode(sha256,'hex') FROM video_assets").split("|")
    parts = urlsplit(url)
    assert (parts.scheme, parts.netloc) == urlsplit(admin.meta.endpoint_url)[:2]
    assert parts.path == f"/{BUCKET}/{key}" and parse_qs(parts.query)["versionId"] == [version]
    with urlopen(Request(url, headers={"Range": "bytes=128-255"}), timeout=5) as response:
        assert response.status == 206 and len(response.read()) == 128
    try:
        urlopen(parts._replace(query="").geturl(), timeout=5)
        raise AssertionError("Anonymous playback")
    except HTTPError as error:
        assert error.code == 403
    response = admin.get_object(Bucket=BUCKET, Key=key, VersionId=version)
    with closing(response["Body"]) as body:
        assert response["ServerSideEncryption"] == "AES256" and hashlib.sha256(body.read()).hexdigest() == digest
    print("PASS private version, digest, SSE-S3, HTTP 206 and anonymous 403")


def decision_payload(moderation, submission):
    payload = json.loads(moderation(f"SELECT payload FROM moderation_outbox WHERE aggregate_id='{submission}'"))
    assert set(payload) - {"reason"} == {"caseId", "decisionId", "admissionId", "admissionVersion",
                                         "submissionId", "taskId", "decidedAt", "verdict"}
    assert payload["submissionId"] == str(submission)
    return payload


def verify_decision(sql, submission):
    moderation, challenge = sql["moderation"], sql["challenge"]
    review["wait_for"](lambda: moderation("SELECT count(*) FROM moderation_outbox WHERE published_at IS NOT NULL") == "1")
    assert moderation("""
        SELECT count(*) FROM moderation_review_decisions d JOIN moderation_review_cases c ON c.id=d.case_id
         WHERE ai_status='NOT_RECOGNIZED' AND ai_count IS NULL AND candidate_counts IS NULL
           AND counter_version='experiment-2' AND observed @> '{"exerciseId":2,"variationId":2,
               "value":30,"unit":"REP","technique":"CORRECT"}' AND verdict='APPROVE'
    """) == "1"
    payload = decision_payload(moderation, submission)
    assert payload["verdict"] == "APPROVE" and not payload.get("reason")
    assert challenge(f"""
        SELECT a.decision_id,s.status,p.status FROM challenge_proof_authorizations a
          JOIN participant_task_states s USING(participant_id,task_id)
          JOIN challenge_participants p ON p.id=a.participant_id
         WHERE a.submission_id='{submission}' AND a.verdict='APPROVE'
    """) == payload["decisionId"] + "|COMPLETED|ACTIVE"
    print("PASS NOT_RECOGNIZED, manual 30 REP, verdict only, Challenge COMPLETED/ACTIVE")


class GatewayReview:
    """Plug the three review services into the existing Gateway + Identity acceptance fixture."""

    def __init__(self, setup, admin, options, phone_password):
        self.container, self.ports, self.directory, self.start = setup
        self.admin, self.options = admin, options
        self.phone_password = phone_password

    def start_services(self, container, directory, ports, environment, gateway_env):
        run("docker", "exec", container, "createdb", "-U", "postgres", "catalog")
        catalog = fixture["free_port"]()
        env = environment("catalog")
        env.update(SERVER_PORT=str(catalog), SERVER_ADDRESS="127.0.0.1")
        process = fixture["start"]("exercise-catalog-service", env, self.directory)
        fixture["await_health"](catalog, process)
        catalog_url = f"http://127.0.0.1:{catalog}"
        gateway_env["EXERCISE_CATALOG_HTTP_BASE_URL"] = catalog_url
        for service in ("challenge", "video-proof", "moderation"):
            key = service.upper().replace("-", "_") + "_HTTP_BASE_URL"
            gateway_env[key] = f"http://127.0.0.1:{self.ports[service + '-http']}"
        self.start("challenge")
        self.start("moderation", MODERATION_CATALOG_BASE_URL=catalog_url)
        self.start("video-proof", **self.options)
        return None

    def verify(self, gateway, container, stack):
        def database(name):
            return lambda query: fixture["sql"](self.container, name, query)

        sql = {name: database(name) for name in ("challenge", "video_proof", "moderation")}
        password = self.phone_password or auth["TEST_PASSWORD"]
        account = auth["register"](gateway, EMAIL, password=password)
        moderator = UUID(account["user"]["id"])
        fixture["sql"](container, "test_identity",
                       f"UPDATE user_roles SET role_id=2 WHERE user_id='{moderator}' AND role_id=1")
        other = auth["register"](gateway, "player@example.com")
        player = other["session"]["accessToken"]
        request = fixture["request_json"]

        def login(email, secret):
            status, _, body = request(gateway + "/api/v1/auth/login", "POST",
                                      {"email": email, "password": secret})
            assert status == 200, status
            return body["accessToken"]

        token = login(EMAIL, password)
        endpoint = self.options["VIDEO_PROOF_S3_PRESIGN_ENDPOINT"]
        submission, second = uuid4(), uuid4()
        proofs = training["prepare_challenge"](sql["challenge"], [submission, second],
                                              first_player=other["user"]["id"], target=30)
        assemble(sql["video_proof"], self.directory, endpoint, proofs, submission, 10)
        moderation = sql["moderation"]
        review["wait_for"](lambda: moderation("SELECT count(*) FROM moderation_review_cases") == "1")
        cases = gateway + CASES
        item, = request(cases, token=token)[2]["items"]
        case = cases + "/" + item["caseId"]
        detail = request(case, token=token)[2]
        assert item["aiStatus"] == detail["aiStatus"] == "NOT_RECOGNIZED" and detail["ai"] is None
        playback = gateway + "/api/v1/video-proof/assets/" + detail["asset"]["id"] + "/playback?caseId=" + item["caseId"]
        command = {"caseVersion": 1, "verdict": "APPROVE", "reason": None,
                   "observed": {"exerciseId": 2, "variationId": 2, "value": 30, "unit": "REP", "technique": "CORRECT"}}
        assert request(cases)[0] == 401
        for path in (cases, case, playback):
            denied(request(path, token=player), 403)
        denied(request(case + "/decisions", "POST", command, player, str(uuid4())), 403)
        check_storage(self.admin, sql["video_proof"], request(playback, token=token)[2]["url"])
        assert request(cases, token=token)[2]["items"] == [item]
        if self.phone_password:
            print("READY Gateway", urlsplit(gateway).port, "MinIO", urlsplit(endpoint).port, flush=True)
            deadline = time.monotonic() + 1200
            while moderation("SELECT count(*) FROM moderation_review_decisions") == "0":
                if time.monotonic() > deadline:
                    raise TimeoutError("Phone did not submit the decision")
                time.sleep(3)
        else:
            args = (case + "/decisions", "POST", command, token, str(uuid4()))
            status, _, receipt = request(*args)
            assert status == 201 and request(*args)[2] == receipt
        verify_decision(sql, submission)
        # A phone run can take longer than either original access token's lifetime.
        token = login(EMAIL, password)
        player = login("player@example.com", auth["TEST_PASSWORD"])
        denied(request(playback, token=token), 404)
        assert request(cases, token=token)[2]["items"] == []
        assemble(sql["video_proof"], self.directory, endpoint, proofs, second, 6)
        review["wait_for"](lambda: moderation("SELECT count(*) FROM moderation_review_cases") == "2")
        item, = request(cases, token=token)[2]["items"]
        case = cases + "/" + item["caseId"]
        asset = request(case, token=token)[2]["asset"]["id"]
        playback = gateway + "/api/v1/video-proof/assets/" + asset + "/playback?caseId=" + item["caseId"]
        reject = {"caseVersion": 1, "verdict": "REJECT_UNSUITABLE_CONTENT",
                  "reason": "Неподходящее видео", "observed": None}
        assert request(case + "/decisions", "POST", reject, token, str(uuid4()))[0] == 201
        review["wait_for"](lambda: moderation("SELECT count(*) FROM moderation_outbox WHERE published_at IS NOT NULL") == "2")
        payload = decision_payload(moderation, second)
        assert payload["reason"] == reject["reason"] and payload["verdict"] == reject["verdict"]
        assert sql["challenge"](f"""
            SELECT a.decision_id,a.verdict,s.status,p.status FROM challenge_proof_authorizations a
              JOIN participant_task_states s USING(participant_id,task_id)
              JOIN challenge_participants p ON p.id=a.participant_id
             WHERE a.submission_id='{second}' AND a.reason='Неподходящее видео'
        """) == payload["decisionId"] + "|REJECT_UNSUITABLE_CONTENT|FAILED|ELIMINATED"
        denied(request(case, token=player), 403)
        denied(request(playback, token=player), 403)
        denied(request(playback, token=token), 404)
        assert request(cases, token=token)[2]["items"] == []
        versions = self.admin.list_object_versions(Bucket=BUCKET)
        assert len(versions["Versions"]) == 6 and not versions.get("DeleteMarkers")
        work = self.directory / "processing"
        remaining = {path.relative_to(work).as_posix(): path.stat().st_size
                     for path in work.rglob("*") if path.is_file()}
        assert remaining == {"ai/workspace.lock": 0}, remaining
        print("PASS Gateway, USER denied, Reject, closed playback, four source versions + two MP4, empty AI lock only")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run without -O")
    install_opener(build_opener(ProxyHandler({}), NoRedirect()))
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--phone", action="store_true", help="Wait for the moderator on an isolated device")
    phone = parser.parse_args().phone
    password = os.environ.pop("REVIEW_TEST_PASSWORD", None)
    if phone and not password:
        parser.error("Set REVIEW_TEST_PASSWORD to a fresh temporary password for the test moderator")
    for name in list(os.environ):
        if name.upper().startswith(("SPRING_", "SERVER_", "GATEWAY_", "IDENTITY_", "DATABASE_", "JAVA_TOOL_OPTIONS",
                                    "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS")):
            del os.environ[name]
    os.environ["JAVA_TOOL_OPTIONS"] = "-Xmx192m -XX:ActiveProcessorCount=2 -XX:TieredStopAtLevel=1"
    os.environ["SERVER_ADDRESS"] = "127.0.0.1"
    auth = runpy.run_path("scripts/verify-daily-reward-e2e.py")
    with review["stand"]() as setup, infrastructure(setup[2]) as (admin, options):
        auth["main"](GatewayReview(setup, admin, options, password if phone else None))
