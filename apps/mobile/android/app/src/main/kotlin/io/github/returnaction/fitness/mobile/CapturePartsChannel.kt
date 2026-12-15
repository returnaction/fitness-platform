package io.github.returnaction.fitness.mobile

import android.content.Context
import android.os.SystemClock
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.util.UUID

internal class CapturePartsChannel(private val context: Context) : MethodChannel.MethodCallHandler {
    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        try {
            // У FlutterEngine разные фоновые очереди. Изменяем позицию на диске последовательно.
            val receivedAt = SystemClock.elapsedRealtime()
            result.success(synchronized(CapturePartsChannel::class.java) { execute(call, receivedAt) })
        } catch (_: IncompleteCapture) {
            result.error("capture_incomplete", "The encrypted recording is incomplete.", null)
        } catch (_: Exception) {
            result.error("capture_storage_failed", "Could not access encrypted capture parts.", null)
        }
    }

    private fun execute(call: MethodCall, receivedAt: Long): Any? {
        if (call.method == "pauseUploads") {
            VideoUploadWorker.pause()
            return null
        }
        val args = call.arguments as Map<*, *>
        if (call.method == "storedAttempts") return CaptureFiles.origins(context, args["accountId"] as String)
        val files = CaptureFiles(context, args)
        if (call.method == "interruptedAttempts") return files.attempts()
        val attempt = UUID.fromString(args["attemptId"] as String)
        val queue = files.open(attempt)
        when (call.method) {
            "enqueueUpload" -> {
                val deadline = receivedAt + (args["remainingMs"] as Number).toLong()
                if (SystemClock.elapsedRealtime() < deadline) VideoUploadWorker.enqueue(context, args, queue, deadline)
            }
            "nextPart" -> return queue.next()
            "latestPartNumber" -> return queue.latestNumber()
            "ackPart" -> queue.acknowledge(args["partNumber"] as Int, args["receivedAt"] as String)
            "rewindParts" -> queue.rewind(args["partNumber"] as Int)
            "saveAbort" -> {
                val reason = args["reason"] as String
                // Flutter can observe a hidden window before receiving the native lock notification.
                return files.saveAbort(attempt, if (reason == "APP_BACKGROUNDED") backgroundReason(context) else reason)
            }
            "abortReason" -> return queue.abortReason()
            "finishState" -> return CaptureFinish(queue).state()
            "prepareFinish" -> return files.prepareFinish(attempt)
            "markFinishRejected" -> CaptureFinish(queue).reject()
            "deleteParts" -> files.delete(attempt)
            else -> throw IllegalArgumentException("Unsupported capture storage command")
        }
        return null
    }
}
