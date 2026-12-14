package io.github.returnaction.fitness.mobile

import android.Manifest
import android.content.pm.PackageManager
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.common.StandardMethodCodec
import java.util.UUID

class MainActivity : FlutterActivity() {
    private companion object {
        const val TASK_PERMISSIONS = 29
        val requiredPermissions = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
    }

    private var profileStorageChannel: MethodChannel? = null
    private var registrationChannel: MethodChannel? = null
    private var permissionChannel: MethodChannel? = null
    private var permissionResult: MethodChannel.Result? = null

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        val messenger = flutterEngine.dartExecutor.binaryMessenger
        permissionChannel = MethodChannel(messenger, "fitness/task_permissions").also { channel ->
            channel.setMethodCallHandler { call, result ->
                when {
                    call.method != "request" -> result.notImplemented()
                    permissionResult != null -> result.error("busy", "Permission request in progress.", null)
                    hasTaskPermissions() -> result.success(true)
                    else -> {
                        permissionResult = result
                        requestPermissions(requiredPermissions, TASK_PERMISSIONS)
                    }
                }
            }
        }
        registrationChannel = MethodChannel(
            messenger,
            "fitness/device_registration",
            StandardMethodCodec.INSTANCE,
            messenger.makeBackgroundTaskQueue(),
        ).also { it.setMethodCallHandler(DeviceRegistrationChannel) }
        profileStorageChannel = MethodChannel(
            messenger,
            "fitness/profile_storage",
            StandardMethodCodec.INSTANCE,
            messenger.makeBackgroundTaskQueue(),
        ).also { channel ->
            channel.setMethodCallHandler { call, result ->
                // In flutter_secure_storage 11 the namespace is also the data preferences name.
                val name = when (call.method) {
                    "flush" -> "FlutterSecureStorage"
                    "flushRegistration" -> "fitness_registration_v1"
                    else -> return@setMethodCallHandler result.notImplemented()
                }
                try {
                    val preferences = applicationContext.getSharedPreferences(name, MODE_PRIVATE)
                    // A fresh, non-sensitive value forces a new disk snapshot, including
                    // the preceding encrypted write/delete. commit also waits for apply.
                    val committed = preferences.edit()
                        .putString("profile_disk_barrier", UUID.randomUUID().toString())
                        .commit()
                    if (committed) {
                        result.success(true)
                    } else {
                        result.error("profile_storage_flush_failed", "Could not persist data.", null)
                    }
                } catch (_: Exception) {
                    result.error("profile_storage_flush_failed", "Could not persist data.", null)
                }
            }
        }
    }

    private fun hasTaskPermissions() =
        requiredPermissions.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        if (requestCode != TASK_PERMISSIONS) {
            super.onRequestPermissionsResult(requestCode, permissions, grantResults)
            return
        }
        permissionResult?.success(grantResults.isNotEmpty() && hasTaskPermissions())
        permissionResult = null
    }

    override fun cleanUpFlutterEngine(flutterEngine: FlutterEngine) {
        permissionResult?.success(false)
        permissionResult = null
        permissionChannel?.setMethodCallHandler(null)
        permissionChannel = null
        registrationChannel?.setMethodCallHandler(null)
        registrationChannel = null
        profileStorageChannel?.setMethodCallHandler(null)
        profileStorageChannel = null
        super.cleanUpFlutterEngine(flutterEngine)
    }
}
