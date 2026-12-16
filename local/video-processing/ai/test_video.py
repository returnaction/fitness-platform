"""Container tests with tiny in-memory MP4s. No personal recordings."""

import io
import json
import unittest
from itertools import islice
from types import SimpleNamespace
from unittest.mock import patch

import av
import mediapipe as mp
import numpy as np

import analyze
from test_counter import pose


def video(rotation=0, count=12):
    data = io.BytesIO()
    pixels = np.zeros((64, 128, 3), dtype=np.uint8)
    pixels[:, :64] = 255
    with av.open(data, mode="w", format="mp4") as output:
        stream = output.add_stream("libx264", rate=25)
        stream.cctx.width, stream.cctx.height = 128, 64
        stream.set_display_rotation(rotation)
        for index in range(count):
            frame = av.VideoFrame.from_ndarray(pixels, format="rgb24")
            frame.pts = index
            output.mux(stream.encode(frame))
        output.mux(stream.encode())
    data.seek(0)
    return data


class VideoTest(unittest.TestCase):
    def test_real_model_without_a_person(self):
        self.assertEqual(analyze.analyze(video(90)), {"status": "NO_ESTIMATE", "version": "experiment-2"})

    def test_rotation_direction_and_presentation_timestamps(self):
        for rotation in (0, 90, -90, 180):
            decoded = list(analyze.frames(video(rotation)))
            self.assertEqual([pts for _, pts in decoded], list(range(0, 480, 40)))
            pixels = decoded[0][0]
            self.assertEqual(pixels.shape[:2], (128, 64) if abs(rotation) == 90 else (64, 128))
            self.assertEqual(pixels[0, 0, 0] > 128, rotation in (0, -90))

    def test_one_model_call_per_frame_with_simulated_landmarks(self):
        with patch.object(mp.tasks.vision.PoseLandmarker, "create_from_options") as create:
            detect = create.return_value.__enter__.return_value.detect_for_video
            detect.side_effect = [SimpleNamespace(pose_landmarks=[pose(angle)])
                                  for angle in [170, 80, 80, 170] * 3]
            result = analyze.analyze(video())
        self.assertEqual(detect.call_count, 12)
        self.assertEqual(result["counts"], [3, 3, 3])

    def test_incomplete_decode_never_reports_partial_count(self):
        with av.open(video(count=15)) as source, patch("av.open") as opened, \
                patch.object(mp.tasks.vision.PoseLandmarker, "create_from_options") as create, \
                patch("sys.stdout", new_callable=io.StringIO) as output:
            truncated = opened.return_value.__enter__.return_value
            truncated.streams = source.streams
            truncated.decode.return_value = islice(source.decode(video=0), 12)
            detect = create.return_value.__enter__.return_value.detect_for_video
            detect.side_effect = [SimpleNamespace(pose_landmarks=[pose(angle)])
                                  for angle in [170, 80, 80, 170] * 3]
            self.assertEqual(analyze.main(), 1)
            self.assertEqual(detect.call_count, 12)
            self.assertEqual(json.loads(output.getvalue()), {"status": "ERROR"})

    def test_corrupt_file_fails_to_open(self):
        with self.assertRaises(av.FFmpegError):
            list(analyze.frames(io.BytesIO(b"invalid")))
