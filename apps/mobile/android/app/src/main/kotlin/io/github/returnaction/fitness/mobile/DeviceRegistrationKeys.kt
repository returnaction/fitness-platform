package io.github.returnaction.fitness.mobile

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.spec.ECGenParameterSpec
import java.util.UUID

internal object DeviceRegistrationKeys : MethodChannel.MethodCallHandler {
    private const val PROVIDER = "AndroidKeyStore"

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        try {
            val accountId = requireNotNull(call.argument<String>("accountId"))
            require(accountId.isNotBlank())
            val id = UUID.fromString(requireNotNull(call.argument<String>("registrationChallengeId")))
            when (call.method) {
                "hasKey" -> result.success(hasKey(accountId, id))
                "prepare" -> {
                    val challenge = requireNotNull(call.argument<ByteArray>("challenge"))
                    require(challenge.size == 32)
                    val expiresAt = requireNotNull(call.argument<Long>("expiresAt"))
                    val proof = prepare(accountId, id, challenge, expiresAt)
                    if (proof == null) {
                        result.error("challenge_expired", "Registration challenge expired.", null)
                    } else {
                        result.success(proof)
                    }
                }
                else -> result.notImplemented()
            }
        } catch (_: Exception) {
            // Исключения провайдера могут содержать alias и сведения о ключе.
            result.error("key_unavailable", "Could not use the device key.", null)
        }
    }

    @Synchronized
    fun hasKey(accountId: String, id: UUID): Boolean {
        val store = keyStore()
        val alias = RegistrationProof.alias(accountId, id)
        if (!store.containsAlias(alias)) return false
        // Наличие записи само по себе не гарантирует, что Android разрешит подпись.
        RegistrationProof.signer(store.getKey(alias, null) as PrivateKey)
        return true
    }

    // У каждого FlutterEngine своя очередь. Два движка не должны одновременно
    // увидеть свободный alias и заменить ключ друг друга при генерации.
    @Synchronized
    fun prepare(accountId: String, id: UUID, challenge: ByteArray, expiresAt: Long): Map<String, Any>? {
        val store = keyStore()
        val alias = RegistrationProof.alias(accountId, id)
        if (System.currentTimeMillis() >= expiresAt) return null
        val key = if (store.containsAlias(alias)) {
            store.getKey(alias, null) as PrivateKey
        } else {
            generate(alias, challenge)
        }
        val chain = checkNotNull(store.getCertificateChain(alias))
        return RegistrationProof.prepare(id, challenge, key, chain)
    }

    private fun keyStore() = KeyStore.getInstance(PROVIDER).apply { load(null) }

    private fun generate(alias: String, challenge: ByteArray): PrivateKey {
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setAttestationChallenge(challenge)
            .build()
        return KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, PROVIDER).run {
            initialize(spec)
            generateKeyPair().private
        }
    }
}
