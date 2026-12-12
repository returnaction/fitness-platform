"""Launch one TAKT task. OpenAPI, backend, mobile or acceptance."""
import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import time
import uuid

sys.dont_write_bytecode = True
from takt_plan import active_directory, check_branch, check_route, digest, finish_task, read, task_packet
from takt_evidence import WaitingForUser, account, approved_review, decision, required, version
from takt_workspace import doctor, isolated_run
from takt_scope import ROOT, RUNS, branch, check_changes, checkpoint, run_lock, save_json, snapshot


def cli_command():
    launcher = shutil.which("takt.cmd") or shutil.which("takt")
    if not launcher:
        raise ValueError("TAKT not found in PATH")
    if os.name == "nt":
        directory = Path(launcher).parent
        module = directory.parent if directory.name == ".bin" else directory / "node_modules"
        return ["node", str(module / "takt/bin/takt")]
    return [launcher]


def render(task, manifest, initial):
    import yaml
    name = "task-maven" if task["checks"] else "task-implementation"
    if task.get("report_only"):
        name = "task-report"
    template = read(ROOT, ".takt/workflows/" + name + ".yaml")
    path = manifest.relative_to(ROOT).as_posix()
    workflow = yaml.safe_load(template.replace("RUNTIME_FILE", path))
    acceptance = task["mode"] == "acceptance"
    if initial or acceptance:
        workflow["initial_step"] = "host_tests" if acceptance else initial
    for step in workflow["steps"]:
        if step.get("mode") == "system":
            continue
        role = {"implement": "developer", "self_review": "developer", "test": "tester"}.get(step["name"], "readonly")
        if not task["scope"].get(role):
            step["edit"] = False
        step["quality_gates"] = [{"type": "command", "name": f"scope-{role}",
                                  "command": f"python -B -X utf8 scripts/takt_scope.py {role} {path}"}]
    if acceptance:
        workflow["steps"] = [s for s in workflow["steps"] if s["name"] not in ("implement", "self_review", "test")]
    target = manifest.with_name(name + ".yaml")
    target.write_text(yaml.safe_dump(workflow, sort_keys=False, allow_unicode=True), encoding="utf-8")
    return str(target)


def token_usage(log):
    usage = log.with_name(log.stem + "-usage-events.phase.jsonl")
    if not usage.is_file():
        return None
    with usage.open(encoding="utf-8") as stream:
        counts = [json.loads(line).get("usage", {}).get("total_tokens") for line in stream if line.strip()]
    return sum(counts) if counts and all(isinstance(n, int) for n in counts) else None


def invoke(task, workflow, final_step, folder, attempt=0):
    logs = set(RUNS.glob("*/logs/*.jsonl"))
    packet = json.dumps(task, ensure_ascii=False)
    args = cli_command() + ["--pipeline", "--skip-git", "--provider", "codex"]
    if os.environ.get("TAKT_TASK_MODEL"):
        args += ["--model", os.environ["TAKT_TASK_MODEL"]]
    result = subprocess.run([*args, "-w", workflow, "--task", packet], cwd=ROOT)
    for log in sorted(set(RUNS.glob("*/logs/*.jsonl")) - logs):
        with log.open(encoding="utf-8") as stream:
            first = json.loads(next(stream, "{}"))
            if first.get("type") != "workflow_start" or task["run_id"] not in str(first.get("task", "")):
                continue
            events = [json.loads(line) for line in stream if line.strip()]
        steps = [e for e in events if e["type"] == "step_complete"]
        trace = {"tokens": token_usage(log), "log": log.relative_to(ROOT).as_posix(), "exit": result.returncode,
                 "steps": [{k: e[k] for k in ("step", "provider", "model", "providerOptions") if k in e}
                           for e in events if e["type"] == "step_start"]}
        save_json(folder / f"{final_step}-{attempt}-trace.json", trace)
        latest = folder / "latest.json"
        if latest.exists():
            build = json.loads(latest.read_text(encoding="utf-8"))["file"]
            waiting = json.loads((folder / build / "result.json").read_text(encoding="utf-8")).get("waiting")
            if waiting:
                raise WaitingForUser(waiting)
        endings = {"review", "correctness", "test", "diagnose"} if final_step == "review" else {final_step}
        if (result.returncode or not steps or events[-1]["type"] != "workflow_complete"
                or steps[-1]["step"] not in endings or steps[-1]["status"] != "done"):
            raise ValueError(f"TAKT stopped before approval. Inspect {trace['log']}")
        return steps
    raise ValueError("No matching TAKT log for this invocation")


def final_result(task, folder, current):
    if not task["checks"]:
        return {}
    latest = json.loads((folder / "latest.json").read_text(encoding="utf-8"))
    report = folder / latest["file"] / "result.json"
    result = json.loads(report.read_text(encoding="utf-8"))
    if (result.get("completed") != task["checks"] or result["run_id"] != task["run_id"]
            or result["snapshot"] != current or not result["commands"]
            or any(cmd["exit"] != 0 for cmd in result["commands"])):
        raise ValueError("Missing, failed or stale host checks")
    return result


def process(task, history, state_file, implement, from_host_tests):
    start = snapshot()
    check_branch(ROOT, start["branch"])
    task.update(run_id=uuid.uuid4().hex, checkout={"root": str(ROOT), "branch": start["branch"]})
    folder = RUNS / ("job-" + task["run_id"])
    folder.mkdir(parents=True)
    history["runs"].append(task["run_id"])
    save_json(state_file, history)
    task["open_findings"] = list(history["open"].values())
    task["run_folder"] = folder.relative_to(ROOT).as_posix()
    manifest = folder / "runtime.json"
    keys = ("USERPROFILE", "JAVA_HOME", "APPDATA", "LOCALAPPDATA", "ProgramFiles", "ProgramData",
            "PATH", "SystemRoot", "TEMP", "TMP", "PUB_CACHE", "FLUTTER_ROOT", "ANDROID_HOME", "ANDROID_SDK_ROOT")
    env = {k: os.environ[k] for k in keys if k in os.environ}
    save_json(manifest, {"task": task, "scope": task["scope"], "environment": env})
    save_json(folder / "scope.json", {"last": start, "steps": []})
    started = time.monotonic()
    takt_version = subprocess.check_output([*cli_command(), "--version"], text=True).strip()
    print("TAKT", takt_version, task["run_folder"], flush=True)
    if not implement or (task.get("prepare") and not from_host_tests):
        handoff = invoke(task, "task-handoff", "review-handoff", folder)
        check_changes(start, snapshot(), [])
        if not implement:
            return
        save_json(folder / "handoff.json", [s.get("content") for s in handoff])
        task["independent_plan"] = task["run_folder"] + "/handoff.json"
    initial = "host_tests" if from_host_tests else history.get("next")
    expected = []
    roles = {"implement": "developer", "self_review": "developer", "test": "tester", "host_tests": "runner"}
    attempt = 0
    while True:
        attempt += 1
        task["open_findings"] = list(history["open"].values())
        workflow = render(task, manifest, initial)
        steps = invoke(task, workflow, "review", folder, attempt)
        current = checkpoint(manifest, "readonly")
        progress = json.loads((folder / "scope.json").read_text(encoding="utf-8"))
        expected.extend(roles.get(step["step"], "readonly") for step in steps)
        expected.append("readonly")
        if [step["role"] for step in progress["steps"]] != expected:
            raise ValueError("Missing role checks")
        verdict = decision(steps[-1])
        if verdict["decision"] == "APPROVED":
            if steps[-1]["step"] != "review":
                raise ValueError("Missing final review")
            break
        if task["mode"] in ("report", "acceptance") or verdict["decision"] not in ("FIX_CODE", "FIX_TEST"):
            raise ValueError(verdict["summary"])
        initial = "implement" if verdict["decision"] == "FIX_CODE" else "test"
        history["next"] = initial
        account(history, verdict)
        save_json(state_file, history)
        if history["status"] == "WAITING_FOR_USER":
            raise WaitingForUser(f"Repeated or excessive returns: {history['counts']}. Inspect {state_file}")
    paths = task["scope"]["developer"] + task["scope"]["tester"]
    files = check_changes(start, current, paths)
    for path, expected in task["documents"].items():
        if digest(read(ROOT, path)) != expected:
            raise ValueError(f"Assignment changed during execution: {path}")
    result = final_result(task, folder, current)
    if task.get("contract"):
        if check_route(ROOT, task["contract"]) != (task.get("pins") or result.get("pins")):
            raise ValueError("The reviewed contract differs from the verified contract")
    if task["mode"] == "report":
        review = approved_review(task, steps, result)
    else:
        if len(steps) < 2 or steps[-2]["step"] != "correctness":
            raise ValueError("Missing correctness review")
        review = approved_review(task, steps[:-1], result)
        review["summary"] += "\n\nЧитаемость. " + verdict["summary"]
        review["findings"].extend(verdict["findings"])
        for item in history["open"].values():
            if item.get("needs_root_cause"):
                required(review.get("root_causes", {}), item["id"])
    trace = json.loads((folder / f"review-{attempt}-trace.json").read_text(encoding="utf-8"))
    summary = {"task": task["task_id"], "run_id": task["run_id"], "takt": takt_version,
               "base": start["head"], "version": version(task.get("inputs", ["services/", "apps/", "contracts/"])),
               "seconds": round(history["seconds"] + time.monotonic() - started, 1),
               "files": files, "review": review, "trace": trace, "commands": result.get("commands", []),
               "counts": {suite: {k: len(v) for k, v in data.items()} for suite, data in result.get("tests", {}).items()},
               "pins": result.get("pins"), "returns": history["returns"], "runs": history["runs"],
               "mutations": result.get("mutations", {}), "observations": result.get("observations", {})}
    traces = [json.loads(path.read_text(encoding="utf-8")) for run in history["runs"]
              for path in (RUNS / ("job-" + run)).glob("*-trace.json")]
    summary["tokens"] = (sum(t["tokens"] for t in traces) if traces and all(t.get("tokens") is not None
                         for t in traces) else None)
    summary["resumes"] = len(history["runs"]) - 1
    save_json(folder / "summary.json", summary)

    return summary


def launch(task, implement=True, from_host_tests=False, resume=False):
    if from_host_tests and not (implement and task["checks"] and task["mode"] != "report"):
        raise ValueError("--from-host-tests requires a host verification job")
    key = Path(task["verification_record"]).parent.name + "-" + task["task_id"]
    state = RUNS / ("state-" + key + ".json")
    history = dict(status="RUNNING", runs=[], returns=0, counts={}, open={}, seconds=0,
                   documents=task["documents"], head=snapshot()["head"])
    if implement and state.exists():
        last = json.loads(state.read_text(encoding="utf-8"))
        if last["status"] != "APPROVED":
            if not (resume or from_host_tests):
                raise ValueError(f"{key} interrupted. Review {state} and use -Resume")
            if last["head"] != history["head"] or last["documents"] != history["documents"]:
                raise ValueError("Assignment or HEAD changed, review before restarting in a fresh checkout")
            history = last
            history["status"] = "RUNNING"
            if history.get("waiting_for_evidence"):
                from_host_tests = True
    if not implement:
        state = RUNS / ("plan-" + key + ".json")
    started = time.monotonic()
    try:
        summary = process(task, history, state, implement, from_host_tests)
        history["status"] = "APPROVED" if implement else "PLANNED"
        return summary
    except WaitingForUser as error:
        history["waiting_for_evidence"] = history["status"] != "WAITING_FOR_USER"
        history["status"] = "WAITING_FOR_USER"
        raise ValueError(f"WAITING_FOR_USER: {error}") from error
    finally:
        if history["status"] == "RUNNING":
            history["status"] = "BLOCKED"
        history["seconds"] += time.monotonic() - started
        save_json(state, history)


def main():
    parser = argparse.ArgumentParser(description="Передача одной задачи TAKT")
    parser.add_argument("task_id")
    parser.add_argument("--preview", action="store_true")
    parser.add_argument("--implement", action="store_true")
    parser.add_argument("--from-host-tests", action="store_true")
    parser.add_argument("--doctor", action="store_true")
    parser.add_argument("--resume", action="store_true")
    args = parser.parse_args()
    if args.preview and args.doctor:
        parser.error("Choose either --preview or --doctor")
    if args.preview:
        print(json.dumps(task_packet(ROOT, args.task_id, preview=True), ensure_ascii=False, indent=2))
        return
    if args.doctor:
        doctor(set(task_packet(ROOT, args.task_id, preview=True)["checks"]))
        return
    check_branch(ROOT, branch())
    isolated_run()
    with run_lock():
        directory = active_directory(ROOT)
        task = task_packet(ROOT, args.task_id, directory=directory)
        doctor(set(task["checks"]) if args.implement else set())
        summary = launch(task, args.implement, args.from_host_tests, args.resume)
        if args.implement and (ROOT / directory / "takt.json").exists():
            finish_task(ROOT, directory, task, summary)
            print("APPROVED", args.task_id)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, KeyError, TypeError, subprocess.SubprocessError) as error:
        sys.exit(str(error))
