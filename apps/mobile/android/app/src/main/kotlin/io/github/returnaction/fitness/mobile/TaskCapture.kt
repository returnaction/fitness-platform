package io.github.returnaction.fitness.mobile

import android.graphics.ImageFormat
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CaptureRequest
import android.media.AudioManager
import android.media.ImageReader
import android.os.Handler
import android.os.SystemClock
import android.util.Range
import android.util.Size
import android.view.Surface

/** Lives with one preview. The capture streams stay in memory and never enter the gallery. */
internal class TaskCapture(
    private val main: Handler,
    audio: AudioManager,
    private val deadlineMs: Long,
    private val taskDeadlineMs: Long,
    private val maxDurationSeconds: Int,
    private val initialPromptTimeoutSeconds: Int,
    private val onStarted: () -> Unit,
    private val onFailure: (String) -> Unit,
) {
    private val start = CaptureStart(deadlineMs)
    private val microphone = CaptureMicrophone(
        audio, main,
        onFirstAudio = {
            start.audioReceived()
            checkStart()
        },
        onFailure = { onFailure("MICROPHONE_INTERRUPTED") },
    )
    private val timeout = Runnable {
        val limits = deadlines
        if (limits == null) checkStart() else checkDeadline(limits, SystemClock.elapsedRealtime())
    }
    private var reader: ImageReader? = null
    private var session: CameraCaptureSession? = null
    private var deadlines: CaptureDeadlines? = null
    private var closed = false

    @Suppress("DEPRECATION")
    fun begin(camera: CameraDevice, preview: Surface, size: Size) {
        val remaining = deadlineMs - SystemClock.elapsedRealtime()
        if (remaining <= 0) return onFailure("CAMERA_START_FAILED")
        main.postDelayed(timeout, remaining)
        val frames = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2)
        reader = frames
        frames.setOnImageAvailableListener({ source ->
            if (closed) return@setOnImageAvailableListener
            try {
                val frame = source.acquireLatestImage() ?: return@setOnImageAvailableListener
                frame.close()
                if (deadlines == null) {
                    start.frameReceived()
                    checkStart()
                }
            } catch (_: IllegalStateException) {
                onFailure("CAMERA_INTERRUPTED")
            }
        }, main)
        val output = frames.surface
        camera.createCaptureSession(listOf(preview, output), object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(configured: CameraCaptureSession) {
                if (closed) return configured.close()
                session = configured
                if (SystemClock.elapsedRealtime() >= deadlineMs) return onFailure("CAMERA_START_FAILED")
                try {
                    val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                        addTarget(preview)
                        addTarget(output)
                        set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(30, 30))
                    }
                    configured.setRepeatingRequest(request.build(), null, main)
                    microphone.start()
                } catch (_: CameraAccessException) {
                    onFailure("CAMERA_START_FAILED")
                } catch (_: RuntimeException) {
                    onFailure("CAMERA_START_FAILED")
                }
            }

            override fun onConfigureFailed(configured: CameraCaptureSession) {
                configured.close()
                if (!closed) onFailure("CAMERA_START_FAILED")
            }

            override fun onClosed(session: CameraCaptureSession) {
                if (!closed) onFailure("CAMERA_INTERRUPTED")
            }
        }, main)
    }

    private fun checkStart() {
        if (closed || deadlines != null) return
        val now = SystemClock.elapsedRealtime()
        when (start.status(now)) {
            CaptureStart.Status.WAITING -> return
            CaptureStart.Status.EXPIRED -> onFailure("CAMERA_START_FAILED")
            CaptureStart.Status.READY -> {
                val limits = CaptureDeadlines(taskDeadlineMs, now, maxDurationSeconds, initialPromptTimeoutSeconds)
                deadlines = limits
                checkDeadline(limits, now)
                onStarted()
            }
        }
    }

    fun initialReceived(): String? {
        val limits = deadlines ?: return "CAMERA_START_FAILED"
        val now = SystemClock.elapsedRealtime()
        val failure = limits.initialReceived(now)
        checkDeadline(limits, now)
        return failure
    }

    private fun checkDeadline(limits: CaptureDeadlines, now: Long) {
        main.removeCallbacks(timeout)
        limits.expired(now)?.let { return onFailure(it) }
        main.postDelayed(timeout, limits.next - now)
    }

    fun close() {
        if (closed) return
        closed = true
        main.removeCallbacks(timeout)
        microphone.stop()
        session?.close()
        reader?.close()
    }
}
