"""Start the local fitness-s3 project, preserving its volume, container and secrets."""

import argparse
import base64
import hashlib
import json
import os
import secrets
import subprocess
import time
from contextlib import closing
from pathlib import Path

from botocore.exceptions import ClientError, EndpointConnectionError, ConnectionClosedError
from settings import BUCKET, SECRETS, client, host

HERE = Path(__file__).resolve().parent
VOLUME = "fitness-s3_video"


def prepare_secrets():
    files = ("root_user", "root_password", "kms")
    if all((SECRETS / name).is_file() and (SECRETS / name).stat().st_size for name in files):
        return
    volumes = subprocess.check_output(["docker", "volume", "ls", "--format", "{{.Name}}"], text=True)
    if VOLUME in volumes.splitlines() or SECRETS.exists():
        raise SystemExit("Incomplete secrets. Restore the original key files before starting.")
    SECRETS.mkdir(mode=0o700)
    values = (secrets.token_hex(10), secrets.token_urlsafe(36),
              "local-video:" + base64.b64encode(secrets.token_bytes(32)).decode("ascii"))
    for name, value in zip(files, values):
        with (SECRETS / name).open("x", encoding="ascii") as f:
            f.write(value)
    subprocess.run(["docker", "volume", "create", VOLUME], check=True)


def check_port_bindings(bindings):
    expected = [
        ("9000/tcp", "127.0.0.1", "19000"),
        ("9000/tcp", str(host), "19001"),
        ("9001/tcp", "127.0.0.1", "19002"),
    ]
    actual = [(port, item["HostIp"], item["HostPort"])
              for port, items in bindings.items() for item in items]
    if sorted(actual) != sorted(expected):
        raise SystemExit("Unexpected MinIO ports. Check 127.0.0.1:19000, MINIO_BIND_IP:19001 "
                         "and 127.0.0.1:19002. Container unchanged.")


def provision_video_proof(*, processing=False, directory=HERE.parents[1] / "secrets", port=19000):
    """Keep upload and processing credentials separate, including after interrupted setup."""
    stem = "video-processing" if processing else "video-proof-s3"
    access = directory / f"{stem}-access-key"
    secret = directory / f"{stem}-secret-key"
    pending = directory / f"{stem}-secret-key.pending"
    creating = pending.exists() or not (access.exists() or secret.exists())
    if creating:
        create_video_proof_account(access, secret, pending, processing, port)
    else:
        if not all(path.is_file() and path.read_text().strip() for path in (access, secret)):
            raise SystemExit("Incomplete Video Proof credentials. Restore the original pair.")
        if access.read_text().strip() == (SECRETS / "root_user").read_text().strip():
            raise SystemExit("Video Proof must use a separate account.")
    prefix = "v1/playback/" if processing else "v1/submissions/"
    with closing(client(f"http://127.0.0.1:{port:d}", credentials=(access, pending if creating else secret))) as s3:
        s3.list_object_versions(Bucket=BUCKET, Prefix=prefix, MaxKeys=1)
    if creating:
        pending.rename(secret)
    print(f"Video Proof key files ready. Version history verified for {prefix}")


def create_video_proof_account(access, secret, pending, processing, port=19000):
    from minio.credentials import StaticProvider
    from minio.minioadmin import MinioAdmin

    admin = MinioAdmin(endpoint=f"127.0.0.1:{port:d}", region="us-east-1", secure=False,
                       credentials=StaticProvider((SECRETS / "root_user").read_text().strip(),
                                                  (SECRETS / "root_password").read_text().strip()))
    name = "video-proof-local-playback" if processing else "video-proof-local-parts"
    existing = json.loads(admin.policy_list()).get(name)
    bucket = f"arn:aws:s3:::{BUCKET}"
    policy = {"Version": "2012-10-17", "Statement": [
        {"Effect": "Allow", "Action": ["s3:GetObjectVersion", "s3:PutObject"],
         "Resource": [bucket + "/v1/submissions/*"]},
        {"Effect": "Allow", "Action": ["s3:ListBucketVersions"], "Resource": [bucket],
         "Condition": {"StringLike": {"s3:prefix": ["v1/submissions/*"]}}},
    ]}
    if processing:
        policy = {"Version": "2012-10-17", "Statement": [
            {"Effect": "Allow", "Action": ["s3:GetObjectVersion"],
             "Resource": [bucket + "/v1/submissions/*"]},
            {"Effect": "Allow", "Action": ["s3:GetObjectVersion", "s3:PutObject"],
             "Resource": [bucket + "/v1/playback/*"]},
            {"Effect": "Allow", "Action": ["s3:ListBucketVersions"], "Resource": [bucket],
             "Condition": {"StringLike": {"s3:prefix": ["v1/playback/*"]}}},
        ]}
    if existing is not None:
        # MinIO returns IAM action sets in arbitrary order.
        for statement in existing.get("Statement", []):
            if isinstance(statement.get("Action"), list):
                statement["Action"].sort()
        if not pending.exists() or existing != policy:
            raise SystemExit("Existing policy. Restore the original key files or review the policy.")

    # Derive only new IDs from the random secret. A retry cannot select an
    # unrelated account by changing the access file after a lost response.
    access.parent.mkdir(mode=0o700, exist_ok=True)
    if secret.exists():
        raise SystemExit("Both pending and active keys found. Check the original files.")
    if not pending.exists():
        with os.fdopen(os.open(pending, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600), "w") as file:
            file.write(secrets.token_urlsafe(36))
    password = pending.read_text().strip()
    user = hashlib.sha256(password.encode("ascii")).hexdigest()[:20]
    if len(password) != 48 or user == (SECRETS / "root_user").read_text().strip():
        raise SystemExit("Check pending Video Proof credentials.")
    if not access.exists():
        with access.open("x", encoding="ascii") as file:
            file.write(user)
    elif access.read_text().strip() != user:
        raise SystemExit("Video Proof access key does not match pending credentials.")
    if existing is None:
        admin.policy_add(name, policy=policy)
    account = json.loads(admin.user_list()).get(user)
    if account is None:
        admin.user_add(user, password)
    if account is None or not account.get("policyName"):
        admin.attach_policy([name], user=user)
    elif account["policyName"] != name:
        raise SystemExit("Unexpected Video Proof policy. Existing account unchanged.")


def setup():
    env = dict(os.environ, MINIO_BIND_IP=str(host))
    compose = ["docker", "compose", "-p", "fitness-s3", "-f", "compose.yaml"]
    containers = subprocess.check_output(compose + ["ps", "-aq", "minio"], cwd=HERE, env=env, text=True)
    running = False
    if containers.strip():
        running = subprocess.check_output(
            ["docker", "inspect", "--format", "{{.State.Running}}", containers.strip()], text=True,
        ).strip() == "true"
        bindings = subprocess.check_output(
            ["docker", "inspect", "--format", '{{json .HostConfig.PortBindings}}', containers.strip()],
            text=True,
        )
        check_port_bindings(json.loads(bindings) or {})
    prepare_secrets()
    try:
        subprocess.run(compose + ["up", "-d", "--no-recreate", "--pull", "never", "minio"],
                       cwd=HERE, env=env, check=True)
        configure_bucket(client())
    except (Exception, SystemExit, KeyboardInterrupt):
        if not running:
            subprocess.run(compose + ["stop", "minio"], cwd=HERE, env=env, check=True)
        raise


def configure_bucket(s3):
    for _ in range(60):
        try:
            buckets = s3.list_buckets()["Buckets"]
            break
        except ClientError as error:
            if error.response["ResponseMetadata"]["HTTPStatusCode"] != 503:
                raise
        except (EndpointConnectionError, ConnectionClosedError):
            pass
        time.sleep(1)
    else:
        raise SystemExit("MinIO did not become ready.")
    if not any(item["Name"] == BUCKET for item in buckets):
        s3.create_bucket(Bucket=BUCKET)
    try:
        s3.get_bucket_policy(Bucket=BUCKET)
    except ClientError as error:
        if error.response["Error"]["Code"] != "NoSuchBucketPolicy":
            raise
    else:
        raise SystemExit("Unexpected bucket policy. Review it before continuing.")
    s3.put_bucket_versioning(Bucket=BUCKET, VersioningConfiguration={"Status": "Enabled"})
    rule = {"ApplyServerSideEncryptionByDefault": {"SSEAlgorithm": "AES256"}}
    s3.put_bucket_encryption(Bucket=BUCKET, ServerSideEncryptionConfiguration={"Rules": [rule]})
    rules = s3.get_bucket_encryption(Bucket=BUCKET)["ServerSideEncryptionConfiguration"]["Rules"]
    if rules[0]["ApplyServerSideEncryptionByDefault"]["SSEAlgorithm"] != "AES256":
        raise SystemExit("Expected SSE-S3.")
    print("Private local bucket configured with versioning and SSE-S3.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--video-proof", action="store_true", help="Provision local Video Proof credentials once")
    parser.add_argument("--processing", action="store_true", help="Provision separate playback credentials")
    args = parser.parse_args()
    try:
        setup()
        if args.video_proof:
            provision_video_proof()
        if args.processing:
            provision_video_proof(processing=True)
    except ClientError as error:
        raise SystemExit(f"MinIO setup failed: {error.operation_name} HTTP {error.response['ResponseMetadata']['HTTPStatusCode']}") from None
    except Exception as error:
        raise SystemExit(f"MinIO setup failed: {type(error).__name__}") from None
