package io.github.returnaction.fitness.mobile

import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.common.StandardMethodCodec

class MainActivity : FlutterActivity() {
    private val permissions = TaskPermissionsChannel(this)
    private val channels = mutableListOf<MethodChannel>()

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        val messenger = flutterEngine.dartExecutor.binaryMessenger
        flutterEngine.platformViewsController.registry.registerViewFactory(
            "fitness/task_preview", TaskPreviewFactory(this, messenger, permissions),
        )
        channels += MethodChannel(messenger, "fitness/task_permissions")
            .also { it.setMethodCallHandler(permissions) }

        fun backgroundChannel(name: String, handler: MethodChannel.MethodCallHandler) =
            MethodChannel(messenger, name, StandardMethodCodec.INSTANCE, messenger.makeBackgroundTaskQueue())
                .also { it.setMethodCallHandler(handler) }

        channels += backgroundChannel("fitness/device_registration", DeviceRegistrationChannel)
        channels += backgroundChannel("fitness/capture_signature", CaptureSignatureChannel)
        channels += backgroundChannel("fitness/capture_parts", CapturePartsChannel(applicationContext))
            .also(UploadFlutter::attach)
        channels += backgroundChannel("fitness/profile_storage", SecureStorageChannel(applicationContext))
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        if (!this.permissions.handleResult(requestCode, grantResults)) {
            super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        }
    }

    override fun cleanUpFlutterEngine(flutterEngine: FlutterEngine) {
        permissions.cancel()
        channels.forEach {
            UploadFlutter.detach(it)
            it.setMethodCallHandler(null)
        }
        channels.clear()
        super.cleanUpFlutterEngine(flutterEngine)
    }
}
