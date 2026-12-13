"""T005. Send a synthetic signed PUT from a USB-connected Android over Wi-Fi."""

import base64
import os
import re
import shutil
import subprocess
from contextlib import closing
from email.parser import BytesHeaderParser
from ipaddress import IPv4Address, IPv4Network
from pathlib import Path
from urllib.parse import urlsplit
from uuid import uuid4


def shell(*args, payload=b""):
    adb = shutil.which("adb") or Path(os.environ["LOCALAPPDATA"]) / "Android/Sdk/platform-tools/adb.exe"
    # -d selects one USB device. No PTY, no adb reverse and no URL on the command line.
    return subprocess.run(
        [adb, "-d", "shell", "-T", *args], input=payload, capture_output=True,
        timeout=20, check=True,
    ).stdout


def main():
    from settings import BUCKET, PUBLIC_ENDPOINT, client, put_request

    endpoint = urlsplit(PUBLIC_ENDPOINT)
    host = IPv4Address(endpoint.hostname)
    if endpoint.scheme != "http" or not any(host in IPv4Network(cidr) for cidr in (
        "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16",
    )):
        raise SystemExit("Set the public endpoint to the trusted LAN IPv4 address of the PC.")

    if shell("getprop", "ro.kernel.qemu").strip() == b"1":
        raise SystemExit("Use a physical Android device.")
    route = shell("ip", "route", "get", str(host))
    if not re.search(rb"\bdev wlan\d+\b", route):
        raise SystemExit("No Android Wi-Fi route to the configured endpoint.")

    key = f"v1/submissions/{uuid4()}/parts/00000.m4s"
    data = bytes(range(256)) * 16
    url, headers = put_request(key, data)
    target = urlsplit(url)
    if (target.scheme, target.netloc) != (endpoint.scheme, endpoint.netloc):
        raise SystemExit("Signed endpoint differs from the configured LAN endpoint.")
    def send(method, path, fields, body=b""):
        lines = [f"{method} {path} HTTP/1.1", f"Host: {target.netloc}", "Connection: close"]
        lines.extend(f"{name}: {value}" for name, value in fields.items())
        request = ("\r\n".join(lines) + "\r\n\r\n").encode("ascii") + body
        # Windows adb may treat binary 0x1a as EOF. Decode on the phone without files.
        reply = shell(f"(toybox base64 -d; sleep 2) | toybox nc -w 10 {host} {endpoint.port or 80}",
                      payload=base64.b64encode(request) + b"\n")
        # Keep stdin open during the response and undo Windows adb CRLF translation.
        reply = reply.replace(b"\r\r\n", b"\r\n")
        status, _, rest = reply.partition(b"\r\n")
        return status.split()[1:2], rest

    signed_path = f"{target.path}?{target.query}"
    status, rest = send("PUT", signed_path, headers, data)
    if status != [b"200"]:
        raise SystemExit("Android PUT did not return HTTP 200. Check LAN access and signed headers.")
    version = BytesHeaderParser().parsebytes(rest).get("x-amz-version-id")
    if not version or version.strip() in ("", "null"):
        raise SystemExit("PUT response has no usable version ID.")

    if send("PUT", signed_path, headers, data)[0] != [b"412"]:
        raise SystemExit("Expected HTTP 412 on repeated Android PUT.")
    for method in ("GET", "DELETE"):
        if send(method, target.path, {})[0] != [b"403"]:
            raise SystemExit("Expected HTTP 403 for anonymous Android request.")

    obj = client().get_object(Bucket=BUCKET, Key=key, VersionId=version)
    with closing(obj["Body"]) as body:
        if obj.get("VersionId") != version or body.read() != data:
            raise SystemExit("Stored version or payload mismatch.")
    print("Android Wi-Fi PUT OK: HTTP 200, repeat 412, anonymous GET/DELETE 403, exact S3 version and 4096 synthetic bytes verified.")


if __name__ == "__main__":
    try:
        main()
    except (FileNotFoundError, KeyError):
        raise SystemExit("Check Android SDK platform-tools and local MinIO configuration.") from None
    except subprocess.SubprocessError:
        raise SystemExit("Check USB authorization, one physical phone, Wi-Fi route and toybox nc.") from None
    except Exception:
        # A transport exception may include the full presigned request.
        raise SystemExit("Android check failed. Verify the LAN endpoint and local S3 settings.") from None
