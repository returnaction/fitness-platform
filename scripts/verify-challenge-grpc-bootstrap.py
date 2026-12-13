"""Verify local configuration and certificates in a disposable workspace."""
import hashlib
import shutil
import subprocess
import tempfile
from pathlib import Path


def main():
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

        def initialize(*options):
            subprocess.run([shell, "-NoProfile", "-File", str(script), "-OpenSslPath", openssl, *options],
                           check=True, capture_output=True)

        secrets = root / "secrets"

        def hashes():
            return {f.name: hashlib.sha256(f.read_bytes()).digest() for f in secrets.iterdir() if f.is_file()}

        initialize()
        assert env.read_bytes() == template.read_bytes()
        local = "# Тестовое окружение\r\nDATABASE_PASSWORD=local=only\r\nVIDEO_PROOF_CHALLENGE_GRPC_PORT = 10101"
        env.write_bytes(local.encode())
        initial = hashes()
        initialize()
        assert hashes() == initial
        updated = env.read_bytes()
        assert updated.startswith(local.encode() + b"\r\n")
        assert b"DATABASE_PASSWORD=replace_with_local_password" not in updated
        assert b"VIDEO_PROOF_CHALLENGE_GRPC_PORT=" not in updated

        def keys(data):
            return sorted(line.split("=", 1)[0].strip() for line in data.decode().splitlines()
                          if not line.startswith("#") and "=" in line)

        assert keys(updated) == keys(template.read_bytes())
        assert "# Настройки приложения Video Proof" in updated.decode()
        pair = ["video-proof-client.crt", "video-proof-client-pkcs8.key"]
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
        for name in ("challenge", "video-proof"):
            cert = secrets / f"{name}-client.crt"
            details = subprocess.check_output([openssl, "x509", "-noout", "-text", "-in", str(cert)])
            assert f"spiffe://fitness.local/{name}-service".encode() in details
            assert b"TLS Web Client Authentication" in details
        print("OK new installation, incremental issuance, idempotent rerun and legacy CA rotation")


if __name__ == "__main__":
    main()
