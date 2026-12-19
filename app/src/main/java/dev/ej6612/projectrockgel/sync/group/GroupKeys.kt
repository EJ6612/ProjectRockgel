// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync.group

import dev.ej6612.projectrockgel.sync.group.GroupCrypto.derive

/*
 * The values each phone derives from its secrets (docs/sync-protocol.md,
 * "Keys"). A shared secret only sets a mailbox's address and encrypts what
 * is in it; access to the server is always a device key or an account's grant.
 */

/**
 * The group secret `G` for one epoch. Held by partners, the Day-of
 * Coordinator and viewers, never vendors (SRS R11.6b).
 */
class GroupSecret(val bytes: ByteArray) {
    init {
        require(bytes.size == SECRET_BYTES)
    }

    val mailboxId: ByteArray = derive(bytes, "rockgel/group/mailbox")
    val encryptKey: ByteArray = derive(bytes, "rockgel/group/encrypt")

    /** Encrypts the team cloud ("The team cloud", R11.7). */
    val cloudKey: ByteArray get() = derive(bytes, "rockgel/group/cloud")

    /** `groupWifi`: the key of the group's Wi-Fi tag and connections (R13). */
    val wifiKey: ByteArray get() = derive(bytes, "rockgel/wifi/group")

    companion object {
        fun generate() = GroupSecret(GroupCrypto.randomBytes(SECRET_BYTES))
    }
}

/** A vendor account's secret `V`, held by that vendor, the partners and the coordinator (R11.6c). */
class VendorSecret(val bytes: ByteArray) {
    init {
        require(bytes.size == SECRET_BYTES)
    }

    val mailboxId: ByteArray = derive(bytes, "rockgel/vendor/mailbox")
    val encryptKey: ByteArray = derive(bytes, "rockgel/vendor/encrypt")

    companion object {
        fun generate() = VendorSecret(GroupCrypto.randomBytes(SECRET_BYTES))
    }
}

/**
 * This device's own secret `P`, which never leaves it. Every device has its
 * own server access key (R11.8b), so one device can be signed out, or a
 * viewer removed, without touching anyone else's.
 */
class DeviceSecret(val bytes: ByteArray) {
    init {
        require(bytes.size == SECRET_BYTES)
    }

    /** The device key: this device's access to the server ("Keys"). */
    val deviceKey: ByteArray = derive(bytes, "rockgel/device/access")

    /** `SHA-256` of the device key, the form the server and other members know it by. */
    val deviceKeyHash: ByteArray get() = GroupCrypto.sha256(deviceKey)

    /** A viewer's inbox secret `I`; an account's is in its keyring. */
    val viewerInboxSecret: InboxSecret get() = InboxSecret(derive(bytes, "rockgel/inbox/secret"))

    companion object {
        fun generate() = DeviceSecret(GroupCrypto.randomBytes(SECRET_BYTES))
    }
}

/**
 * A member's inbox secret `I`: their personal inbox, where a new group
 * secret or a snapshot arrives.
 */
class InboxSecret(val bytes: ByteArray) {
    init {
        require(bytes.size == SECRET_BYTES)
    }

    val inboxId: ByteArray = derive(bytes, "rockgel/inbox/mailbox")

    /** Lets the group send to the inbox during [epoch]; replaced at every new epoch. */
    fun sendKey(epoch: Int): ByteArray = derive(bytes, "rockgel/inbox/send/$epoch")
}

/** An invite's one-time secret `S` (docs/sync-protocol.md, "Joining"; R11.6d). */
class InviteSecret(val bytes: ByteArray) {
    init {
        require(bytes.size == SECRET_BYTES)
    }

    /** `T`: the server knows the invite only by SHA-256 of this. */
    val token: ByteArray = derive(bytes, "rockgel/invite/token")
    /** `Kinv`: encrypts the join request. */
    val key: ByteArray = derive(bytes, "rockgel/invite/key")
    /** Names the invite in `invite` messages; unlike [token], it gives no way to join. */
    val id: ByteArray = derive(bytes, "rockgel/invite/id")
    /** The Wi-Fi join tag's key (Wi-Fi-only groups). */
    val wifiKey: ByteArray get() = derive(bytes, "rockgel/wifi/join")

    /**
     * The 6-digit code both phones show for [request], the exact join
     * request bytes: the first 4 bytes of an HMAC as an unsigned big-endian
     * number, mod 1,000,000, with leading zeros (R11.2d).
     */
    fun code(request: ByteArray): String {
        val mac = GroupCrypto.hmac(derive(bytes, "rockgel/invite/code"), request)
        val number = ((mac[0].toLong() and 0xFF) shl 24) or ((mac[1].toLong() and 0xFF) shl 16) or
                ((mac[2].toLong() and 0xFF) shl 8) or (mac[3].toLong() and 0xFF)
        return (number % 1_000_000).toString().padStart(6, '0')
    }

    companion object {
        fun generate() = InviteSecret(GroupCrypto.randomBytes(SECRET_BYTES))
    }
}

const val SECRET_BYTES = 32
/** Member ids, device ids and reader ids. */
const val ID_BYTES = 16
