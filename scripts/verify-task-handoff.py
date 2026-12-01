"""Offline T2 acceptance check against the installed TAKT mock provider."""

import json
import os
from pathlib import Path
import runpy
import shutil
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[1]
api = runpy.run_path(str(ROOT / "scripts/run-backend-task.py"))


def verify(root):
    subprocess.run(["git", "init", "-q"], cwd=root, check=True)
    for folder in ("facets", "workflows"):
        shutil.copytree(ROOT / ".takt" / folder, root / ".takt" / folder)
    spec = root / "specs/999-fixture"
    spec.mkdir(parents=True)
    (root / "AGENTS.md").write_text("### Active specification\n[fixture](specs/999-fixture/spec.md)\n")
    (spec / "spec.md").write_text("> **Статус:** approved\n", encoding="utf-8")
    (spec / "plan.md").write_text("Acceptance fixture.")
    path = "contracts/openapi/coins-wallet-v1.yaml"
    content = api["read"](ROOT, path)
    handoff = {"status": "ready", "depends_on": ["T1"], "contracts": [
        {"path": path, "operation": "getOwnWalletBalance", "sha256": api["digest"](content)}]}
    tasks = spec / "tasks.md"
    tasks.write_text("- [x] T1. Previous\n- [ ] T2. Wallet\n```takt-handoff\n"
                     + json.dumps(handoff) + "\n```\n", encoding="utf-8")

    def rejected(task):
        try:
            api["task_packet"](root, task)
        except (ValueError, OSError):
            return
        raise AssertionError(f"Unexpected acceptance: {task}")

    rejected("unknown")
    rejected("T1")
    rejected("T2")  # approved contract not yet published
    target = root / path
    target.parent.mkdir(parents=True)
    target.write_text("stale")
    rejected("T2")
    target.write_text(content, encoding="utf-8")
    approved = tasks.read_text(encoding="utf-8")
    for invalid in (approved.replace("[x]", "[ ]"), approved + "- [ ] T2. Duplicate\n",
                    approved.replace('"ready"', '"pending"'), approved.replace("getOwnWalletBalance", "unknown")):
        tasks.write_text(invalid, encoding="utf-8")
        rejected("T2")
    tasks.write_text(approved, encoding="utf-8")
    packet = json.dumps(api["task_packet"](root, "T2"), ensure_ascii=False, indent=2)
    scenario = root / "mock.json"
    scenario.write_text(json.dumps([{"content": "ready", "structured_output": {"step": 1, "reason": "ready"}}] * 12))
    log = root / "prompts.jsonl"
    env = {**os.environ, "TAKT_MOCK_SCENARIO": str(scenario), "TAKT_MOCK_PROMPT_LOG": str(log)}
    cli = Path(shutil.which("takt.cmd")).parent / "node_modules/takt/bin/takt"
    subprocess.run(["node", str(cli), "--pipeline", "--skip-git", "--provider", "mock",
                    "-w", "task-handoff", "--task", packet], cwd=root, env=env, check=True)
    calls = [json.loads(line) for line in log.read_text(encoding="utf-8").splitlines()]
    # TAKT escapes template braces in user inputs before injecting them into prompts.
    rendered = packet.translate(str.maketrans("{}", "｛｝"))
    for role in ("backend-developer", "test-engineer"):
        assert any(call["personaName"] == role and rendered in call["prompt"] for call in calls), role
    print("PASS: preflight rejections and identical task packets for both roles.")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="takt-handoff-") as directory:
        verify(Path(directory).resolve())
