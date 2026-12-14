"""Изолированная PKI Android LOCAL. Только для одноразового стенда registration_challenge.py."""

import base64
import hashlib
import uuid
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone
from threading import Barrier

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

PATH = "/api/v1/video-proof/devices"
DER = serialization.Encoding.DER


def encode(data):
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode()


def certificate(key, name, issuer=None):
    now = datetime.now(timezone.utc)
    subject = x509.Name([x509.NameAttribute(x509.NameOID.COMMON_NAME, name)])
    return (x509.CertificateBuilder().subject_name(subject).issuer_name(issuer or subject)
            .not_valid_before(now - timedelta(minutes=1)).not_valid_after(now + timedelta(hours=1))
            .public_key(key.public_key()).serial_number(x509.random_serial_number())
            .add_extension(x509.BasicConstraints(ca=issuer is None, path_length=None), critical=True))


def authority(directory):
    key = ec.generate_private_key(ec.SECP256R1())
    root = certificate(key, "Test root").sign(key, hashes.SHA256())
    (directory / "android.pem").write_bytes(root.public_bytes(serialization.Encoding.PEM))
    return key, root


def description(challenge):
    # Длины полей фиксированной фикстуры меньше 256 байт.
    def field(tag, data):
        length = len(data)
        return tag + (b"" if length < 128 else b"\x81") + bytes([length]) + data

    def sequence(data):
        return field(b"\x30", data)

    def octets(data):
        return field(b"\x04", data)

    package = sequence(octets(b"io.github.returnaction.fitness.mobile") + bytes.fromhex("020101"))
    app = sequence(field(b"\x31", package) + field(b"\x31", octets(b"\xab" * 32)))
    software = sequence(field(bytes.fromhex("bf8545"), octets(app)))  # [709] attestationApplicationId
    version_and_level = bytes.fromhex("0201640a0100")
    return sequence(version_and_level * 2 + octets(challenge) + octets(b"") + software + sequence(b""))


def signed(issued, authority, key):
    ca, root = authority
    challenge = base64.urlsafe_b64decode(issued["challenge"] + "=")
    extension = x509.UnrecognizedExtension(x509.ObjectIdentifier("1.3.6.1.4.1.11129.2.1.17"),
                                           description(challenge))
    leaf = certificate(key, "Phone", root.subject).add_extension(extension, False).sign(ca, hashes.SHA256())
    spki = key.public_key().public_bytes(DER, serialization.PublicFormat.SubjectPublicKeyInfo)
    identifier = issued["registrationChallengeId"]
    message = (b"VIDEO_PROOF_DEVICE_REGISTRATION_V1" + uuid.UUID(identifier).bytes
               + challenge + hashlib.sha256(spki).digest())
    return {"registrationChallengeId": identifier,
            "certificateChain": [encode(cert.public_bytes(DER)) for cert in (leaf, root)],
            "signature": encode(key.sign(message, ec.ECDSA(hashes.SHA256())))}


def verify(fixture, gateway, urls, sql, authority, directory):
    player = fixture["register"](gateway, f"phone-{uuid.uuid4()}@example.com")
    token = player["session"]["accessToken"]
    owner = uuid.UUID(player["user"]["id"])
    key = ec.generate_private_key(ec.SECP256R1())

    def issue():
        status, _, issued = fixture["request_json"](gateway + PATH + "/registration-challenges", "POST",
                                                   token=token, idempotency_key=str(uuid.uuid4()))
        assert status == 201, status
        return issued

    def post(url, body):
        return fixture["request_json"](url + PATH, "POST", body=body, token=token)

    def count():
        return int(sql(f"select count(*) from trusted_capture_devices where user_id='{owner}'"))

    first = issue()
    request = signed(first, authority, key)
    status, _, error = post(gateway, dict(request, signature=request["signature"] + "="))
    assert status == 400 and error["error"]["code"] == "invalid_request", status
    status, headers, result = post(gateway, request)
    assert status == 201, (status, result.get("error", {}).get("code"))
    assert set(result) == {"deviceId", "registeredAt", "status"} and result["status"] == "ACTIVE"
    assert {k.lower(): v for k, v in headers.items()}["cache-control"] == "no-store"
    identifier = uuid.UUID(first["registrationChallengeId"])
    device = uuid.UUID(result["deviceId"])
    registered = datetime.fromisoformat(result["registeredAt"].replace("Z", "+00:00"))
    assert sql(f"""select count(*) from trusted_capture_devices d
                    join device_registration_challenges c on c.device_id=d.id and c.user_id=d.user_id
                    where d.user_id='{owner}' and d.id='{device}' and c.id='{identifier}'
                    and d.created_at='{registered.isoformat()}' and c.consumed_at=d.created_at
                    and d.attestation_mode='LOCAL' and d.status='ACTIVE'""") == "1"
    status, headers, replay = post(gateway, request)
    assert status == 200 and result == replay and count() == 1
    assert {k.lower(): v for k, v in headers.items()}["cache-control"] == "no-store"
    print("PASS Gateway 201/200, same device and timestamp, one committed registration")

    for same in (True, False):
        issued = issue()
        left = signed(issued, authority, ec.generate_private_key(ec.SECP256R1()))
        right = left if same else signed(issued, authority, ec.generate_private_key(ec.SECP256R1()))
        ready = Barrier(2)

        def send(url, body):
            ready.wait(timeout=10)
            return post(url, body)

        before = count()
        with ThreadPoolExecutor(2) as pool:
            responses = sorted(pool.map(send, urls, [left, right]), key=lambda r: r[0])
        statuses = [response[0] for response in responses]
        assert statuses == ([200, 201] if same else [201, 409]), statuses
        if same:
            assert responses[0][2] == responses[1][2]
        else:
            assert responses[1][2]["error"]["code"] == "registration_challenge_consumed"
        assert count() == before + 1
        assert sql(f"""select count(*) from device_registration_challenges
                       where id='{uuid.UUID(issued["registrationChallengeId"])}'
                       and device_id is not null and consumed_at is not null""") == "1"
        print("PASS direct POST devices, two JVMs", statuses)

    # JVM 0 получила один отказ по формату, два запроса через Gateway и два прямых запроса.
    status, _, error = post(gateway, request)
    assert status == 429 and error["error"]["code"] == "registration_rate_limit_exceeded", status
    assert post(urls[1], request)[0] == 200
    print("PASS configured limit 5, independent JVM windows")
    for table in ("video_capture_attempts", "capture_prompts", "capture_commitments", "video_submissions", "video_parts"):
        assert sql(f"select count(*) from {table}") == "0"

    for path in directory.rglob("*.log"):
        log = path.read_text(encoding="utf-8", errors="replace")
        for value in (token, result["deviceId"], first["challenge"], request["signature"], *request["certificateChain"],
                      encode(key.public_key().public_bytes(DER, serialization.PublicFormat.SubjectPublicKeyInfo))):
            assert value not in log, path.name
