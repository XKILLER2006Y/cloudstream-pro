package com.lagradost.cloudstream3.utils

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.lagradost.cloudstream3.mvvm.logError
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * Android Keystore backed encryption for sensitive preference values.
 *
 * The audit found that a Keystore/cipher failure silently stored secrets as
 * plaintext and that a decryption failure returned raw ciphertext. Both are
 * fail-closed now:
 *
 * - [encrypt] returns null when the key or cipher is unavailable, and the
 *   caller must skip the write instead of persisting plaintext;
 * - [decrypt] returns null for corrupt `enc::` payloads instead of returning
 *   the ciphertext, while legacy values without the prefix are still readable
 *   so the next write can migrate them.
 */
object SecureStore {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "CloudStreamSecureAuthKey"

    @Synchronized
    private fun getSecretKey(): SecretKey? {
        return try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (!keyStore.containsAlias(KEY_ALIAS)) {
                val keyGenerator = KeyGenerator.getInstance(
                    KeyProperties.KEY_ALGORITHM_AES,
                    ANDROID_KEYSTORE
                )
                val keyGenParameterSpec = KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build()
                keyGenerator.init(keyGenParameterSpec)
                keyGenerator.generateKey()
            } else {
                (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
            }
        } catch (t: Throwable) {
            logError(t)
            null
        }
    }

    /** @return the `enc::` payload, or null if it must not be persisted. */
    fun encryptOrNull(plainText: String): String? {
        return try {
            SecureStoreCipher.encrypt(
                plainText = plainText,
                keyProvider = ::getSecretKey,
                encode = { Base64.encodeToString(it, Base64.NO_WRAP) },
            )
        } catch (t: Throwable) {
            logError(t)
            null
        }
    }

    /** @return the plaintext, legacy plaintext, or null for corrupt ciphertext. */
    fun decryptOrNull(cipherText: String): String? {
        return try {
            SecureStoreCipher.decrypt(
                cipherText = cipherText,
                keyProvider = ::getSecretKey,
                decode = { raw ->
                    try {
                        Base64.decode(raw, Base64.NO_WRAP)
                    } catch (t: Throwable) {
                        null
                    }
                },
            )
        } catch (t: Throwable) {
            logError(t)
            null
        }
    }

    /**
     * Legacy non-null wrappers for older call sites. A failure yields an empty
     * string rather than the plaintext or raw ciphertext, so secrets are never
     * silently persisted or surfaced unencrypted.
     */
    fun encrypt(plainText: String): String = encryptOrNull(plainText).orEmpty()

    fun decrypt(cipherText: String): String = decryptOrNull(cipherText).orEmpty()
}
