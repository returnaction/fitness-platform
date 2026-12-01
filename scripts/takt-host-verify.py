"""Run the assigned Maven reactor on the TAKT host and report fresh build evidence."""
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import uuid


def review_patch(root, module, paths):
    chunks = []
    for item in paths:
        path = (root / item).resolve()
        if not path.is_relative_to(root / module / "src") or path.suffix not in (".sql", ".yaml", ".java", ".xml"):
            raise ValueError("Invalid path in task review list")
        tracked = subprocess.run(["git", "ls-files", "--error-unmatch", "--", item],
                                 cwd=root, capture_output=True)
        args = ["git", "diff", "--no-ext-diff", "--no-color"]
        if tracked.returncode == 0:
            args += ["HEAD", "--", item]
        elif tracked.returncode == 1 and path.is_file():
            args += ["--no-index", "--", os.devnull, item]
        else:
            raise ValueError("Missing review path: " + item)
        diff = subprocess.run(args, cwd=root, capture_output=True)
        if diff.returncode not in ((0,) if tracked.returncode == 0 else (0, 1)):
            raise ValueError("Cannot read diff for " + item)
        chunks.append(diff.stdout)
    return b"\n".join(chunks)


def main():
    root = Path(__file__).resolve().parents[1]
    module, manifest = sys.argv[1:]
    if module != "." and not re.fullmatch(r"services/[a-z0-9]+(?:-[a-z0-9]+)*", module):
        raise ValueError("Invalid Maven module")
    if module != "." and not (root / module / "pom.xml").resolve(strict=True).is_relative_to(root / "services"):
        raise ValueError("Service is outside the checkout")
    config = (root / manifest).resolve(strict=True)
    if not config.is_relative_to(root / ".takt") or config.name != "runtime.json":
        raise ValueError("Unexpected runtime configuration")
    env = os.environ.copy()
    runtime = json.loads(config.read_text(encoding="utf-8"))
    for name in ("USERPROFILE", "JAVA_HOME", "APPDATA", "LOCALAPPDATA", "ProgramFiles", "ProgramData"):
        if name in runtime:
            env[name] = runtime[name]
    log = root / ".takt" / "runs" / ("host-verify-" + uuid.uuid4().hex + ".log")
    goals = ["verify"] if module == "." else ["-pl", module, "-am", "verify"]
    print("Maven Wrapper", *goals, "log:", log.relative_to(root))
    patch = review_patch(root, module, runtime["review_paths"])
    with log.open("wb") as stream:
        result = subprocess.run([str(root / "mvnw.cmd"), *goals],
                                cwd=root, env=env, stdout=stream, stderr=subprocess.STDOUT)
    lines = log.read_text(encoding="utf-8", errors="replace").splitlines()
    for line in lines:
        if "Tests run:" in line or "BUILD SUCCESS" in line or "BUILD FAILURE" in line:
            print(line)
    if result.returncode:
        print("\n".join(lines[-30:]))
    if result.returncode == 0 and patch:
        if patch != review_patch(root, module, runtime["review_paths"]):
            print("Assigned files changed during Maven verification. Rerun required.")
            return 1
        patch_path = log.with_suffix(".patch")
        patch_path.write_bytes(patch)
        print("Diff of explicitly assigned files:", patch_path.relative_to(root))
        if len(patch) <= 46000:
            print(patch.decode("utf-8"))
    return result.returncode


if __name__ == "__main__":
    sys.exit(main())
