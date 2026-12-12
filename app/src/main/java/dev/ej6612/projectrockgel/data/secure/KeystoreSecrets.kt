// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.data.secure

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Small secrets (the backup recovery code, the partner sync secret) kept in
 * the app's private storage, each encrypted with a key held by the Android
 * Keystore. The Keystore never lets its key leave the phone's secure
 * hardware (where the phone has it), so a copy of the app's files alone
 * can't reveal the secrets.
 *
 * Android's own cloud backup doesn't copy these files (see the manifest).
 *
 * @param fileName the SharedPreferences file to keep them in.
 * @param keyAlias the Keystore key's name.
 */
class KeystoreSecrets(context: Context, fileName: String, private val keyAlias: String) {

    private val preferences = context.applicationContext
        .getSharedPreferences(fileName, Context.MODE_PRIVATE)

    /** The secret saved as [name], or null if none (or it can no longer be read). */
    @Synchronized
    fun get(name: String): String? {
        val stored = preferences.getString(name, null) ?: return null
        return runCatching {
            val bytes = Base64.decode(stored, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, keystoreKey(), GCMParameterSpec(128, bytes, 0, IV_BYTES))
            cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES).decodeToString()
        }.getOrNull() // e.g. the Keystore key was lost after a security update
    }

    /** Saves [value] as [name], replacing any old one. */
    @Synchronized
    fun put(name: String, value: String) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, keystoreKey())
        val sealed = cipher.iv + cipher.doFinal(value.toByteArray())
        preferences.edit { putString(name, Base64.encodeToString(sealed, Base64.NO_WRAP)) }
    }

    @Synchronized
    fun remove(name: String) {
        preferences.edit { remove(name) }
    }

    /** The Keystore key, created the first time. */
    private fun keystoreKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(keyAlias, null) as? SecretKey)?.let { return it }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                keyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
    }
}
