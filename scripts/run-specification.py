"""Run every open task of one approved specification, retaining review evidence."""
import argparse
from contextlib import contextmanager
import json
import os
from pathlib import Path
import re
import runpy
import subprocess
import sys
import tempfile
import uuid

api = runpy.run_path(str(Path(__file__).with_name("run-backend-task.py")))
ROOT = api["ROOT"]


def git(*args):
    return subprocess.check_output(["git", *args], cwd=ROOT)


@contextmanager
def run_lock():
    # Windows releases the byte-range lock even if the coordinator is interrupted.
    import msvcrt
    path = ROOT / ".takt/runs/specification.lock"
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("a+b") as lock:
        if path.stat().st_size == 0:
            lock.write(b"0")
            lock.flush()
        lock.seek(0)
        try:
            msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
        except OSError as error:
            raise ValueError("A specification run is already active in this checkout") from error
        yield


def save(path, text):
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as handle:
        path_tmp = Path(handle.name)
        handle.write(text.encode("utf-8"))
    try:
        os.replace(path_tmp, path)
    finally:
        path_tmp.unlink(missing_ok=True)


def schedule(directory):
    tasks = api["read"](ROOT, directory / "tasks.md")
    entries = list(api["TASK"].finditer(tasks))
    ids = [row[2] for row in entries]
    if not ids or len(ids) != len(set(ids)):
        raise ValueError("Expected distinct task IDs in tasks.md")
    remaining = [row[2] for row in entries if row[1] == " "]
    order = []
    while remaining:
        errors = []
        for task_id in remaining:
            try:
                api["task_packet"](ROOT, task_id, planned=order)
            except ValueError as error:
                errors.append(f"{task_id}: {error}")
                continue
            order.append(task_id)
            remaining.remove(task_id)
            break
        else:
            raise ValueError("\n".join(errors))
    return order


def approved_review(run_id, previous_logs):
    for log in sorted(set((ROOT / ".takt/runs").glob("*/logs/*.jsonl")) - previous_logs):
        with log.open(encoding="utf-8") as stream:
            first = json.loads(next(stream, "{}"))
            if first.get("type") != "workflow_start" or run_id not in str(first.get("task", "")):
                continue
            records = [json.loads(line) for line in stream if line.strip()]
        steps = [e for e in records if e.get("type") == "step_complete"]
        if (records and records[-1]["type"] == "workflow_complete" and steps
                and steps[-1]["step"] == "review" and steps[-1]["status"] == "done"):
            return log.relative_to(ROOT), steps
    raise ValueError("No successful final review for this invocation; task remains open")


def finish_task(directory, task_id, log, steps):
    path = ROOT / directory / "tasks.md"
    tasks = path.read_text(encoding="utf-8-sig")
    entry = next(row for row in api["TASK"].finditer(tasks) if row[2] == task_id)
    if entry[1] != " ":
        raise ValueError("Task status changed during execution")
    block = re.match(r"(\s*```takt-handoff\n)(.*?)(\n```)", tasks[entry.end():], re.S)
    state = json.loads(block[2])
    if state["status"] != "ready":
        raise ValueError("Handoff changed during execution")
    updated, count = re.subn(r'("status"\s*:\s*)"ready"', r'\1"completed"', block[2], count=1)
    if count != 1:
        raise ValueError("Missing ready checkpoint")
    tasks = (tasks[:entry.start(1)] + "x" + tasks[entry.end(1):entry.end()+block.start(2)]
             + updated + tasks[entry.end()+block.end(2):])
    report = ROOT / directory / "verification.md"
    text = report.read_text(encoding="utf-8-sig") if report.exists() else "# Проверка спецификации\n"
    evidence = [e for e in steps if e["step"] in ("test", "audit", "review")]
    section = "\n\n".join("### " + e["step"] + "\n\n" + e["content"] for e in evidence if e.get("content"))
    save(report, text.rstrip() + f"\n\n## {task_id} — принято ревьюером\n\n"
         + f"[Протокол TAKT](../../{log.as_posix()})\n\n" + section + "\n")
    save(path, tasks)


def run(number, commit, preview):
    directory = api["active_directory"](ROOT)
    if directory.name.split("-", 1)[0] != number:
        raise ValueError(f"Active specification is {directory.name}, requested {number}")
    branch = git("branch", "--show-current").decode().strip()
    if not branch or branch == "main":
        raise ValueError("Select the specification work branch")
    order = schedule(directory)
    print(f"{number} ({branch}): " + (" -> ".join(order) or "all tasks completed"), flush=True)
    if preview or not order:
        return
    for task_id in order:
        if api["active_directory"](ROOT) != directory or git("branch", "--show-current").decode().strip() != branch:
            raise ValueError("Active branch or specification changed")
        if commit and git("status", "--porcelain", "--untracked-files=all"):
            raise ValueError("Local per-task commits require a clean checkout before starting a task. "
                             "Save earlier changes or run without -Commit.")
        task = api["task_packet"](ROOT, task_id)
        task.update(checkout={"root": str(ROOT), "branch": branch}, run_id=uuid.uuid4().hex,
                    verification_record=(directory / "verification.md").as_posix())
        logs = set((ROOT / ".takt/runs").glob("*/logs/*.jsonl"))
        api["launch"](task)
        log, steps = approved_review(task["run_id"], logs)
        if api["active_directory"](ROOT) != directory or git("branch", "--show-current").decode().strip() != branch:
            raise ValueError("Checkout changed during execution")
        for path, digest in task["documents"].items():
            if api["digest"](api["read"](ROOT, path)) != digest:
                raise ValueError(f"Assignment changed during execution: {path}")
        if commit:
            paths = git("ls-files", "-moz", "--exclude-standard").split(b"\0")
            changed = list(dict.fromkeys(os.fsdecode(path) for path in paths if path))
            allowed = task.get("commit_paths", [])
            unexpected = [path for path in changed if not any(
                path == scope or (scope.endswith("/") and path.startswith(scope)) for scope in allowed)]
            if unexpected or git("diff", "--cached", "--name-only"):
                raise ValueError(f"Unexpected staged or out-of-scope changes; commit stopped: {unexpected}")
        finish_task(directory, task_id, log, steps)
        if commit:
            paths = git("ls-files", "-moz", "--exclude-standard").split(b"\0")
            changed = list(dict.fromkeys(os.fsdecode(path) for path in paths if path))
            if git("diff", "--cached", "--name-only"):
                raise ValueError("Unexpected staged changes: inspect before committing")
            git("add", "--", *changed)
            git("commit", "--only", "-m", f"{number} {task_id}: {task['task'].split('. ', 1)[-1].split('. ')[0][:100]}", "--", *changed)
        print(f"{task_id}: approved", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("number")
    parser.add_argument("--commit", action="store_true")
    parser.add_argument("--preview", action="store_true")
    args = parser.parse_args()
    try:
        if args.preview:
            run(args.number, args.commit, True)
        else:
            with run_lock():
                run(args.number, args.commit, False)
    except (OSError, ValueError, KeyError, TypeError, subprocess.CalledProcessError) as error:
        sys.exit(str(error))
