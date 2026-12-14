package io.github.returnaction.fitness.mobile

import org.junit.Assert.assertEquals
import org.junit.Test

class CaptureStartTest {
    @Test
    fun acceptedStartCanRecoverAfterThirtyButNotAtThirtySevenSeconds() {
        val recovered = CaptureDeadlines(60_000, 27_000, 600, 10)
        assertEquals(37_000L, recovered.next)
        assertEquals(null, recovered.initialReceived(31_000))
        assertEquals(null, recovered.expired(37_000))
        assertEquals("TASK_DEADLINE_PASSED", recovered.expired(60_000))

        val late = CaptureDeadlines(60_000, 27_000, 600, 10)
        assertEquals(null, late.expired(36_999))
        assertEquals("INITIAL_PROMPT_TIMEOUT", late.initialReceived(37_000))
        assertEquals("INITIAL_PROMPT_TIMEOUT", late.expired(38_000))
    }

    @Test
    fun changedPromptTimeoutExpiresUnlessInitialAlreadyReceived() {
        val timeout = CaptureDeadlines(100_000, 27_000, 30, 2)
        assertEquals("INITIAL_PROMPT_TIMEOUT", timeout.expired(29_000))
        val running = CaptureDeadlines(100_000, 27_000, 30, 2)
        assertEquals(null, running.initialReceived(28_999))
        assertEquals(null, running.initialReceived(35_000))
        assertEquals(57_000L, running.next)
        assertEquals("CAPTURE_TIMEOUT", running.expired(57_000))
    }

    @Test
    fun cannotStartWithOnlyOneStreamInEitherOrder() {
        val frameFirst = CaptureStart(30_000)
        frameFirst.frameReceived()
        frameFirst.frameReceived()
        assertEquals(CaptureStart.Status.WAITING, frameFirst.status(27_000))
        frameFirst.audioReceived()
        assertEquals(CaptureStart.Status.READY, frameFirst.status(27_001))

        val audioFirst = CaptureStart(30_000)
        audioFirst.audioReceived()
        assertEquals(CaptureStart.Status.WAITING, audioFirst.status(27_000))
        audioFirst.frameReceived()
        assertEquals(CaptureStart.Status.READY, audioFirst.status(29_999))
    }

    @Test
    fun deadlineWinsEvenWhenBothStreamsHaveArrived() {
        val start = CaptureStart(30_000)
        start.frameReceived()
        assertEquals(CaptureStart.Status.WAITING, start.status(29_999))
        start.audioReceived()
        assertEquals(CaptureStart.Status.EXPIRED, start.status(30_000))
        assertEquals(CaptureStart.Status.EXPIRED, start.status(31_000))
    }
}
