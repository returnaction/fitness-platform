"""Optional execution metadata. Markdown owns task text, dependencies are checked before dispatch."""
import hashlib
import json
from pathlib import Path
import re

from takt_evidence import receipts, version


TASK = re.compile(r"^- \[([ xX])\]\s+(?:\*\*)?(T\d+(?:[.-]\w+)*)(?=[.\s:*]|$)(.*)$", re.M)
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


def check_branch(root, branch):
    active = active_directory(root)
    line = next(line for line in read(root, "AGENTS.md").splitlines()
                if f"({active.as_posix()}/spec.md)" in line)
    expected = re.search(r" on \x60([^\x60]+)\x60", line)
    if expected and branch != expected[1]:
        raise ValueError(f"Active work branch is {expected[1]}, got {branch}")


def check_route(root, contract):
    import yaml
    owner, gateway = contract["owner"], contract["gateway"]
    route, method = contract["route"], contract["method"]
    source = yaml.safe_load(read(root, owner))
    public = yaml.safe_load(read(root, gateway))
    reference = public["paths"][route]["$ref"]
    name, pointer = reference.split("#/", 1)
    if (Path(gateway).parent / name).as_posix() != owner:
        raise ValueError("Gateway points to another owner")
    target = source
    for key in pointer.split("/"):
        target = target[key.replace("~1", "/").replace("~0", "~")]
    declared = source["paths"][route]
    if declared != target and declared.get("$ref") != "#/" + pointer:
        raise ValueError("Gateway points to another path")
    if "$ref" in target:
        target_ref = target["$ref"]
        if not target_ref.startswith("#/"):
            raise ValueError("Expected a local owner reference")
        target = source
        for key in target_ref[2:].split("/"):
            target = target[key.replace("~1", "/").replace("~0", "~")]
    if target[method]["operationId"] != contract["operation"]:
        raise ValueError("Wrong contract operation")
    if route not in public["x-gateway-policy"]["protected-paths"]:
        raise ValueError("Missing authenticated Gateway path")
    return {path: digest(read(root, path)) for path in (owner, gateway)}


def role_scope(job, contract):
    scope = {role: job[role] for role in ("developer", "tester")}
    for role, paths in scope.items():
        if not isinstance(paths, list):
            raise ValueError("Role scope must be a list")
        for path in paths:
            if not re.fullmatch(r"[\w./-]+", path) or ".." in path or path.startswith("/"):
                raise ValueError(f"Invalid scope: {path}")
            if role == "tester":
                valid = re.match(r"(services/[\w-]+/src/test/(java|resources|python)|apps/mobile/test)/", path)
            elif job.get("mode") == "contract_change":
                valid = path in (contract["owner"], contract["gateway"])
            else:
                valid = re.match(r"(services/[\w-]+/src/main/(java|resources)|apps/mobile/lib)/", path)
            if not valid:
                raise ValueError(f"Invalid {role} scope: {path}")
    return scope


def load_job(root, directory, entry, tasks, preview):
    sidecar = directory / "takt.json"
    if not (root / sidecar).is_file():
        return legacy_job(root, entry, tasks)
    config = json.loads(read(root, sidecar))
    task_id = entry[2]
    if task_id not in config["tasks"]:
        raise ValueError(f"Нет настроек запуска {task_id} в {sidecar}")
    job = config["tasks"][task_id]
    contract = config["contract"]
    for key in ("owner", "gateway"):
        if not CONTRACT.fullmatch(contract[key]):
            raise ValueError("Invalid contract path")
    mode = job.get("mode", "implementation")
    if mode not in ("contract_change", "implementation", "acceptance", "report"):
        raise ValueError(f"Unknown task mode: {mode}")
    checks = job["checks"]
    if not isinstance(checks, list) or set(checks) - {"openapi", "maven", "flutter", "apk", "device", "gateway", "multi-instance", "mutations"}:
        raise ValueError("Unknown verification command")
    if (not checks) != (mode == "report") or ("maven" in checks) != bool(job.get("maven_module")):
        raise ValueError("Inconsistent build profile")
    if not job["criteria"] or not all(isinstance(item, str) for item in job["criteria"]):
        raise ValueError("Missing acceptance criteria")
    scope = role_scope(job, contract)
    del job["developer"], job["tester"]
    if mode in ("acceptance", "report") and any(scope.values()):
        raise ValueError("Acceptance and audit must be read-only")
    if mode == "contract_change" and ("openapi" not in checks or task_id != contract["producer"]):
        raise ValueError("Contract creation requires validation")
    required = config.get("requires")
    if required and not preview and not re.search(r"^> \*\*Статус:\*\*\s+implemented\b", read(root, required), re.M):
        raise ValueError(f"Сначала завершите {required}")
    job["inputs"] = config.get("inputs", ["services/", "contracts/", "apps/", "pom.xml"])
    job["observations"] = {key: value for key, value in config.get("observations", {}).items()
                           if key in job["criteria"]}
    job["suites"] = {}
    job["criteria_pattern"] = config.get("criteria_pattern")
    if "mutations" in checks:
        if not job.get("mutations") or "maven" not in checks:
            raise ValueError("Mutation checks need a Maven baseline and explicit substitutions")
        for mutation in job["mutations"]:
            key = mutation["criterion"]
            if key not in job["criteria"] or not re.fullmatch(r"[a-zA-Z][A-Za-z0-9_]*", key):
                raise ValueError("Unexpected mutation ID")
    if mode in ("implementation", "acceptance"):
        for key in job["criteria"]:
            if key in job["observations"]:
                if not re.fullmatch(r"[A-Za-z0-9_-]+", key) or job["observations"][key]["kind"] not in checks:
                    raise ValueError(f"Missing observation profile for {key}")
            elif key != "OpenAPI":
                suites = [k for k, prefixes in config["suites"].items() if key.startswith(tuple(prefixes))]
                if len(suites) != 1 or suites[0] not in checks:
                    raise ValueError(f"Expected one test suite for {key}")
                job["suites"][key] = suites[0]
    job.update(mode=mode, scope=scope, contract=contract, report_only=mode == "report")
    return job


def legacy_job(root, entry, tasks):
    # Compatibility with the inline packets used in 024.
    block = re.match(r"\s*```takt-handoff\n(.*?)\n```(?:\n|$)", tasks[entry.end():], re.S)
    if not block:
        raise ValueError("У задачи отсутствует согласованный блок takt-handoff.")
    handoff = json.loads(block[1])
    if handoff.get("status") != "ready":
        raise ValueError("Передача задачи ещё не согласована.")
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
    paths = handoff.get("commit_paths") or handoff.get("review_paths", [])
    scope = {"developer": [], "tester": []}
    for path in paths:
        if path.endswith("/src/"):
            scope["developer"].append(path + "main/")
            scope["tester"].append(path + "test/")
        else:
            scope["tester" if "/src/test/" in path else "developer"].append(path)
    handoff.update(scope=scope, mode="report" if handoff.get("report_only") else "implementation",
                   checks=["maven"] if module else [], criteria=[])
    return handoff


def task_packet(root, task_id, planned=(), directory=None, preview=False):
    directory = directory or active_directory(root)
    docs = {(directory / name).as_posix(): read(root, directory / name)
            for name in ("spec.md", "plan.md", "tasks.md")}
    spec, _, tasks = docs.values()
    if not re.search(r"^> \*\*Статус:\*\*\s+(?:approved|in-progress)\b", spec, re.M):
        raise ValueError("Спецификация должна иметь статус approved или in-progress.")
    entries = list(TASK.finditer(tasks))
    matches = [row for row in entries if row[2] == task_id]
    if len(matches) != 1 or matches[0][1] != " ":
        raise ValueError(f"Ожидается одна открытая задача с точным ID {task_id}.")
    entry = matches[0]
    job = load_job(root, directory, entry, tasks, preview)
    if job.get("criteria_pattern"):
        pattern = re.compile(job["criteria_pattern"])
        ids = {key for key in re.findall(r"^\| (\w+) \|", tasks, re.M) if pattern.fullmatch(key)}
        requested = {key for key in job["criteria"] if pattern.fullmatch(key)}
        if requested - ids or (job["mode"] == "acceptance" and ids != requested):
            raise ValueError(f"{task_id}: сверить ID проверок в tasks.md и takt.json")
    if "depends_on" not in job and job.get("contract"):
        job["depends_on"] = [row[2] for row in entries if row.start() < entry.start()]
    if not isinstance(job["depends_on"], list):
        raise ValueError("depends_on должен быть списком ID.")
    for dep in job["depends_on"]:
        rows = [row for row in entries if row[2] == dep]
        if len(rows) != 1 or (rows[0][1].lower() != "x" and dep not in planned):
            raise ValueError(f"Зависимость не закрыта: {dep}")
    contract = job.get("contract")
    if contract and job["mode"] != "contract_change" and contract["producer"] not in planned:
        pins = check_route(root, contract)
        record = directory / "verification.md"
        if (root / record).is_file():
            previous = re.findall(r"^<!-- takt-contracts: (.+) -->$", read(root, record), re.M)
            if previous and json.loads(previous[-1]) != pins:
                raise ValueError("OpenAPI changed after acceptance. Review the contract before continuing.")
        job["pins"] = pins
    module = job.get("maven_module")
    if module:
        if module != "." and not all(re.fullmatch(r"services/[a-z0-9]+(?:-[a-z0-9]+)*", m) for m in module.split(",")):
            raise ValueError("Invalid Maven service path")
        for part in module.split(","):
            read(root, part + "/pom.xml")
    sidecar = directory / "takt.json"
    if (root / sidecar).exists():
        docs[sidecar.as_posix()] = read(root, sidecar)
        if job["mode"] == "report" and not preview and not planned:
            record = read(root, directory / "verification.md")
            job["receipts"] = receipts(record, job["criteria"], version(job["inputs"]))
    return {**job, "task_id": task_id, "task": entry[0],
            "documents": {p: digest(t) for p, t in docs.items()},
            "verification_record": (directory / "verification.md").as_posix()}


def report_section(summary, mode):
    review = summary["review"]
    lines = [f"## {summary['task']} — принято ревьюером", "",
             f"TAKT {summary['takt']}, запуск «{summary['run_id']}», "
             f"исходный коммит {summary['base']}, {summary['seconds']} с, возвратов {summary['returns']}.",
             "", review["summary"], ""]
    tokens = summary.get("tokens")
    lines.append(f"Продолжений {summary.get('resumes', 0)}, токенов {tokens if tokens is not None else 'нет данных'}.")
    lines.append("")
    for criterion, evidence in review["evidence"].items():
        if isinstance(evidence, dict):
            evidence = json.dumps(evidence, ensure_ascii=False)
        lines.append(f"- {criterion} — {evidence}")
    for key, proof in summary.get("observations", {}).items():
        lines.append(f"- {key} — PASSED, сборка {proof['build']}, {proof['observedAt']}, "
                     + json.dumps(proof["observed"], ensure_ascii=False))
    for key, tests in summary.get("mutations", {}).items():
        lines.append(f"- {key} — контролируемое изменение обнаружено: {', '.join(tests)}")
    for command in summary["commands"]:
        name = Path(command["command"][0]).name
        args = " ".join(command["command"][1:])
        lines.append(f"- {name} {args} ({command['cwd']}), код {command['exit']}")
    for suite, counts in summary["counts"].items():
        lines.append(f"- {suite} — успешно {counts['passed']}, пропущено {counts['skipped']}")
    if mode == "contract_change":
        lines.append("\n<!-- takt-contracts: " + json.dumps(summary["pins"], sort_keys=True) + " -->")
    text = "\n".join(lines)
    if re.search(r"(?i)(\b[a-z]:[\\/]|\.takt/runs/|bearer\s+\S+|https?://\S+@\S+)", text):
        raise ValueError("Remove local links or credentials before recording the review")
    receipt = dict(task=summary["task"], status="APPROVED", run=summary["run_id"],
                   version=summary["version"], digest=digest(text.rstrip()))
    return text + "\n<!-- takt-receipt: " + json.dumps(receipt) + " -->"


def finish_task(root, directory, task, summary):
    from takt_scope import save

    path = root / directory / "tasks.md"
    tasks = read(root, path)
    entry = next(row for row in TASK.finditer(tasks) if row[2] == task["task_id"])
    if entry[1] != " " or entry[0] != task["task"]:
        raise ValueError("Task changed during execution")
    if not (root / directory / "takt.json").exists():
        # Keep 024's inline status in sync. New specs have one checkbox only.
        block = re.match(r"(\s*[\x60]{3}takt-handoff\n)(.*?)(\n[\x60]{3})", tasks[entry.end():], re.S)
        if not block or json.loads(block[2])["status"] != "ready":
            raise ValueError("Missing ready checkpoint")
        updated = re.sub(r'("status"\s*:\s*)"ready"', r'\1"completed"', block[2], count=1)
        tasks = tasks[:entry.end() + block.start(2)] + updated + tasks[entry.end() + block.end(2):]
    tasks = tasks[:entry.start(1)] + "x" + tasks[entry.end(1):]
    report = root / directory / "verification.md"
    previous = read(root, report) if report.exists() else "# Проверка спецификации"
    save(report, previous.rstrip() + "\n\n" + report_section(summary, task["mode"]) + "\n")
    save(path, tasks)
