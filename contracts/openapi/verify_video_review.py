"""Validate the public 032 contracts and synthetic examples without a running service."""

from contract_validation import DOCS, GATEWAY, resolve, validator

MODERATION = "moderation-v1.yaml"
VIDEO_PROOF = "video-proof-v1.yaml"
QUEUE = "/api/v1/moderation/review-cases"
DETAIL = QUEUE + "/{id}"
DECISIONS = DETAIL + "/decisions"
PLAYBACK = "/api/v1/video-proof/assets/{assetId}/playback"
EXAMPLE_ID = "77777777-7777-4777-8777-777777777777"
EXAMPLE_URL = "https://media.example.invalid/preview"


def json_body(container):
    return container["content"]["application/json"]


def check_examples(media):
    check = validator(media)
    if "example" in media:
        check.validate(media["example"])
    for example in media.get("examples", {}).values():
        check.validate(example["value"])


def check_error(op, status, code):
    check = validator(json_body(op["responses"][status]))
    error = {"code": code, "message": "Request failed", "requestId": EXAMPLE_ID}
    check.validate({"error": error})
    assert not check.is_valid({"error": dict(error, url=EXAMPLE_URL)})


def operation(owner, path, method, operation_id, parameters):
    gateway = DOCS[GATEWAY]
    policy = gateway["x-gateway-policy"]
    assert path in policy["protected-paths"]
    assert path not in policy["video-proof"]["device-header-paths"]
    entry = resolve(gateway["paths"][path], GATEWAY)
    assert entry == resolve(DOCS[owner]["paths"][path], owner)
    assert set(entry) == {method}
    op = entry[method]
    assert op["operationId"] == operation_id
    assert op["security"] == [{"BearerAccess": []}] and op["x-required-role"] == "MODERATOR"
    assert {(p["in"], p["name"]) for p in op["parameters"]} == parameters
    for p in op["parameters"]:
        if p["name"] not in ("limit", "cursor"):
            assert p["required"] and p["schema"] == {"type": "string", "format": "uuid"}
    errors = {**policy["errors"], **policy["reserved-errors"]}
    assert {"400", "401", "403", "429", "500", "503"} <= set(op["responses"])
    check_error(op, "403", "forbidden")
    check_error(op, "503", "dependency_unavailable" if owner == MODERATION else "service_unavailable")
    if path != QUEUE:
        check_error(op, "404", "case_not_found" if owner == MODERATION else "not_found")
    for status, response in op["responses"].items():
        cache = response["headers"]["Cache-Control"]
        assert cache["required"] and cache["schema"]["const"] == "no-store"
        media = json_body(response)
        check_examples(media)
        if status in errors:
            check_error(op, status, errors[status])
    return op


def check_queue_and_detail():
    queue = operation(MODERATION, QUEUE, "get", "listReviewCases",
                      {("query", "limit"), ("query", "cursor")})
    params = {p["name"]: p for p in queue["parameters"]}
    assert not any(p.get("required") for p in params.values())
    assert params["limit"]["schema"] == {"type": "integer", "minimum": 1, "maximum": 100, "default": 20}
    detail = operation(MODERATION, DETAIL, "get", "getReviewCase", {("path", "id")})
    page = json_body(queue["responses"]["200"])
    media = json_body(detail["responses"]["200"])
    case = media["examples"]["counted"]["value"]
    plank = media["examples"]["noEstimate"]["value"]
    row = page["example"]["items"][0]
    for field in ("caseId", "state", "version", "aiStatus"):
        assert row[field] == case[field]
    for field in ("exerciseName", "variationName", "target"):
        assert row[field] == case["task"][field]
    assert not validator(page).is_valid(dict(page["example"], items=[dict(row, durationMs=1000)]))
    check = validator(media)
    assert plank["ai"] is None and plank["task"]["target"]["unit"] == "SECOND"
    assert case["ai"]["value"] == 28 and case["ai"]["unit"] == "REP"
    for field in ("version", "aiStatus", "ai"):
        assert not check.is_valid({k: v for k, v in case.items() if k != field}), field
    assert case["aiStatus"] == "SUCCESS" and plank["aiStatus"] is None
    assert not check.is_valid(dict(case, ai=None))
    assert not check.is_valid(dict(case, aiStatus=None, ai=None))
    assert not check.is_valid(dict(plank, aiStatus="NOT_RECOGNIZED"))
    for status in ("DISABLED", "NOT_RECOGNIZED"):
        check.validate(dict(case, aiStatus=status, ai=None))
        assert not check.is_valid(dict(case, aiStatus=status))
    for status in ("TIMEOUT", "ERROR", "RETRY", "PROCESSING"):
        assert not check.is_valid(dict(case, aiStatus=status, ai=None))
        assert not validator(page).is_valid(dict(page["example"], items=[dict(row, aiStatus=status)]))
    check.validate(dict(case, ai=dict(case["ai"], value=0)))
    for change in ({"unit": "SECOND"}, {"technique": "CORRECT"}, {"exerciseId": 2}, {"value": -1}):
        assert not check.is_valid(dict(case, ai={**case["ai"], **change}))
    assert not check.is_valid(dict(plank, ai=case["ai"]))
    task = case["task"]
    assert not check.is_valid(dict(case, task=dict(task, variationId=4)))
    assert not check.is_valid(dict(case, task=dict(task, target=dict(task["target"], unit="SECOND"))))
    assert not check.is_valid(dict(case, asset=dict(case["asset"], durationMs=1000)))
    private = {"url": EXAMPLE_URL, "participantId": EXAMPLE_ID,
               "durationMs": 1000, "candidateCounts": [28, 26, 30]}
    for field, value in private.items():
        assert not check.is_valid(dict(case, **{field: value}))
    return case


def check_playback(case):
    op = operation(VIDEO_PROOF, PLAYBACK, "get", "getReviewPlayback",
                   {("path", "assetId"), ("query", "caseId")})
    assert {p["name"]: p["example"] for p in op["parameters"]} == {
        "assetId": case["asset"]["id"], "caseId": case["caseId"]}
    media = json_body(op["responses"]["200"])
    assert not validator(media).is_valid(dict(media["example"], durationMs=1000))


def check_verdict_reasons(check, version):
    allowed = {
        "APPROVE": {None},
        "DISAPPROVE_WRONG_EXERCISE_OR_REPS": {
            "Другое упражнение", "Другой вариант", "Мало повторений", "Не выдержано время"
        },
        "DISAPPROVE_TECHNIQUE": {"Нарушена техника"},
        "REJECT_UNSUITABLE_CONTENT": {"Неподходящее видео"},
    }
    reasons = set.union(*allowed.values(), {"Произвольная причина"})
    for verdict, valid_reasons in allowed.items():
        decision = {"caseVersion": version, "verdict": verdict}
        assert not check.is_valid(decision), (verdict, "missing reason")
        for reason in reasons:
            valid = check.is_valid(dict(decision, reason=reason))
            assert valid == (reason in valid_reasons), (verdict, reason)


def check_decision(case):
    op = operation(MODERATION, DECISIONS, "post", "recordReviewDecision",
                   {("path", "id"), ("header", "Idempotency-Key")})
    assert {"201", "404", "409", "422"} <= set(op["responses"])
    assert op["requestBody"]["required"]
    media = json_body(op["requestBody"])
    check_examples(media)
    check = validator(media)
    examples = {key: obj["value"] for key, obj in media["examples"].items()}
    request = examples["correction"]
    observed = request["observed"]
    assert request["caseVersion"] == case["version"] and observed["value"] == 30
    assert len({obj["verdict"] for obj in examples.values()}) == 4
    for obj in examples.values():
        check.validate({k: v for k, v in obj.items() if k != "observed"})
        check.validate(dict(obj, observed=None))
        if obj["verdict"] != "REJECT_UNSUITABLE_CONTENT":
            check.validate(dict(obj, observed=dict(examples["seconds"]["observed"], value=3600)))
    check.validate(dict(request, observed=dict(observed, unit=None, value=None)))
    check.validate(dict(request, observed=dict(observed, value=0)))
    for change in ({"value": None}, {"unit": None}, {"value": -1}, {"value": 1.5},
                   {"exerciseId": None}, {"variationId": 0}, {"unit": "MINUTE"}):
        assert not check.is_valid(dict(request, observed={**observed, **change}))
    assert not check.is_valid(dict(examples["reject"], observed=observed))
    assert not check.is_valid({k: v for k, v in request.items() if k != "caseVersion"}), "caseVersion"
    check_verdict_reasons(check, case["version"])
    forbidden = {"aiStatus": "SUCCESS", "ai": case["ai"], "moderatorUserId": EXAMPLE_ID, "role": "MODERATOR",
                 "appealAllowed": True, "durationMs": 1000}
    for field, value in forbidden.items():
        assert not check.is_valid(dict(request, **{field: value}))
    receipts = json_body(op["responses"]["201"])["examples"]
    created = receipts["created"]["value"]
    assert created == receipts["replay"]["value"]
    assert created["caseId"] == case["caseId"] and created["verdict"] == request["verdict"]


if __name__ == "__main__":
    assert set(DOCS[MODERATION]["paths"]) == {QUEUE, DETAIL, DECISIONS}
    counted = check_queue_and_detail()
    check_playback(counted)
    check_decision(counted)
    print("032 OK: 4 protected routes, examples, snapshots, assessments, privacy and replay")
