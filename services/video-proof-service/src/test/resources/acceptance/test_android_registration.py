"""Run from the repository root with unittest discover. No services or device needed."""

import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import Mock, patch

import android_registration as stand


class CleanupTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.work = Path(directory.name) / "t0086"
        (self.work / "pg").mkdir(parents=True)
        (self.work / "pg/postmaster.pid").touch()
        self.first, self.last = Mock(), Mock()
        self.first.poll.return_value = self.last.poll.return_value = None
        self.logs = [Mock(), Mock()]
        self.pg = Mock()
        self.enterContext(patch.multiple(stand, work=self.work, run=self.pg))
        self.enterContext(patch.dict(stand.fixture, PROCESSES=list(zip([self.first, self.last], self.logs))))

    def test_timeout_kills_only_stuck_child_and_removes_private_files(self):
        self.last.wait.side_effect = [subprocess.TimeoutExpired("java", 20), 0]
        stand.cleanup()
        self.last.kill.assert_called_once()
        self.assertEqual(self.last.wait.call_count, 2)
        self.first.kill.assert_not_called()
        self.first.terminate.assert_called_once()
        self.pg.assert_called_once_with("pg_ctl", "-D", self.work / "pg", "-m", "fast", "-w", "stop")
        self.assertFalse(self.work.exists())

    def test_child_error_does_not_skip_other_services_logs_or_postgres(self):
        self.last.terminate.side_effect = PermissionError()
        with self.assertRaises(PermissionError):
            stand.cleanup()
        self.first.terminate.assert_called_once()
        for log in self.logs:
            log.close.assert_called_once()
        self.pg.assert_called_once()

    def test_failed_postgres_stop_preserves_cluster(self):
        self.pg.side_effect = subprocess.CalledProcessError(1, "pg_ctl")
        with self.assertRaises(subprocess.CalledProcessError):
            stand.cleanup()
        self.assertTrue((self.work / "pg/postmaster.pid").exists())
