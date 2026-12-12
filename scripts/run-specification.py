"""Run open Markdown tasks in dependency order. Only explicit -Spec invokes orchestration."""
import argparse
from pathlib import Path
import re
import runpy
import subprocess
import sys

sys.dont_write_bytecode = True
from takt_plan import TASK, active_directory, check_branch, finish_task, read, task_packet
from takt_workspace import doctor, isolated_run
from takt_scope import ROOT, branch, check_changes, git, run_lock, snapshot

launch = runpy.run_path(str(Path(__file__).with_name("run-task.py")))["launch"]


def schedule(directory, preview=False):
    entries = list(TASK.finditer(read(ROOT, directory / "tasks.md")))
    ids = [row[2] for row in entries]
    if not ids or len(ids) != len(set(ids)):
        raise ValueError("Expected distinct task IDs in tasks.md")
    remaining = [row[2] for row in entries if row[1] == " "]
    order = []
    while remaining:
        errors = []
        for task_id in remaining:
            try:
                task_packet(ROOT, task_id, planned=order, directory=directory, preview=preview)
            except ValueError as error:
                errors.append(f"{task_id}: {error}")
                continue
            order.append(task_id)
            remaining.remove(task_id)
            break
        else:
            raise ValueError("\n".join(errors))
    return order


def run(number, commit, preview, diagnosis=False, resume=False):
    if not re.fullmatch(r"\d+", number):
        raise ValueError("Expected a numeric specification ID")
    if preview:
        matches = list((ROOT / "specs").glob(number + "-*/spec.md"))
        if len(matches) != 1:
            raise ValueError("Expected one matching specification")
        directory = matches[0].parent.relative_to(ROOT)
        print("Preview only. Active specification and prerequisites are enforced on execution.")
    else:
        directory = active_directory(ROOT)
        if directory.name.split("-", 1)[0] != number:
            raise ValueError(f"Active specification is {directory.name}, requested {number}")
        check_branch(ROOT, branch())
    order = schedule(directory, preview)
    print(f"{number}: " + (" -> ".join(order) or "all tasks completed"), flush=True)
    if diagnosis or (not preview and order):
        checks = set()
        for index, key in enumerate(order):
            checks.update(task_packet(ROOT, key, planned=order[:index], directory=directory, preview=preview)["checks"])
        doctor(checks)
    if preview:
        return
    for task_id in order:
        if active_directory(ROOT) != directory:
            raise ValueError("Active specification changed")
        before = snapshot()
        if commit and before["files"]:
            raise ValueError("Per-task commits require a clean checkout")
        task = task_packet(ROOT, task_id)
        summary = launch(task, resume=resume)
        allowed = task["scope"]["developer"] + task["scope"]["tester"]
        check_changes(before, snapshot(), allowed)
        finish_task(ROOT, directory, task, summary)
        metadata = [(directory / name).as_posix() for name in ("tasks.md", "verification.md")]
        files = check_changes(before, snapshot(), allowed + metadata)
        if commit:
            git("add", "--", *files)
            git("commit", "--only", "-m", f"{number} {task_id}: {task['task'][:110]}", "--", *files)
        print(f"{task_id}: approved", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("number")
    parser.add_argument("--commit", action="store_true")
    parser.add_argument("--preview", action="store_true")
    parser.add_argument("--doctor", action="store_true")
    parser.add_argument("--resume", action="store_true")
    args = parser.parse_args()
    try:
        if args.preview or args.doctor:
            run(args.number, args.commit, True, diagnosis=args.doctor)
        else:
            if active_directory(ROOT).name.split("-", 1)[0] != args.number:
                raise ValueError(f"{args.number} is not active")
            isolated_run()
            with run_lock():
                run(args.number, args.commit, False, resume=args.resume)
    except (OSError, ValueError, KeyError, TypeError, subprocess.SubprocessError) as error:
        sys.exit(str(error))
