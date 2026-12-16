"""Offline experiment on one approved MP4, with no intermediate media files."""

import json
import os
import sys
import time

from counter import Counter, Settings


def frames(source):
    import av
    import numpy as np

    with av.open(source, format="mov", options={"protocol_whitelist": "file"}) as video:
        stream = video.streams.video[0]
        stream.cctx.thread_count = 2
        stream.cctx.options = {"err_detect": "explode"}
        decoded = 0
        for frame in video.decode(stream):
            if frame.rotation % 90:
                raise ValueError("Unsupported rotation")
            rgb = frame.to_ndarray(format="rgb24")
            pixels = np.ascontiguousarray(np.rot90(rgb, frame.rotation // 90))
            yield pixels, round(frame.pts * frame.time_base * 1000)
            decoded += 1
        if not decoded or (stream.frames and stream.frames != decoded):
            raise ValueError("Incomplete video")


def analyze(source):
    import mediapipe as mp

    counter = Counter(Settings.load())
    vision = mp.tasks.vision
    options = vision.PoseLandmarkerOptions(
        base_options=mp.tasks.BaseOptions(model_asset_path="models/pose_landmarker_full.task"),
        running_mode=vision.RunningMode.VIDEO,
    )
    with vision.PoseLandmarker.create_from_options(options) as detector:
        for pixels, timestamp in frames(source):
            image = mp.Image(image_format=mp.ImageFormat.SRGB, data=pixels)
            poses = detector.detect_for_video(image, timestamp).pose_landmarks
            counter.observe(poses[0] if poses else None, image.width, image.height)
    return counter.result()


def main():
    started = time.monotonic()
    try:
        source = sys.stdin.buffer if sys.argv[1:] == ["--stdin"] else "/input.mp4"
        result = analyze(source)
    except Exception:
        # Never print decoder errors, file metadata or partial counts.
        print(json.dumps({"status": "ERROR"}))
        return 1
    result["elapsedMs"] = round((time.monotonic() - started) * 1000)
    print(json.dumps(result))
    return 0


if __name__ == "__main__":
    # Native decoders may write input metadata directly to descriptor 2.
    with open(os.devnull, "wb") as sink:
        os.dup2(sink.fileno(), 2)
    sys.exit(main())
