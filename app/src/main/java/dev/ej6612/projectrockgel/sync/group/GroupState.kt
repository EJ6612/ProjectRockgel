package dev.ej6612.projectrockgel.sync.group

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import java.security.PrivateKey

/**
 * Everything this phone keeps about its sync group. Stored encrypted with a
 * Keystore key on Android (it holds the group secret and private keys).
 *
 * @property myId this phone's member id (16 bytes, base64url).
 * @property signingPrivate this phone's ECDSA private key, PKCS#8, base64url.
 * @property phoneSecret `P` (server-first groups).
 * @property groupSecret `G` for [epoch] (not for vendors).
 * @property groupReader this phone's reader id on the group mailbox.
 * @property inboxReader this phone's reader id on its own inbox.
 * @property groupAfter the last group mailbox message handled.
 * @property inboxAfter the last inbox message handled.
 * @property sentUpToSeq this phone's own changes up to this change number
 *   have been sent (see [PlanData.localChanges]).
 * @property weddingDateSent the wedding date's change time last sent or received.
 * @property invites the open invites, this phone's and other members' (R11.1b).
 * @property myInvites invites this phone made, with their secrets.
 * @property lastSyncAt when the last online sync finished, milliseconds since 1970.
 * @property left members who said they are leaving, until a partner removes them.
 * @property removal a removal this phone started and hasn't finished.
 * @property removed true once this phone finds it is no longer in the group
 *   (removed, or its group was deleted): it stops syncing.
 */
@Serializable
data class GroupState(
    val group: GroupRecord,
    val myId: String,
    val role: Role,
    val signingPrivate: String,
    val signingPublic: String,
    val agreementPrivate: String,
    val agreementPublic: String,
    val phoneSecret: String? = null,
    val groupSecret: String? = null,
    val epoch: Int = 1,
    val roster: List<Member> = emptyList(),
    val groupReader: String? = null,
    val inboxReader: String? = null,
    val groupAfter: Long = 0,
    val inboxAfter: Long = 0,
    val sentUpToSeq: Long = 0,
    val weddingDateSent: Long = 0,
    val invites: List<OpenInvite> = emptyList(),
    val myInvites: List<MyInvite> = emptyList(),
    val lastSyncAt: Long = 0,
    val left: List<String> = emptyList(),
    val removal: PendingRemoval? = null,
    val removed: Boolean = false
) {
    @Transient private var signingKeyCache: PrivateKey? = null
    @Transient private var agreementKeyCache: PrivateKey? = null

    val me: Member? get() = roster.firstOrNull { it.id == myId }
    val myIdBytes: ByteArray get() = GroupCrypto.unb64(myId, ID_BYTES)
    val signingKey: PrivateKey
        get() = signingKeyCache ?: GroupCrypto.privateKey(GroupCrypto.unb64(signingPrivate)).also { signingKeyCache = it }
    val agreementKey: PrivateKey
        get() = agreementKeyCache ?: GroupCrypto.privateKey(GroupCrypto.unb64(agreementPrivate)).also { agreementKeyCache = it }
    val agreementPublicBytes: ByteArray get() = GroupCrypto.unb64(agreementPublic)
    val phone: PhoneSecret? get() = phoneSecret?.let { PhoneSecret(GroupCrypto.unb64(it, SECRET_BYTES)) }
    val secret: GroupSecret? get() = groupSecret?.let { GroupSecret(GroupCrypto.unb64(it, SECRET_BYTES)) }

    fun member(id: String): Member? = roster.firstOrNull { it.id == id }

    /** The other partner, shown as "Paired with [name]" (R11.5a). */
    val otherPartner: Member? get() = roster.firstOrNull { it.role == Role.Partner && it.id != myId }

    /** Open invites that haven't expired, as of [now]. */
    fun liveInvites(now: Long): List<OpenInvite> = invites.filter { it.expiresAt > now }
}

/**
 * A removal in progress on the remover's phone ("Removing a member"). Every
 * step is saved as it is done, so a removal cut short carries on at the
 * next sync, with the same new secret.
 *
 * @property removed the member ids being removed.
 * @property oldSecret `G` of the epoch being left, whose mailbox is deleted last.
 * @property secret `G'`.
 * @property roster the new member list.
 * @property readers each remaining member's reader id on the new mailbox, by member id.
 * @property created the new mailbox exists, with grants and readers.
 * @property rekeys the inbox messages sent so far, by member id, base64url.
 * @property switched this phone has moved to the new epoch.
 * @property announced the snapshot and rekey bundle are on the new mailbox.
 */
@Serializable
data class PendingRemoval(
    val removed: List<String>,
    val oldSecret: String,
    val secret: String,
    val epoch: Int,
    val roster: List<Member>,
    val readers: Map<String, String>,
    val created: Boolean = false,
    val rekeys: Map<String, String> = emptyMap(),
    val switched: Boolean = false,
    val announced: Boolean = false
)

/** An open invite, counted toward the role limits until it closes or expires (R11.1b). */
@Serializable
data class OpenInvite(val id: String, val role: Role, val vendorId: String? = null, val expiresAt: Long)

/**
 * An invite this phone made.
 *
 * @property secret `S`, base64url, so the link can be shown again.
 * @property expiresAt milliseconds since 1970.
 * @property reader the reader id registered for the joiner on the group
 *   mailbox, so it misses no message sent while it collects the welcome.
 * @property welcome the sealed welcome once approving has started, kept so
 *   a lost answer can be repeated with the same bytes.
 * @property member the new member, once the server has the approval; the
 *   rest of approving (telling the group, the snapshot) is then finished,
 *   or retried at the next sync.
 */
@Serializable
data class MyInvite(
    val secret: String,
    val role: Role,
    val expiresAt: Long,
    val vendorId: String? = null,
    val reader: String? = null,
    val welcome: String? = null,
    val member: Member? = null
) {
    val inviteSecret: InviteSecret get() = InviteSecret(GroupCrypto.unb64(secret, SECRET_BYTES))
    val id: String get() = GroupCrypto.b64(inviteSecret.id)
}

/**
 * A join in progress on the joining phone, kept so it survives the app
 * closing while the inviter decides (R11.2d: either phone can repeat its step).
 *
 * @property request the exact encrypted join request bytes, base64url, so a
 *   repeat sends the same bytes and both phones keep the same code.
 */
@Serializable
data class PendingJoin(
    val server: String,
    val secret: String,
    val name: String,
    val myId: String,
    val signingPrivate: String,
    val signingPublic: String,
    val agreementPrivate: String,
    val agreementPublic: String,
    val phoneSecret: String,
    val inboxReader: String,
    val request: String,
    val code: String
) {
    val inviteSecret: InviteSecret get() = InviteSecret(GroupCrypto.unb64(secret, SECRET_BYTES))
}

/**
 * The plan's data, as group sync sees it. On Android this is Room and
 * DataStore (see RoomPlanData); in tests, a map.
 */
interface PlanData {
    /** This phone's member id, which it also stamps its own changes with. */
    suspend fun memberId(): String

    /**
     * Changes made on this phone after change number [afterSeq], and the
     * current wedding date.
     */
    suspend fun localChanges(afterSeq: Long): LocalChanges

    /** The whole plan, for a snapshot. */
    suspend fun snapshot(): LocalChanges

    /**
     * Saves the changes that are newer than this phone's version of each
     * item ("the most recent change is kept", R11.4e).
     *
     * @return how many items changed.
     */
    suspend fun apply(changes: List<ItemChange>, weddingDate: WeddingDateValue?): Int

    /** The name of the person using this phone. */
    suspend fun myName(): String

    /** Another partner's own name, which replaces the one typed on this phone (R11.5a). */
    suspend fun setPartnerName(name: String)
}

/** @property upToSeq the newest change number included. */
class LocalChanges(val changes: List<ItemChange>, val weddingDate: WeddingDateValue?, val upToSeq: Long)
