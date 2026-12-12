// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync.sharing

import android.content.Context
import dev.ej6612.projectrockgel.data.secure.KeystoreSecrets
import dev.ej6612.projectrockgel.sync.group.AccountState
import dev.ej6612.projectrockgel.sync.group.groupJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerializationException

/**
 * Keeps the account this device is signed in to, encrypted with a Keystore
 * key ([KeystoreSecrets]): it holds the device's secrets, the account key
 * and the keyring (docs/sync-protocol.md, "The keyring"). Android's cloud
 * backup is off, and a phone-to-phone transfer doesn't copy the Keystore
 * key, so a new phone signs in afresh.
 */
class AccountStore(context: Context) {

    private val secrets = KeystoreSecrets(context, "account_secrets", "account_state_key")

    private val _account = MutableStateFlow(read())

    /** The signed-in account, or null. */
    val account: StateFlow<AccountState?> = _account.asStateFlow()

    @Synchronized
    fun save(account: AccountState) {
        secrets.put(KEY_ACCOUNT, groupJson.encodeToString(AccountState.serializer(), account))
        _account.value = account
    }

    /** Forgets the account: signed out, or deleted. */
    @Synchronized
    fun clear() {
        secrets.remove(KEY_ACCOUNT)
        _account.value = null
    }

    private fun read(): AccountState? {
        val text = secrets.get(KEY_ACCOUNT) ?: return null
        return try {
            groupJson.decodeFromString(AccountState.serializer(), text)
        } catch (e: SerializationException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    private companion object {
        const val KEY_ACCOUNT = "account_state"
    }
}
