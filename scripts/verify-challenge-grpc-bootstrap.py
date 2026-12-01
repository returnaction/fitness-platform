"""Verify local certificate initialization and rotation in an empty disposable workspace."""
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

        def initialize(*options):
            subprocess.run([shell, "-NoProfile", "-File", str(script), "-OpenSslPath", openssl, *options],
                           check=True, capture_output=True)

        secrets = root / "secrets"

        def hashes():
            return {f.name: hashlib.sha256(f.read_bytes()).digest() for f in secrets.iterdir() if f.is_file()}

        initialize()
        initial = hashes()
        initialize()
        assert hashes() == initial
        pair = ["challenge-client.crt", "challenge-client-pkcs8.key"]
        for name in pair:
            (secrets / name).unlink()
        initialize()
        current = hashes()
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
        details = subprocess.check_output([openssl, "x509", "-noout", "-text", "-in", str(secrets / pair[0])])
        assert b"spiffe://fitness.local/challenge-service" in details and b"TLS Web Client Authentication" in details
        print("OK new installation, incremental issuance, idempotent rerun and legacy CA rotation")


if __name__ == "__main__":
    main()
