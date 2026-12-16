"""Verify local configuration and certificates in a disposable workspace."""
import hashlib
import shutil
import subprocess
import tempfile
from pathlib import Path


def main():
    if not __debug__:
        raise RuntimeError("Run without -O so configuration checks are enabled.")
    repository = Path(__file__).resolve().parent.parent
    shell = shutil.which("pwsh") or shutil.which("powershell")
    openssl = shutil.which("openssl")
    with tempfile.TemporaryDirectory(prefix="fitness-ca-verification-") as directory:
        root = Path(directory)
        scripts = root / "scripts"
        scripts.mkdir()
        script = scripts / "initialize-local-env.ps1"
        shutil.copyfile(repository / "scripts" / script.name, script)
        service = root / "services" / "challenge-service"
        service.mkdir(parents=True)
        shutil.copyfile(repository / "services" / service.name / ".env.example", service / ".env.example")

        video = root / "services" / "video-proof-service"
        video.mkdir()
        template = video / ".env.example"
        shutil.copyfile(repository / "services" / video.name / template.name, template)
        env = video / ".env"

        for service_name in ("identity-service", "gateway-service", "moderation-service"):
            target = root / "services" / service_name
            target.mkdir()
            shutil.copyfile(repository / "services" / service_name / template.name, target / template.name)

        def initialize(*options):
            subprocess.run([shell, "-NoProfile", "-File", str(script), "-OpenSslPath", openssl, *options],
                           check=True, capture_output=True)

        secrets = root / "secrets"

        def hashes():
            return {f.name: hashlib.sha256(f.read_bytes()).digest() for f in secrets.iterdir() if f.is_file()}

        initialize()
        assert env.read_bytes() == template.read_bytes()
        challenge = service / ".env"
        defaults = (service / ".env.example").read_bytes()
        assert challenge.read_bytes() == defaults
        server = ["challenge-server.crt", "challenge-server-pkcs8.key"]
        installed = hashes()
        for name in server:
            (secrets / name).unlink()
        previous = b"# existing\r\nDATABASE_PASSWORD=local=only\r\nCHALLENGE_GRPC_PORT=10093\r\n"
        challenge.write_bytes(previous)
        initialize()
        upgraded = challenge.read_bytes()
        assert upgraded.startswith(previous)
        for line in defaults.splitlines():
            if line.startswith(b"CHALLENGE_GRPC_") and not line.startswith(b"CHALLENGE_GRPC_PORT="):
                assert upgraded.splitlines().count(line) == 1
        assert upgraded.count(b"CHALLENGE_GRPC_PORT=") == 1
        assert upgraded.count(b"CHALLENGE_TASK_DEADLINE_CRON=") == 1
        assert upgraded.count(b"DATABASE_PASSWORD=") == 1
        issued = hashes()
        assert all(issued[name] == value for name, value in installed.items() if name not in server)
        assert all(name in issued for name in server)
        for option, host in (("-verify_hostname", "localhost"), ("-verify_ip", "127.0.0.1")):
            subprocess.run([openssl, "verify", "-CAfile", str(secrets / "ca.crt"), "-purpose", "sslserver",
                            option, host, str(secrets / server[0])], check=True, capture_output=True)
        local = "# Тестовое окружение\r\nDATABASE_PASSWORD=local=only\r\nVIDEO_PROOF_CHALLENGE_GRPC_PORT = 10101"
        env.write_bytes(local.encode())
        initial = hashes()
        initialize()
        assert hashes() == initial
        assert challenge.read_bytes() == upgraded
        updated = env.read_bytes()
        assert updated.startswith(local.encode() + b"\r\n")
        assert b"DATABASE_PASSWORD=replace_with_local_password" not in updated
        assert b"VIDEO_PROOF_CHALLENGE_GRPC_PORT=" not in updated

        def keys(data):
            return sorted(line.split("=", 1)[0].strip() for line in data.decode().splitlines()
                          if not line.startswith("#") and "=" in line)

        assert keys(updated) == keys(template.read_bytes())
        assert "# Настройки приложения Video Proof" in updated.decode()
        identity = root / "services/identity-service/.env"
        gateway = root / "services/gateway-service/.env"
        old = {
            identity: b"IDENTITY_MANAGEMENT_PORT=9080\r\nIDENTITY_SESSION_GRPC_PORT=9093\r\n",
            gateway: b"MANAGEMENT_PORT=9088\r\nIDENTITY_SESSION_PORT=9093\r\n",
        }
        for path, content in old.items():
            path.write_bytes(content)
        initialize("-UpdateServicePorts")
        assert b"IDENTITY_SESSION_GRPC_PORT=9090\r\n" in identity.read_bytes()
        assert b"IDENTITY_SESSION_PORT=9090\r\n" in gateway.read_bytes()
        assert all(b"MANAGEMENT_PORT=" not in path.read_bytes() for path in old)
        assert env.read_bytes() == updated
        env.write_bytes(updated.replace(b"10101", b"9094"))
        initialize("-UpdateServicePorts")
        updated = updated.replace(b"10101", b"9093")
        assert env.read_bytes() == updated
        migrated = [path.read_bytes() for path in old]
        initialize("-UpdateServicePorts")
        assert migrated == [path.read_bytes() for path in old]
        assert env.read_bytes() == updated
        assert hashes() == initial
        pair = [name + suffix for name in ("video-proof-client", "video-proof-server", "moderation-client", "moderation-server")
                for suffix in (".crt", "-pkcs8.key")]
        for name in pair:
            (secrets / name).unlink()
        initialize()
        assert env.read_bytes() == updated
        current = hashes()
        assert all(name in current for name in pair)
        assert all(current[name] == value for name, value in initial.items() if name not in pair)
        (secrets / "ca.key").unlink()
        legacy = hashes()
        initialize()
        assert hashes() == legacy
        initialize("-RotateGrpcCertificates")
        rotated = hashes()
        assert all(rotated[name] == value for name, value in legacy.items() if name.startswith("identity-jwt-"))
        assert rotated["ca.crt"] != current["ca.crt"]
        for cert in secrets.glob("*.crt"):
            subprocess.run([openssl, "verify", "-CAfile", str(secrets / "ca.crt"), str(cert)],
                           check=True, capture_output=True)
        subprocess.run([openssl, "verify", "-CAfile", str(secrets / "ca.crt"), "-purpose", "sslserver",
                        "-verify_ip", "127.0.0.1", str(secrets / "video-proof-server.crt")],
                       check=True, capture_output=True)
        subprocess.run([openssl, "verify", "-CAfile", str(secrets / "ca.crt"), "-purpose", "sslserver",
                        "-verify_hostname", "localhost", str(secrets / "moderation-server.crt")],
                       check=True, capture_output=True)
        for name in ("challenge", "video-proof", "moderation"):
            cert = secrets / f"{name}-client.crt"
            details = subprocess.check_output([openssl, "x509", "-noout", "-text", "-in", str(cert)])
            assert f"spiffe://fitness.local/{name}-service".encode() in details
            assert b"TLS Web Client Authentication" in details
        print("OK new installation, incremental issuance, idempotent rerun and legacy CA rotation")


if __name__ == "__main__":
    main()
