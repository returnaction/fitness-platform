"""Verify observations independently of the model's routing decision."""
from datetime import datetime
import hashlib
import json
from pathlib import Path
import re

from takt_scope import ROOT, RUNS, git, save_json


def files():
    for raw in git("ls-files", "-co", "--exclude-standard", "-z").split(b"\0"):
        if raw:
            name = raw.decode("utf-8")
            path = ROOT / name
            if path.is_symlink() or not path.resolve().is_relative_to(ROOT):
                raise ValueError(f"Unexpected link: {name}")
            if path.is_file():
                yield name, path


def version(prefixes):
    digest = hashlib.sha256()
    for name, path in sorted(files()):
        if name.startswith(tuple(prefixes)):
            digest.update(name.encode() + b"\0" + hashlib.sha256(path.read_bytes()).digest())
    return digest.hexdigest()


def required(obj, *keys):
    for key in keys:
        if not isinstance(obj.get(key), str) or obj[key].strip().lower() in ("", "todo", "n/a", "unknown", "…"):
            raise ValueError(f"Missing evidence: {key}")


def validate_observation(data, criterion, profile, build):
    if (data.get("status"), data.get("criterion"), data.get("build")) != ("PASSED", criterion, build):
        raise ValueError(f"Missing or stale PASSED record for {criterion}")
    required(data, "source", "observedAt")
    if datetime.fromisoformat(data["observedAt"].replace("Z", "+00:00")).tzinfo is None:
        raise ValueError("Provide observedAt in ISO 8601 with timezone")
    observed = data["observed"]
    required(observed, *profile.get("fields", []))
    for key, expected in profile.get("expected", {}).items():
        if type(observed.get(key)) is not type(expected) or observed.get(key) != expected:
            raise ValueError(f"{criterion}: expected {key} = {expected}")
    for group in profile.get("distinct", []):
        required(observed, *group)
        if len({observed[k].strip() for k in group}) != len(group):
            raise ValueError(f"{criterion}: expected different values for {group}")


def observations(task):
    proofs, missing = {}, []
    folder = RUNS / "evidence" / Path(task["verification_record"]).parent.name
    versions = {}
    for key, profile in task.get("observations", {}).items():
        folder.mkdir(parents=True, exist_ok=True)
        scope = tuple(profile["inputs"])
        if scope not in versions:
            versions[scope] = version(scope)
        build = versions[scope]
        path = folder / (key + ".json")
        template = dict(criterion=key, build=build, status="PENDING", source="", observedAt="",
                        observed={field: None for field in [*profile.get("fields", []), *profile.get("expected", {})]})
        if path.is_symlink() or not path.resolve().is_relative_to(RUNS):
            raise ValueError("Invalid evidence location")
        if not path.exists():
            save_json(path, template)
        try:
            data = json.loads(path.read_text(encoding="utf-8-sig"))
            validate_observation(data, key, profile, build)
            proofs[key] = data
        except (ValueError, KeyError, TypeError, AttributeError) as error:
            missing.append(f"{path}: {error}. Required build {build}")
    if missing:
        raise WaitingForUser("\n".join(missing))
    return proofs


class WaitingForUser(ValueError):
    pass


def decision(step):
    review = json.loads(step["content"].strip())
    required(review, "decision", "summary")
    if not isinstance(review.get("findings"), list):
        raise ValueError("Missing findings array")
    for item in review["findings"]:
        required(item, "id", "priority", "owner", "criterion", "location", "trigger", "observed", "expected", "impact", "fix")
        if item["priority"] not in ("P0", "P1", "P2", "P3"):
            raise ValueError("Invalid priority")
    blockers = [item for item in review["findings"] if item["priority"] != "P3"]
    if review["decision"] == "APPROVED" and blockers:
        raise ValueError("Unresolved blocking findings")
    if review["decision"] in ("FIX_CODE", "FIX_TEST") and not blockers:
        raise ValueError("A return requires a concrete blocking finding")
    return review


def test_proof(proof, suite, result):
    required(proof, "test", "assertion", "file", "expected", "observed")
    test = proof["test"]
    passed = result["tests"][suite]
    if test not in passed["passed"] or test in passed.get("skipped", []) or test in passed.get("failed", []):
        raise ValueError(f"No passing {suite} test for {test}")
    name = proof["file"]
    path = (ROOT / name).resolve(strict=True)
    pattern = r"services/[\w-]+/src/test/java/[\w/.-]+\.java" if suite == "maven" else r"apps/mobile/test/[\w/.-]+\.dart"
    if not path.is_relative_to(ROOT.resolve(strict=True)) or not re.fullmatch(pattern, name) or ".." in name:
        raise ValueError(f"Expected {suite} test source: {name}")
    source = path.read_text(encoding="utf-8")
    if suite == "maven":
        cls, method = test.split("#", 1)
        if cls.split("$")[0].split(".")[-1] != path.stem or method.split("(")[0].split("[")[0] not in source:
            raise ValueError(f"Wrong source for {test}")
    if proof["assertion"] not in source:
        raise ValueError(f"Missing assertion in {name}")


def approved_review(task, steps, result):
    review = decision(steps[-1])
    if review["decision"] != "APPROVED":
        raise ValueError("Missing explicit reviewer approval")
    evidence = review.get("evidence")
    if not isinstance(evidence, dict) or set(evidence) != set(task["criteria"]):
        raise ValueError("Expected evidence for every assigned criterion only")
    seen = set()
    for key, proof in evidence.items():
        if task["mode"] == "report":
            if proof != task["receipts"][key]["run"]:
                raise ValueError(f"Wrong receipt for {key}")
        elif key in task.get("observations", {}):
            if proof != key or key not in result["observations"]:
                raise ValueError(f"Missing independent observation for {key}")
        elif key == "OpenAPI":
            if not result.get("pins") or proof != "openapi":
                raise ValueError("Missing OpenAPI result")
        else:
            if not isinstance(proof, dict):
                raise ValueError(f"Expected structured proof for {key}")
            test_proof(proof, task["suites"][key], result)
            signature = tuple(proof[k].strip() for k in ("test", "assertion", "expected", "observed"))
            if signature in seen:
                raise ValueError(f"{key}: explain the separate behavior confirmed by this test")
            seen.add(signature)
    return review


def account(history, response):
    blocking = {f["id"]: f for f in response["findings"] if f["priority"] != "P3"}
    history["open"].update(blocking)
    for key in blocking:
        count = history["counts"].get(key, 0) + 1
        history["counts"][key] = count
        if count == 2:
            history["open"][key]["needs_root_cause"] = True
        if count >= 3:
            history["status"] = "WAITING_FOR_USER"
    history["returns"] += 1
    if history["returns"] >= 6:
        history["status"] = "WAITING_FOR_USER"


def receipts(record, ids, current):
    records = {}
    for section in re.split(r"(?m)(?=^## T[\w.-]+ — )", record):
        marker = re.search(r"^<!-- takt-receipt: (.+) -->$", section, re.M)
        if not marker:
            continue
        receipt = json.loads(marker[1])
        task_id = receipt["task"]
        body = section[:marker.start()].rstrip()
        if (not body.startswith(f"## {task_id} — ") or receipt["status"] != "APPROVED"
                or not receipt["run"] or hashlib.sha256(body.encode()).hexdigest() != receipt["digest"]):
            raise ValueError(f"Invalid record for {task_id}")
        records[task_id] = receipt
    if not ids or not set(ids).issubset(records):
        raise ValueError("Missing approved task receipts in verification.md")
    if records[ids[-1]]["version"] != current:
        raise ValueError("Sources changed after acceptance, repeat verification")
    return {k: records[k] for k in ids}
