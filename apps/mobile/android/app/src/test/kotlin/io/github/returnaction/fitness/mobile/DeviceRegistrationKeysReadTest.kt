package io.github.returnaction.fitness.mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.UnrecoverableKeyException
import java.util.UUID

class DeviceRegistrationKeysReadTest {
    private val id = UUID.randomUUID()
    private val challenge = ByteArray(32)

    @Test
    fun temporaryReadFailureNeverReplacesTheKey() {
        val key = KeyPairGenerator.getInstance("EC").generateKeyPair().private
        var unavailable = true
        val keys = DeviceRegistrationKeys(
            readKey = {
                if (unavailable) throw UnrecoverableKeyException()
                key
            },
            generate = { _, _ -> error("Must not generate after a read failure") },
        )

        assertThrows(UnrecoverableKeyException::class.java) { keys.hasKey("boris", id) }
        assertThrows(UnrecoverableKeyException::class.java) {
            keys.prepare("boris", id, challenge, Long.MAX_VALUE)
        }
        unavailable = false
        assertTrue(keys.hasKey("boris", id))
    }

    @Test
    fun missingKeyIsGeneratedOnlyWhenPreparingAnUnexpiredChallenge() {
        var generations = 0
        val keys = DeviceRegistrationKeys(
            readKey = { null },
            generate = { _, _ ->
                generations++
                throw java.security.ProviderException()
            },
        )

        assertFalse(keys.hasKey("boris", id))
        assertTrue(keys.prepare("boris", id, challenge, 0) == null)
        assertEquals(0, generations)
        assertThrows(java.security.ProviderException::class.java) {
            keys.prepare("boris", id, challenge, Long.MAX_VALUE)
        }
        assertEquals(1, generations)
    }
}
