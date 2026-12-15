"""Local-only fixtures. Never use these root credentials outside the isolated stand."""

import base64
import hashlib
import os
from ipaddress import IPv4Address, IPv4Network
from pathlib import Path

import boto3
from botocore.config import Config

SECRETS = Path(__file__).parent / "secrets"
BUCKET = "fitness-video"
ENDPOINT = "http://127.0.0.1:19000"
host = IPv4Address(os.environ.get("MINIO_BIND_IP", "127.0.0.1"))
if not any(host in IPv4Network(net) for net in ("127.0.0.1/32", "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")):
    raise SystemExit("Use loopback or a trusted private IPv4 address.")
PUBLIC_ENDPOINT = f"http://{host}:19001"


def client(endpoint=ENDPOINT, *, credentials=None):
    if credentials is None:
        credentials = (SECRETS / "root_user", SECRETS / "root_password")
    access, secret = credentials
    return boto3.client(
        "s3", endpoint_url=endpoint, region_name="us-east-1",
        aws_access_key_id=access.read_text().strip(),
        aws_secret_access_key=secret.read_text().strip(),
        config=Config(signature_version="s3v4", s3={"addressing_style": "path"},
                      proxies={}, retries={"total_max_attempts": 1}, connect_timeout=3, read_timeout=10),
    )


def put_request(key, data, expires=60):
    checksum = base64.b64encode(hashlib.sha256(data).digest()).decode("ascii")
    media_type = "video/mp4" if key.endswith("/init.mp4") else "video/iso.segment"
    url = client(PUBLIC_ENDPOINT).generate_presigned_url(
        "put_object", ExpiresIn=expires,
        Params=dict(Bucket=BUCKET, Key=key, ContentType=media_type, ContentLength=len(data),
                    ChecksumSHA256=checksum, IfNoneMatch="*"),
    )
    return url, {"Content-Type": media_type, "Content-Length": str(len(data)),
                 "If-None-Match": "*", "x-amz-checksum-sha256": checksum}
