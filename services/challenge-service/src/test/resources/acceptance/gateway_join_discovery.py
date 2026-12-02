"""Verify personalized discovery through Gateway on the disposable publication fixture."""

import json
import runpy
import sys
import uuid

publication = runpy.run_path("scripts/verify-challenge-publication-e2e.py")
fixture = publication["fixture"]
start_services = publication["start_services"]


def verify(gateway, container, stack):
    try:
        verify_member_visibility(gateway)
    finally:
        stack["coins_gate"].close()


def verify_member_visibility(gateway):
    author, member, observer = [publication["funded_player"](gateway) for _ in range(3)]

    def request(actor, path, method="GET", body=None):
        user, token = actor
        key = str(uuid.uuid4()) if method == "POST" else None
        status, _, result = fixture["request_json"](gateway + "/api/v1/" + path, method, body, token, key)
        print(user, method, "/api/v1/" + path, key or "", status, json.dumps(result), flush=True)
        return status, result

    status, created = request(author, "challenges", "POST", publication["program"]("GROUP", 1))
    assert status == 201 and created["status"] == "OPEN"
    group = created["challengeId"]

    def visible_seats(actor):
        status, page = request(actor, "challenges")
        assert status == 200 and page["nextCursor"] is None
        return [(card["joined"], card["maxParticipants"]) for card in page["items"] if card["challengeId"] == group]

    assert visible_seats(member) == [(1, 3)]
    assert visible_seats(observer) == [(1, 3)]
    assert request(member, f"challenges/{group}/joins", "POST") == (
        200, {"challengeId": group, "participationStatus": "JOINED"},
    )
    assert visible_seats(member) == []
    assert visible_seats(observer) == [(2, 3)]


if __name__ == "__main__":
    fixture["main"](sys.modules[__name__])
