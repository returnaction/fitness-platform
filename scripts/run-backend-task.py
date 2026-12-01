"""Validate an approved SDD task before invoking TAKT. See the T2 plan."""

import argparse
import hashlib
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


def task_packet(root, task_id):
    instructions = read(root, "AGENTS.md")
    section = re.search(r"^### Active specification\s*$(.*?)(?=^#{1,3} |\Z)", instructions, re.M | re.S)
    specs = set(re.findall(r"\]\((specs/[\w-]+/spec\.md)\)", section[1])) if section else set()
    if len(specs) != 1:
        raise ValueError("В AGENTS.md должна быть одна активная спецификация.")
    directory = Path(specs.pop()).parent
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
        if len(rows) != 1 or rows[0][1].lower() != "x":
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
        op = re.escape(contract["operation"])
        pattern = rf"^\s*operationId:\s*{op}\s*$" if "/openapi/" in path else rf"^\s*rpc\s+{op}\s*\("
        if len(re.findall(pattern, content, re.M)) != 1:
            raise ValueError(f"Операция должна встречаться один раз: {path} {contract['operation']}")
    return {"task_id": task_id, "task": entry[0], "documents": {p: digest(t) for p, t in docs.items()},
            "contracts": contracts, "no_api_reason": handoff.get("no_api_reason"), "depends_on": dependencies}


def main():
    parser = argparse.ArgumentParser(description="Передача согласованной задачи двум ролям TAKT")
    parser.add_argument("task_id")
    parser.add_argument("--preview", action="store_true", help="показать пакет без запуска агентов")
    args = parser.parse_args()
    packet = json.dumps(task_packet(ROOT, args.task_id), ensure_ascii=False, indent=2)
    if args.preview:
        print(packet)
        return
    launcher = shutil.which("takt.cmd")
    if not launcher:
        raise ValueError("takt.cmd отсутствует в PATH.")
    cli = Path(launcher).parent / "node_modules/takt/bin/takt"
    subprocess.run(["node", str(cli), "--pipeline", "--skip-git", "--provider", "codex",
                    "-w", "task-handoff", "--task", packet], cwd=ROOT, check=True)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, KeyError, TypeError, subprocess.CalledProcessError) as error:
        sys.exit(str(error))
