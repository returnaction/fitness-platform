"""Single LOCAL consumer. Only Java can publish or withdraw an input."""

import json
import signal
import subprocess
import sys
import time
from pathlib import Path
from uuid import UUID

ROOT = Path("/work")
POLL = 0.1
TIMEOUT = 15 * 60
COMMAND = [sys.executable, "-B", "analyze.py", "--stdin"]
stopping = False


def stop(signum, frame):
    global stopping
    stopping = True


def current(*, starting=False):
    try:
        if stopping:
            return None
        with (ROOT / "in/request.json").open("rb") as source:
            data = json.loads(source.read(1025))
        if starting and time.time_ns() // 1_000_000 >= data["startBeforeMs"]:
            return None
        value = data["requestId"]
        if isinstance(value, str) and str(UUID(value)) == value:
            return value
    except (OSError, KeyError, TypeError, ValueError):
        pass
    return None


def publish(name, content):
    target = ROOT / "out" / name
    temporary = target.with_suffix(".tmp")
    temporary.write_text(content, encoding="ascii")
    temporary.replace(target)


def count(request_id):
    """Reap the decoder before releasing the slot, including on cancellation."""
    deadline = time.monotonic() + TIMEOUT
    with (ROOT / "in/input.mp4").open("rb") as video, subprocess.Popen(
            COMMAND, stdin=video, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL) as child:
        try:
            while current() == request_id:
                left = deadline - time.monotonic()
                if left <= 0:
                    break
                try:
                    output, _ = child.communicate(timeout=min(POLL, left))
                except subprocess.TimeoutExpired:
                    continue
                if time.monotonic() >= deadline:
                    break
                if child.returncode != 0:
                    return {"status": "ERROR"}
                result = json.loads(output)
                if result["status"] == "OK":
                    return {"status": "OK", "counts": result["counts"], "version": result["version"]}
                if result["status"] == "NO_ESTIMATE":
                    return {"status": "NOT_RECOGNIZED", "version": result["version"]}
                return {"status": "ERROR"}
        finally:
            if child.poll() is None:
                child.kill()
                child.wait()
    return {"status": "TIMEOUT" if time.monotonic() >= deadline else "ERROR"}


def process(request_id):
    publish("running", request_id)
    try:
        # Java withdraws request.json before checking running. A late claim
        # must never open the MP4 of the next request.
        if current(starting=True) != request_id:
            return
        try:
            result = count(request_id)
        except (OSError, ValueError, TypeError, KeyError):
            result = {"status": "ERROR"}
        if current() == request_id:
            publish("result.json", json.dumps({"requestId": request_id, **result}))
    finally:
        (ROOT / "out/running").unlink(missing_ok=True)


def serve():
    # A restarted container has no surviving decoder. Never replay a job
    # interrupted by a crash or one whose result is still awaiting cleanup.
    output = ROOT / "out"
    try:
        previous = (output / "running").read_text(encoding="ascii")
    except FileNotFoundError:
        try:
            previous = json.loads((output / "result.json").read_bytes())["requestId"]
        except (FileNotFoundError, ValueError, TypeError, KeyError):
            previous = None
    for name in ("running", "running.tmp", "result.tmp"):
        (output / name).unlink(missing_ok=True)
    while not stopping:
        request_id = current(starting=True)
        if request_id and request_id != previous:
            previous = request_id
            process(request_id)
        time.sleep(POLL)


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, stop)
    serve()
