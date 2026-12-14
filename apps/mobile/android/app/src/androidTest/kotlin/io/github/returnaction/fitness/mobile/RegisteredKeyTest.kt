package io.github.returnaction.fitness.mobile

import androidx.test.platform.app.InstrumentationRegistry
import java.security.KeyStore
import java.security.MessageDigest
import java.util.UUID
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class RegisteredKeyTest {
    // T008.6. Read only the test registration identified by the acceptance harness.
    @Test
    fun checkRegistration() {
        val args = InstrumentationRegistry.getArguments()
        // Only a general suite without a registration fixture may skip this check.
        val selected = args.getString("class").orEmpty().split(',').any {
            it.substringBefore('#') == javaClass.name
        }
        val supplied = listOf("expectedKey", "account", "registrationId", "spkiSha256").any(args::containsKey)
        assumeTrue(selected || supplied)
        val expected = args.getString("expectedKey")
        require(expected == "registered" || expected == "absent") { "Expected registered or absent" }
        val account = uuid(args.getString("account")).toString()
        val id = uuid(args.getString("registrationId"))
        val alias = RegistrationProof.alias(account, id)
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val present = DeviceRegistrationKeys.android.hasKey(account, id)
        when (expected) {
            "registered" -> {
                assertTrue("Missing signing key", present)
                val publicKey = store.getCertificate(alias).publicKey
                val digest = MessageDigest.getInstance("SHA-256").digest(publicKey.encoded)
                assertTrue("SPKI mismatch", digest.toHexString() == args.getString("spkiSha256"))
            }
            "absent" -> {
                assertFalse("Old signing key is available", present)
                assertFalse("Old entry remains", store.containsAlias(alias))
            }
        }
    }

    private fun uuid(value: String?): UUID {
        val id = try {
            UUID.fromString(requireNotNull(value))
        } catch (_: IllegalArgumentException) {
            error("Missing or invalid registration argument")
        }
        require(id.toString().equals(value, ignoreCase = true)) { "Invalid UUID" }
        return id
    }
}
