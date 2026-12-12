"""Read-only environment diagnosis and a persistent, independent local checkout."""
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys

from takt_scope import ROOT, branch, git, save_json, snapshot


def doctor(checks, mock=False):
    errors = []

    def probe(command, pattern=None):
        name, *args = command
        try:
            path = shutil.which(name)
            if not path:
                raise FileNotFoundError(name)
            result = subprocess.run([path, *args], stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                    text=True, errors="replace", timeout=45)
            if result.returncode or (pattern and not re.search(pattern, result.stdout)):
                errors.append(f"{name} {' '.join(args)}: check version, access and availability")
            else:
                print("OK", name)
        except (OSError, subprocess.TimeoutExpired) as error:
            errors.append(str(error))

    if sys.version_info < (3, 10):
        errors.append("Python 3.10+ required")
    probe(["git", "--version"])
    probe(["node", "-p", "Number(process.versions.node.split('.')[0]) > 22 || "
           "(process.versions.node.startsWith('22.') && Number(process.versions.node.split('.')[1]) >= 22)"], r"true")
    probe(["takt", "--version"], r"\b0\.78\.0\b")
    probe([sys.executable, "-c", "import yaml, openapi_spec_validator"])
    if not mock:
        probe(["codex", "--version"])
        probe(["codex", "login", "status"])
    if "maven" in checks:
        java = Path(os.environ["JAVA_HOME"]) / "bin/java" if os.environ.get("JAVA_HOME") else "java"
        probe([str(java), "-version"], r'\b25\.0\.5\b')
        probe(["docker", "info", "--format", "{{.ServerVersion}}"], r"\d+\.")
        if not (ROOT / ("mvnw.cmd" if os.name == "nt" else "mvnw")).is_file():
            errors.append("Missing Maven Wrapper")
    if checks & {"flutter", "apk"}:
        probe(["flutter", "--version"])
    if "apk" in checks:
        sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
        if not sdk or not all((Path(sdk) / d).is_dir() for d in ("platforms", "build-tools", "platform-tools")):
            errors.append("Set ANDROID_HOME or ANDROID_SDK_ROOT to a complete Android SDK")
    if errors:
        raise ValueError("Doctor failed:\n" + "\n".join(errors))


def isolated_run():
    """Re-enter the same CLI in a local clone. Never copy credentials, staged or untracked files."""
    marker = ".git/takt-source.json"
    if (ROOT / marker).is_file():
        source = json.loads((ROOT / marker).read_text(encoding="utf-8"))
        if source["branch"] != branch() or Path(source["checkout"]) != ROOT:
            raise ValueError("Unexpected TAKT workspace")
        return
    state = snapshot()
    if state["files"]:
        raise ValueError("Start from a clean checkout. Uncommitted work is not copied.")
    target = ROOT.with_name(f"{ROOT.name}-takt-{state['head'][:12]}")
    identity = {"checkout": str(target), "source": str(ROOT), "head": state["head"], "branch": branch()}
    if not target.exists():
        subprocess.run(["git", "clone", "--no-hardlinks", "--single-branch", "--branch", branch(),
                        "--", str(ROOT), str(target)], check=True)
        subprocess.run(["git", "remote", "remove", "origin"], cwd=target, check=True)
        if subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=target).decode().strip() != state["head"]:
            raise ValueError("Source branch changed during clone")
        save_json(target / marker, identity)
    if (target.is_symlink() or not (target / marker).is_file()
            or json.loads((target / marker).read_text(encoding="utf-8")) != identity):
        raise ValueError(f"Unrelated directory, refusing to reuse {target}")
    print("TAKT checkout:", target, flush=True)
    command = [sys.executable, "-B", "-X", "utf8", "scripts/" + Path(sys.argv[0]).name, *sys.argv[1:]]
    raise SystemExit(subprocess.run(command, cwd=target).returncode)
