"""Launch one TAKT task. The historic CLI name also accepts Flutter and OpenAPI jobs."""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time
import uuid

sys.dont_write_bytecode = True
from takt_plan import active_directory, check_branch, check_route, digest, finish_task, read, task_packet
from takt_scope import ROOT, RUNS, branch, check_changes, checkpoint, run_lock, save_json, snapshot


def cli_command():
    launcher = shutil.which("takt.cmd") or shutil.which("takt")
    if not launcher:
        raise ValueError("TAKT not found in PATH")
    if os.name == "nt":
        return ["node", str(Path(launcher).parent / "node_modules/takt/bin/takt")]
    return [launcher]


def render(task, manifest, resume):
    import yaml
    name = "task-maven" if task["checks"] else "task-implementation"
    if task.get("report_only"):
        name = "task-report"
    template = read(ROOT, ".takt/workflows/" + name + ".yaml")
    path = manifest.relative_to(ROOT).as_posix()
    workflow = yaml.safe_load(template.replace("RUNTIME_FILE", path))
    acceptance = task["mode"] == "acceptance"
    if resume or acceptance:
        workflow["initial_step"] = "host_tests"
    for step in workflow["steps"]:
        if step.get("mode") == "system":
            continue
        role = {"implement": "developer", "test": "tester"}.get(step["name"], "readonly")
        if not task["scope"].get(role):
            step["edit"] = False
        step["quality_gates"] = [{"type": "command", "name": f"scope-{role}",
                                  "command": f"python -B -X utf8 scripts/takt_scope.py {role} {path}"}]
        if acceptance:
            for rule in step["rules"]:
                if rule["next"] in ("implement", "test"):
                    rule["next"] = "ABORT"
    if acceptance:
        workflow["steps"] = [s for s in workflow["steps"] if s["name"] not in ("implement", "test")]
    target = manifest.with_name(name + ".yaml")
    target.write_text(yaml.safe_dump(workflow, sort_keys=False, allow_unicode=True), encoding="utf-8")
    return str(target)


def invoke(task, workflow, final_step, folder):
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
        trace = {"log": log.relative_to(ROOT).as_posix(), "exit": result.returncode,
                 "steps": [{k: e[k] for k in ("step", "provider", "model", "providerOptions") if k in e}
                           for e in events if e["type"] == "step_start"]}
        save_json(folder / (final_step + "-trace.json"), trace)
        if (result.returncode or not steps or events[-1]["type"] != "workflow_complete"
                or steps[-1]["step"] != final_step or steps[-1]["status"] != "done"):
            raise ValueError(f"TAKT stopped before approval. Inspect {trace['log']}")
        return steps
    raise ValueError("No matching TAKT log for this invocation")


def approved_review(task, steps, result):
    review = json.loads(steps[-1]["content"].strip())
    if review["decision"] != "APPROVED" or not review["summary"].strip():
        raise ValueError("Missing explicit reviewer approval")
    if not isinstance(review["findings"], list) or any(item["priority"] != "P3" for item in review["findings"]):
        raise ValueError("Unresolved blocking findings")
    evidence = review["evidence"]
    if not isinstance(evidence, dict):
        raise ValueError("Missing evidence map")
    for criterion in task["criteria"]:
        proof = evidence.get(criterion)
        if not isinstance(proof, str) or not proof.strip():
            raise ValueError(f"Missing evidence for {criterion}")
        if task["mode"] == "report":
            continue
        if criterion in ("device", "F13"):
            if "device" not in result["completed"] or proof != "Android T006":
                raise ValueError("Missing phone verification")
        elif criterion == "OpenAPI":
            if not result.get("pins") or proof != "openapi":
                raise ValueError("Missing OpenAPI result")
        elif criterion in ("B02", "B13", "B20") and proof == f"verification.md#{criterion}":
            record = read(ROOT, task["verification_record"])
            section = re.search(rf"^### {criterion} [^\n]+\n(.*?)(?=^#{{1,3}} |\Z)", record, re.M | re.S)
            if not section or not section[1].strip():
                raise ValueError(f"Missing integration record for {criterion}")
        else:
            suite = "flutter" if criterion.startswith("F") else "maven"
            if proof not in result["tests"][suite]["passed"]:
                raise ValueError(f"No passing {suite} test for {criterion}: {proof}")
    return review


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


def launch(task, implement=True, from_host_tests=False):
    if from_host_tests and not (implement and task["checks"] and task["mode"] != "report"):
        raise ValueError("--from-host-tests requires a host verification job")
    start = snapshot()
    check_branch(ROOT, start["branch"])
    task.update(run_id=uuid.uuid4().hex, checkout={"root": str(ROOT), "branch": start["branch"]})
    folder = RUNS / ("job-" + task["run_id"])
    folder.mkdir(parents=True)
    task["run_folder"] = folder.relative_to(ROOT).as_posix()
    manifest = folder / "runtime.json"
    keys = ("USERPROFILE", "JAVA_HOME", "APPDATA", "LOCALAPPDATA", "ProgramFiles", "ProgramData",
            "PATH", "SystemRoot", "TEMP", "TMP", "PUB_CACHE", "FLUTTER_ROOT", "ANDROID_HOME", "ANDROID_SDK_ROOT")
    env = {k: os.environ[k] for k in keys if k in os.environ}
    save_json(manifest, {"task": task, "scope": task["scope"], "environment": env})
    save_json(folder / "scope.json", {"last": start, "steps": []})
    started = time.monotonic()
    version = subprocess.check_output([*cli_command(), "--version"], text=True).strip()
    print("TAKT", version, task["run_folder"], flush=True)
    if not implement or (task.get("prepare") and not from_host_tests):
        handoff = invoke(task, "task-handoff", "review-handoff", folder)
        check_changes(start, snapshot(), [])
        if not implement:
            return
        save_json(folder / "handoff.json", [s.get("content") for s in handoff])
        task["independent_plan"] = task["run_folder"] + "/handoff.json"
    workflow = render(task, manifest, from_host_tests)
    steps = invoke(task, workflow, "review", folder)
    current = checkpoint(manifest, "readonly")
    progress = json.loads((folder / "scope.json").read_text(encoding="utf-8"))
    roles = {"implement": "developer", "test": "tester", "host_tests": "runner"}
    expected = [roles.get(step["step"], "readonly") for step in steps] + ["readonly"]
    if [step["role"] for step in progress["steps"]] != expected:
        raise ValueError("Missing role checks")
    paths = task["scope"]["developer"] + task["scope"]["tester"]
    files = check_changes(start, current, paths)
    for path, expected in task["documents"].items():
        if digest(read(ROOT, path)) != expected:
            raise ValueError(f"Assignment changed during execution: {path}")
    result = final_result(task, folder, current)
    if task.get("contract"):
        if check_route(ROOT, task["contract"]) != (task.get("pins") or result.get("pins")):
            raise ValueError("The reviewed contract differs from the verified contract")
    review = approved_review(task, steps, result)
    trace = json.loads((folder / "review-trace.json").read_text(encoding="utf-8"))
    summary = {"task": task["task_id"], "run_id": task["run_id"], "takt": version,
               "base": start["head"], "seconds": round(time.monotonic() - started, 1),
               "files": files, "review": review, "trace": trace, "commands": result.get("commands", []),
               "counts": {suite: {k: len(v) for k, v in data.items()} for suite, data in result.get("tests", {}).items()},
               "pins": result.get("pins"), "returns": sum(s["step"] == "review" for s in steps) - 1}
    save_json(folder / "summary.json", summary)
    print("APPROVED", task["task_id"], folder.relative_to(ROOT) / "summary.json")
    return summary


def main():
    parser = argparse.ArgumentParser(description="Передача одной задачи TAKT")
    parser.add_argument("task_id")
    parser.add_argument("--preview", action="store_true")
    parser.add_argument("--implement", action="store_true")
    parser.add_argument("--from-host-tests", action="store_true")
    args = parser.parse_args()
    if args.preview:
        print(json.dumps(task_packet(ROOT, args.task_id, preview=True), ensure_ascii=False, indent=2))
        return
    with run_lock():
        directory = active_directory(ROOT)
        task = task_packet(ROOT, args.task_id, directory=directory)
        summary = launch(task, args.implement, args.from_host_tests)
        if args.implement and (ROOT / directory / "takt.json").exists():
            finish_task(ROOT, directory, task, summary)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, KeyError, TypeError, subprocess.SubprocessError) as error:
        sys.exit(str(error))
