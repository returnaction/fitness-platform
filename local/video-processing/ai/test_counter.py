import math
import unittest
from types import SimpleNamespace

from counter import Counter, Settings, arm


def point(x, y, confidence=1.0):
    return SimpleNamespace(x=x, y=y, presence=confidence, visibility=confidence)


def pose(left, right=None):
    points = [point(0, 0, 0)] * 33
    for index, angle in enumerate((left, right), start=11):
        if angle is not None:
            radians = math.radians(angle)
            points[index] = point(.6, .5)
            points[index + 2] = point(.5, .5)
            points[index + 4] = point(.5 + .1 * math.cos(radians), .5 + .2 * math.sin(radians))
    return points


class CounterTest(unittest.TestCase):
    def setUp(self):
        self.counter = Counter(Settings("test", 155, [100, 90, 110]))

    def feed(self, *angles):
        for angle in angles:
            self.counter.observe(pose(angle) if angle else None, 800, 400)

    def test_ten_full_cycles_with_pauses(self):
        for _ in range(10):
            self.feed(170, 170, 130, 80, 80, 80, 120, 170)
        self.assertEqual(self.counter.result(), {"status": "OK", "version": "test", "counts": [10] * 3})

    def test_starts_low_shallow_excursion_and_unfinished_last_rep(self):
        self.feed(75, 120, 170, 170, 135, 120, 170, 130, 80, 120)
        self.assertEqual(self.counter.result()["counts"], [0] * 3)

    def test_one_minimum_per_cycle_in_configured_order(self):
        self.feed(170, 105, 150, 95, 96, 140, 170, 160, 105, 106, 130, 170)
        self.assertEqual(self.counter.result()["counts"], [1, 0, 2])

    def test_inclusive_thresholds(self):
        for angle in [155, 100, 100, 155, 90, 90, 155, 110, 110, 155]:
            self.counter.observe_angle(angle)
        self.assertEqual(self.counter.counts, [2, 1, 3])

    def test_lost_pose_resets_only_unfinished_cycle(self):
        self.feed(*([170] * 10), 80, 80, 170, 80, 80, None, 170)
        self.assertEqual(self.counter.result()["counts"], [1] * 3)

    def test_side_switch_cannot_complete_another_arms_cycle(self):
        self.feed(170, 80, 80)
        for angle in [170] * 10 + [80, 80, 170]:
            self.counter.observe(pose(None, angle), 800, 400)
        self.assertEqual(self.counter.result()["counts"], [1] * 3)

    def test_missing_and_fragmented_pose_are_not_zero(self):
        self.feed(*([None] * 30))
        self.assertEqual(self.counter.result(), {"status": "NO_ESTIMATE", "version": "test"})
        self.feed(*([170, 80, 80, 170, None] * 20))
        self.assertEqual(self.counter.result(), {"status": "NO_ESTIMATE", "version": "test"})

    def test_brief_glimpse_is_not_enough(self):
        self.feed(*([170] * 7 + [80, 80, 170] + [None] * 11))
        self.assertEqual(self.counter.result(), {"status": "NO_ESTIMATE", "version": "test"})

    def test_all_descents_hidden_despite_long_visible_pauses(self):
        for sequence in ([170] * 20 + [None] * 10, [170] * 10 + [125, None, 125]):
            with self.subTest(sequence=sequence):
                self.counter = Counter(Settings("test", 155, [100, 90, 110]))
                self.feed(*(sequence * 10))
                self.assertEqual(self.counter.result(), {"status": "NO_ESTIMATE", "version": "test"})

    def test_one_frame_dip_during_pause_does_not_add_a_rep(self):
        self.feed(*([170] * 30), 89, *([170] * 30))
        self.feed(*([170, 130, 80, 82, 120, 170] * 5))
        self.assertEqual(self.counter.result()["counts"], [5, 5, 5])

    def test_each_threshold_needs_two_adjacent_frames(self):
        self.feed(170, 95, 105, 95, 105, 170, 170, 170, 170, 170)
        self.assertEqual(self.counter.result()["counts"], [0, 0, 1])

    def test_small_adjustment_does_not_hide_loss_of_all_descents(self):
        self.feed(*([165] * 20), *([154] * 5), *([165] * 10))
        self.feed(*(([165] * 20 + [None] * 10) * 10))
        self.assertEqual(self.counter.result(), {"status": "NO_ESTIMATE", "version": "test"})

    def test_partial_movements_and_long_pause(self):
        self.feed(*([170, 120, 80, 80, 130, 170] * 5))
        self.feed(*([170, 120, 120, 170] * 3), *([170] * 60))
        self.assertEqual(self.counter.result()["counts"], [5, 5, 5])

    def test_projection_too_short_outside_or_obscured(self):
        for wrist in (point(.51, .5), point(.4, 1.1), point(.4, .5, .4)):
            self.assertIsNone(arm([point(.6, .5), point(.5, .5), wrist], 800, 400))

    def test_non_square_pixels_in_normalized_coordinates(self):
        self.assertAlmostEqual(arm([point(.6, .5), point(.5, .5), point(.4, .7)], 800, 400)[1], 135)

    def test_settings_version_and_order(self):
        self.assertEqual(Settings.load(), Settings("experiment-2", 155, [100, 90, 110]))
        for invalid in ([100, 90], [100, 100, 110], [100, 90, 155]):
            with self.assertRaises(ValueError):
                Settings("test", 155, invalid)
