package io.github.jjsmackay.speakeasy.settings

import java.security.ProviderException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TokenCipherTest {
    @Test
    fun readableTokenDecrypts() {
        val cipher = FakeTokenCipher()
        assertEquals("made-up-token", cipher.decryptOrNull(cipher.encrypt("made-up-token")))
    }

    @Test
    fun decryptionFailureReadsAsNotSet() {
        val cipher = FakeTokenCipher()
        val stored = cipher.encrypt("made-up-token")
        cipher.broken = true
        assertNull(cipher.decryptOrNull(stored))
    }

    @Test
    fun providerFailureReadsAsNotSet() {
        val cipher = object : TokenCipher {
            override fun encrypt(plaintext: String) = error("unused")
            override fun decrypt(token: EncryptedToken): String = throw ProviderException("keystore gone")
        }
        assertNull(cipher.decryptOrNull(EncryptedToken(byteArrayOf(1), byteArrayOf(2))))
    }
}
