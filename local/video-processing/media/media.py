"""Validate the two local tracks and remux without decoding in the Java process."""

import errno
import json
import os
import selectors
import subprocess
import time
from decimal import Decimal, ROUND_HALF_UP
from pathlib import Path

SOURCE = Path("in/source.mp4")
PART = Path("out/playback.part.mp4")
PLAYBACK = Path("out/playback.mp4")
TOLERANCE = 0.100
TRACK_END_TOLERANCE = 0.200
INPUT = ["-protocol_whitelist", "file", "-f", "mov", "-i"]
FFMPEG = ["ffmpeg", "-nostdin", "-v", "error", "-xerror", "-n", *INPUT, SOURCE,
          "-map", "0:v:0", "-map", "0:a:0"]
REMUX = [*FFMPEG, "-c", "copy", "-map_metadata", "-1", "-map_metadata:s", "-1",
         "-map_chapters", "-1", "-movflags", "+faststart", PART]


def remaining(deadline):
    seconds = deadline - time.time()
    if seconds <= 0:
        raise TimeoutError
    return seconds


def run(command, deadline):
    """Bound both pipes, and always reap the child before publishing any result."""
    remaining(deadline)
    with subprocess.Popen(command, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                          stderr=subprocess.PIPE) as child, selectors.DefaultSelector() as streams:
        output = bytearray()
        errors = bytearray()
        streams.register(child.stdout, selectors.EVENT_READ, (output, 32 * 1024 * 1024))
        streams.register(child.stderr, selectors.EVENT_READ, (errors, 16384))
        try:
            while streams.get_map():
                for key, _ in streams.select(min(1, remaining(deadline))):
                    block = os.read(key.fd, 65536)
                    if not block:
                        streams.unregister(key.fileobj)
                        continue
                    target, limit = key.data
                    target.extend(block)
                    if b"No space left on device" in errors:
                        raise OSError(errno.ENOSPC, "disk full")
                    if len(target) > limit:
                        raise ValueError
            code = child.wait(timeout=remaining(deadline))
            if code < 0:
                raise InterruptedError
            if code or errors:
                raise ValueError
            return output
        finally:
            if child.poll() is None:
                child.kill()
                child.wait()


def track(stream, packets):
    """Compare presentation order (including B frames) and encoded sample contents."""
    samples = sorted((float(p["pts_time"]), float(p["duration_time"]), p["data_hash"])
                     for p in packets if p["stream_index"] == stream["index"])
    # FragmentMuxer derives duration from the next PTS. A missing interval
    # can therefore appear as a single long sample with no explicit gap.
    period = 1 / 30 if stream["codec_name"] == "h264" else 1024 / int(stream["sample_rate"])
    if not samples or any(not 0 < duration <= period + TOLERANCE for _, duration, _ in samples):
        raise ValueError
    for (pts, duration, _), (following, _, _) in zip(samples, samples[1:]):
        if not 0 < following - pts <= period + TOLERANCE or abs(following - pts - duration) > TOLERANCE:
            raise ValueError
    start = samples[0][0]
    end = samples[-1][0] + samples[-1][1]
    return start, end, samples


def check_layout(path, packets, tags):
    """Fast start and interleaving are properties of the stored bytes."""
    if tags.keys() - {"major_brand", "minor_version", "compatible_brands", "encoder"}:
        raise ValueError
    order = []
    with path.open("rb") as file:
        size = os.fstat(file.fileno()).st_size
        while file.tell() < size:
            offset = file.tell()
            length = int.from_bytes(file.read(4))
            kind = file.read(4)
            if length == 1:
                length = int.from_bytes(file.read(8))
            if length < file.tell() - offset or offset + length > size:
                raise ValueError
            if kind != b"free":
                order.append(kind)
            file.seek(offset + length)
    if order != [b"ftyp", b"moov", b"mdat"]:
        raise ValueError
    positions = sorted((int(p["pos"]), p["stream_index"]) for p in packets)
    if len(positions) > 4 and len({index for _, index in positions}) == 2:
        changes = sum(a[1] != b[1] for a, b in zip(positions, positions[1:]))
        if changes < 2:
            raise ValueError


def inspect(path, deadline):
    report = json.loads(run([
        "ffprobe", "-v", "error", *INPUT, path, "-show_entries",
        "stream=index,codec_name,width,height,sample_rate,channels,pix_fmt,extradata_hash:"
        "stream_side_data=rotation:stream_tags:format=duration:format_tags:"
        "packet=stream_index,pts_time,duration_time,pos,data_hash",
        "-show_data_hash", "sha256", "-of", "json"
    ], deadline))
    streams = report["streams"]
    packets = report["packets"]
    if len(streams) != 2 or {s["codec_name"] for s in streams} != {"h264", "aac"}:
        raise ValueError
    if path != SOURCE:
        check_layout(path, packets, report["format"].get("tags", {}))
    tracks = {}
    for stream in streams:
        tags = stream.pop("tags", {})
        if path != SOURCE and tags.keys() - {"language", "handler_name", "vendor_id", "encoder"}:
            raise ValueError
        start, end, samples = track(stream, packets)
        stream.pop("index")
        tracks[stream["codec_name"]] = (stream, start, end, samples)
    video, audio = tracks["h264"], tracks["aac"]
    duration = Decimal(report["format"]["duration"])
    if (not duration.is_finite() or duration <= 0
            or abs(video[1] - audio[1]) > TOLERANCE
            or round(abs(video[2] - audio[2]), 6) > TRACK_END_TOLERANCE
            or abs(float(duration) - max(video[2], audio[2])) > TOLERANCE):
        raise ValueError
    # Decode both complete tracks, with a fixed-size digest of the decoded frames.
    decoded = run(["ffmpeg", "-nostdin", "-v", "error", "-xerror", *INPUT, path,
                   "-map", "0:v:0", "-map", "0:a:0", "-fps_mode", "passthrough",
                   "-f", "hash", "-hash", "sha256", "-"], deadline)
    return tracks, decoded, int((duration * 1000).to_integral_value(rounding=ROUND_HALF_UP))


def assemble(deadline):
    remaining(deadline)
    if PART.exists():
        return {"errorCode": "WORKER_UNAVAILABLE"}
    source = inspect(SOURCE, deadline)
    try:
        return prepare_playback(source, deadline)
    except (ValueError, KeyError, TypeError, ArithmeticError):
        # The input passed validation. Let Java clean the failed output and schedule a new attempt.
        return {"errorCode": "WORKER_UNAVAILABLE"}


def prepare_playback(source, deadline):
    before, original, duration = source
    path = PLAYBACK
    if not PLAYBACK.exists():
        run(REMUX, deadline)
        path = PART
    after, decoded, measured = inspect(path, deadline)
    if decoded != original or abs(measured - duration) > 100:
        raise ValueError
    for codec, (params, start, end, samples) in before.items():
        new_params, new_start, new_end, new_samples = after[codec]
        if (params != new_params or abs(start - new_start) > TOLERANCE
                or abs(end - new_end) > TOLERANCE or len(samples) != len(new_samples)):
            raise ValueError
        for (pts, _, digest), (new_pts, _, new_digest) in zip(samples, new_samples):
            if digest != new_digest or abs(pts - new_pts) > TOLERANCE:
                raise ValueError
    remaining(deadline)
    if path == PART:
        PART.rename(PLAYBACK)
    return {"durationMs": measured}
