"""Check the 029 examples against both published views of the HTTP contract."""

import json
import re
from datetime import datetime, timedelta
from pathlib import Path

import yaml
from jsonschema import Draft202012Validator, FormatChecker

HERE = Path(__file__).resolve().parent
SPEC = (HERE / "../../specs/029-task-camera/spec.md").read_text(encoding="utf-8")
VECTORS = json.loads((HERE / "../examples/video-proof-v1/vectors.json").read_text(encoding="utf-8"))
OWNER = "video-proof-v1.yaml"
GATEWAY = "gateway-v1.yaml"
DOCS = {p.name: yaml.safe_load(p.read_text(encoding="utf-8")) for p in HERE.glob("*.yaml")}
PREFIX = "/api/v1/video-proof"


def resolve(node, source=OWNER):
    """Expand the acyclic contract fragment, keeping OpenAPI 3.1 schema siblings."""
    if isinstance(node, list):
        return [resolve(item, source) for item in node]
    if not isinstance(node, dict):
        return node
    result = {k: resolve(v, source) for k, v in node.items() if k != "$ref"}
    if "$ref" not in node:
        return result
    name, pointer = node["$ref"].split("#/")
    name = Path(name).name if name else source
    target = DOCS[name]
    for part in pointer.split("/"):
        target = target[part.replace("~1", "/").replace("~0", "~")]
    base = resolve(target, name)
    return {"allOf": [base, result]} if result else base


def validator(media):
    return Draft202012Validator(media["schema"], format_checker=FormatChecker())


def check_errors(number, op, policy):
    """The public route must accept both Gateway and Video Proof errors."""
    registration = number in (2, 3)
    gateway_errors = {**policy["errors"], **policy["reserved-errors"], "413": policy["video-proof"]["body-limit-error"]}
    codes = {
        "413": set(),  # Только Gateway.
        "429": {"registration_rate_limit_exceeded" if registration else "rate_limit_exceeded"},
        "503": {"service_unavailable"},
    }
    if number == 3:
        codes["503"].add("attestation_unavailable")
    error = {"message": "Try again later.", "details": [],
             "requestId": "40344ee2-931a-465b-8357-91f28a7351f0"}
    for status, service_codes in codes.items():
        allowed = service_codes | {gateway_errors[status]}
        response = op["responses"][status]
        check = validator(response["content"]["application/json"])
        for code in allowed:
            check.validate({"error": dict(error, code=code)})
        rejected = {"request_too_large", "payload_too_large", "rate_limited", "identity_unavailable",
                    "registration_rate_limit_exceeded",
                    "rate_limit_exceeded", "attestation_unavailable", "service_unavailable", "unknown_error"} - allowed
        for code in rejected:
            assert not check.is_valid({"error": dict(error, code=code)}), (number, status, code)
    if registration:
        retry = op["responses"]["429"]["headers"]["Retry-After"]
        assert not retry.get("required", False)
        assert retry["schema"]["minimum"] == 1


def check_operations():
    paths = DOCS[OWNER]["paths"]
    gateway = DOCS[GATEWAY]
    policy = gateway["x-gateway-policy"]
    rows = re.findall(r"^\| (\d+) \| [^|]+ \| (GET|POST) \| `([^`]+)`", SPEC, re.M)
    assert len(rows) == len(paths) == 14
    assert set(paths) == {p for p in gateway["paths"] if p.startswith(PREFIX + "/")}
    assert set(paths) <= set(policy["protected-paths"])
    assert policy["video-proof"]["preserve-body-bytes"]
    assert policy["request-deadline-milliseconds"] == 7000
    assert policy["video-proof"]["max-body-bytes"] == 16384
    assert policy["rate-limiting-enabled"] is False
    assert policy["reserved-errors"]["429"] == "rate_limited"
    assert policy["video-proof"]["body-limit-error"] == "request_too_large"
    assert policy["video-proof"]["body-limit-overrides"][PREFIX + "/devices"]["max-body-bytes"] == 65536
    operations = {}
    for number, method, suffix in rows:
        number = int(number)
        path = PREFIX + suffix
        entry = resolve(paths[path])
        assert entry == resolve(gateway["paths"][path], GATEWAY), path
        assert set(entry) == {method.lower()}, path
        op = entry[method.lower()]
        operations[number] = op
        check_errors(number, op, policy)
        assert op["security"] == [{"BearerAccess": []}]
        params = op.get("parameters", [])
        assert all(p["required"] for p in params)
        assert {p["name"] for p in params if p["in"] == "path"} == set(re.findall(r"{(\w+)}", path))
        headers = {p["name"] for p in params if p["in"] == "header"}
        assert ("Idempotency-Key" in headers) == (number in (2, 4, 9))
        assert (path in policy["video-proof"]["device-header-paths"]) == (number >= 11)
        for header in ("X-Device-Id", "X-Device-Signature"):
            assert (header in headers) == (number >= 11)
        assert ("requestBody" in op) == (method == "POST" and number != 2)
        for message in [*op["responses"].values(), *([op["requestBody"]] if "requestBody" in op else [])]:
            media = message["content"]["application/json"]
            if "example" in media:
                validator(media).validate(media["example"])
        for vector in VECTORS["vectors"]:
            if vector["operation"] != number:
                continue
            assert vector["method"] == method
            assert re.fullmatch(re.sub(r"{\w+}", "[0-9a-f-]{36}", path), vector["path"])
            if vector["body"] is not None:
                media = op["requestBody"]["content"]["application/json"]
                validator(media).validate(vector["body"])
                if number != 7 or vector["body"]["partNumber"] == 1:
                    assert media["example"] == vector["body"]
    assert len({op["operationId"] for op in operations.values()}) == 14
    return operations


def check_scenario(operations):
    def response(n, code="200"):
        return operations[n]["responses"][code]["content"]["application/json"]

    def example(n):
        return response(n)["example"]

    attempt = example(4)["attemptId"]
    assert all(example(n)["attemptId"] == attempt for n in range(5, 12))
    assert example(2)["challenge"] == VECTORS["challenge"]
    assert example(3)["deviceId"] == VECTORS["deviceId"]
    assert example(5)["prompt"]["promptId"] == example(6)["promptId"]
    assert example(5)["prompt"]["action"] != example(8)["prompt"]["action"]
    manifest = operations[9]["requestBody"]["content"]["application/json"]["example"]["manifest"]
    assert manifest["attemptId"] == attempt
    assert manifest["deviceId"] == example(3)["deviceId"]
    assert manifest["finalPromptId"] == example(8)["prompt"]["promptId"]
    assert example(9)["submissionId"] == example(12)["submissionId"] == example(14)["submissionId"]
    assert example(9)["submissionStatus"] == example(13)["status"] == example(14)["status"]
    assert example(9)["maxPartsPerRequest"] == example(14)["maxPartsPerRequest"]
    parts = [v for v in VECTORS["vectors"] if v["operation"] == 7]
    assert example(12)["uploads"][0]["requiredHeaders"]["x-amz-checksum-sha256"] == parts[1]["s3Checksum"]
    assert example(9)["totalBytes"] == sum(v["body"]["sizeBytes"] for v in parts)
    assert example(14)["confirmedBytes"] == sum(v["body"]["sizeBytes"] for v in parts[:2])
    results = {r["partNumber"]: r["status"] for r in example(13)["results"]}
    confirmed = set(example(12)["alreadyConfirmedPartNumbers"])
    confirmed.update(n for n, status in results.items() if status == "CONFIRMED")
    numbers = {part["body"]["partNumber"] for part in parts}
    assert set(example(14)["confirmedPartNumbers"]) == confirmed
    assert set(example(14)["unconfirmedPartNumbers"]) == numbers - confirmed
    for n in (13, 14):
        assert example(n)["confirmedParts"] == len(confirmed)
        assert example(n)["confirmedBytes"] == example(14)["confirmedBytes"]
        assert example(n)["totalParts"] == len(numbers)
        assert example(n)["totalBytes"] == manifest["totalBytes"]
    examples = [json.loads(body) for body in re.findall(r"```json\n(.*?)\n```", SPEC, re.S)]
    auth = next(o["authorization"] for o in examples if o.get("outcome") == "AUTHORIZED")
    for field in ("submissionId", "uploadStartedAt", "uploadDeadlineAt"):
        assert auth[field] == example(9)[field]
    assert auth["taskId"] == example(1)["taskId"] == example(11)["taskId"]
    assert auth["taskDeadlineAt"] == example(4)["taskDeadlineAt"]
    assert example(1)["deadlineAt"] == auth["taskDeadlineAt"]
    assert example(7)["receivedAt"] <= auth["uploadStartedAt"] < auth["taskDeadlineAt"]
    assert example(5)["startedAt"] < example(6)["completedAt"] < example(8)["prompt"]["issuedAt"]
    deadline = datetime.fromisoformat(example(4)["taskDeadlineAt"])
    assert datetime.fromisoformat(example(4)["serverTime"]) == deadline - timedelta(minutes=1)
    assert datetime.fromisoformat(example(9)["uploadDeadlineAt"]) == deadline + timedelta(hours=1)
    for state in ("ABORTED", "SEALED", "UPLOAD_STARTED", "COMPLETED", "FAILED"):
        validator(response(8)).validate(dict(example(8), state=state))
    assert not validator(response(8)).is_valid(dict(example(8), state="AUTHORIZED"))
    for code in ("TASK_NOT_FOUND", "TASK_UNAVAILABLE"):
        for number in (10, 11):
            failure = dict(example(number), state="FAILED", failureCode=code,
                           finishedAt=example(9)["serverTime"], sealedAt=example(7)["receivedAt"],
                           serverTime=example(9)["serverTime"])
            if number == 11:
                failure["lastAcceptedPartNumber"] = 1
            validator(response(number)).validate(failure)
            assert not validator(response(number)).is_valid(dict(failure, sealedAt=None))
    for header in ("Authorization", "X-Device-Id", "X-Device-Signature"):
        invalid = json.loads(json.dumps(example(12)))
        invalid["uploads"][0]["requiredHeaders"][header] = "unexpected"
        assert not validator(response(12)).is_valid(invalid)
    assert not validator(response(9, "202")).is_valid(example(9))
    assert not validator(response(11)).is_valid(dict(example(11), authorizationRecoveryBlocked=False))
    gap = response(7, "409")
    assert not validator(gap).is_valid({"error": gap["example"]["error"]})
    wait = dict(example(1), nextAction="WAIT_FOR_AUTHORIZATION", attemptId=attempt)
    del wait["maxDurationSeconds"]
    validator(response(1)).validate(wait)
    del wait["attemptId"]
    assert not validator(response(1)).is_valid(wait)


if __name__ == "__main__":
    check_scenario(check_operations())
    print("029 OK: 14 Gateway operations, 413/429/503 errors, JSON examples, TVP1 requests and recovery cases")
