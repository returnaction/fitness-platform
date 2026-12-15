package io.github.returnaction.fitness.mobile

import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID

// Only canonical TVP1 messages can be signed. Flutter cannot submit arbitrary bytes.
internal object CaptureSignatureChannel : MethodChannel.MethodCallHandler {
    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        if (call.method !in setOf("start", "complete", "final-prompt", "abort", "get")) {
            result.notImplemented()
            return
        }
        try {
            val args = call.arguments as Map<*, *>
            val owner = args["accountId"] as String
            require(owner.isNotBlank())
            val registration = UUID.fromString(args["registrationChallengeId"] as String)
            val message = CaptureProof.message(call.method, args)
            result.success(DeviceRegistrationKeys.android.signCapture(owner, registration, message))
        } catch (_: Exception) {
            result.error("key_unavailable", "Could not sign capture command.", null)
        }
    }
}

internal object CaptureProof {
    private val reasons = setOf(
        "USER_CANCELLED", "APP_BACKGROUNDED", "SCREEN_LOCKED", "CAMERA_START_FAILED",
        "CAMERA_INTERRUPTED", "MICROPHONE_INTERRUPTED", "INSUFFICIENT_STORAGE",
        "DEVICE_OVERHEATED", "NETWORK_TIMEOUT", "CAPTURE_TIMEOUT", "INITIAL_PROMPT_TIMEOUT",
        "COMMITMENT_CONFLICT", "TASK_DEADLINE_PASSED",
    )

    fun message(method: String, args: Map<*, *>): ByteArray {
        val attempt = UUID.fromString(args["attemptId"] as String)
        val device = UUID.fromString(args["deviceId"] as String)
        return when (method) {
            "start" -> encode("VIDEO_PROOF_CAPTURE_START_V1", attempt, device)
            "final-prompt" -> encode("VIDEO_PROOF_FINAL_PROMPT_V1", attempt, device)
            "complete" -> encode(
                "VIDEO_PROOF_PROMPT_COMPLETE_V1", attempt, UUID.fromString(args["promptId"] as String), device,
            )
            "abort" -> {
                val reason = args["reason"] as String
                require(reason in reasons)
                encode("VIDEO_PROOF_ABORT_V1", attempt, device) + reason.toByteArray(Charsets.US_ASCII)
            }
            // Operation 11 signs its single-byte number, device, resource and SHA-256 of the empty body.
            "get" -> request(11, device, attempt, byteArrayOf())
            else -> throw IllegalArgumentException("Unsupported capture command")
        }
    }

    fun request(operation: Int, device: UUID, resource: UUID, body: ByteArray): ByteArray =
        encode("VIDEO_PROOF_REQUEST_V1" + operation.toChar(), device, resource) +
            MessageDigest.getInstance("SHA-256").digest(body)

    private fun encode(prefix: String, vararg ids: UUID): ByteArray {
        val bytes = prefix.toByteArray(Charsets.US_ASCII)
        val buffer = ByteBuffer.allocate(bytes.size + 16 * ids.size).put(bytes)
        for (id in ids) buffer.putLong(id.mostSignificantBits).putLong(id.leastSignificantBits)
        return buffer.array()
    }
}
