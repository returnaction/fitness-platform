"""Validate an approved SDD task before invoking TAKT. See the T2 plan."""

import argparse
import hashlib
import os
import tempfile
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys


ROOT = Path(__file__).resolve().parents[1]
TASK = re.compile(r"^- \[([ xX])\]\s+(?:\*\*)?([\w]+(?:[.-][\w]+)*)(?=[.\s:*]|$)(.*)$", re.M)
CONTRACT = re.compile(r"contracts/(?:openapi/[\w-]+\.ya?ml|proto/[\w-]+\.proto)")


def read(root, path):
    target = (root / path).resolve(strict=True)
    if not target.is_relative_to(root):
        raise ValueError(f"Путь вне проекта: {path}")
    return target.read_text(encoding="utf-8-sig")


def digest(text):
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def active_directory(root):
    instructions = read(root, "AGENTS.md")
    section = re.search(r"^### Active specification\s*$(.*?)(?=^#{1,3} |\Z)", instructions, re.M | re.S)
    specs = set(re.findall(r"\]\((specs/[\w-]+/spec\.md)\)", section[1])) if section else set()
    if len(specs) != 1:
        raise ValueError("В AGENTS.md должна быть одна активная спецификация.")
    return Path(specs.pop()).parent


def task_packet(root, task_id, planned=()):
    directory = active_directory(root)
    docs = {(directory / name).as_posix(): read(root, directory / name)
            for name in ("spec.md", "plan.md", "tasks.md")}
    spec, _, tasks = docs.values()
    if not re.search(r"^> \*\*Статус:\*\*\s+(?:approved|in-progress)\b", spec, re.M):
        raise ValueError("Спецификация должна иметь статус approved или in-progress.")
    entries = list(TASK.finditer(tasks))
    matches = [entry for entry in entries if entry[2] == task_id]
    if len(matches) != 1 or matches[0][1] != " ":
        raise ValueError(f"Ожидается одна открытая задача с точным ID {task_id}.")
    entry = matches[0]
    # The handoff block belongs to the task only when it immediately follows its description.
    block = re.match(r"\s*```takt-handoff\n(.*?)\n```(?:\n|$)", tasks[entry.end():], re.S)
    if not block:
        raise ValueError("У задачи отсутствует согласованный блок takt-handoff.")
    handoff = json.loads(block[1])
    if handoff.get("status") != "ready":
        raise ValueError("Передача задачи ещё не согласована.")
    dependencies = handoff["depends_on"]
    if not isinstance(dependencies, list):
        raise ValueError("depends_on должен быть списком ID.")
    for dep in dependencies:
        rows = [row for row in entries if row[2] == dep]
        if len(rows) != 1 or (rows[0][1].lower() != "x" and dep not in planned):
            raise ValueError(f"Зависимость не закрыта: {dep}")
    contracts = handoff["contracts"]
    if not isinstance(contracts, list) or (not contracts and not str(handoff.get("no_api_reason") or "").strip()):
        raise ValueError("Укажите контракты или причину отсутствия API.")
    for contract in contracts:
        path = contract["path"]
        if not CONTRACT.fullmatch(path):
            raise ValueError(f"Недопустимый путь контракта: {path}")
        content = read(root, path)
        if digest(content) != contract["sha256"]:
            raise ValueError(f"Версия контракта отличается от согласованной: {path}")
        if "route" in contract:
            # Gateway publishes operations by referencing a path item in the owner's pinned contract.
            import yaml
            route = contract["route"]
            method = contract["method"]
            item = yaml.safe_load(content)["paths"][route]
            filename, pointer = item["$ref"].split("#/", 1)
            owner = (Path(path).parent / filename).as_posix()
            if not any(c["path"] == owner and c["operation"] == contract["operation"] for c in contracts):
                raise ValueError(f"Referenced operation must have a pinned owner contract: {owner}")
            target = yaml.safe_load(read(root, owner))
            for key in pointer.split("/"):
                target = target[key.replace("~1", "/").replace("~0", "~")]
            if target.get(method, {}).get("operationId") != contract["operation"]:
                raise ValueError(f"Unexpected operation for {method} {route}")
            continue
        op = re.escape(contract["operation"])
        pattern = rf"^\s*operationId:\s*{op}\s*$" if "/openapi/" in path else rf"^\s*rpc\s+{op}\s*\("
        if len(re.findall(pattern, content, re.M)) != 1:
            raise ValueError(f"Операция должна встречаться один раз: {path} {contract['operation']}")
    module = handoff.get("maven_module")
    if module is not None:
        if not isinstance(module, str) or (module != "." and not re.fullmatch(r"services/[a-z0-9]+(?:-[a-z0-9]+)*", module)):
            raise ValueError("Invalid Maven service path")
        read(root, module + "/pom.xml")
    packet = {"task_id": task_id, "task": entry[0], "documents": {p: digest(t) for p, t in docs.items()},
            "contracts": contracts, "no_api_reason": handoff.get("no_api_reason"), "depends_on": dependencies}
    if module:
        packet.update(maven_module=module, review_paths=handoff.get("review_paths", []))
    if "commit_paths" in handoff:
        packet["commit_paths"] = handoff["commit_paths"]
    if handoff.get("report_only") is True:
        packet["report_only"] = True
    return packet


def main():
    parser = argparse.ArgumentParser(description="Передача согласованной задачи двум ролям TAKT")
    parser.add_argument("task_id")
    parser.add_argument("--preview", action="store_true", help="показать пакет без запуска агентов")
    parser.add_argument("--implement", action="store_true", help="run implementation, tests and review")
    parser.add_argument("--from-host-tests", action="store_true", help="rerun host tests on existing edits and continue to review")
    args = parser.parse_args()
    task = task_packet(ROOT, args.task_id)
    if args.implement:
        branch = subprocess.check_output(["git", "branch", "--show-current"], cwd=ROOT, text=True).strip()
        if not branch:
            parser.error("Implementation requires a checked-out branch")
        task["checkout"] = {"root": str(ROOT), "branch": branch}
        record = Path(next(iter(task["documents"]))).parent / "verification.md"
        if (ROOT / record).is_file():
            task["verification_record"] = record.as_posix()
    packet = json.dumps(task, ensure_ascii=False, indent=2)
    if args.preview:
        print(packet)
        return
    launch(task, args.implement, args.from_host_tests)


def launch(task, implement=True, from_host_tests=False):
    launcher = shutil.which("takt.cmd")
    if not launcher:
        raise ValueError("takt.cmd отсутствует в PATH.")
    cli = Path(launcher).parent / "node_modules/takt/bin/takt"
    packet = json.dumps(task, ensure_ascii=False, indent=2)
    module = task.get("maven_module")
    workflow = "task-implementation" if implement else "task-handoff"
    if implement and task.get("report_only"):
        workflow = "task-report"
    if from_host_tests and not (module and implement):
        raise ValueError("--from-host-tests requires --implement and a maven_module")
    if implement and module:
        template = read(ROOT, ".takt/workflows/task-maven.yaml")
        runs = ROOT / ".takt" / "runs"
        runs.mkdir(exist_ok=True)
        path = Path(tempfile.mkdtemp(prefix="maven-config-", dir=runs))
        # TAKT filters the system-step environment. Pass only local runtime paths.
        keys = ("USERPROFILE", "JAVA_HOME", "APPDATA", "LOCALAPPDATA", "ProgramFiles", "ProgramData")
        env = {k: os.environ[k] for k in keys if k in os.environ}
        env["review_paths"] = task["review_paths"]
        (path / "runtime.json").write_text(json.dumps(env), encoding="utf-8")
        manifest = (path / "runtime.json").relative_to(ROOT).as_posix()
        rendered = template.replace("MODULE_PATH", module).replace("RUNTIME_FILE", manifest)
        if from_host_tests:
            rendered = rendered.replace("initial_step: implement", "initial_step: host_tests")
        workflow = str(path / "task-maven.yaml")
        Path(workflow).write_text(rendered, encoding="utf-8")
    subprocess.run(["node", str(cli), "--pipeline", "--skip-git", "--provider", "codex",
                    "-w", workflow, "--task", packet], cwd=ROOT, check=True)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, KeyError, TypeError, subprocess.CalledProcessError) as error:
        sys.exit(str(error))
