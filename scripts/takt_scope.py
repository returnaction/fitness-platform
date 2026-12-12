"""Check actual changes at TAKT role boundaries. This is a diff guard, not an OS sandbox."""
from contextlib import contextmanager
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
RUNS = ROOT / ".takt/runs"


def save(path, text):
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as handle:
        temp = Path(handle.name)
        handle.write(text.encode("utf-8"))
    try:
        os.replace(temp, path)
    finally:
        temp.unlink(missing_ok=True)


def save_json(path, data):
    save(path, json.dumps(data, ensure_ascii=False, indent=2) + "\n")


def git(*args):
    return subprocess.check_output(["git", *args], cwd=ROOT)


def branch():
    name = git("branch", "--show-current").decode().strip()
    if not name or name.lower() in ("main", "master"):
        raise ValueError("Select a specification work branch")
    return name


@contextmanager
def run_lock():
    """Both single tasks and full runs use the same OS lock, released on exit."""
    RUNS.mkdir(parents=True, exist_ok=True)
    with (RUNS / "specification.lock").open("a+b") as lock:
        if os.name == "nt":
            import msvcrt
            if not lock.tell():
                lock.write(b"0")
                lock.flush()
            lock.seek(0)
            msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
        else:
            import fcntl
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        yield


def snapshot():
    if git("diff", "--cached", "--name-only", "-z"):
        raise ValueError("Staged changes detected. Keep the index unchanged during TAKT.")
    names = git("ls-files", "-moz", "--exclude-standard").split(b"\0")
    files = {}
    for raw in sorted(set(names) - {b""}):
        name = os.fsdecode(raw)
        path = ROOT / name
        if path.is_symlink() or not path.resolve().is_relative_to(ROOT):
            raise ValueError(f"Unexpected link: {name}")
        files[name] = hashlib.sha256(path.read_bytes()).hexdigest() if path.exists() else None
    return {"branch": branch(), "head": git("rev-parse", "HEAD").decode().strip(), "files": files}


def changed(before, after):
    if any(before[k] != after[k] for k in ("branch", "head")):
        raise ValueError("Branch or HEAD changed during execution")
    old, new = before["files"], after["files"]
    missing = object()
    return sorted(p for p in old.keys() | new.keys() if old.get(p, missing) != new.get(p, missing))


def allowed(name, paths):
    return any(name == scope or (scope.endswith("/") and name.startswith(scope)) for scope in paths)


def check_changes(before, after, paths):
    delta = changed(before, after)
    extra = [name for name in delta if not allowed(name, paths)]
    if extra:
        raise ValueError(f"Out-of-scope changes: {extra}")
    return delta


def runtime_path(name):
    path = (ROOT / name).resolve(strict=True)
    if not path.is_relative_to(RUNS) or path.name != "runtime.json":
        raise ValueError("Unexpected TAKT runtime")
    return path


def checkpoint(manifest, role):
    runtime = json.loads(manifest.read_text(encoding="utf-8"))
    progress = manifest.with_name("scope.json")
    state = json.loads(progress.read_text(encoding="utf-8"))
    if state.get("blocked"):
        raise ValueError(state["blocked"])
    try:
        current = snapshot()
        delta = check_changes(state["last"], current, runtime["scope"].get(role, []))
    except (ValueError, OSError, subprocess.SubprocessError) as error:
        state["blocked"] = f"{role}: {error}"
        save_json(progress, state)
        raise
    state["last"] = current
    state["steps"].append({"role": role, "files": delta})
    save_json(progress, state)
    return current


if __name__ == "__main__":
    checkpoint(runtime_path(sys.argv[2]), sys.argv[1])
