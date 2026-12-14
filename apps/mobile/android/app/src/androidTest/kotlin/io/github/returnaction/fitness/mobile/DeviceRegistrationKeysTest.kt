package io.github.returnaction.fitness.mobile

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import java.security.KeyStore
import java.security.Signature
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import kotlin.io.encoding.Base64

class DeviceRegistrationKeysTest {
    private val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val challenge = ByteArray(32) { it.toByte() }
    private val id = UUID.randomUUID()
    private val owner = "instrumentation-boris-$id"
    private val keys = DeviceRegistrationKeys.android
    private val cleanup = mutableSetOf<String>()
    private val codec = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

    @After
    fun removeTestKeys() {
        for (alias in cleanup) {
            store.deleteEntry(alias)
            assertFalse(store.containsAlias(alias))
        }
    }

    @Test
    fun signsWithAttestedNonExportableKeyAndReturnsLeafFirst() {
        val alias = testAlias(owner, id)
        assertFalse(keys.hasKey(owner, id))
        val proof = checkNotNull(keys.prepare(owner, id, challenge, Long.MAX_VALUE))
        assertTrue(keys.hasKey(owner, id))
        assertTrue("Unexpected exportable key", store.getKey(alias, null).encoded == null)
        val chain = store.getCertificateChain(alias)
        assertTrue("Unexpected certificate order", chain.map { codec.encode(it.encoded) } == proof["certificateChain"])
        for (i in 1 until chain.size) chain[i - 1].verify(chain[i].publicKey)
        val leaf = chain.first() as X509Certificate
        val publicKey = leaf.publicKey as ECPublicKey
        assertEquals(256, publicKey.params.curve.field.fieldSize)
        val extension = checkNotNull(leaf.getExtensionValue("1.3.6.1.4.1.11129.2.1.17"))
        assertTrue(extension.toList().windowed(challenge.size).contains(challenge.toList()))
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(publicKey)
        verifier.update(RegistrationProof.message(id, challenge, publicKey.encoded))
        assertTrue(verifier.verify(codec.decode(proof["signature"] as String)))
        store.deleteEntry(alias)
        assertFalse(keys.hasKey(owner, id))
        assertFalse(store.containsAlias(alias))
    }

    @Test
    fun simultaneousRetriesAndSeparateAccounts() {
        val anna = "instrumentation-anna-$id"
        val nextId = UUID.randomUUID()
        testAlias(owner, id)
        testAlias(anna, id)
        testAlias(owner, nextId)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val barrier = CyclicBarrier(2)
            val attempts = List(2) {
                executor.submit<Any> {
                    barrier.await(10, TimeUnit.SECONDS)
                    chain(owner, id, challenge)
                }
            }
            val first = attempts.first().get(90, TimeUnit.SECONDS)
            assertTrue("Concurrent calls replaced the key", first == attempts.last().get(90, TimeUnit.SECONDS))
            val second = chain(anna, id, challenge)
            assertFalse("Shared account key", first == second)
            assertFalse("Reused old key", first == chain(owner, nextId, ByteArray(32) { 42 }))
            assertTrue("Lost first key", first == chain(owner, id, challenge))
            assertTrue("Lost second key", second == chain(anna, id, challenge))
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun failedGenerationPreservesPreviousSigningKey() {
        testAlias(owner, id)
        val first = chain(owner, id, challenge)
        val nextId = UUID.randomUUID()
        val nextAlias = testAlias(owner, nextId)
        // Только для теста провайдера. KeyMint ограничивает challenge 128 байтами.
        val failure = runCatching { chain(owner, nextId, ByteArray(129)) }.exceptionOrNull()
        assertTrue("Expected a provider rejection", failure is java.security.ProviderException ||
            failure is java.security.InvalidAlgorithmParameterException || failure is IllegalArgumentException)
        assertFalse(store.containsAlias(nextAlias))
        assertTrue("Previous signing key changed", first == chain(owner, id, challenge))
    }

    @Test
    fun unavailableEntryIsNeverOverwrittenOrSilentlyTreatedAsMissing() {
        val alias = testAlias(owner, id)
        assertTrue("Expired challenge produced a proof", keys.prepare(owner, id, challenge, 0L) == null)
        assertFalse(store.containsAlias(alias))
        // Существующая запись непригодна для подписи. Генерация поверх неё уничтожила бы ключ.
        KeyGenerator.getInstance("AES", "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
            generateKey()
        }
        assertTrue(runCatching { keys.hasKey(owner, id) }.exceptionOrNull() is IllegalStateException)
        assertTrue(runCatching { keys.prepare(owner, id, challenge, Long.MAX_VALUE) }.exceptionOrNull() is IllegalStateException)
        assertEquals("AES", store.getKey(alias, null).algorithm)
    }

    // D05 запускается отдельно дважды с общим случайным restartId и phase=create/read.
    @Test
    fun survivesProcessRestart() {
        val args = InstrumentationRegistry.getArguments()
        assumeNotNull(args.getString("restartId"))
        val restartId = UUID.fromString(args.getString("restartId"))
        val testOwner = "instrumentation-restart-$restartId"
        val alias = testAlias(testOwner, restartId)
        when (args.getString("phase")) {
            "create" -> {
                assertFalse(keys.hasKey(testOwner, restartId))
                chain(testOwner, restartId, challenge)
                cleanup.remove(alias)
            }
            "read" -> {
                assertTrue(keys.hasKey(testOwner, restartId))
                val before = store.getCertificate(alias).encoded
                chain(testOwner, restartId, challenge)
                assertTrue("Key changed after restart", before.contentEquals(store.getCertificate(alias).encoded))
            }
            else -> error("Expected phase=create or phase=read")
        }
    }

    private fun chain(account: String, challengeId: UUID, bytes: ByteArray): Any =
        checkNotNull(keys.prepare(account, challengeId, bytes, Long.MAX_VALUE)).getValue("certificateChain")

    private fun testAlias(account: String, challengeId: UUID): String =
        RegistrationProof.alias(account, challengeId).also { cleanup.add(it) }
}
