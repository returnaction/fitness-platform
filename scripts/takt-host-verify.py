"""Run a fixed set of host checks. Only results produced by this invocation count."""
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import uuid
from xml.etree import ElementTree

from takt_plan import check_route
from takt_scope import ROOT, changed, checkpoint, runtime_path, save_json, snapshot


def reports():
    return {path: path.stat().st_mtime_ns for path in ROOT.glob("**/target/surefire-reports/TEST-*.xml")}


def maven_results(previous):
    passed, skipped, failed = [], [], []
    for path, stamp in reports().items():
        if previous.get(path) == stamp:
            continue
        for case in ElementTree.parse(path).iter("testcase"):
            name = case.attrib["classname"] + "#" + case.attrib["name"]
            if case.find("skipped") is not None:
                skipped.append(name)
            elif case.find("failure") is not None or case.find("error") is not None:
                failed.append(name)
            else:
                passed.append(name)
    return passed, skipped, failed


def flutter_results(log):
    names, passed, skipped, failed = {}, [], [], []
    for line in log.read_text(encoding="utf-8", errors="replace").splitlines():
        if not line.startswith("{"):
            continue
        event = json.loads(line)
        if event.get("type") == "testStart":
            case = event["test"]
            names[case["id"]] = case["name"]
        if event.get("type") == "testDone" and not event.get("hidden"):
            name = names[event["testID"]]
            if event.get("skipped"):
                skipped.append(name)
            elif event["result"] == "success":
                passed.append(name)
            else:
                failed.append(name)
    return passed, skipped, failed


def device_record(record):
    text = record.read_text(encoding="utf-8") if record.is_file() else ""
    section = re.search(r"^## Android T006[ \t]*\n(.*?)(?=^#{1,2} |\Z)", text, re.M | re.S)
    if not section or not re.search(r"\bF13\b[^\n]*\w", section[1]):
        raise ValueError("Record actual Android observations including F13 in verification.md under ## Android T006")


def run(manifest):
    runtime = json.loads(manifest.read_text(encoding="utf-8"))
    task = runtime["task"]
    before = checkpoint(manifest, "runner")
    output = manifest.parent / ("build-" + uuid.uuid4().hex)
    output.mkdir()
    result = {"run_id": task["run_id"], "snapshot": before, "commands": [], "tests": {}}
    print("Evidence:", output.relative_to(ROOT) / "result.json")
    env = {**os.environ, **runtime["environment"]}

    def execute(args, cwd=ROOT, suite=None):
        log = output / f"{len(result['commands']) + 1}.log"
        previous = reports() if suite == "maven" else {}
        print("Run", *args, "in", cwd.relative_to(ROOT))
        with log.open("wb") as stream:
            process = subprocess.run(args, cwd=cwd, env=env, stdout=stream, stderr=subprocess.STDOUT)
        result["commands"].append({"command": args, "cwd": cwd.relative_to(ROOT).as_posix(),
                                   "exit": process.returncode, "log": log.name})
        if process.returncode:
            raise ValueError(f"Command failed ({process.returncode}). Inspect {log.relative_to(ROOT)}")
        if suite:
            passed, skipped, failed = maven_results(previous) if suite == "maven" else flutter_results(log)
            result["tests"][suite] = {"passed": passed, "skipped": skipped, "failed": failed}
            print(f"{suite}: {len(passed)} passed, {len(skipped)} skipped, {len(failed)} failed")
            if failed or not passed:
                raise ValueError(f"{suite}: no fresh passing suite or failures in test reports")

    try:
        for check in task["checks"]:
            if check == "openapi":
                contract = task["contract"]
                for key in ("owner", "gateway"):
                    execute([sys.executable, "-m", "openapi_spec_validator", contract[key]])
                result["pins"] = check_route(ROOT, contract)
            elif check == "maven":
                module = task["maven_module"]
                goals = [] if module == "." else ["-pl", module, "-am"]
                wrapper = "mvnw.cmd" if os.name == "nt" else "mvnw"
                execute([str(ROOT / wrapper), *goals, "verify"], suite="maven")
            elif check in ("flutter", "apk"):
                mobile = ROOT / "apps/mobile"
                flutter = shutil.which("flutter", path=env["PATH"])
                if not flutter:
                    raise ValueError("Flutter missing from host PATH")
                if check == "flutter":
                    execute([flutter, "analyze"], mobile)
                    execute([flutter, "test", "--machine"], mobile, "flutter")
                else:
                    execute([flutter, "build", "apk", "--debug"], mobile)
            elif check == "device":
                record = ROOT / task["verification_record"]
                device_record(record)
            else:
                raise ValueError(f"Unknown check: {check}")
        if changed(before, snapshot()):
            raise ValueError("Working files changed during verification")
        result["completed"] = task["checks"]
    finally:
        save_json(output / "result.json", result)
        save_json(manifest.with_name("latest.json"), {"file": output.name})


if __name__ == "__main__":
    try:
        run(runtime_path(sys.argv[1]))
    except (ValueError, KeyError, OSError, subprocess.SubprocessError, ElementTree.ParseError) as error:
        sys.exit(str(error))
