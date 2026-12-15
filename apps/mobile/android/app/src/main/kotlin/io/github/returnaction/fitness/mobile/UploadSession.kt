package io.github.returnaction.fitness.mobile

import android.os.Handler
import android.os.Looper
import io.flutter.plugin.common.MethodChannel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal class UploadSession(val owner: String, val baseUrl: String, @Volatile var access: String)

// Only Flutter owns the refresh token. Never wait for its reply on a channel queue or under
// the session lock: refresh can itself trigger pauseUploads before it completes.
internal object UploadFlutter {
    @Volatile private var channel: MethodChannel? = null
    private val main = Handler(Looper.getMainLooper())

    fun attach(value: MethodChannel) {
        channel = value
    }

    fun detach(value: MethodChannel) {
        if (channel === value) channel = null
    }

    fun refresh(owner: String, rejected: String, active: () -> Boolean): String? {
        val target = channel ?: return null
        val reply = UploadAccessReply()
        main.post {
            if (channel !== target || !active()) {
                reply.success(null)
                return@post
            }
            val args = mapOf("accountId" to owner, "access" to rejected)
            target.invokeMethod("refreshUploadAccess", args, reply)
        }
        return reply.await { channel === target && active() }
    }

    fun progress(owner: String, origin: Map<String, String>, progress: UploadProgress, active: () -> Boolean) {
        val target = channel ?: return
        main.post {
            if (channel === target && active()) {
                target.invokeMethod("uploadProgress", progress.event(owner, origin))
            }
        }
    }

    fun failed(owner: String, origin: Map<String, String>, code: String, active: () -> Boolean) {
        val target = channel ?: return
        main.post {
            if (channel === target && active()) {
                target.invokeMethod("uploadFailed", origin + mapOf(
                    "accountId" to owner, "uploadFailureCode" to code,
                ))
            }
        }
    }

    fun lost(owner: String, origin: Map<String, String>, active: () -> Boolean) {
        val target = channel ?: return
        main.post {
            if (channel === target && active()) {
                target.invokeMethod("uploadPartLost", mapOf(
                    "accountId" to owner, "taskId" to origin.getValue("taskId"),
                    "attemptId" to origin.getValue("attemptId"),
                ))
            }
        }
    }
}

internal class UploadAccessUnavailable : Exception()

// A temporary Identity outage must leave the work scheduled. A missing Flutter
// session waits for the owner to sign in or reopen the app.
internal class UploadAccessReply : MethodChannel.Result {
    private val pending = CountDownLatch(1)
    private var access: String? = null
    private var unavailable = false

    override fun success(result: Any?) {
        access = result as? String
        pending.countDown()
    }

    override fun error(code: String, message: String?, details: Any?) {
        unavailable = code == "identity_unavailable"
        pending.countDown()
    }

    override fun notImplemented() = pending.countDown()

    fun await(active: () -> Boolean): String? {
        if (!pending.await(30, TimeUnit.SECONDS) || !active()) return null
        if (unavailable) throw UploadAccessUnavailable()
        return access
    }
}

internal class InvalidUploadAccess : Exception()

// Retry only a Gateway invalid_access_token rejection and only with a replacement credential.
internal fun <T> withUploadAccess(
    token: () -> String,
    refresh: (String) -> String?,
    request: (String) -> T,
): T {
    val sent = token()
    return try {
        request(sent)
    } catch (_: InvalidUploadAccess) {
        val replacement = refresh(sent)?.takeUnless { it.isBlank() || it == sent } ?: throw UploadPaused()
        try {
            request(replacement)
        } catch (_: InvalidUploadAccess) {
            throw UploadPaused()
        }
    }
}
