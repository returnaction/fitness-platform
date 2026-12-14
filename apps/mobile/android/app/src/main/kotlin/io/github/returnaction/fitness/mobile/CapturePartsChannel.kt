package io.github.returnaction.fitness.mobile

import android.content.Context
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.util.UUID

internal class CapturePartsChannel(private val context: Context) : MethodChannel.MethodCallHandler {
    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        try {
            // У FlutterEngine разные фоновые очереди. Изменяем позицию на диске последовательно.
            result.success(synchronized(CapturePartsChannel::class.java) { execute(call) })
        } catch (_: Exception) {
            result.error("capture_storage_failed", "Could not access encrypted capture parts.", null)
        }
    }

    private fun execute(call: MethodCall): Any? {
        val args = call.arguments as Map<*, *>
        if (call.method == "storedAttempts") return CaptureFiles.origins(context, args["accountId"] as String)
        val files = CaptureFiles(context, args)
        if (call.method == "interruptedAttempts") return files.attempts()
        val attempt = UUID.fromString(args["attemptId"] as String)
        val queue = files.open(attempt)
        when (call.method) {
            "nextPart" -> return queue.next()
            "latestPartNumber" -> return queue.latestNumber()
            "ackPart" -> queue.acknowledge(args["partNumber"] as Int)
            "rewindParts" -> queue.rewind(args["partNumber"] as Int)
            "deleteParts" -> files.delete(attempt)
            else -> throw IllegalArgumentException("Unsupported capture storage command")
        }
        return null
    }
}
