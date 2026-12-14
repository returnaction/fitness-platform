package io.github.returnaction.fitness.mobile

import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.util.UUID

/** Канал принимает только команды регистрации. Закрытый ключ остаётся в Android. */
internal object DeviceRegistrationChannel : MethodChannel.MethodCallHandler {
    private val keys = DeviceRegistrationKeys.android

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        if (call.method != "hasKey" && call.method != "prepare") {
            result.notImplemented()
            return
        }
        try {
            val accountId = requireNotNull(call.argument<String>("accountId"))
            require(accountId.isNotBlank())
            val id = UUID.fromString(requireNotNull(call.argument<String>("registrationChallengeId")))
            if (call.method == "hasKey") {
                result.success(keys.hasKey(accountId, id))
                return
            }

            val challenge = requireNotNull(call.argument<ByteArray>("challenge"))
            require(challenge.size == 32)
            val expiresAt = requireNotNull(call.argument<Long>("expiresAt"))
            val proof = keys.prepare(accountId, id, challenge, expiresAt)
            if (proof == null) {
                result.error("challenge_expired", "Registration challenge expired.", null)
            } else {
                result.success(proof)
            }
        } catch (_: Exception) {
            // Исключения провайдера могут содержать alias и сведения о ключе.
            result.error("key_unavailable", "Could not use the device key.", null)
        }
    }
}
