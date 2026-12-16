"""One continuous, visible arm per movement. No pose history is retained."""

import json
import math
from dataclasses import dataclass
from pathlib import Path


@dataclass(frozen=True)
class Settings:
    version: str
    top: int
    bottoms: list[int]

    def __post_init__(self):
        if (not self.version.strip() or len(self.bottoms) != 3 or len(set(self.bottoms)) != 3
                or not all(0 < angle < self.top <= 180 for angle in self.bottoms)):
            raise ValueError("Invalid counter settings")

    @classmethod
    def load(cls):
        return cls(**json.loads(Path(__file__).with_name("counter.json").read_text()))


def arm(points, width, height):
    shoulder, elbow, wrist = points
    quality = min(min(p.visibility, p.presence) for p in points)
    if quality < 0.6 or not all(0 <= p.x <= 1 and 0 <= p.y <= 1 for p in points):
        return None

    # Normalized coordinates have different scales on the two axes.
    ax, ay = (shoulder.x - elbow.x) * width, (shoulder.y - elbow.y) * height
    bx, by = (wrist.x - elbow.x) * width, (wrist.y - elbow.y) * height
    if min(math.hypot(ax, ay), math.hypot(bx, by)) < 0.04 * min(width, height):
        return None
    angle = math.degrees(math.atan2(abs(ax * by - ay * bx), ax * bx + ay * by))
    return quality, angle


class Counter:
    def __init__(self, settings):
        self.settings = settings
        self.counts = [0, 0, 0]
        self.observed_return = False
        self.frames = self.visible = self.longest = 0
        self.reset_motion()

    def reset_motion(self):
        self.side = None
        self.streak = 0
        self.minimum = None
        self.previous = None

    def observe(self, landmarks, width, height):
        self.frames += 1
        if not landmarks:
            self.reset_motion()
            return
        arms = [arm([landmarks[i], landmarks[i + 2], landmarks[i + 4]], width, height)
                for i in (11, 12)]
        if self.side is not None and arms[self.side] is None:
            self.reset_motion()
        if self.side is None:
            if not any(arms):
                return
            self.side = max(range(2), key=lambda i: arms[i][0] if arms[i] else 0)
        self.visible += 1
        self.streak += 1
        self.longest = max(self.longest, self.streak)
        self.observe_angle(arms[self.side][1])

    def observe_angle(self, angle):
        # A top closes the previous excursion and starts the next one.
        if angle >= self.settings.top:
            if self.minimum is not None and self.minimum < self.settings.top:
                self.observed_return = True
                for index, threshold in enumerate(self.settings.bottoms):
                    if self.minimum <= threshold:
                        self.counts[index] += 1
            self.minimum = angle
            self.previous = None
        elif self.minimum is not None:
            # Both adjacent frames must reach a threshold; ignore a one-frame dip.
            if self.previous is not None:
                self.minimum = min(self.minimum, max(self.previous, angle))
            self.previous = angle

    def result(self):
        if not self.observed_return or self.longest < 10 or self.visible * 2 < self.frames:
            return {"status": "NO_ESTIMATE", "version": self.settings.version}
        # A shallow adjustment does not prove zero if descents could be hidden.
        if not any(self.counts) and self.visible < self.frames:
            return {"status": "NO_ESTIMATE", "version": self.settings.version}
        return {"status": "OK", "version": self.settings.version, "counts": self.counts}
