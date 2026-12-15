"""Start the local fitness-s3 project, preserving its volume, container and secrets."""

import base64
import json
import os
import secrets
import subprocess
import time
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
    try:
        setup()
    except ClientError as error:
        raise SystemExit(f"MinIO setup failed: {error.operation_name} HTTP {error.response['ResponseMetadata']['HTTPStatusCode']}") from None
    except Exception as error:
        raise SystemExit(f"MinIO setup failed: {type(error).__name__}") from None
