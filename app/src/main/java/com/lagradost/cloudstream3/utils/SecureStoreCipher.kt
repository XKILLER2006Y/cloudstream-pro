package com.lagradost.cloudstream3.utils

import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Typed failures so callers can distinguish a broken keystore from bad ciphertext. */
sealed class SecureStoreException(message: String, cause: Throwable? = null) :
    Exception(message, cause) {
    class KeystoreUnavailable(cause: Throwable? = null) :
        SecureStoreException("Secure storage key is unavailable", cause)

    class EncryptionFailed(cause: Throwable? = null) :
        SecureStoreException("Failed to encrypt a sensitive value", cause)

    class CorruptCiphertext(cause: Throwable? = null) :
        SecureStoreException("Stored sensitive value is corrupt", cause)
}

/**
 * Platform-independent AES/GCM payload handling.
 *
 * [SecureStore] supplies the Android Keystore key and Android's Base64 codec;
 * tests supply a normal JVM AES key and java.util.Base64. A value without the
 * `enc::` prefix is legacy plaintext and is returned as-is for migration. A
 * value *with* the prefix is never returned as plaintext: a missing key or a
 * bad payload is a typed failure so callers can fail closed.
 */
internal object SecureStoreCipher {
    const val PREFIX = "enc::"
    private const val IV_LENGTH = 12
    private const val TAG_LENGTH_BIT = 128
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    fun encrypt(
        plainText: String,
        keyProvider: () -> SecretKey?,
        encode: (ByteArray) -> String,
    ): String {
        val key = keyProvider() ?: throw SecureStoreException.KeystoreUnavailable()
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val cipherBytes = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(iv.size + cipherBytes.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(cipherBytes, 0, combined, iv.size, cipherBytes.size)
            PREFIX + encode(combined)
        } catch (t: Throwable) {
            if (t is SecureStoreException) throw t
            throw SecureStoreException.EncryptionFailed(t)
        }
    }

    fun decrypt(
        cipherText: String,
        keyProvider: () -> SecretKey?,
        decode: (String) -> ByteArray?,
    ): String {
        // Values written before encryption existed are still valid; the next
        // setKey migrates them. Do not confuse them with corrupt ciphertext.
        if (!cipherText.startsWith(PREFIX)) return cipherText

        val key = keyProvider() ?: throw SecureStoreException.KeystoreUnavailable()
        val combined = decode(cipherText.removePrefix(PREFIX))
            ?: throw SecureStoreException.CorruptCiphertext()
        if (combined.size <= IV_LENGTH) throw SecureStoreException.CorruptCiphertext()

        return try {
            val iv = ByteArray(IV_LENGTH)
            val cipherBytes = ByteArray(combined.size - IV_LENGTH)
            System.arraycopy(combined, 0, iv, 0, IV_LENGTH)
            System.arraycopy(combined, IV_LENGTH, cipherBytes, 0, cipherBytes.size)

            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_LENGTH_BIT, iv))
            String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
        } catch (t: Throwable) {
            throw SecureStoreException.CorruptCiphertext(t)
        }
    }
}
