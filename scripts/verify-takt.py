"""Offline checks for the TAKT coordinator. No application, credentials, Docker or live agents."""
import json
import os
import re
from pathlib import Path
import runpy
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.dont_write_bytecode = True
from takt_plan import task_packet, check_route
from takt_scope import ROOT, branch, check_changes, snapshot, save_json

launcher = runpy.run_path(str(ROOT / "scripts/run-backend-task.py"))
verify = runpy.run_path(str(ROOT / "scripts/takt-host-verify.py"))
coordinator = runpy.run_path(str(ROOT / "scripts/run-specification.py"))
SPEC = Path("specs/028-my-tasks")


class CoordinatorTest(unittest.TestCase):
    def test_028_preview_before_start(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp).resolve()
            shutil.copytree(ROOT / SPEC, root / SPEC)
            shutil.copyfile(ROOT / "pom.xml", root / "pom.xml")
            (root / "specs/027-automatic-challenge-start").mkdir()
            (root / "specs/027-automatic-challenge-start/spec.md").write_text("pending")
            tasks = root / SPEC / "tasks.md"
            tasks.write_text(re.sub(r"\[[xX]\]", "[ ]", tasks.read_text(encoding="utf-8")), encoding="utf-8")
            (root / SPEC / "spec.md").write_text("> **Статус:** approved\n", encoding="utf-8")
            schedule = coordinator["schedule"]
            with patch.dict(schedule.__globals__, ROOT=root):
                order = schedule(SPEC, preview=True)
            with self.assertRaises(ValueError):
                task_packet(root, "T001", directory=SPEC)
            with self.assertRaises(ValueError):
                task_packet(root, "T003", directory=SPEC, preview=True)
        self.assertEqual(order, [f"T00{i}" for i in range(1, 8)])
        self.assertNotIn("takt-handoff", (ROOT / SPEC / "tasks.md").read_text(encoding="utf-8"))

    def test_role_boundaries_include_new_and_deleted_files(self):
        old = {"head": "1", "branch": "work", "files": {"a": "original"}}
        new = {**old, "files": {"a": "original", "module/test/case.py": "new"}}
        self.assertEqual(check_changes(old, new, ["module/test/"]), ["module/test/case.py"])
        for paths in ([], ["module/test"], ["module/src/"]):
            with self.assertRaises(ValueError):
                check_changes(new, old, paths)
        with self.assertRaises(ValueError):
            check_changes(old, {**old, "head": "2"}, [])

    def test_review_requires_explicit_decision_and_passing_method(self):
        task = {"criteria": ["B10"], "mode": "implementation"}
        result = {"tests": {"maven": {"passed": ["Test#boundary"]}}}
        valid = dict(decision="APPROVED", summary="OK", evidence={"B10": "Test#boundary"}, findings=[])
        for change in ({"decision": "FIX_CODE"}, {"evidence": {}}, {"evidence": {"B10": "skipped"}},
                       {"findings": [{"priority": "P1"}]}):
            steps = [{"content": json.dumps({**valid, **change})}]
            with self.assertRaises(ValueError):
                launcher["approved_review"](task, steps, result)
        launcher["approved_review"](task, [{"content": json.dumps(valid)}], result)

    def test_old_surefire_reports_do_not_count(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "TEST-example.xml"
            path.write_text('<testsuite><testcase classname="A" name="ok"/>'
                            '<testcase classname="A" name="off"><skipped/></testcase></testsuite>')
            method = verify["maven_results"]
            with patch.dict(method.__globals__, reports=lambda: {path: 10}):
                self.assertEqual(method({path: 10}), ([], [], []))
                self.assertEqual(method({}), (["A#ok"], ["A#off"], []))

    def test_flutter_results_exclude_hidden_and_skipped(self):
        with tempfile.TemporaryDirectory() as temp:
            log = Path(temp) / "flutter.log"
            events = []
            for i, name in enumerate(("beforeAll", "deadline", "disabled")):
                events.append(dict(type="testStart", test=dict(id=i, name=name)))
                events.append(dict(type="testDone", testID=i, hidden=i == 0, skipped=i == 2, result="success"))
            log.write_text("\n".join(map(json.dumps, events)))
            self.assertEqual(verify["flutter_results"](log), (["deadline"], ["disabled"], []))

    def test_phone_heading_alone_is_insufficient(self):
        with tempfile.TemporaryDirectory() as temp:
            record = Path(temp) / "verification.md"
            record.write_text("## Android T006\n\n## Other\nF13 OK\n")
            with self.assertRaises(ValueError):
                verify["device_record"](record)
            record.write_text("## Android T006\nF13 Minsk 19:05 UTC 16:05\n")
            verify["device_record"](record)

    def test_stale_evidence(self):
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp)
            save_json(folder / "latest.json", {"file": "."})
            task = dict(run_id="1", checks=["openapi"])
            save_json(folder / "result.json", dict(run_id="1", completed=["openapi"], snapshot=1, commands=[{"exit": 0}]))
            with self.assertRaises(ValueError):
                launcher["final_result"](task, folder, 2)


def fixture(root):
    for sub in ("scripts", ".takt/workflows", ".takt/facets/personas"):
        for path in (ROOT / sub).glob("*"):
            if path.is_file() and "analy" not in path.name:
                target = root / path.relative_to(ROOT)
                target.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(path, target)
    for name in (".takt/config.yaml", ".takt/.gitignore"):
        shutil.copyfile(ROOT / name, root / name)
    spec = root / "specs/999-offline"
    spec.mkdir(parents=True)
    (root / "AGENTS.md").write_text("### Active specification\n[x](specs/999-offline/spec.md)\n")
    (spec / "spec.md").write_text("> **Статус:** approved\n", encoding="utf-8")
    (spec / "plan.md").write_text("offline")
    (spec / "tasks.md").write_text("- [ ] **T001. Validate.**\n- [ ] **T002. Review.**\n")
    owner, gateway = "contracts/openapi/demo.yaml", "contracts/openapi/gw.yaml"
    contract = dict(owner=owner, gateway=gateway, method="get", route="/demo", operation="getDemo", producer="T001")
    save_json(spec / "takt.json", {"contract": contract, "tasks": {
        "T001": dict(mode="contract_change", depends_on=[], developer=[owner, gateway], tester=[],
                     checks=["openapi"], criteria=["OpenAPI"]),
        "T002": dict(mode="report", depends_on=["T001"], developer=[], tester=[], checks=[], criteria=["T001"])}})
    (root / owner).parent.mkdir(parents=True)
    header = "openapi: 3.1.0\ninfo: {title: Demo, version: '1'}\npaths:\n  /demo:\n"
    (root / owner).write_text(header + "    get:\n      operationId: getDemo\n      responses:\n        '200': {description: OK}\n")
    (root / gateway).write_text(header + "    $ref: './demo.yaml#/paths/~1demo'\n"
                                "x-gateway-policy:\n  protected-paths: [/demo]\n")
    for args in (["init", "-q", "-b", "fixture"], ["add", "."],
                 ["-c", "user.name=fixture", "-c", "user.email=fixture@example.invalid", "commit", "-qm", "base"]):
        subprocess.run(["git", *args], cwd=root, check=True)
    return spec


class CheckoutTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.spec = fixture(self.root)

    def test_no_operation_needed_until_producer_has_finished(self):
        packet = task_packet(self.root, "T001")
        contract = packet["contract"]
        owner = self.root / contract["owner"]
        owner.unlink()
        task_packet(self.root, "T001")
        task_packet(self.root, "T002", planned=["T001"])
        with self.assertRaises(ValueError):
            task_packet(self.root, "T002")
        with self.assertRaises(FileNotFoundError):
            check_route(self.root, contract)

    def test_real_git_changes_and_branch(self):
        with patch.dict(snapshot.__globals__, ROOT=self.root):
            before = snapshot()
            (self.root / "new.dart").write_text("change")
            with self.assertRaises(ValueError):
                check_changes(before, snapshot(), [])
            subprocess.run(["git", "branch", "-m", "main"], cwd=self.root, check=True)
            with self.assertRaises(ValueError):
                branch()

    def test_contract_change_after_approval_blocks_consumer(self):
        packet = task_packet(self.root, "T001")
        contract = packet["contract"]
        pins = check_route(self.root, contract)
        tasks = self.spec / "tasks.md"
        tasks.write_text(tasks.read_text().replace("[ ]", "[x]", 1))
        record = self.spec / "verification.md"
        record.write_text(f"T001 complete\n<!-- takt-contracts: {json.dumps(pins)} -->\n")
        task_packet(self.root, "T002")
        with (self.root / contract["owner"]).open("a") as out:
            out.write("\n# unreviewed\n")
        with self.assertRaisesRegex(ValueError, "OpenAPI changed"):
            task_packet(self.root, "T002")

    def test_integration_heading_alone_is_insufficient(self):
        record = self.spec / "verification.md"
        task = {"criteria": ["B20"], "mode": "implementation", "verification_record": record.relative_to(self.root)}
        steps = [{"content": json.dumps(dict(decision="APPROVED", summary="OK", findings=[],
                                             evidence={"B20": "verification.md#B20"}))}]
        review = launcher["approved_review"]
        with patch.dict(review.__globals__, ROOT=self.root):
            record.write_text("### B20 Read\n\n### Another\ntext\n")
            with self.assertRaises(ValueError):
                review(task, steps, {})
            record.write_text("### B20 Read\nSame task ID and deadline from both processes.\n")
            review(task, steps, {})

    @unittest.skipUnless("--mock" in sys.argv, "use --mock with TAKT and OpenAPI validator installed")
    def test_real_takt_with_mock_provider(self):
        # Replace the provider only in the disposable fixture, never in the real launcher.
        script = self.root / "scripts/run-backend-task.py"
        script.write_text(script.read_text(encoding="utf-8").replace('"--provider", "codex"', '"--provider", "mock"'),
                          encoding="utf-8")
        scenario = self.root / ".takt/scenario.json"
        def reply(step, content):
            return {"content": content, "structured_output": {"step": step, "reason": "offline"}}
        def approval(evidence):
            return json.dumps(dict(decision="APPROVED", summary="OK", findings=[], evidence=evidence))
        env = dict(os.environ, TAKT_MOCK_SCENARIO=str(scenario))
        tasks = self.spec / "tasks.md"
        config = self.spec / "takt.json"
        data = json.loads(config.read_text())
        data["tasks"]["T003"] = data["tasks"]["T002"]
        data["tasks"]["T003"].update(depends_on=["T002"], criteria=["T001", "T002"])
        data["tasks"]["T002"] = dict(mode="acceptance", developer=[], tester=[], checks=["openapi"],
                                      criteria=["OpenAPI"])
        save_json(config, data)
        tasks.write_text("- [ ] **T001. Validate.**\n- [ ] **T002. Accept.**\n- [ ] **T003. Audit.**\n")
        for responses in ([reply(1, "ready"), reply(1, "tests"), reply(2, '{"decision":"FIX_TEST"}'),
                           reply(1, "fixed"), reply(3, approval({"OpenAPI": "openapi"}))],
                          [reply(3, approval({"OpenAPI": "openapi"}))],
                          [reply(1, "audit"), reply(1, approval({"T001": "verification.md", "T002": "verified"}))]):
            save_json(scenario, [item for response in responses for item in (response, response)])
            completed = tasks.read_text().count("[x]")
            command = (["scripts/run-backend-task.py", f"T00{completed+1}", "--implement"] if completed < 2
                       else ["scripts/run-specification.py", "999"])
            subprocess.run([sys.executable, "-B", *command], cwd=self.root, check=True, env=env)
            self.assertEqual(tasks.read_text().count("[x]"), completed + 1)
        self.assertEqual(len(list(self.root.glob(".takt/runs/job-*/build-*/result.json"))), 3)
        self.assertIn("takt-contracts:", (self.spec / "verification.md").read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main(argv=[arg for arg in sys.argv if arg != "--mock"])
