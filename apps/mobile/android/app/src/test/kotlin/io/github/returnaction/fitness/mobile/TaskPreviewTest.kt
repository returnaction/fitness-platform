package io.github.returnaction.fitness.mobile

import org.junit.Assert.assertEquals
import org.junit.Test

class TaskPreviewTest {
    @Test
    fun portraitFitsBothTallAndShortViewsWithoutCropping() {
        assertEquals(0.5f, previewScale(360f, 800f, 720, 1280, 0), 0.0001f)
        assertEquals(0.25f, previewScale(360f, 320f, 720, 1280, 0), 0.0001f)
    }

    @Test
    fun landscapeFitsTheWholeFrameEvenInAShortWindow() {
        assertEquals(108f / 720, previewScale(640f, 108f, 720, 1280, 90), 0.0001f)
        assertEquals(0.5f, previewScale(640f, 400f, 720, 1280, 270), 0.0001f)
    }
}
