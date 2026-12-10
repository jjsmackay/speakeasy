package io.github.jjsmackay.speakeasy.settings

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** A token encrypted by a [TokenCipher]. Deliberately not a data class, so it never prints. */
class EncryptedToken(val ciphertext: ByteArray, val iv: ByteArray)

/** Encrypts and decrypts the Speakr token. Implementations throw on failure. */
interface TokenCipher {
    fun encrypt(plaintext: String): EncryptedToken

    fun decrypt(token: EncryptedToken): String
}

/**
 * Decrypts [token], or returns null if it can't be read, for example because the Keystore key
 * was removed or invalidated. Callers treat null as "token not set".
 */
fun TokenCipher.decryptOrNull(token: EncryptedToken): String? =
    try {
        decrypt(token)
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: ProviderException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

/**
 * AES-256-GCM with a key generated in `AndroidKeyStore`. The key needs no user authentication,
 * so background work can decrypt the token while the device is locked.
 */
class KeystoreTokenCipher(private val alias: String = KEY_ALIAS) : TokenCipher {
    override fun encrypt(plaintext: String): EncryptedToken =
        try {
            encryptWith(existingKey() ?: createKey(), plaintext)
        } catch (_: GeneralSecurityException) {
            // A broken key would otherwise fail every save; replace it and try once more.
            keyStore().deleteEntry(alias)
            encryptWith(createKey(), plaintext)
        }

    override fun decrypt(token: EncryptedToken): String {
        val key = existingKey() ?: throw KeyStoreException("No token key in the Keystore")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, token.iv))
        return cipher.doFinal(token.ciphertext).decodeToString()
    }

    private fun encryptWith(key: SecretKey, plaintext: String): EncryptedToken {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        return EncryptedToken(cipher.doFinal(plaintext.encodeToByteArray()), cipher.iv)
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    private fun existingKey(): SecretKey? = keyStore().getKey(alias, null) as? SecretKey

    private fun createKey(): SecretKey {
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(KEY_BITS)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
            .apply { init(spec) }
            .generateKey()
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "speakr_token"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val KEY_BITS = 256
        const val TAG_BITS = 128
    }
}
