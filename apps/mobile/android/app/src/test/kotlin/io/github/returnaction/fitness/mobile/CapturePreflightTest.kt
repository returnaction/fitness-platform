package io.github.returnaction.fitness.mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CapturePreflightTest {
    private val standard = CaptureProfile(600)
    private var free = 250_000_000L
    private val preflight = CapturePreflight(minBatteryPercent = 10) { free }

    @Test
    fun acceptsThresholdOrExternalPower() {
        assertEquals(PreviewFailure.LOW_BATTERY, preflight.check(standard, true, 9, false, false))
        assertNull(preflight.check(standard, true, 10, false, false))
        assertNull(preflight.check(standard, true, 9, true, false))
        val stricter = CapturePreflight(minBatteryPercent = 20) { free }
        assertEquals(PreviewFailure.LOW_BATTERY, stricter.check(standard, true, 10, false, false))
        assertNull(stricter.check(standard, true, 20, false, false))
    }

    @Test
    fun requiresMicrophoneAndSafeTemperatureEvenOnPower() {
        assertEquals(PreviewFailure.MICROPHONE_UNAVAILABLE, preflight.check(standard, false, 90, true, false))
        assertEquals(PreviewFailure.DEVICE_OVERHEATED, preflight.check(standard, true, 90, true, true))
    }

    @Test
    fun secondRecordingUsesRemainingSpaceWithoutSubtractingPendingUploadAgain() {
        assertEquals(250_000_000L, standard.requiredBytes())
        assertNull(preflight.check(standard, true, 50, false, false))
        free = 249_999_999L
        assertEquals(PreviewFailure.INSUFFICIENT_STORAGE, preflight.check(standard, true, 50, false, false))
    }

    @Test
    fun changedCaptureSettingsCanBlockPreviouslyEligibleStart() {
        assertNull(preflight.check(standard, true, 50, false, false))
        for (profile in listOf(
            standard.copy(maxDurationSeconds = 601),
            standard.copy(videoBitrate = 3_000_000),
            standard.copy(audioBitrate = 128_000),
        )) {
            assertEquals(PreviewFailure.INSUFFICIENT_STORAGE, preflight.check(profile, true, 50, false, false))
        }
    }

    @Test
    fun roundsUpFractionalBytesAndDoesNotOverflowAtInt32Limits() {
        assertEquals(92_800_001L, CaptureProfile(1, 1, 1).requiredBytes())
        val largest = CaptureProfile(Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE)
        assertEquals(PreviewFailure.INSUFFICIENT_STORAGE, preflight.check(largest, true, 50, false, false))
    }
}
