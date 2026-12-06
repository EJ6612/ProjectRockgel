package dev.ej6612.projectrockgel.backup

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
 * Keeps this phone's backup recovery code (SRS 7.1, 8.2), so automatic
 * backups can be encrypted without asking, and the user can see the code
 * again on the Backup screen.
 *
 * The code is itself encrypted with a key held by the Android Keystore,
 * which never lets the key leave the phone's secure hardware (where the
 * phone has it). The encrypted code sits in the app's private storage,
 * which Android's own cloud backup doesn't copy (see the manifest).
 */
class RecoveryCodeStore(context: Context) {

    private val preferences = context.applicationContext
        .getSharedPreferences(PREFERENCES_FILE, Context.MODE_PRIVATE)

    private val lock = Any()

    /** The saved code, making and saving a new one the first time. */
    fun getOrCreate(): String = synchronized(lock) {
        read() ?: BackupCrypto.generateRecoveryCode().also(::save)
    }

    /** The saved code, or null if there is none (or it can no longer be read). */
    fun read(): String? = synchronized(lock) {
        val stored = preferences.getString(KEY_CODE, null) ?: return@synchronized null
        runCatching {
            val bytes = Base64.decode(stored, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, keystoreKey(), GCMParameterSpec(128, bytes, 0, IV_BYTES))
            cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES).decodeToString()
        }.getOrNull() // e.g. the Keystore key was lost after a security update
    }

    /** Saves [code] as this phone's recovery code, replacing the old one. */
    fun save(code: String) = synchronized(lock) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, keystoreKey())
        val sealed = cipher.iv + cipher.doFinal(BackupCrypto.normalizeRecoveryCode(code).toByteArray())
        preferences.edit { putString(KEY_CODE, Base64.encodeToString(sealed, Base64.NO_WRAP)) }
    }

    /** The app's Keystore key, created the first time. */
    private fun keystoreKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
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
        const val PREFERENCES_FILE = "backup_secrets"
        const val KEY_CODE = "recovery_code"
        const val KEY_ALIAS = "backup_recovery_code_key"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
    }
}
