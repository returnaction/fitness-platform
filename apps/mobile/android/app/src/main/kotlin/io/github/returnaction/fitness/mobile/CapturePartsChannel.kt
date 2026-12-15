package io.github.returnaction.fitness.mobile

import android.content.Context
import android.net.ConnectivityManager
import android.os.SystemClock
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.util.UUID

internal class CapturePartsChannel(private val context: Context) : MethodChannel.MethodCallHandler {
    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        try {
            if (call.method == "hasUploadNetwork") {
                // A local Gateway does not require public Internet validation.
                result.success(context.getSystemService(ConnectivityManager::class.java)?.activeNetwork != null)
                return
            }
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
            VideoUploadWorker.pause(context)
            return null
        }
        val args = call.arguments as Map<*, *>
        if (call.method == "storedAttempts") {
            val owner = args["accountId"] as String
            return CaptureFiles.origins(context, owner).map { origin ->
                val files = CaptureFiles(context, origin + ("accountId" to owner))
                val queue = files.open(UUID.fromString(origin.getValue("attemptId")))
                val failure = queue.uploadFailureCode()
                if (failure == null) origin else origin + ("uploadFailureCode" to failure)
            }
        }
        val files = CaptureFiles(context, args)
        if (call.method == "interruptedAttempts") return files.attempts()
        val attempt = UUID.fromString(args["attemptId"] as String)
        val queue = files.open(attempt)
        when (call.method) {
            "recoverUpload" -> VideoUploadWorker.recover(context, args, queue)
            "saveUploadFailure" -> queue.saveUploadFailure(args["uploadFailureCode"] as String)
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
