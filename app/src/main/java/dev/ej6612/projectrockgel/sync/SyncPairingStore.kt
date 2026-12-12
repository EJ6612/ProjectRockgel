// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync

import android.content.Context
import androidx.core.content.edit
import dev.ej6612.projectrockgel.data.secure.KeystoreSecrets
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Who the partner is, as their phone said when pairing or syncing.
 *
 * @property name the partner's own name, e.g. "Sam"; empty if they hadn't set it.
 * @property deviceName their phone's name, e.g. "Pixel 8".
 */
data class PartnerNames(val name: String, val deviceName: String) {
    /** e.g. "Sam"; their phone's name if their own name isn't known. */
    val label: String
        get() = name.ifBlank { deviceName.ifBlank { "your partner" } }

    /** e.g. "Sam's phone". */
    val phone: String
        get() = when {
            name.isNotBlank() -> "$name's phone"
            deviceName.isNotBlank() -> deviceName
            else -> "your partner's phone"
        }
}

/**
 * This phone's partner sync pairing.
 *
 * @property secret the shared secret agreed during pairing.
 * @property partnerDeviceId the partner phone's sync ID.
 * @property partner the partner's name and their phone's.
 * @property lastReceivedSeq the partner's latest change number received;
 *   the next sync asks only for changes after it.
 * @property lastSyncAt when the last sync finished, milliseconds since 1970; 0 if never.
 */
data class SyncPairing(
    val secret: String,
    val partnerDeviceId: String,
    val partner: PartnerNames,
    val lastReceivedSeq: Long,
    val lastSyncAt: Long
)

/**
 * Keeps the pairing. The secret is stored encrypted with a Keystore key
 * ([KeystoreSecrets]); the rest isn't secret.
 */
class SyncPairingStore(context: Context) {

    private val secrets = KeystoreSecrets(context, "sync_secrets", "sync_pairing_key")
    private val preferences = context.applicationContext
        .getSharedPreferences("sync_pairing", Context.MODE_PRIVATE)

    private val _pairing = MutableStateFlow(load())

    /** The pairing, or null if this phone isn't paired. */
    val pairing: StateFlow<SyncPairing?> = _pairing.asStateFlow()

    /** Saves a new pairing, replacing any old one. */
    @Synchronized
    fun pair(secret: String, partnerDeviceId: String, partner: PartnerNames) {
        secrets.put(KEY_SECRET, secret)
        preferences.edit {
            clear()
            putString(KEY_PARTNER_ID, partnerDeviceId)
            putString(KEY_PARTNER_NAME, partner.name)
            putString(KEY_PARTNER_DEVICE_NAME, partner.deviceName)
        }
        _pairing.value = load()
    }

    @Synchronized
    fun unpair() {
        secrets.remove(KEY_SECRET)
        preferences.edit { clear() }
        _pairing.value = null
    }

    /** Records new names for the partner or their phone. */
    @Synchronized
    fun setPartner(partner: PartnerNames) {
        preferences.edit {
            putString(KEY_PARTNER_NAME, partner.name)
            putString(KEY_PARTNER_DEVICE_NAME, partner.deviceName)
        }
        _pairing.value = load()
    }

    /**
     * Records a finished sync. Two syncs can overlap (both phones connect at
     * once), so the change number only ever moves forward.
     */
    @Synchronized
    fun recordSync(receivedUpToSeq: Long, at: Long) {
        preferences.edit {
            putLong(KEY_RECEIVED_SEQ, maxOf(receivedUpToSeq, preferences.getLong(KEY_RECEIVED_SEQ, 0L)))
            putLong(KEY_LAST_SYNC_AT, at)
        }
        _pairing.value = load()
    }

    private fun load(): SyncPairing? {
        val secret = secrets.get(KEY_SECRET) ?: return null
        val partnerId = preferences.getString(KEY_PARTNER_ID, null) ?: return null
        return SyncPairing(
            secret = secret,
            partnerDeviceId = partnerId,
            partner = PartnerNames(
                name = preferences.getString(KEY_PARTNER_NAME, null).orEmpty(),
                deviceName = preferences.getString(KEY_PARTNER_DEVICE_NAME, null).orEmpty()
            ),
            lastReceivedSeq = preferences.getLong(KEY_RECEIVED_SEQ, 0L),
            lastSyncAt = preferences.getLong(KEY_LAST_SYNC_AT, 0L)
        )
    }

    private companion object {
        const val KEY_SECRET = "pairing_secret"
        const val KEY_PARTNER_ID = "partner_device_id"
        const val KEY_PARTNER_NAME = "partner_user_name"
        const val KEY_PARTNER_DEVICE_NAME = "partner_device_name"
        const val KEY_RECEIVED_SEQ = "last_received_seq"
        const val KEY_LAST_SYNC_AT = "last_sync_at"
    }
}
