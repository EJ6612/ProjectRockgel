// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync.sharing

import android.content.Context
import dev.ej6612.projectrockgel.data.secure.KeystoreSecrets
import dev.ej6612.projectrockgel.sync.group.GroupState
import dev.ej6612.projectrockgel.sync.group.PendingJoin
import dev.ej6612.projectrockgel.sync.group.groupJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException

/**
 * Keeps this phone's sharing group, and a join in progress, encrypted with a
 * Keystore key ([KeystoreSecrets]): both hold private keys and secrets.
 * Android's cloud backup is off; a phone-to-phone transfer copies the file
 * but not the Keystore key, so the new phone joins the group afresh.
 */
class GroupStore(context: Context) {

    private val secrets = KeystoreSecrets(context, "group_secrets", "group_state_key")

    private val _group = MutableStateFlow(read(KEY_GROUP, GroupState.serializer()))
    private val _pendingJoin = MutableStateFlow(read(KEY_PENDING_JOIN, PendingJoin.serializer()))

    /** This phone's group, or null if it isn't in one. */
    val group: StateFlow<GroupState?> = _group.asStateFlow()

    /** A join waiting for the inviter's answer, or null. */
    val pendingJoin: StateFlow<PendingJoin?> = _pendingJoin.asStateFlow()

    @Synchronized
    fun saveGroup(state: GroupState) {
        secrets.put(KEY_GROUP, groupJson.encodeToString(GroupState.serializer(), state))
        _group.value = state
    }

    /** Forgets the group (after leaving it, or if it was deleted). */
    @Synchronized
    fun clearGroup() {
        secrets.remove(KEY_GROUP)
        _group.value = null
    }

    @Synchronized
    fun savePendingJoin(pending: PendingJoin?) {
        if (pending == null) {
            secrets.remove(KEY_PENDING_JOIN)
        } else {
            secrets.put(KEY_PENDING_JOIN, groupJson.encodeToString(PendingJoin.serializer(), pending))
        }
        _pendingJoin.value = pending
    }

    private fun <T> read(name: String, serializer: KSerializer<T>): T? {
        val text = secrets.get(name) ?: return null
        return try {
            groupJson.decodeFromString(serializer, text)
        } catch (e: SerializationException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    private companion object {
        const val KEY_GROUP = "group_state"
        const val KEY_PENDING_JOIN = "pending_join"
    }
}
