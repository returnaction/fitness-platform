"""Run a fixed set of host checks. Only results produced by this invocation count."""
import json
import os
from pathlib import Path
import tempfile
import shutil
import subprocess
import sys
import uuid
from xml.etree import ElementTree

from takt_evidence import WaitingForUser, files, observations
from takt_plan import check_route
from takt_scope import ROOT, changed, checkpoint, runtime_path, save_json, snapshot


def maven(root):
    return [str(root / "mvnw.cmd")] if os.name == "nt" else ["sh", "./mvnw"]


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


def mutation_checks(task, output, env, baseline):
    """Only a failing assertion of the designated, previously green test can kill a mutant."""
    killed = {}
    with tempfile.TemporaryDirectory(prefix="takt-mut-") as temp:
        sandbox = Path(temp).resolve(strict=True)
        for name, path in files():
            if name.startswith(("services/", "contracts/", ".mvn/")) or name in ("pom.xml", "mvnw", "mvnw.cmd"):
                dest = sandbox / name
                dest.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(path, dest)
        for mutation in task["mutations"]:
            key = mutation["criterion"]
            name = mutation["file"]
            target = (sandbox / name).resolve(strict=True)
            if (not target.is_relative_to(sandbox) or not name.endswith(".java")
                    or not any(name.startswith(prefix) for prefix in task["scope"]["developer"])):
                raise ValueError(f"Forbidden mutation target {name}")
            original = target.read_bytes()
            old, new = mutation["before"].encode(), mutation["after"].encode()
            if not old or original.count(old) != 1 or old == new:
                raise ValueError(f"{key}: update mutation profile for current code in {name}")
            prefix = "#" + key.lower()
            tests = [test for test in baseline if prefix in test.lower()]
            if not tests:
                raise ValueError(f"{key}: missing passing test method starting with {key.lower()}")
            module = name.split("/src/")[0]
            args = [*maven(sandbox), "-pl", module, "-am", "clean", "test", f"-Dtest=*{prefix}*",
                    "-Dsurefire.failIfNoSpecifiedTests=false"]
            previous = {p: p.stat().st_mtime_ns for p in sandbox.rglob("target/surefire-reports/TEST-*.xml")}
            try:
                target.write_bytes(original.replace(old, new))
                with (output / (key + ".log")).open("wb") as stream:
                    code = subprocess.run(args, cwd=sandbox, env=env, stdout=stream, stderr=subprocess.STDOUT).returncode
                detected = []
                for path in sandbox.rglob("target/surefire-reports/TEST-*.xml"):
                    if previous.get(path) == path.stat().st_mtime_ns:
                        continue
                    for case in ElementTree.parse(path).iter("testcase"):
                        method = case.attrib["classname"] + "#" + case.attrib["name"]
                        if method in tests and case.find("failure") is not None:
                            detected.append(method)
                if not code or not detected:
                    raise ValueError(f"{key}: no verified assertion failure, inspect {key}.log")
                killed[key] = detected
            finally:
                target.write_bytes(original)
    return killed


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
                execute([*maven(ROOT), *goals, "verify"], suite="maven")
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
            elif check == "mutations":
                result["mutations"] = mutation_checks(task, output, env, result["tests"]["maven"]["passed"])
            elif check in ("gateway", "multi-instance", "device"):
                if "observations" not in result:
                    result["observations"] = observations(task)
            else:
                raise ValueError(f"Unknown check: {check}")
        if changed(before, snapshot()):
            raise ValueError("Working files changed during verification")
        result["completed"] = task["checks"]
    except WaitingForUser as error:
        result["waiting"] = str(error)
        print("WAITING_FOR_USER", error)
        sys.exit(42)
    except (OSError, ValueError, KeyError, subprocess.SubprocessError) as error:
        result["error"] = str(error)
        raise
    finally:
        save_json(output / "result.json", result)
        save_json(manifest.with_name("latest.json"), {"file": output.name})


if __name__ == "__main__":
    try:
        run(runtime_path(sys.argv[1]))
    except (ValueError, KeyError, OSError, subprocess.SubprocessError, ElementTree.ParseError) as error:
        sys.exit(str(error))
