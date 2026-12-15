"""One fixed workspace, one worker and a separate watchdog for container restart."""

import errno
import json
import os
import select
import subprocess
import time
from datetime import datetime
from pathlib import Path
from uuid import UUID

from media import PART, PLAYBACK, assemble

REQUEST = Path("in/request.json")
RESULT = Path("out/result.json")
TEMP = Path("out/result.tmp")
NO_SPACE = Path("out/no-space")


def answered(request):
    """A foreign reply must not keep this request waiting forever."""
    try:
        with RESULT.open("rb") as file:
            answer = json.loads(file.read(1025))
    except (FileNotFoundError, ValueError):
        return False
    if not isinstance(answer, dict) or len(answer) != 3:
        return False
    if (answer.get("jobId") != request["jobId"] or type(answer.get("attemptCount")) is not int
            or answer["attemptCount"] != request["attemptCount"]):
        return False
    duration = answer.get("durationMs")
    return (type(duration) is int and 0 < duration < 2**63
            or answer.get("errorCode") in ("TIMEOUT", "INVALID_MEDIA", "NO_SPACE", "WORKER_UNAVAILABLE"))


def read_request():
    # Java removes the request before the result. Recheck after reading to
    # exclude a complete cleanup and handoff between the two observations.
    if not REQUEST.exists():
        return None
    with REQUEST.open("rb") as file:
        body = file.read(1025)
    request = json.loads(body)
    if len(body) > 1024 or set(request) != {"jobId", "attemptCount", "deadlineAt"} or answered(request):
        return None
    with REQUEST.open("rb") as file:
        if file.read(1025) != body:
            return None
    attempt = request["attemptCount"]
    if str(UUID(request["jobId"])) != request["jobId"] or type(attempt) is not int or not 1 <= attempt <= 5:
        return None
    deadline = datetime.fromisoformat(request.pop("deadlineAt"))
    if deadline.tzinfo is None:
        return None
    return request, deadline.timestamp()


def outcome(deadline):
    if NO_SPACE.exists():
        return {"errorCode": "NO_SPACE"}
    try:
        return assemble(deadline)
    except (TimeoutError, subprocess.TimeoutExpired):
        return {"errorCode": "TIMEOUT"}
    except (ValueError, KeyError, TypeError, ArithmeticError):
        return {"errorCode": "INVALID_MEDIA"}
    except OSError as error:
        return {"errorCode": "NO_SPACE" if error.errno == errno.ENOSPC else "WORKER_UNAVAILABLE"}


def remember_full_disk():
    # Keep the error across a restart, even if publishing the tiny JSON
    # still fails. Reuse an existing entry before releasing its bytes.
    if not NO_SPACE.exists():
        for path in (PART, PLAYBACK, TEMP):
            if path.exists():
                path.replace(NO_SPACE)
                break
    with NO_SPACE.open("wb"):
        pass


def publish(owner, result, deadline, heartbeat):
    while True:
        heartbeat(time.time())
        if time.time() >= deadline and result.get("errorCode") != "NO_SPACE":
            result = {"errorCode": "TIMEOUT"}
        try:
            if result.get("errorCode") == "NO_SPACE":
                remember_full_disk()
            with TEMP.open("w", encoding="ascii") as file:
                json.dump(owner | result, file)
                file.flush()
                os.fsync(file.fileno())
            TEMP.replace(RESULT)
            return
        except OSError as error:
            if error.errno == errno.ENOSPC:
                result = {"errorCode": "NO_SPACE"}
                try:
                    remember_full_disk()
                except OSError:
                    pass
            time.sleep(1)


def serve(heartbeat):
    while True:
        heartbeat(time.time())
        try:
            request = read_request()
        except (ValueError, KeyError, TypeError, AttributeError, OSError):
            request = None
        if request is None:
            time.sleep(0.25)
            continue
        owner, deadline = request
        heartbeat(deadline)
        result = outcome(deadline)
        publish(owner, result, deadline, heartbeat)


def supervise():
    # Linux container only. If the worker itself hangs, exiting the main
    # process stops the namespace and Compose starts a clean process tree.
    reader, writer = os.pipe()
    if os.fork() == 0:
        os.close(reader)
        try:
            serve(lambda until: os.write(writer, f"{until}\n".encode("ascii")))
        finally:
            os._exit(1)
    os.close(writer)
    limit = time.time() + 5
    with os.fdopen(reader, "rb", buffering=0) as pipe:
        while select.select([pipe], [], [], max(0, limit - time.time()))[0]:
            line = pipe.readline()
            if not line:
                break
            limit = max(time.time(), min(time.time() + 900, float(line))) + 5
    os._exit(1)


if __name__ == "__main__":
    supervise()
