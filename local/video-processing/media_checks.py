"""Runs via verify.py inside the isolated worker with an empty workspace."""

import errno
import json
import os
import sys
import time
import unittest
from unittest.mock import patch

sys.path.insert(0, "/opt")
import media
import worker


class MediaTest(unittest.TestCase):
    def test_timeout_reaps_stalled_process(self):
        with self.assertRaises(TimeoutError):
            media.run(["sleep", "60"], time.time() + 1)
        with self.assertRaises(ChildProcessError):
            os.waitpid(-1, os.WNOHANG)

    def test_duration_follows_video_regardless_of_audio_offset(self):
        for start, end in ((0, 600.201), (0, 590), (0, 610), (2, 602)):
            report = dict(streams=[dict(index=0, codec_name="h264"), dict(index=1, codec_name="aac")],
                          packets=[])
            tracks = [(0, 600, []), (start, end, [])]
            with self.subTest(audio=(start, end)), patch.object(media, "track", side_effect=tracks), \
                    patch.object(media, "run", side_effect=[json.dumps(report), b"hash"]) as run:
                _, _, duration = media.inspect(media.SOURCE, time.time() + 10)
                self.assertEqual(duration, 600000)
                command = run.call_args.args[0]
                self.assertLess(command.index("0:v:0"), command.index("hash"))
                self.assertGreater(command.index("0:a:0"), command.index("hash"))

    def test_changed_decoded_video_still_rejects_output(self):
        source = ({}, b"video-A", 1000)
        changed = ({}, b"video-B", 1000)
        with patch.object(media, "inspect", side_effect=[source, changed]), patch.object(media, "run"):
            self.assertEqual(media.assemble(time.time() + 10), {"errorCode": "WORKER_UNAVAILABLE"})

    def test_gap_hidden_by_sample_duration(self):
        for codec in ("h264", "aac"):
            stream = dict(index=0, codec_name=codec, sample_rate=48000)
            packets = [dict(stream_index=0, pts_time=t, duration_time=d, data_hash="hash")
                       for t, d in ((0, .033), (.033, 1), (1.033, .033))]
            with self.assertRaises(ValueError):
                media.track(stream, packets)

    def test_bad_output_does_not_invalidate_source(self):
        for path in (media.PART, media.PLAYBACK):
            with self.subTest(path=path):
                if path == media.PLAYBACK:
                    path.write_bytes(b"damaged")
                try:
                    with patch.object(media, "inspect", side_effect=[({}, b"hash", 1000), ValueError()]), \
                            patch.object(media, "run") as remux:
                        self.assertEqual(worker.outcome(time.time() + 10), {"errorCode": "WORKER_UNAVAILABLE"})
                        if path == media.PART:
                            remux.assert_called_once()
                        else:
                            remux.assert_not_called()
                finally:
                    path.unlink(missing_ok=True)

    def test_restart_after_failed_result_publication(self):
        owner = {"jobId": "test", "attemptCount": 1}
        for path in (media.PART, media.PLAYBACK):
            path.write_bytes(b"partial")
            with patch.object(worker.json, "dump", side_effect=OSError(errno.ENOSPC, "full")), \
                    patch.object(worker.time, "sleep", side_effect=InterruptedError):
                with self.assertRaises(InterruptedError):
                    worker.publish(owner, {"durationMs": 1000}, time.time() + 10, lambda _: None)
            self.assertFalse(path.exists())
            with patch.object(worker, "assemble", side_effect=AssertionError):
                result = worker.outcome(time.time() - 1)
                worker.publish(owner, result, time.time() - 1, lambda _: None)
            self.assertEqual(json.loads(worker.RESULT.read_text()), owner | {"errorCode": "NO_SPACE"})
            worker.NO_SPACE.unlink()
            worker.RESULT.unlink()


if __name__ == "__main__":
    unittest.main()
