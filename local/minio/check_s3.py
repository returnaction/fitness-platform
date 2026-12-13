"""T005. Exercise a local S3 endpoint with synthetic data only. No signed URLs in output."""

import argparse
import base64
import hashlib
import http.client
import select
import time
import uuid
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone
from threading import Barrier
from urllib.parse import parse_qs, urlsplit

from settings import BUCKET, PUBLIC_ENDPOINT, client, put_request

DATA = bytes(range(256)) * 256
CHECKSUM = base64.b64encode(hashlib.sha256(DATA).digest()).decode("ascii")
REQUIRED = {"content-length", "content-type", "if-none-match", "x-amz-checksum-sha256"}


class CheckFailed(Exception):
    """Only use constant messages or numeric HTTP status codes."""


def require(condition, label):
    if not condition:
        raise CheckFailed(label)


def now():
    return datetime.now(timezone.utc)


def new_key():
    return f"v1/submissions/{uuid.uuid4()}/parts/00000.m4s"


def signed(key, data=DATA, expires=60):
    url, headers = put_request(key, data, expires=expires)
    parsed = urlsplit(url)
    query = parse_qs(parsed.query)
    fields = {k.lower(): str(v) for k, v in headers.items()}
    require(parsed.netloc == urlsplit(PUBLIC_ENDPOINT).netloc, "wrong PUT host")
    require(query["X-Amz-Algorithm"] == ["AWS4-HMAC-SHA256"], "expected SigV4")
    require(set(query["X-Amz-SignedHeaders"][0].split(";")) == REQUIRED | {"host"}, "signed headers")
    require(set(fields) == REQUIRED and fields["if-none-match"] == "*", "PUT headers")
    return url, fields


def request(method, url, headers=None, body=b"", slow=False, lose_response=False, barrier=None):
    # Never follow redirects, forward credentials, log the query or print a response body.
    target = urlsplit(url)
    transport = {"http": http.client.HTTPConnection, "https": http.client.HTTPSConnection}[target.scheme]
    conn = transport(target.hostname, target.port, timeout=15)
    try:
        path = target.path + ("?" + target.query if target.query else "")
        conn.putrequest(method, path, skip_accept_encoding=True)
        for name, value in (headers or {}).items():
            conn.putheader(name, value)
        conn.endheaders()
        if slow:
            conn.send(body[:1024])
            time.sleep(1.3)
            print("last chunk", now().isoformat())
            body = body[1024:]
        if barrier is not None:
            conn.send(body[:1024])
            barrier.wait(timeout=10)
            body = body[1024:]
        conn.send(body)
        if lose_response:
            # Wait for the peer to respond, then discard the entire response including versionId.
            require(select.select([conn.sock], [], [], 15)[0], "no response to discard")
            return None
        response = conn.getresponse()
        response.read()
        return response.status
    finally:
        conn.close()


def versions(s3, key):
    found = []
    pages = s3.get_paginator("list_object_versions").paginate(Bucket=BUCKET, Prefix=key)
    for page in pages:
        require(not any(d["Key"] == key for d in page.get("DeleteMarkers", [])), "delete marker")
        found.extend(v for v in page.get("Versions", []) if v["Key"] == key)
    return found


def verify(s3, key, expected=None):
    history = versions(s3, key)
    require(len(history) == 1, f"expected one version, found {len(history)}")
    version = history[0]["VersionId"]
    require(version and version != "null" and expected in (None, version), "version mismatch")
    args = dict(Bucket=BUCKET, Key=key, VersionId=version, ChecksumMode="ENABLED")
    head = s3.head_object(**args)
    obj = s3.get_object(**args)
    with obj["Body"] as stream:
        require(stream.read() == DATA, "decrypted content mismatch")
    for result in (head, obj):
        require(result["VersionId"] == version, "version read")
        require(result["ContentLength"] == len(DATA), "stored size")
        require(result.get("ServerSideEncryption") == "AES256", "SSE missing")
        require(result.get("ChecksumSHA256") == CHECKSUM, "checksum mismatch")
    print("SSE", head["ServerSideEncryption"], "SHA-256 verified by GET",
          "HEAD checksum present", "ChecksumSHA256" in head)
    print("LastModified HEAD", head["LastModified"].isoformat(), "list", history[0]["LastModified"].isoformat())
    return version


def expect(label, status, allowed):
    print(label, status)
    require(status in allowed, f"unexpected status for {label}")


def negative_puts(s3):
    # Fresh keys keep an existing object / 412 from masking a bad signature or checksum.
    cases = [
        ("type", {"content-type": "text/plain"}, DATA),
        ("length", {"content-length": str(len(DATA) - 1)}, DATA[:-1]),
        ("larger", {"content-length": str(len(DATA) + 1)}, DATA + b"x"),
        ("condition omitted", {"if-none-match": None}, DATA),
        ("digest header", {"x-amz-checksum-sha256": base64.b64encode(bytes(32)).decode()}, DATA),
        ("wrong bytes, signed digest", {}, DATA[::-1]),
    ]
    for label, changes, data in cases:
        key = new_key()
        url, headers = signed(key)
        headers.update(changes)
        headers = {k: v for k, v in headers.items() if v is not None}
        # A digest failure (400) must not mask a missing size/signature check (403).
        expected = 400 if not changes or None in changes.values() else 403
        expect(label, request("PUT", url, headers, data), {expected})
        require(not versions(s3, key), "invalid PUT created a version")


def check_put_access(s3):
    # Keep the key unused until both refusals so If-None-Match cannot mask a failure.
    key = new_key()
    ttl = 2
    url, headers = signed(key, expires=ttl)
    public = url.split("?", 1)[0]
    expect("anonymous PUT", request("PUT", public, headers, DATA), {403})
    require(not versions(s3, key), "anonymous PUT created a version")

    time.sleep(ttl + 1)
    expect("expired PUT", request("PUT", url, headers, DATA), {403})
    require(not versions(s3, key), "expired PUT created a version")

    renewed, headers = signed(key)
    expect("fresh PUT after expiry", request("PUT", renewed, headers, DATA), {200})
    verify(s3, key)


def interval_result(lower, upper, deadline):
    if lower is None or upper is None or lower > upper:
        return "VERIFYING"
    if upper < deadline:
        return "ON_TIME"
    if lower >= deadline:
        return "LATE"
    return "VERIFYING"


def slow_upload(s3, key, url, headers):
    started = now()
    deadline = started + timedelta(seconds=4)
    print("slow PUT started", started.isoformat())
    request("PUT", url, headers, DATA, slow=True, lose_response=True)
    print("response discarded", now().isoformat())
    version = verify(s3, key)
    verified = now()
    # Illustrate the specification's interval rule with a synthetic clock error, not a measured bound.
    uncertainty = timedelta(milliseconds=100)
    lower, upper = started - uncertainty, verified + uncertainty
    require(interval_result(lower, upper, deadline) == "ON_TIME", "test deadline too early")
    print("verified UTC", verified.isoformat(), "test uncertainty 100ms, upper bound", upper.isoformat())
    print("test deadline", deadline.isoformat(), "confirmed before deadline")
    for boundary in (verified, upper):
        require(interval_result(lower, upper, boundary) == "VERIFYING", "boundary test")
    require(interval_result(lower, upper, lower) == "LATE", "lower bound equality")
    print("deadline at verification time: VERIFYING")
    # A previously confirmed interval remains valid after the deadline.
    time.sleep(max(0, (deadline - now()).total_seconds()) + 0.1)
    require(now() >= deadline, "late check ran too early")
    verify(s3, key, version)
    require(interval_result(None, None, deadline) == "VERIFYING", "missing evidence")
    print("late check without prior observation: VERIFYING (LastModified alone is not proof)")
    return version


def run(s3):
    init = new_key().replace("parts/00000.m4s", "init.mp4")
    url, headers = signed(init)
    require(headers["content-type"] == "video/mp4", "init media type")
    expect("init", request("PUT", url, headers, DATA), {200})
    verify(s3, init)
    negative_puts(s3)
    check_put_access(s3)
    key = new_key()
    url, headers = signed(key)
    version = slow_upload(s3, key, url, headers)
    print("restart check --recheck", key, version)
    public = url.split("?", 1)[0]
    expect("anonymous list", request("GET", PUBLIC_ENDPOINT.rstrip("/") + "/" + BUCKET + "?list-type=2"), {403})
    for method in ("GET", "DELETE"):
        expect("anonymous " + method, request(method, public), {403})
        expect("PUT URL as " + method, request(method, url, headers, DATA), {400, 403})
    expect("same URL", request("PUT", url, headers, DATA), {409, 412})
    renewed, fields = signed(key, expires=45)
    require(renewed != url, "unchanged presign")
    expect("new URL", request("PUT", renewed, fields, DATA), {409, 412})
    other, fields = signed(key, DATA[::-1])
    expect("different content with valid signature", request("PUT", other, fields, DATA[::-1]), {409, 412})
    verify(s3, key, version)

    race = new_key()
    url, headers = signed(race)
    barrier = Barrier(2)
    with ThreadPoolExecutor(max_workers=2) as pool:
        statuses = sorted(pool.map(lambda _: request("PUT", url, headers, DATA, barrier=barrier), range(2)))
    print("two concurrent PUTs", statuses)
    require(statuses in ([200, 409], [200, 412]), "concurrent writes")
    verify(s3, race)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--recheck", nargs=2, metavar=("KEY", "VERSION"))
    args = parser.parse_args()
    try:
        storage = client()
        require(storage.get_bucket_versioning(Bucket=BUCKET).get("Status") == "Enabled", "versioning")
        if args.recheck:
            verify(storage, *args.recheck)
        else:
            run(storage)
        print("T005 S3 checks OK")
    except CheckFailed as error:
        raise SystemExit(f"T005 failed: {error}") from None
    except Exception as error:
        # SDK exceptions and malformed HTTP responses can contain signed URLs.
        raise SystemExit(f"T005 failed: {type(error).__name__}") from None
