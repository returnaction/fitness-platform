"""Run the read-only TAKT analyst and publish only interactively approved API changes."""

import difflib
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import uuid


ROOT = Path(__file__).resolve().parents[1]
ALLOWED = re.compile(r"contracts/(?:README\.md|openapi/[a-z0-9][a-z0-9_-]*\.ya?ml|proto/[a-z0-9][a-z0-9_-]*\.proto)")


def read_target(root, name):
    if not isinstance(name, str) or not ALLOWED.fullmatch(name):
        raise ValueError(f"Недопустимый путь: {name!r}")
    target = root / name
    for path in (target, *target.parents):
        if path == root:
            break
        if path.is_symlink() or path.is_junction() or path.is_reserved():
            raise ValueError(f"Недопустимый объект: {path}")
    if target.exists() and (not target.is_file() or target.stat().st_nlink != 1):
        raise ValueError(f"Требуется обычный файл: {name}")
    return target.read_bytes() if target.exists() else None


def make_patch(root, changes, baseline):
    if not isinstance(changes, list):
        raise ValueError("Ожидается JSON-массив.")
    seen = set()
    chunks = []
    for change in changes:
        name, content = change["path"], change["content"]
        original = read_target(root, name)
        if name in seen or original != baseline.get(name):
            raise ValueError(f"Повтор пути или параллельное изменение: {name}")
        seen.add(name)
        if not isinstance(content, str) or not content.strip():
            raise ValueError(f"Пустое содержимое: {name}")
        new = content.replace("\r\n", "\n").removesuffix("\n") + "\n"
        old = original.decode("utf-8").replace("\r\n", "\n") if original is not None else ""
        lines = difflib.unified_diff(old.splitlines(True), new.splitlines(True),
                                     "a/" + name if original is not None else "/dev/null",
                                     "b/" + name)
        for line in lines:
            chunks.append(line if line.endswith("\n") else line + "\n\\ No newline at end of file\n")
    return "".join(chunks)


def publish(root, changes, baseline):
    patch = make_patch(root, changes, baseline)
    if not patch:
        print("Изменений контрактов нет.")
        return
    if any(ord(c) < 32 and c not in "\n\t" or 127 <= ord(c) <= 159 for c in patch):
        raise ValueError("Управляющий символ в diff.")
    data = patch.encode("utf-8")
    command = ["git", "apply", "--whitespace=nowarn"]
    subprocess.run([*command, "--check", "-"], cwd=root, input=data, check=True)
    print(patch, flush=True)
    if not sys.stdin.isatty() or input("Записать показанные изменения API? Введите ДА: ").strip() != "ДА":
        print("Запись отменена.")
        return
    if make_patch(root, changes, baseline) != patch:
        raise ValueError("Файлы изменились после просмотра.")
    subprocess.run([*command, "-"], cwd=root, input=data, check=True)
    print("Согласованные контракты записаны. Проверка совместимости — отдельный шаг.")


def main():
    task = input("Задание аналитику: ").strip()
    if not task:
        raise ValueError("Пустое задание.")
    launcher = shutil.which("takt.cmd")
    if not launcher:
        raise ValueError("takt.cmd отсутствует в PATH.")
    cli = Path(launcher).parent / "node_modules/takt/bin/takt"
    baseline = {}
    for file in (ROOT / "contracts").rglob("*"):
        name = file.relative_to(ROOT).as_posix()
        if ALLOWED.fullmatch(name):
            baseline[name] = read_target(ROOT, name)
    task += f"\nИдентификатор запуска: {uuid.uuid4()}"
    subprocess.run(["node", str(cli), "--pipeline", "--skip-git", "--provider", "codex",
                    "-w", "spec-analysis", "--task", task], cwd=ROOT, check=True)
    for meta in (ROOT / ".takt/runs").glob("*/meta.json"):
        info = json.loads(meta.read_text(encoding="utf-8"))
        if info.get("task") != task or info.get("workflow") != "spec-analysis":
            continue
        if info.get("status") != "completed":
            raise ValueError("Анализ не завершён.")
        if info.get("currentStep") != "draft":
            print("Обсуждение завершено. Контракты не записывались.")
            return
        report = meta.parent / "reports/api-changes.md"
        raw = report.read_text(encoding="utf-8-sig").strip()
        if raw.startswith("```json\n") and raw.endswith("\n```"):
            raw = raw[8:-4]
        publish(ROOT, json.loads(raw), baseline)
        return
    raise ValueError("Отчёт текущего запуска не найден.")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, KeyError, TypeError, EOFError, subprocess.CalledProcessError) as error:
        sys.exit(str(error))
