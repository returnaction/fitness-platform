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
from types import SimpleNamespace
from unittest.mock import patch

sys.dont_write_bytecode = True
from takt_plan import task_packet, check_route, report_section
from takt_evidence import account, approved_review, validate_observation, receipts
from takt_scope import ROOT, branch, check_changes, snapshot, save_json

launcher = runpy.run_path(str(ROOT / "scripts/run-task.py"))
verify = runpy.run_path(str(ROOT / "scripts/takt-host-verify.py"))
coordinator = runpy.run_path(str(ROOT / "scripts/run-specification.py"))
SPEC = Path("specs/028-my-tasks")


class CoordinatorTest(unittest.TestCase):
    def test_028_preview_before_start(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp).resolve()
            shutil.copytree(ROOT / SPEC, root / SPEC)
            shutil.copyfile(ROOT / "pom.xml", root / "pom.xml")
            for module in ("services/challenge-service", "services/gateway-service"):
                (root / module).mkdir(parents=True)
                shutil.copyfile(ROOT / module / "pom.xml", root / module / "pom.xml")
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
        task = {"criteria": ["B10"], "mode": "implementation", "suites": {"B10": "maven"}}
        result = {"tests": {"maven": {"passed": ["Test#boundary"]}}}
        with tempfile.TemporaryDirectory() as temp, patch.dict(approved_review.__globals__, ROOT=Path(temp)):
            name = "services/example/src/test/java/Test.java"
            path = Path(temp) / name
            path.parent.mkdir(parents=True)
            path.write_text("void boundary() { assertEquals(2, day); }")
            proof = dict(test="Test#boundary", file=name, assertion="assertEquals(2, day)", expected="2", observed="2")
            valid = dict(decision="APPROVED", summary="OK", evidence={"B10": proof}, findings=[])
            for change in ({"decision": "FIX_CODE"}, {"evidence": {}}, {"evidence": {"B10": "Test#boundary"}},
                           {"evidence": {"B10": dict(proof, assertion="assertEquals(1, day)")}},
                           {"evidence": {"B10": dict(proof, test="Test#skipped")}}, {"findings": [{"priority": "P1"}]}):
                with self.assertRaises(ValueError):
                    approved_review(task, [{"content": json.dumps({**valid, **change})}], result)
            approved_review(task, [{"content": json.dumps(valid)}], result)
            task["criteria"].append("B11")
            task["suites"]["B11"] = "maven"
            valid["evidence"]["B11"] = proof.copy()
            with self.assertRaisesRegex(ValueError, "separate behavior"):
                approved_review(task, [{"content": json.dumps(valid)}], result)

    def test_repeated_finding_stops_only_on_third_occurrence(self):
        state = dict(status="RUNNING", returns=0, counts={}, open={})
        for key in ["R001", "R002", "R001"]:
            account(state, {"findings": [{"id": key, "priority": "P1"}]})
        self.assertTrue(state["open"]["R001"]["needs_root_cause"])
        self.assertEqual(state["status"], "RUNNING")
        account(state, {"findings": [{"id": "R001", "priority": "P1"}]})
        self.assertEqual(state["status"], "WAITING_FOR_USER")

    def test_receipt_requires_verified_current_sources(self):
        summary = dict(task="T001", review={"summary":"OK", "evidence":{}}, takt="0.78", run_id="a",
                       base="1", seconds=1, returns=0, commands=[], counts={}, version="abc")
        record = report_section(summary, "implementation")
        self.assertEqual(receipts(record, ["T001"], "abc")["T001"]["run"], "a")
        for text, version in (("T001", "abc"), (record, "stale"), (record.replace("OK","edited"), "abc")):
            with self.assertRaises(ValueError):
                receipts(text, ["T001"], version)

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

    def test_phone_requires_real_status_build_and_both_zones(self):
        profile = json.loads((ROOT / SPEC / "takt.json").read_text(encoding="utf-8"))["observations"]["F13"]
        observed = {**profile["expected"], **dict.fromkeys(profile["fields"], "check")}
        data = dict(criterion="F13", status="PASSED", build="b", source="phone", observedAt="2026-12-12T19:00:00Z", observed=observed)
        for override in (dict(status="F13 not executed"), dict(build="old"), dict(observed=dict(observed, UTC="19:05"))):
            with self.assertRaises(ValueError):
                validate_observation({**data, **override}, "F13", profile, "b")
        validate_observation(data, "F13", profile, "b")

    def test_mutation_must_fail_the_selected_test_without_changing_original(self):
        mutate = verify["mutation_checks"]
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            name = "services/example/src/main/java/Example.java"
            path = root / name
            path.parent.mkdir(parents=True)
            path.write_text("before")
            task = dict(scope={"developer":["services/example/src/main/java/"]},
                        mutations=[dict(criterion="B10", file=name, before="before", after="after")])
            method = "Test#b10Boundary"

            def build(args, cwd, **kwargs):
                self.assertEqual((cwd / name).read_text(), "after")
                self.assertEqual(path.read_text(), "before")
                report = cwd / "services/example/target/surefire-reports/TEST-example.xml"
                report.parent.mkdir(parents=True)
                report.write_text(f'<testsuite><testcase classname="Test" name="b10Boundary">{result}</testcase></testsuite>')
                return SimpleNamespace(returncode=1)

            with patch.dict(mutate.__globals__, files=lambda: [(name, path)]), patch.object(subprocess, "run", build):
                for result in ("<error/>", ""):
                    with self.assertRaisesRegex(ValueError, "no verified assertion"):
                        mutate(task, root, {}, [method])
                result = "<failure/>"
                self.assertEqual(mutate(task, root, {}, [method]), {"B10":[method]})
                self.assertEqual(path.read_text(), "before")

    def test_doctor_blocks_without_docker_only_for_backend(self):
        from takt_workspace import doctor
        def probe(args, **kwargs):
            if args[0] == "docker":
                raise FileNotFoundError("docker")
            return SimpleNamespace(returncode=0, stdout="true 0.78.0 25.0.5")
        with patch.object(shutil, "which", lambda x: x), patch.object(subprocess, "run", probe):
            doctor({"openapi"}, mock=True)
            with self.assertRaisesRegex(ValueError, "docker"):
                doctor({"maven"}, mock=True)

    def test_usage_is_unknown_if_a_phase_has_no_counts(self):
        with tempfile.TemporaryDirectory() as temp:
            log = Path(temp) / "run.jsonl"
            usage = Path(temp) / "run-usage-events.phase.jsonl"
            usage.write_text('{"usage":{"total_tokens":12}}\n{"usage":{"total_tokens":5}}')
            self.assertEqual(launcher["token_usage"](log), 17)
            usage.write_text('{"usage":{"total_tokens":12}}\n{"usage_missing":true}')
            self.assertIsNone(launcher["token_usage"](log))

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
        task_packet(self.root, "T002", preview=True)
        with (self.root / contract["owner"]).open("a") as out:
            out.write("\n# unreviewed\n")
        with self.assertRaisesRegex(ValueError, "OpenAPI changed"):
            task_packet(self.root, "T002")

    def test_multi_instance_needs_distinct_processes(self):
        profile = json.loads((ROOT / SPEC / "takt.json").read_text(encoding="utf-8"))["observations"]["B20"]
        observed = dict(profile["expected"], instanceA="one", instanceB="one", command="check")
        data = dict(criterion="B20", status="PASSED", build="b", source="local", observedAt="2026-12-12T19:00:00Z", observed=observed)
        with self.assertRaises(ValueError):
            validate_observation(data, "B20", profile, "b")
        observed["instanceB"] = "two"
        validate_observation(data, "B20", profile, "b")

    @unittest.skipUnless("--mock" in sys.argv, "use --mock with TAKT and OpenAPI validator installed")
    def test_real_takt_with_mock_provider(self):
        # Replace the provider only in the disposable fixture, never in the real launcher.
        script = self.root / "scripts/run-task.py"
        script.write_text(script.read_text(encoding="utf-8").replace('"--provider", "codex"', '"--provider", "mock"'),
                          encoding="utf-8")
        self.assertIn('"--provider", "mock"', script.read_text(encoding="utf-8"))
        self.assertNotIn('"--provider", "codex"', script.read_text(encoding="utf-8"))
        # Each retry starts a new TAKT process. Select its next offline scenario only inside this fixture.
        script.write_text(script.read_text(encoding="utf-8").replace(
            "    result = subprocess.run([*args,", '    if attempt > 1: os.environ["TAKT_MOCK_SCENARIO"] += ".retry"\n    result = subprocess.run([*args,'), encoding="utf-8")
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
        data["tasks"]["T002"] = dict(mode="acceptance", developer=[], tester=[], checks=["openapi","device"],
                                      criteria=["OpenAPI", "phone"])
        data["observations"] = {"phone": dict(kind="device", inputs=["contracts/"], expected={"day":2})}
        save_json(config, data)
        tasks.write_text("- [ ] **T001. Validate.**\n- [ ] **T002. Accept.**\n- [ ] **T003. Audit.**\n")
        workspace = self.root / "scripts/takt_workspace.py"
        workspace.write_text(workspace.read_text(encoding="utf-8").replace("if not mock:", "if False:"), encoding="utf-8")
        for args in (["add","."],["-c","user.name=fixture","-c","user.email=fixture@example.invalid","commit","-qm","mock"]):
            subprocess.run(["git",*args], cwd=self.root, check=True)
        head = subprocess.check_output(["git","rev-parse","HEAD"], cwd=self.root).decode().strip()
        clone = self.root.with_name(self.root.name + "-takt-" + head[:12])
        self.addCleanup(shutil.rmtree, clone, True)

        def run(args, responses, success=True):
            save_json(scenario, [item for response in responses for item in (response, response)])
            result = subprocess.run([sys.executable, "-B", *args], cwd=self.root, env=env)
            self.assertEqual(result.returncode == 0, success)

        defect = dict(id="R001", priority="P2", owner="tester", location="file:1", criterion="OpenAPI",
                      trigger="read", observed="missing", expected="present", impact="gap", fix="review")
        retry = [reply(1,"checked"),reply(1,approval({"OpenAPI":"openapi"})),reply(1,approval({}))]
        save_json(Path(str(scenario) + ".retry"), [item for item in retry for _ in range(2)])
        run(["scripts/run-backend-task.py","T001","--implement"],
            [reply(1,"ready"),reply(1,"simplified"),reply(1,"tests"),
             reply(2,json.dumps(dict(decision="FIX_TEST", summary="missing", findings=[defect], evidence={})))])
        other = clone / tasks.relative_to(self.root)
        self.assertEqual(other.read_text().count("[x]"), 1)
        self.assertNotIn("[x]", tasks.read_text())
        single = ["scripts/run-task.py","T002","--implement"]
        run(single, [reply(1,"unused")], False)
        proof = clone / ".takt/runs/evidence/999-offline/phone.json"
        pending = json.loads(proof.read_text())
        save_json(proof, dict(pending, status="PASSED", source="phone", observedAt="2026-12-12T19:00:00Z", observed={"day":2}))
        run([*single,"--resume"], [reply(1,approval({"OpenAPI":"openapi","phone":"phone"})),reply(1,approval({}))])
        evidence = {}
        for path in clone.glob(".takt/runs/job-*/summary.json"):
            summary = json.loads(path.read_text(encoding="utf-8"))
            if summary["task"] == "T001":
                self.assertEqual(summary["returns"], 1)
            evidence[summary["task"]] = summary["run_id"]
        run(["scripts/run-specification.py", "999"],[reply(1,"audit"),reply(1,approval(evidence))])
        self.assertEqual(other.read_text().count("[x]"), 3)
        self.assertEqual(len(list(clone.glob(".takt/runs/job-*/build-*/result.json"))), 4)
        self.assertIn("takt-contracts:", other.with_name("verification.md").read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main(argv=[arg for arg in sys.argv if arg != "--mock"])
