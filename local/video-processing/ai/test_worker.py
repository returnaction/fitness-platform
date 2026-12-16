"""Exercise the file handshake with a real, disposable subprocess."""

import json
import signal
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path
from unittest.mock import patch
from uuid import uuid4

import worker


class WorkerTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        root = Path(directory.name)
        self.enterContext(patch.object(worker, "ROOT", root))
        (root / "in").mkdir()
        self.out = root / "out"
        self.out.mkdir()
        self.request = root / "in/request.json"
        self.video = root / "in/input.mp4"
        self.video.write_bytes(b"synthetic")
        self.identifier = str(uuid4())
        self.request.write_text(json.dumps({"requestId": self.identifier, "startBeforeMs": int(time.time()*1000)+5000}))
        self.enterContext(patch.object(worker, "stopping", False))

    def run_child(self, script):
        with patch.object(worker, "COMMAND", [sys.executable, "-c", script]):
            worker.process(self.identifier)
        self.assertEqual(list(self.out.iterdir()), [self.out / "result.json"])
        self.assertEqual(self.video.read_bytes(), b"synthetic")
        return json.loads((self.out / "result.json").read_bytes())

    def test_only_counts_and_version_leave_the_worker(self):
        reply = self.run_child("""
import sys, json
assert sys.stdin.buffer.read() == b'synthetic'
print(json.dumps(dict(status='OK', counts=[0, 1, 2], version='v1', elapsedMs=1)))
""")
        self.assertEqual(reply, dict(requestId=self.identifier, status="OK", counts=[0, 1, 2], version="v1"))

    def test_completed_without_recognition_preserves_version(self):
        reply = self.run_child("import json; print(json.dumps(dict(status='NO_ESTIMATE', version='v1')))")
        self.assertEqual(reply, dict(requestId=self.identifier, status="NOT_RECOGNIZED", version="v1"))

    def test_decoder_failure_never_exports_partial_counts_or_errors(self):
        for script in ("raise SystemExit(1)", "print('not json')", "print('{}')"):
            with self.subTest(script=script):
                self.assertEqual(self.run_child(script), dict(requestId=self.identifier, status="ERROR"))

    def test_timeout_reaps_process_before_publishing(self):
        start, publish = subprocess.Popen, worker.publish
        children = []

        def capture(*args, **kwargs):
            children.append(start(*args, **kwargs))
            return children[-1]

        def check(name, data):
            if name == "result.json":
                self.assertNotIn(children[0].returncode, (None, 0))
            publish(name, data)

        with patch.object(worker, "TIMEOUT", 0.15), patch.object(subprocess, "Popen", side_effect=capture), \
                patch.object(worker, "publish", side_effect=check):
            reply = self.run_child("import time; time.sleep(30)")
        self.assertEqual(reply, dict(requestId=self.identifier, status="TIMEOUT"))

    def test_withdrawn_request_cancels_the_child_and_leaves_no_answer(self):
        start = subprocess.Popen
        children = []

        def withdraw(*args, **kwargs):
            children.append(start(*args, **kwargs))
            self.request.unlink()
            return children[-1]

        with patch.object(worker, "COMMAND", [sys.executable, "-c", "import time; time.sleep(30)"]), \
                patch.object(subprocess, "Popen", side_effect=withdraw):
            worker.process(self.identifier)
        self.assertIsNotNone(children[0].returncode)
        self.assertEqual(list(self.out.iterdir()), [])

    def test_stale_claim_cannot_read_the_next_video(self):
        with patch.object(worker, "count") as count:
            worker.process(str(uuid4()))
            count.assert_not_called()
        self.assertEqual(list(self.out.iterdir()), [])

    def test_expired_request_left_by_java_cannot_start(self):
        self.request.write_text(json.dumps({"requestId": self.identifier, "startBeforeMs": 1}))
        with patch.object(worker, "count") as count:
            worker.process(self.identifier)
            count.assert_not_called()
        self.assertEqual(list(self.out.iterdir()), [])

    def test_restart_after_old_result_still_processes_new_request(self):
        (self.out / "result.json").write_text(json.dumps({"requestId": str(uuid4())}))
        with patch.object(worker, "process") as process, patch.object(worker.time, "sleep", side_effect=StopIteration):
            with self.assertRaises(StopIteration):
                worker.serve()
            process.assert_called_once_with(self.identifier)

    def test_sigterm_reaps_decoder_before_releasing_marker(self):
        start = subprocess.Popen
        children = []

        def terminate(*args, **kwargs):
            children.append(start(*args, **kwargs))
            self.assertTrue((self.out / "running").exists())
            signal.raise_signal(signal.SIGTERM)
            return children[-1]

        self.addCleanup(signal.signal, signal.SIGTERM, signal.signal(signal.SIGTERM, worker.stop))
        with patch.object(worker, "COMMAND", [sys.executable, "-c", "import time; time.sleep(30)"]), \
                patch.object(subprocess, "Popen", side_effect=terminate):
            worker.serve()
        self.assertNotIn(children[0].returncode, (None, 0))
        self.assertEqual(list(self.out.iterdir()), [])

    def test_restart_releases_dead_worker_without_restarting_its_job(self):
        (self.out / "running").write_text(self.identifier)
        with patch.object(worker, "count") as count, patch.object(worker.time, "sleep", side_effect=StopIteration):
            with self.assertRaises(StopIteration):
                worker.serve()
            count.assert_not_called()
        self.assertEqual(list(self.out.iterdir()), [])
