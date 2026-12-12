// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.backup

import android.content.Context
import dev.ej6612.projectrockgel.data.secure.KeystoreSecrets

/**
 * Keeps this phone's backup recovery code (SRS R10.5), so automatic
 * backups can be encrypted without asking, and the user can see the code
 * again on the Backup screen. Stored encrypted, see [KeystoreSecrets].
 */
class RecoveryCodeStore(context: Context) {

    private val secrets = KeystoreSecrets(context, "backup_secrets", "backup_recovery_code_key")

    /** The saved code, making and saving a new one the first time. */
    @Synchronized
    fun getOrCreate(): String = read() ?: BackupCrypto.generateRecoveryCode().also(::save)

    /** The saved code, or null if there is none (or it can no longer be read). */
    fun read(): String? = secrets.get(KEY_CODE)

    /** Saves [code] as this phone's recovery code, replacing the old one. */
    fun save(code: String) = secrets.put(KEY_CODE, BackupCrypto.normalizeRecoveryCode(code))

    private companion object {
        const val KEY_CODE = "recovery_code"
    }
}
