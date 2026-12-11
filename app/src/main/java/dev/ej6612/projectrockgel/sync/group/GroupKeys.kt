package dev.ej6612.projectrockgel.sync.group

import dev.ej6612.projectrockgel.sync.group.GroupCrypto.derive

/*
 * The values each phone derives from its secrets (docs/sync-protocol.md,
 * "Keys"). A shared secret only sets a mailbox's address and encrypts what
 * is in it; access to the server is always this phone's own key.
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
 * This phone's own secret `P`, which never leaves it. Every phone has its
 * own server access key (R11.8b), so one phone's access can be taken away
 * without touching anyone else's.
 */
class PhoneSecret(val bytes: ByteArray) {
    init {
        require(bytes.size == SECRET_BYTES)
    }

    /** Access to the group mailbox and vendor mailboxes. */
    val phoneKey: ByteArray = derive(bytes, "rockgel/phone/access")
    /** Its personal inbox, where a new group secret arrives after a removal. */
    val inboxId: ByteArray = derive(bytes, "rockgel/inbox/mailbox")
    /** Owns the inbox. */
    val inboxKey: ByteArray = derive(bytes, "rockgel/inbox/access")
    /** Shared with the group, so other members can send to the inbox. */
    val inboxSendKey: ByteArray = derive(bytes, "rockgel/inbox/send")

    /** `SHA-256` of the phone key, the form other phones and the server know it by. */
    val phoneKeyHash: ByteArray get() = GroupCrypto.sha256(phoneKey)

    companion object {
        fun generate() = PhoneSecret(GroupCrypto.randomBytes(SECRET_BYTES))
    }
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
/** Member ids and reader ids. */
const val ID_BYTES = 16
