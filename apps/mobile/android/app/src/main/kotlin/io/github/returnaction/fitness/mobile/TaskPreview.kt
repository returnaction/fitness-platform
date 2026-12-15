package io.github.returnaction.fitness.mobile

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.util.Size
import android.view.Surface
import android.view.TextureView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.common.StandardMessageCodec
import io.flutter.plugin.platform.PlatformView
import io.flutter.plugin.platform.PlatformViewFactory
import java.util.UUID

internal class TaskPreviewFactory(
    private val activity: MainActivity,
    private val messenger: BinaryMessenger,
    private val permissions: TaskPermissionsChannel,
) : PlatformViewFactory(StandardMessageCodec.INSTANCE) {
    override fun create(context: Context, viewId: Int, args: Any?): PlatformView {
        val duration = (args as? Map<*, *>)?.get("maxDurationSeconds") as? Int
        val channel = MethodChannel(messenger, "fitness/task_preview/$viewId")
        return TaskPreview(context, activity, permissions, channel, duration)
    }
}

private class TaskPreview(
    context: Context,
    private val activity: MainActivity,
    private val permissions: TaskPermissionsChannel,
    private val channel: MethodChannel,
    private val duration: Int?,
) : PlatformView, TextureView.SurfaceTextureListener, LifecycleEventObserver {
    private val texture = TextureView(context).apply { isOpaque = false }
    private val main = Handler(Looper.getMainLooper())
    private val size = Size(1280, 720)
    private var sensorOrientation = 0
    private var pending: MethodChannel.Result? = null
    private var surface: Surface? = null
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var capture: TaskCapture? = null
    private var networkMonitor: ConnectivityManager.NetworkCallback? = null
    private var starting: MethodChannel.Result? = null
    private var closed = false
    private var interrupted: String? = null

    init {
        texture.surfaceTextureListener = this
        activity.lifecycle.addObserver(this)
        channel.setMethodCallHandler { call, result ->
            when {
                call.method == "beginCapture" -> beginCapture(call.arguments, result)
                call.method == "initialReceived" -> {
                    val recording = capture
                    if (recording == null) {
                        result.error("CAMERA_INTERRUPTED", null, null)
                    } else {
                        val failure = recording.initialReceived()
                        if (failure == null) result.success(null) else result.error(failure, null, null)
                    }
                }
                call.method == "finishCapture" || call.method == "stopCapture" -> {
                    val recording = capture
                    val rejection = if (call.method == "finishCapture") {
                        if (recording == null) "CAMERA_INTERRUPTED"
                        else interrupted ?: recording.confirm(UUID.fromString(call.argument<String>("finalPromptId")))
                    } else null
                    close(PREVIEW_PAUSED)
                    // Even a rejected confirmation must await the encoder before Flutter can delete parts.
                    fun respond(failure: String?) {
                        val reason = rejection ?: failure?.let(::interruption)
                        if (reason == null) result.success(null) else result.error(reason, null, null)
                    }
                    if (recording == null) respond(null) else recording.finished.thenAccept(::respond)
                }
                call.method != "start" -> result.notImplemented()
                closed -> result.error(PREVIEW_PAUSED, null, null)
                pending != null || surface != null ->
                    result.error(PreviewFailure.CAMERA_UNAVAILABLE.name, null, null)
                else -> {
                    pending = result
                    openWhenReady()
                }
            }
        }
    }

    override fun getView() = texture

    private fun beginCapture(arguments: Any?, result: MethodChannel.Result) {
        val device = camera
        val preview = surface
        if (closed || capture != null || pending != null || session == null || device == null || preview == null) {
            return result.error("CAMERA_START_FAILED", null, null)
        }
        starting = result
        withCamera {
            val args = arguments as Map<*, *>
            val now = SystemClock.elapsedRealtime()
            val budgetMs = (args["startBudgetMs"] as Number).toLong()
            val taskBudgetMs = (args["taskBudgetMs"] as Number).toLong()
            require(budgetMs > 0 && taskBudgetMs > 0)
            val taskDeadlineMs = now + minOf(taskBudgetMs, Long.MAX_VALUE - now)
            val deadlineMs = now + minOf(budgetMs, taskDeadlineMs - now)
            val settings = args["captureSettings"] as Map<*, *>
            val initialTimeout = settings["initialPromptTimeoutSeconds"] as Int
            require(initialTimeout > 0)
            require(settings["videoWidth"] == size.width && settings["videoHeight"] == size.height)
            require(settings["frameRate"] == 30)
            val profile = CaptureProfile(
                settings["maxDurationSeconds"] as Int,
                settings["videoBitrate"] as Int,
                settings["audioBitrate"] as Int,
            )
            if (activity.lifecycle.currentState != Lifecycle.State.RESUMED) return interrupt(backgroundReason())
            if (!permissions.granted()) return interrupt("PERMISSION_DENIED")
            preflight(profile)?.let {
                return interrupt(if (it == PreviewFailure.MICROPHONE_UNAVAILABLE) "MICROPHONE_INTERRUPTED" else it.name)
            }
            val audio = activity.getSystemService(AudioManager::class.java) ?: return interrupt("MICROPHONE_INTERRUPTED")
            val recording = TaskCapture(
                main, audio, deadlineMs, taskDeadlineMs, profile, initialTimeout,
                rotationDegrees = frontCameraRotation(sensorOrientation, displayDegrees()),
                onStarted = {
                    starting?.success(null)
                    starting = null
                },
                onPartReady = { channel.invokeMethod("partReady", it) },
                onFailure = ::interrupt,
            )
            capture = recording
            recording.begin(activity.applicationContext, args, device, preview, size)
            watchNetwork()
        }
    }

    // A brief outage between two successful POSTs is invisible to the HTTP client.
    private fun watchNetwork() {
        val connectivity = activity.getSystemService(ConnectivityManager::class.java) ?: return
        val monitor = object : ConnectivityManager.NetworkCallback() {
            private var lost = false

            override fun onLost(network: Network) {
                lost = true
                main.post { if (!closed) channel.invokeMethod("connectionLost", null) }
            }

            override fun onAvailable(network: Network) {
                if (!lost) return
                lost = false
                main.post { if (!closed) channel.invokeMethod("connectionRestored", null) }
            }
        }
        connectivity.registerDefaultNetworkCallback(monitor)
        networkMonitor = monitor
    }

    private fun backgroundReason() = backgroundReason(activity)

    private fun overheated(): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        val power = activity.getSystemService(PowerManager::class.java) ?: return false
        return power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE
    }

    private fun interruption(reason: String): String =
        interruptedStream(reason, ::overheated)

    private fun interrupt(reason: String) {
        if (closed) return
        val running = starting == null
        val cause = interruption(reason)
        interrupted = cause
        close(cause)
        if (running) channel.invokeMethod("interrupted", cause)
    }

    private fun preflight(profile: CaptureProfile): PreviewFailure? {
        val audio = activity.getSystemService(AudioManager::class.java)
        val battery = activity.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 0) ?: 0
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val plugged = battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val check = CapturePreflight(activity.resources.getInteger(R.integer.min_battery_percent)) {
            StatFs(activity.filesDir.absolutePath).availableBytes
        }
        return check.check(
            profile,
            microphoneAvailable = activity.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)
                && audio?.isMicrophoneMute == false,
            batteryPercent = if (scale > 0) level * 100 / scale else -1,
            pluggedIn = plugged > 0,
            overheated = overheated(),
        )
    }

    @SuppressLint("MissingPermission")
    private fun openWhenReady() {
        if (closed || pending == null || surface != null || !texture.isAvailable) return
        if (activity.lifecycle.currentState != Lifecycle.State.RESUMED) return finishPreview()
        if (duration == null || duration < 1) return fail()
        if (!permissions.granted()) return fail(PreviewFailure.PERMISSION_DENIED)
        withCamera {
            preflight(CaptureProfile(duration))?.let { return fail(it) }
            val manager = activity.getSystemService(CameraManager::class.java) ?: return fail()
            val id = manager.cameraIdList.firstOrNull {
                val info = manager.getCameraCharacteristics(it)
                val streams = info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                info.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT &&
                    streams?.getOutputSizes(SurfaceTexture::class.java)?.contains(size) == true
            } ?: return fail()
            sensorOrientation = manager.getCameraCharacteristics(id)
                .get(CameraCharacteristics.SENSOR_ORIENTATION) ?: return fail()
            val buffer = texture.surfaceTexture ?: return fail()
            buffer.setDefaultBufferSize(size.width, size.height)
            surface = Surface(buffer)
            transform()
            manager.openCamera(id, deviceCallback, main)
        }
    }

    private inline fun withCamera(action: () -> Unit) {
        try {
            action()
        } catch (_: CameraAccessException) {
            fail()
        } catch (_: RuntimeException) {
            fail()
        }
    }

    private val deviceCallback = object : CameraDevice.StateCallback() {
        @Suppress("DEPRECATION")
        override fun onOpened(device: CameraDevice) {
            val output = surface ?: return device.close()
            camera = device
            withCamera {
                device.createCaptureSession(listOf(output), sessionCallback, main)
            }
        }

        override fun onDisconnected(device: CameraDevice) {
            device.close()
            fail()
        }

        override fun onError(device: CameraDevice, error: Int) = onDisconnected(device)
    }

    private val sessionCallback = object : CameraCaptureSession.StateCallback() {
        override fun onConfigured(configured: CameraCaptureSession) {
            val output = surface ?: return configured.close()
            session = configured
            withCamera {
                val request = configured.device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                request.addTarget(output)
                configured.setRepeatingRequest(request.build(), null, main)
            }
        }

        override fun onConfigureFailed(configured: CameraCaptureSession) {
            configured.close()
            fail()
        }
    }

    private fun displayDegrees() = (activity.window.decorView.display?.rotation ?: Surface.ROTATION_0) * 90

    private fun transform() {
        val width = texture.width.toFloat()
        val height = texture.height.toFloat()
        if (width <= 0 || height <= 0) return
        val rotation = displayDegrees()
        // TextureView already applies sensor orientation. Keep the entire buffer visible.
        val sideways = sensorOrientation % 180 != 0
        val bufferWidth = if (sideways) size.height else size.width
        val bufferHeight = if (sideways) size.width else size.height
        val scale = previewScale(width, height, bufferWidth, bufferHeight, rotation)
        texture.setTransform(Matrix().apply {
            setScale(scale * bufferWidth / width, scale * bufferHeight / height, width / 2, height / 2)
            postRotate(-rotation.toFloat(), width / 2, height / 2)
        })
    }

    override fun onSurfaceTextureAvailable(buffer: SurfaceTexture, width: Int, height: Int) = openWhenReady()

    override fun onSurfaceTextureSizeChanged(buffer: SurfaceTexture, width: Int, height: Int) = transform()

    override fun onSurfaceTextureUpdated(buffer: SurfaceTexture) {
        if (session == null) return
        pending?.success(null)
        pending = null
    }

    override fun onSurfaceTextureDestroyed(buffer: SurfaceTexture): Boolean {
        fail()
        return true
    }

    override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
        if (event == Lifecycle.Event.ON_PAUSE) finishPreview()
        if (event == Lifecycle.Event.ON_DESTROY) dispose()
    }

    private fun fail(reason: PreviewFailure = PreviewFailure.CAMERA_UNAVAILABLE) = finishPreview(reason)

    private fun finishPreview(failure: PreviewFailure? = null) {
        if (closed) return
        if (starting != null || capture != null) {
            return interrupt(when {
                failure == null -> backgroundReason()
                starting != null -> "CAMERA_START_FAILED"
                else -> "CAMERA_INTERRUPTED"
            })
        }
        // Before the first frame, reply to start. Afterwards notify the active view.
        val ready = pending == null && session != null
        close(failure?.name ?: PREVIEW_PAUSED)
        if (!ready) return
        if (failure == null) channel.invokeMethod("paused", null)
        else channel.invokeMethod("failed", failure.name)
    }

    private fun close(reason: String) {
        if (closed) return
        closed = true
        capture?.close()
        networkMonitor?.let {
            activity.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(it)
            networkMonitor = null
        }
        starting?.error(reason, null, null)
        starting = null
        session?.close()
        session = null
        camera?.close()
        camera = null
        surface?.release()
        surface = null
        pending?.error(reason, null, null)
        pending = null
    }

    override fun dispose() {
        activity.lifecycle.removeObserver(this)
        channel.setMethodCallHandler(null)
        texture.surfaceTextureListener = null
        close(PREVIEW_PAUSED)
    }
}

private const val PREVIEW_PAUSED = "PREVIEW_PAUSED"

internal fun backgroundReason(context: Context): String = backgroundReason(
    locked = context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true,
    screenOff = context.getSystemService(PowerManager::class.java)?.isInteractive == false,
)

internal fun backgroundReason(locked: Boolean, screenOff: Boolean) =
    if (locked || screenOff) "SCREEN_LOCKED" else "APP_BACKGROUNDED"

// A thermal warning alone does not interrupt an active stream.
internal fun interruptedStream(reason: String, overheated: () -> Boolean): String =
    if ((reason == "CAMERA_INTERRUPTED" || reason == "MICROPHONE_INTERRUPTED") && overheated()) {
        "DEVICE_OVERHEATED"
    } else reason

// A quarter turn swaps the axes available to the sensor-oriented buffer.
internal fun previewScale(
    width: Float,
    height: Float,
    bufferWidth: Int,
    bufferHeight: Int,
    rotationDegrees: Int,
): Float = if (rotationDegrees % 180 == 0) {
    minOf(width / bufferWidth, height / bufferHeight)
} else {
    minOf(height / bufferWidth, width / bufferHeight)
}
