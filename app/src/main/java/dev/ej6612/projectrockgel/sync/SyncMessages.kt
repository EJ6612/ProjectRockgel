// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/*
 * The messages two paired phones exchange, as JSON inside SecureChannel.
 * See docs/sync-protocol.md; keep the two in step.
 */

/**
 * The most characters of a name sent in a hello. Keeps hellos well under
 * SyncCrypto.MAX_UNTRUSTED_FRAME_BYTES, however long a name was typed.
 */
const val MAX_NAME_CHARS = 100

/** The newest sync protocol this app speaks. */
const val SYNC_PROTOCOL_VERSION = 1

/** Lets a newer app add fields without breaking this one. */
val syncJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/**
 * The first message each phone sends.
 *
 * @property deviceId the sender's sync ID.
 * @property deviceName shown on the other phone, e.g. "Pixel 8".
 * @property userName the name of the person using the sender, e.g. "Alex"
 *   (their profile's "your name"); empty if not set.
 * @property sinceSeq the sender wants the changes after this change number
 *   of the receiver's (the last one it received from it), 0 for everything.
 */
@Serializable
data class SyncHello(
    val protocol: Int = SYNC_PROTOCOL_VERSION,
    val deviceId: String,
    val deviceName: String,
    val userName: String = "",
    val sinceSeq: Long
)

/**
 * Everything that changed on the sender since [SyncHello.sinceSeq].
 *
 * @property upToSeq the sender's latest change number; the receiver asks
 *   for changes after it next time.
 * @property weddingDate the sender's wedding date and when it changed,
 *   always sent (it is small). Names aren't sent here: each phone sends its
 *   user's own name in [SyncHello].
 */
@Serializable
data class SyncChangeSet(
    val changes: List<SyncChange>,
    val upToSeq: Long,
    val weddingDate: SyncWeddingDate? = null
)

/**
 * One row's latest state.
 *
 * @property table the table, e.g. "events" (see SyncTable).
 * @property key the row's key, as SyncMeta.rowKey.
 * @property updatedAt when it changed, milliseconds since 1970 (UTC).
 * @property deviceId the phone that changed it.
 * @property row the row, in the backup format's fields (docs/backup-format.md);
 *   null if it was deleted.
 */
@Serializable
data class SyncChange(
    val table: String,
    val key: String,
    val updatedAt: Long,
    val deviceId: String,
    val deleted: Boolean = false,
    val row: JsonObject? = null
)

@Serializable
/** @property date ISO, e.g. "2027-04-17"; null if not set. */
data class SyncWeddingDate(val date: String?, val updatedAt: Long)

// ---- Pairing (inside PairingCrypto's channel) ----

/**
 * Sent by both phones once the pairing handshake is done, so each can say
 * who it is pairing with. [userName] as in [SyncHello].
 */
@Serializable
data class PairingHello(val deviceId: String, val deviceName: String, val userName: String = "")

/** Whether the user said both phones show the same comparison code. */
@Serializable
data class PairingAnswer(val match: Boolean)

/** Sent by the client once both users said the codes match: the secret to sync with. */
@Serializable
data class PairingSecret(val secret: String)

/**
 * The server's reply once it has saved the pairing. The client saves the
 * pairing only after this arrives, so a connection that drops before then
 * leaves neither phone paired by itself.
 */
@Serializable
data class PairingSaved(val saved: Boolean = true)
