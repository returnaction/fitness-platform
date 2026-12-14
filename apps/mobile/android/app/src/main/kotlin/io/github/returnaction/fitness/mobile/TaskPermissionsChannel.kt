package io.github.returnaction.fitness.mobile

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel

internal class TaskPermissionsChannel(private val activity: Activity) : MethodChannel.MethodCallHandler {
    private companion object {
        const val TASK_PERMISSIONS = 29
        val requiredPermissions = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
    }

    private var pending: MethodChannel.Result? = null

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        when {
            call.method == "openSettings" -> {
                try {
                    val uri = Uri.fromParts("package", activity.packageName, null)
                    activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri))
                    result.success(null)
                } catch (error: RuntimeException) {
                    result.error("settings_unavailable", "Could not open settings.", null)
                }
            }
            call.method != "request" -> result.notImplemented()
            pending != null -> result.error("busy", "Permission request in progress.", null)
            granted() -> result.success(true)
            else -> {
                pending = result
                try {
                    activity.requestPermissions(requiredPermissions, TASK_PERMISSIONS)
                } catch (error: RuntimeException) {
                    pending = null
                    result.error("permission_request_failed", "Could not request permissions.", null)
                }
            }
        }
    }

    fun granted() =
        requiredPermissions.all { activity.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    fun handleResult(requestCode: Int, grantResults: IntArray): Boolean {
        if (requestCode != TASK_PERMISSIONS) return false
        finish(grantResults.isNotEmpty() && granted())
        return true
    }

    fun cancel() = finish(false)

    private fun finish(granted: Boolean) {
        val result = pending
        pending = null
        result?.success(granted)
    }
}
