package io.github.returnaction.fitness.mobile

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.Key
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.spec.ECGenParameterSpec
import java.util.UUID
import kotlin.io.encoding.Base64

private const val PROVIDER = "AndroidKeyStore"
private val store by lazy { KeyStore.getInstance(PROVIDER).apply { load(null) } }

internal class DeviceRegistrationKeys(
    private val readKey: (String) -> Key? = { store.getKey(it, null) },
    private val generate: (String, ByteArray) -> PrivateKey = ::generateKey,
) {
    companion object {
        // У каждого FlutterEngine своя очередь. Проверка и генерация используют общую блокировку.
        val android = DeviceRegistrationKeys()
    }

    @Synchronized
    fun hasKey(accountId: String, id: UUID): Boolean {
        val key = signingKey(RegistrationProof.alias(accountId, id)) ?: return false
        RegistrationProof.signer(key)
        return true
    }

    @Synchronized
    fun signCapture(accountId: String, id: UUID, message: ByteArray): String {
        val key = checkNotNull(signingKey(RegistrationProof.alias(accountId, id)))
        val signature = RegistrationProof.signer(key).run {
            update(message)
            sign()
        }
        return Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(signature)
    }

    @Synchronized
    fun prepare(accountId: String, id: UUID, challenge: ByteArray, expiresAt: Long): Map<String, Any>? {
        val alias = RegistrationProof.alias(accountId, id)
        if (System.currentTimeMillis() >= expiresAt) return null
        val existing = signingKey(alias)
        // Чтение Keystore может занять время. Просроченная выдача не должна создавать новую пару.
        if (System.currentTimeMillis() >= expiresAt) return null
        val key = existing ?: generate(alias, challenge)
        val chain = checkNotNull(store.getCertificateChain(alias))
        return RegistrationProof.prepare(id, challenge, key, chain)
    }

    private fun signingKey(alias: String): PrivateKey? {
        // containsAlias может вернуть false при сбое чтения. Исключение getKey прерывает операцию.
        val key = readKey(alias) ?: return null
        check(key is PrivateKey)
        return key
    }
}

private fun generateKey(alias: String, challenge: ByteArray): PrivateKey {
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
