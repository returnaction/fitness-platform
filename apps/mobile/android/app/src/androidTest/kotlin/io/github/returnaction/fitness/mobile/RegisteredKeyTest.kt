package io.github.returnaction.fitness.mobile

import androidx.test.platform.app.InstrumentationRegistry
import java.security.KeyStore
import java.security.MessageDigest
import java.util.UUID
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test

class RegisteredKeyTest {
    // T008.6. Read only the test registration identified by the acceptance harness.
    @Test
    fun checkRegistration() {
        val args = InstrumentationRegistry.getArguments()
        assumeNotNull(args.getString("expectedKey"))
        val account = UUID.fromString(args.getString("account")).toString()
        val id = UUID.fromString(args.getString("registrationId"))
        val alias = RegistrationProof.alias(account, id)
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val present = DeviceRegistrationKeys.android.hasKey(account, id)
        when (args.getString("expectedKey")) {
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
            else -> error("Expected registered or absent")
        }
    }
}
