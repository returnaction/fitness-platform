package io.github.returnaction.fitness.mobile

import android.content.Context
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CaptureRequest
import android.media.AudioManager
import android.os.Handler
import android.os.SystemClock
import android.util.Range
import android.util.Size
import android.view.Surface
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

/** One camera session and one encoder worker per attempt. No network calls on either thread. */
internal class TaskCapture(
    private val main: Handler,
    audio: AudioManager,
    private val deadlineMs: Long,
    private val taskDeadlineMs: Long,
    private val profile: CaptureProfile,
    private val initialPromptTimeoutSeconds: Int,
    private val rotationDegrees: Int,
    private val onStarted: () -> Unit,
    private val onPartReady: (Int) -> Unit,
    private val onFailure: (String) -> Unit,
) {
    private val start = CaptureStart(deadlineMs)
    private val microphone = CaptureMicrophone(audio)
    private val cameraReady = CountDownLatch(1)
    val finished = CompletableFuture<String?>()
    private val timeout = Runnable {
        val limits = deadlines
        if (limits == null) checkStart() else checkDeadline(limits, SystemClock.elapsedRealtime())
    }
    private var session: CameraCaptureSession? = null
    private var deadlines: CaptureDeadlines? = null
    @Volatile private var closed = false
    @Volatile private var finalPrompt: UUID? = null

    fun begin(context: Context, args: Map<*, *>, camera: CameraDevice, preview: Surface, size: Size) {
        main.postDelayed(timeout, deadlineMs - SystemClock.elapsedRealtime())
        thread(name = "capture-encoder") {
            val failure = try {
                encode(context, args, size) { input ->
                    main.post { if (!closed) configure(camera, preview, input) }
                }
                null
            } catch (_: MicrophoneFailure) {
                "MICROPHONE_INTERRUPTED"
            } catch (_: IOException) {
                "INSUFFICIENT_STORAGE"
            } catch (_: Exception) {
                "CAMERA_INTERRUPTED"
            } finally {
                microphone.release()
            }
            main.post {
                finished.complete(failure)
                if (failure != null && !closed) {
                    if (deadlines == null && failure == "CAMERA_INTERRUPTED") onFailure("CAMERA_START_FAILED")
                    else onFailure(failure)
                }
            }
        }
    }

    private fun encode(context: Context, args: Map<*, *>, size: Size, connect: (Surface) -> Unit) {
        val settings = args["captureSettings"] as Map<*, *>
        val store = CapturePartStore(context, args)
        val muxer = FragmentMuxer(
            size.width, size.height, settings["fragmentDurationSeconds"] as Int,
            (settings["maxMediaPartSizeBytes"] as Number).toInt(),
            rotationDegrees,
        ) { number, duration, bytes ->
            store.append(number, duration, bytes)
            main.post { onPartReady(number) }
        }
        CaptureEncoder(
            profile, size, muxer,
            onFirstVideo = { received(start::frameReceived) },
            onFirstAudio = { received(start::audioReceived) },
        ).use { encoder ->
            connect(encoder.prepare())
            cameraReady.await()
            if (closed) return
            withMicrophone { microphone.start() }
            store.withEncoder {
                encoder.record(onStopped = {
                    finalPrompt?.let(store::intendFinish)
                }) { buffer -> withMicrophone { microphone.read(buffer) } }
                muxer.finish()
                if (finalPrompt != null) store.closeRecording()
            }
        }
    }

    private class MicrophoneFailure : Exception()

    private inline fun <T> withMicrophone(read: () -> T): T = try {
        read()
    } catch (_: RuntimeException) {
        throw MicrophoneFailure()
    }

    @Suppress("DEPRECATION")
    private fun configure(camera: CameraDevice, preview: Surface, output: Surface) {
        if (SystemClock.elapsedRealtime() >= deadlineMs) return onFailure("CAMERA_START_FAILED")
        val callback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(configured: CameraCaptureSession) {
                if (closed) return configured.close()
                session = configured
                if (SystemClock.elapsedRealtime() >= deadlineMs) return onFailure("CAMERA_START_FAILED")
                startCamera {
                    val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                        addTarget(preview)
                        addTarget(output)
                        set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(30, 30))
                    }
                    configured.setRepeatingRequest(request.build(), null, main)
                    cameraReady.countDown()
                }
            }

            override fun onConfigureFailed(configured: CameraCaptureSession) {
                configured.close()
                if (!closed) onFailure("CAMERA_START_FAILED")
            }

            override fun onClosed(session: CameraCaptureSession) {
                if (!closed) onFailure("CAMERA_INTERRUPTED")
            }
        }
        startCamera { camera.createCaptureSession(listOf(preview, output), callback, main) }
    }

    private inline fun startCamera(action: () -> Unit) {
        try {
            action()
        } catch (_: CameraAccessException) {
            onFailure("CAMERA_START_FAILED")
        } catch (_: RuntimeException) {
            onFailure("CAMERA_START_FAILED")
        }
    }

    private fun received(firstSample: () -> Unit) {
        main.post {
            firstSample()
            checkStart()
        }
    }

    private fun checkStart() {
        if (closed || deadlines != null) return
        val now = SystemClock.elapsedRealtime()
        when (start.status(now)) {
            CaptureStart.Status.WAITING -> return
            CaptureStart.Status.EXPIRED -> onFailure("CAMERA_START_FAILED")
            CaptureStart.Status.READY -> {
                val limits = CaptureDeadlines(taskDeadlineMs, now, profile.maxDurationSeconds, initialPromptTimeoutSeconds)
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

    fun confirm(prompt: UUID): String? {
        if (closed || finished.isDone) return "CAMERA_INTERRUPTED"
        val limits = deadlines ?: return "CAMERA_START_FAILED"
        limits.expired(SystemClock.elapsedRealtime())?.let { return it }
        finalPrompt = prompt
        return null
    }

    fun close() {
        if (closed) return
        closed = true
        main.removeCallbacks(timeout)
        microphone.stop()
        session?.close()
        cameraReady.countDown()
    }
}
