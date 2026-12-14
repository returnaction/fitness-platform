package io.github.returnaction.fitness.mobile

import android.content.Context
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.util.UUID

internal class SecureStorageChannel(private val context: Context) : MethodChannel.MethodCallHandler {
    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        // In flutter_secure_storage 11 the namespace is also the data preferences name.
        val name = when (call.method) {
            "flush" -> "FlutterSecureStorage"
            "flushRegistration" -> "fitness_registration_v1"
            else -> return result.notImplemented()
        }
        try {
            val preferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)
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
