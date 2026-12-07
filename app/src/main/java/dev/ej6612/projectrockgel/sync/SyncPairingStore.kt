package dev.ej6612.projectrockgel.sync

import android.content.Context
import androidx.core.content.edit
import dev.ej6612.projectrockgel.data.secure.KeystoreSecrets
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * This phone's partner sync pairing.
 *
 * @property pairingCode the shared secret, from the QR code.
 * @property partnerDeviceId the partner phone's sync ID; null until it has
 *   connected once (the phone that showed the QR code learns it then).
 * @property partnerName the partner phone's name, e.g. "Pixel 8".
 * @property lastReceivedSeq the partner's latest change number received;
 *   the next sync asks only for changes after it.
 * @property lastSyncAt when the last sync finished, milliseconds since 1970; 0 if never.
 * @property madeHere true on the phone that made the code (and shows the QR code).
 */
data class SyncPairing(
    val pairingCode: String,
    val partnerDeviceId: String?,
    val partnerName: String?,
    val lastReceivedSeq: Long,
    val lastSyncAt: Long,
    val madeHere: Boolean
)

/**
 * Keeps the pairing. The code is stored encrypted with a Keystore key
 * ([KeystoreSecrets]); the rest isn't secret.
 */
class SyncPairingStore(context: Context) {

    private val secrets = KeystoreSecrets(context, "sync_secrets", "sync_pairing_key")
    private val preferences = context.applicationContext
        .getSharedPreferences("sync_pairing", Context.MODE_PRIVATE)

    private val _pairing = MutableStateFlow(load())

    /** The pairing, or null if this phone isn't paired. */
    val pairing: StateFlow<SyncPairing?> = _pairing.asStateFlow()

    /**
     * Starts a new pairing with [code], replacing any old one.
     * @param madeHere true if this phone made the code, false if it was scanned or typed.
     */
    @Synchronized
    fun pair(code: String, madeHere: Boolean) {
        secrets.put(KEY_CODE, code)
        preferences.edit {
            clear()
            putBoolean(KEY_MADE_HERE, madeHere)
        }
        _pairing.value = load()
    }

    @Synchronized
    fun unpair() {
        secrets.remove(KEY_CODE)
        preferences.edit { clear() }
        _pairing.value = null
    }

    /** Records the partner phone, the first time it connects. */
    @Synchronized
    fun setPartner(deviceId: String, name: String) {
        preferences.edit {
            putString(KEY_PARTNER_ID, deviceId)
            putString(KEY_PARTNER_NAME, name)
        }
        _pairing.value = load()
    }

    /** Records a finished sync. */
    @Synchronized
    fun recordSync(receivedUpToSeq: Long, at: Long) {
        preferences.edit {
            putLong(KEY_RECEIVED_SEQ, receivedUpToSeq)
            putLong(KEY_LAST_SYNC_AT, at)
        }
        _pairing.value = load()
    }

    private fun load(): SyncPairing? {
        val code = secrets.get(KEY_CODE) ?: return null
        return SyncPairing(
            pairingCode = code,
            partnerDeviceId = preferences.getString(KEY_PARTNER_ID, null),
            partnerName = preferences.getString(KEY_PARTNER_NAME, null),
            lastReceivedSeq = preferences.getLong(KEY_RECEIVED_SEQ, 0L),
            lastSyncAt = preferences.getLong(KEY_LAST_SYNC_AT, 0L),
            madeHere = preferences.getBoolean(KEY_MADE_HERE, false)
        )
    }

    private companion object {
        const val KEY_CODE = "pairing_code"
        const val KEY_PARTNER_ID = "partner_device_id"
        const val KEY_PARTNER_NAME = "partner_name"
        const val KEY_RECEIVED_SEQ = "last_received_seq"
        const val KEY_LAST_SYNC_AT = "last_sync_at"
        const val KEY_MADE_HERE = "made_here"
    }
}
