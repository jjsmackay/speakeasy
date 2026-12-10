package io.github.jjsmackay.speakeasy.settings

import javax.crypto.AEADBadTagException

/** Reversible stand-in for the Keystore cipher; [broken] makes every decrypt fail. */
class FakeTokenCipher(var broken: Boolean = false) : TokenCipher {
    override fun encrypt(plaintext: String): EncryptedToken =
        EncryptedToken(plaintext.encodeToByteArray().map { (it.toInt() xor KEY).toByte() }.toByteArray(), byteArrayOf(1, 2, 3))

    override fun decrypt(token: EncryptedToken): String {
        if (broken) throw AEADBadTagException("fake failure")
        return token.ciphertext.map { (it.toInt() xor KEY).toByte() }.toByteArray().decodeToString()
    }

    private companion object {
        const val KEY = 0x5A
    }
}
