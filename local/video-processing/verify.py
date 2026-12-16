"""Run 031 T003/T004 on disposable loopback services. Requires both local images and minio/requirements.txt."""

import base64
import hashlib
import json
import os
import secrets
import subprocess
import sys
import tempfile
import time
import uuid
from contextlib import closing
from datetime import datetime, timedelta, timezone
from pathlib import Path

from botocore.exceptions import ClientError
from minio.credentials import StaticProvider
from minio.minioadmin import MinioAdmin

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[1]
sys.path.insert(0, str(HERE.parent / "minio"))
import settings
import start

BUCKET = settings.BUCKET
IMAGE = "fitness-local-media:8.0.1-r1-031"


def run(*args, **kwargs):
    subprocess.run(args, check=True, **kwargs)


def require(condition, label):
    if not condition:
        raise RuntimeError(label)


def wait_file(path, timeout=30):
    end = time.monotonic() + timeout
    while not path.exists():
        require(time.monotonic() < end, f"Timeout waiting for {path.name}")
        time.sleep(0.1)


def check_watchdog(compose, work):
    # Freeze serve(), leaving the supervisor and Docker init running.
    compose("exec", "-T", "media", "python3", "-c", """
import os, signal
from pathlib import Path
workers = [p for p in Path('/proc').glob('[0-9]*')
           if (p/'cmdline').read_bytes().split(bytes([0]))[0:3] == [b'python3', b'-B', b'/opt/worker.py']]
assert len(workers) == 2
os.kill(max(int(p.name) for p in workers), signal.SIGSTOP)
""")
    owner = {"jobId": str(uuid.uuid4()), "attemptCount": 1}
    request = work / "in/request.json"
    result = work / "out/result.json"
    result.write_text(json.dumps(owner | {"attemptCount": 2, "durationMs": 1}))
    request.write_text(json.dumps(owner | {"deadlineAt": datetime.now(timezone.utc).isoformat()}))
    end = time.monotonic() + 40
    while json.loads(result.read_text()) != owner | {"errorCode": "TIMEOUT"}:
        require(time.monotonic() < end, "Watchdog or foreign reply")
        time.sleep(0.25)
    request.unlink()
    result.unlink()
    print("PASS automatic restart after SIGSTOP, stale reply replaced by matching timeout")


def check_damaged_media(work, data, original, duration):
    source = work / "in/source.mp4"
    playback = work / "out/playback.mp4"
    request = work / "in/request.json"
    result = work / "out/result.json"

    def submit(job, attempt, expected):
        owner = {"jobId": job, "attemptCount": attempt}
        deadline = datetime.now(timezone.utc) + timedelta(seconds=30)
        temp = work / "in/request.tmp"
        temp.write_text(json.dumps(owner | {"deadlineAt": deadline.isoformat()}))
        temp.rename(request)
        wait_file(result)
        require(json.loads(result.read_text()) == owner | expected, "Damaged media or retry")
        request.unlink()
        result.unlink()

    for content, output, error in ((data[:32], original, "INVALID_MEDIA"),
                                   (data, original[:32], "WORKER_UNAVAILABLE")):
        job = str(uuid.uuid4())
        source.write_bytes(content)
        playback.write_bytes(output)
        stamp = playback.stat().st_mtime_ns
        submit(job, 1, {"errorCode": error})
        require(playback.stat().st_mtime_ns == stamp and playback.read_bytes() == output, "Unexpected rebuild")
        playback.unlink()
        if error == "WORKER_UNAVAILABLE":
            submit(job, 2, {"durationMs": duration})
            require(playback.read_bytes() == original, "Retry changed playback")
            playback.unlink()
    print("PASS damaged input rejected, damaged output rebuilt only on the next attempt")


def denied(operation, **params):
    try:
        operation(Bucket=BUCKET, **params)
    except ClientError as error:
        require(error.response["ResponseMetadata"]["HTTPStatusCode"] == 403, "Expected HTTP 403")
    else:
        raise RuntimeError("Unexpected permission")


def check_tracks(work):
    """Exercise rotation, a longer AAC track and missing audio."""
    base = ["docker", "run", "--rm", "--network", "none", "--mount", f"type=bind,src={work},dst=/work",
            IMAGE, "ffmpeg", "-v", "error"]
    run(*base, "-display_rotation", "90", "-i", "in/source.mp4", "-c", "copy", "in/portrait.mp4")
    run(*base, "-i", "in/source.mp4", "-c", "copy", "-an", "in/no-audio.mp4")
    run(*base, "-i", "in/source.mp4", "-f", "lavfi", "-i", "sine=sample_rate=48000:duration=5",
        "-map", "0:v:0", "-map", "1:a:0", "-c:v", "copy", "-c:a", "aac", "in/long-audio.mp4")
    run("docker", "run", "--rm", "--network", "none", "--mount", f"type=bind,src={work},dst=/work",
        IMAGE, "python3", "-B", "-c", """
import sys, time
sys.path.insert(0, '/opt')
import media, worker
deadline = time.time() + 30
media.SOURCE.rename('in/complete.mp4')
media.Path('in/no-audio.mp4').rename(media.SOURCE)
assert worker.outcome(deadline) == {'errorCode': 'INVALID_MEDIA'}
media.SOURCE.unlink()
media.Path('in/portrait.mp4').rename(media.SOURCE)
assert 'durationMs' in worker.outcome(deadline)
tracks, _, _ = media.inspect(media.PLAYBACK, deadline)
assert abs(tracks['h264'][0]['side_data_list'][0]['rotation']) == 90
media.PLAYBACK.unlink()
media.SOURCE.unlink()
media.Path('in/long-audio.mp4').rename(media.SOURCE)
reply = worker.outcome(deadline)
assert 2900 <= reply['durationMs'] <= 3100
tracks, _, _ = media.inspect(media.PLAYBACK, deadline)
assert tracks['aac'][2] >= 4.9
media.PLAYBACK.unlink()
media.SOURCE.unlink()
media.Path('in/complete.mp4').rename(media.SOURCE)
""")
    print("PASS 90 degree rotation and longer audio preserved, missing audio rejected")


def check_media(work, compose):
    source = work / "in/source.mp4"
    playback = work / "out/playback.mp4"
    result = work / "out/result.json"
    request = work / "in/request.json"
    # Run the production assembler without the publisher to recreate the exact rename boundary.
    run("docker", "run", "--rm", "--network", "none", "--mount", f"type=bind,src={work},dst=/work",
        IMAGE, "ffmpeg", "-v", "error", "-f", "lavfi", "-i", "testsrc2=size=320x240:rate=30",
        "-f", "lavfi", "-i", "sine=sample_rate=48000", "-t", "3", "-c:v", "libx264", "-bf", "0",
        "-g", "30", "-c:a", "aac", "-movflags", "+empty_moov+frag_keyframe+default_base_moof",
        "in/source.mp4")
    check_tracks(work)
    run("docker", "run", "--rm", "--network", "none", "--mount", f"type=bind,src={work},dst=/work",
        IMAGE, "python3", "-B", "-c",
        "import sys,time; sys.path.insert(0,'/opt'); import media; media.assemble(time.time()+60)")
    original = playback.read_bytes()
    stamp = playback.stat().st_mtime_ns
    owner = {"jobId": str(uuid.uuid4()), "attemptCount": 1}
    deadline = datetime.now(timezone.utc) + timedelta(seconds=60)
    request.write_text(json.dumps(owner | {"deadlineAt": deadline.isoformat()}))
    compose("up", "-d", "--no-build", "media")
    wait_file(result)
    reply = json.loads(result.read_text())
    require(reply == owner | {"durationMs": 3021}, "Restart verification")
    response_stamp = result.stat().st_mtime_ns
    time.sleep(0.6)
    require(result.stat().st_mtime_ns == response_stamp, "Reprocessed completed request")
    require(playback.stat().st_mtime_ns == stamp and playback.read_bytes() == original, "Unexpected remux")
    request.unlink()
    result.unlink()
    playback.unlink()
    data = source.read_bytes()
    check_damaged_media(work, data, original, reply["durationMs"])
    source.unlink()
    compose("exec", "-T", "media", "python3", "-B", "-", input=(HERE / "media_checks.py").read_bytes())
    check_watchdog(compose, work)
    compose("stop", "-t", "1", "media")
    print("PASS rename recovery without remux, duplicate and child timeout", flush=True)
    return data, original, reply["durationMs"]


def fixtures(root, upload, processing, source, playback, duration):
    split = source.index(b"moof") - 4
    cases = []
    # Outage, two recoveries, S3 quota, two result publication failures, healthy successor.
    for attempts in ([], [1, 2], [1, 5], [], [], [], []):
        job, submission = str(uuid.uuid4()), str(uuid.uuid4())
        parts = []
        for suffix, data in zip(("init.mp4", "parts/00000.m4s"), (source[:split], source[split:])):
            key = f"v1/submissions/{submission}/{suffix}"
            stored = upload.put_object(Bucket=BUCKET, Key=key, IfNoneMatch="*", Body=data)
            parts.append(dict(objectKey=key, objectVersion=stored["VersionId"], sizeBytes=len(data),
                              sha256=hashlib.sha256(data).hexdigest()))
            # A different current version must not affect a confirmed version.
            if not attempts:
                with closing(settings.client()) as admin:
                    admin.put_object(Bucket=BUCKET, Key=key, Body=b"later")
            denied(processing.put_object, Key=key + ".other", Body=b"x")
        cases.append(dict(jobId=job, source=dict(submissionId=submission, durationMs=duration, parts=parts)))
        for number in attempts:
            key = f"v1/playback/{job}/{number}.mp4"
            meta = {"submission-id": submission, "size-bytes": str(len(playback)),
                    "sha256": hashlib.sha256(playback).hexdigest(), "duration-ms": str(duration)}
            stored = processing.put_object(Bucket=BUCKET, Key=key, Body=playback, ContentType="video/mp4",
                                           Metadata=meta, IfNoneMatch="*")
            denied(upload.get_object, Key=key, VersionId=stored["VersionId"])
            denied(upload.put_object, Key=key + ".other", Body=b"x")
            denied(upload.list_object_versions, Prefix=key)
            denied(processing.delete_object, Key=key, VersionId=stored["VersionId"])
            try:
                processing.put_object(Bucket=BUCKET, Key=key, Body=b"x", IfNoneMatch="*")
            except ClientError as error:
                require(error.response["ResponseMetadata"]["HTTPStatusCode"] == 412, "Conditional PUT")
            else:
                raise RuntimeError("Replaced playback")
    (root / "fixtures.json").write_text(json.dumps(cases))
    print("PASS upload and processing IAM, versioned conditional PUT", flush=True)
    return cases


def check_no_space(root, compose, test):
    """Apply faults only inside the disposable stand, between requests from the Java test."""
    def wait(relative):
        end = time.monotonic() + 60
        while not (root / relative).exists():
            require(test.poll() is None and time.monotonic() < end, f"Stand failed before {relative}")
            time.sleep(0.1)

    wait("set-quota")
    keys = root / "keys"
    admin = MinioAdmin(endpoint="127.0.0.1:19000", region="us-east-1", secure=False,
                       credentials=StaticProvider((keys / "root_user").read_text(),
                                                  (keys / "root_password").read_text()))
    admin.bucket_quota_set(BUCKET, 1)
    (root / "quota-ready").touch()
    wait("clear-quota")
    admin.bucket_quota_clear(BUCKET)
    compose("stop", "-t", "1", "media")
    (root / "media-stopped").touch()
    for boundary in ("before", "after"):
        if boundary == "after":
            wait("partial-blocked")
        wait("work/in/request.json")
        compose("run", "--rm", "--no-deps", "-T", "media", "python3", "-B", "-", boundary,
                input=(HERE / "no_space.py").read_bytes(), timeout=30)
    wait("resume-after-space")
    compose("start", "media")


def verify_stand(root, compose, processing, cases, original):
    env = dict(os.environ, VIDEO_STAND_031=str(root))
    run("docker", "info", "--format", "{{.ServerVersion}}")
    with subprocess.Popen([str(REPO / "mvnw.cmd"), "-B", "-ntp", "-pl", "services/video-proof-service", "-am",
                           "-Dtest=ProcessingStandIntegrationTest,PlaybackStorageTest", "-Dsurefire.failIfNoSpecifiedTests=false",
                           "test"], cwd=REPO, env=env) as test:
        while test.poll() is None and not (root / "resume").exists():
            time.sleep(0.2)
        require((root / "resume").exists(), "Test did not reach pause")
        history = processing.list_object_versions(Bucket=BUCKET, Prefix=f"v1/playback/{cases[0]['jobId']}/")
        require(not history.get("Versions"), "PUT before container restart")
        compose("start", "media")
        check_no_space(root, compose, test)
        require(test.wait() == 0, "Java stand test failed")
    assets = json.loads((root / "assets.json").read_text(encoding="utf-8"))
    stored_versions = {}
    for case, numbers in zip(cases, ([2], [1, 2], [1, 5], [], [], [], [1]), strict=True):
        for part in case["source"]["parts"]:
            response = processing.get_object(Bucket=BUCKET, Key=part["objectKey"], VersionId=part["objectVersion"])
            with response["Body"] as body:
                require(hashlib.sha256(body.read()).hexdigest() == part["sha256"], "Source changed")
        prefix = f"v1/playback/{case['jobId']}/"
        history = processing.list_object_versions(Bucket=BUCKET, Prefix=prefix)
        versions = history.get("Versions", [])
        require(not history.get("DeleteMarkers"), "Deleted playback")
        require(sorted(v["Key"] for v in versions) == [f"{prefix}{n}.mp4" for n in numbers], "Extra PUT")
        for version in versions:
            stored_versions[version["Key"]] = version["VersionId"]
            response = processing.get_object(Bucket=BUCKET, Key=version["Key"], VersionId=version["VersionId"])
            with response["Body"] as body:
                require(body.read() == original and response["ContentType"] == "video/mp4"
                        and response["ServerSideEncryption"] == "AES256", "Stored bytes or headers")
    for asset in assets:
        key = asset["object_key"]
        require(stored_versions[key] == asset["object_version"], f"Wrong video_assets.object_version for {key}")
    for folder in ("in", "out"):
        require(not any((root / "work" / folder).iterdir()), "Workspace not empty")
    print("PASS stopped beyond lease, resumed, newest attempts recovered, all accepted MP4 versions match MinIO")
    print("PASS MinIO quota and ENOSPC before/after rename, late NO_SPACE, no retry, healthy successor,"
          " 14 source versions unchanged, 6 MP4s, clean workspace")


def verify(root):
    project = "t003-" + uuid.uuid4().hex[:12]
    work = root / "work"
    (work / "in").mkdir(parents=True)
    (work / "out").mkdir()
    keys = root / "keys"
    keys.mkdir()
    settings.SECRETS = start.SECRETS = keys
    (keys / "root_user").write_text(secrets.token_hex(10))
    (keys / "root_password").write_text(secrets.token_urlsafe(36))
    (keys / "kms").write_text("test:" + base64.b64encode(secrets.token_bytes(32)).decode())
    env = dict(os.environ, VIDEO_PROOF_PROCESSING_WORK_DIR=work.as_posix(),
               RABBITMQ_USERNAME="video-proof", RABBITMQ_PASSWORD=secrets.token_urlsafe(32))

    def compose(*args, **kwargs):
        run("docker", "compose", "-p", project, "-f", str(HERE / "compose.yaml"), *args, env=env, **kwargs)

    run("docker", "run", "-d", "--rm", "--name", project, "--tmpfs", "/data", "-p", "127.0.0.1:19000:9000",
        "--mount", f"type=bind,src={keys},dst=/run/secrets,readonly",
        "-e", "MINIO_ROOT_USER_FILE=/run/secrets/root_user", "-e", "MINIO_ROOT_PASSWORD_FILE=/run/secrets/root_password",
        "-e", "MINIO_KMS_SECRET_KEY_FILE=/run/secrets/kms", "fitness-local-minio:2025-10-15", "server", "/data", "--quiet")
    try:
        with closing(settings.client()) as admin:
            start.configure_bucket(admin)
        for processing in (False, True):
            start.provision_video_proof(processing=processing, directory=root)
        source, playback, duration = check_media(work, compose)

        def account(stem):
            return closing(settings.client(credentials=(root / f"{stem}-access-key", root / f"{stem}-secret-key")))

        with account("video-proof-s3") as upload, account("video-processing") as processing:
            cases = fixtures(root, upload, processing, source, playback, duration)
            verify_stand(root, compose, processing, cases, playback)
    finally:
        run("docker", "stop", project)
        compose("down", "-t", "1")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="video-031-") as directory:
        verify(Path(directory))
