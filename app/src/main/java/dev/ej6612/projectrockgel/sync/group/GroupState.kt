// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync.group

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import java.security.PrivateKey

/**
 * Everything this device keeps about its sync group. Stored encrypted with a
 * Keystore key on Android (it holds the group secret and private keys).
 *
 * @property myId the member id (16 bytes, base64url).
 * @property deviceId this device's id; for a member with no account (a
 *   viewer), the same as [myId].
 * @property signingPrivate the member's identity ECDSA private key, PKCS#8, base64url.
 * @property agreementPrivate the member's identity ECDH private key.
 * @property deviceSigningPrivate this device's own signing key; for a viewer, the identity key.
 * @property accountId the member's account, for partners and the coordinator; null for a viewer.
 * @property deviceSecret `P`, whose device key is this device's server access.
 * @property inboxSecret `I`, which sets the member's personal inbox.
 * @property groupSecret `G` for [epoch] (not for vendors).
 * @property groupReader this device's reader id on the group mailbox.
 * @property inboxReader this device's reader id on the member's inbox.
 * @property groupAfter the last group mailbox message handled.
 * @property inboxAfter the last inbox message handled.
 * @property sentUpToSeq this device's own changes up to this change number
 *   have been sent (see [PlanData.localChanges]).
 * @property weddingDateSent the wedding date's change time last sent or received.
 * @property invites the open invites, this phone's and other members' (R11.1b).
 * @property myInvites invites this phone made, with their secrets.
 * @property lastSyncAt when the last online sync finished, milliseconds since 1970.
 * @property left members who said they are leaving, until a partner removes them.
 * @property removal a removal this phone started and hasn't finished.
 * @property deviceAnnounced false on a device that signed in to an account
 *   already in the team, until it has told the team ("Signing in on a new device").
 * @property inKeyring the team is in the account's keyring.
 * @property removed true once this device finds it is no longer in the group:
 *   it stops syncing. [endReason] says why.
 * @property cloudVersion the team cloud version this device last read or
 *   wrote, the base of its next update (R11.7b); 0 for none yet.
 * @property cloudPending this device sent changes the team cloud doesn't
 *   have yet: it updates it at its next sync.
 * @property cloudToLoad the plan is to be loaded from the team cloud: after
 *   joining, signing in, a new epoch, or missed messages (R11.7c).
 * @property earlierSecrets on a partner's device, the earlier epochs'
 *   secrets that a team cloud backup still needs (R11.7g).
 * @property earlierCheckedAt when [earlierSecrets] was last checked against the backups.
 * @property restoredDay the day of the backup a partner last restored, to
 *   tell the user; null once seen.
 * @property lastSeen the largest stamp applied from the group, sent in a Wi-Fi `hello`.
 * @property previousSecret `G` of the epoch before this one, kept for 30
 *   days after a new one ([previousUntil]) to find, over Wi-Fi, members
 *   who missed it, and pass it on from [rekeyBundle] (R13.5c).
 * @property rekeyFollowUp after a new epoch, this phone's open invites are
 *   still to be told to the group again, and the inbox send key replaced:
 *   done at the next online sync (a new epoch can arrive over Wi-Fi).
 */
@Serializable
data class GroupState(
    val group: GroupRecord,
    val myId: String,
    val deviceId: String,
    val role: Role,
    val signingPrivate: String,
    val signingPublic: String,
    val agreementPrivate: String,
    val agreementPublic: String,
    val deviceSigningPrivate: String,
    val deviceSigningPublic: String,
    val accountId: String? = null,
    val deviceSecret: String? = null,
    val inboxSecret: String? = null,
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
    val deviceAnnounced: Boolean = true,
    val inKeyring: Boolean = false,
    val removed: Boolean = false,
    val endReason: EndReason? = null,
    val cloudVersion: Long = 0,
    val cloudPending: Boolean = false,
    val cloudToLoad: Boolean = false,
    val earlierSecrets: List<EarlierSecret> = emptyList(),
    val earlierCheckedAt: Long = 0,
    val restoredDay: String? = null,
    val lastSeen: Stamp? = null,
    val previousSecret: String? = null,
    val previousUntil: Long = 0,
    val rekeyBundle: RekeyBundlePayload? = null,
    val rekeyFollowUp: Boolean = false,
    /**
     * This phone's own name as the team last heard it from here: null until
     * the first sync, so the name typed when joining stays (R11.5a).
     */
    val profileName: String? = null
) {
    @Transient private var signingKeyCache: PrivateKey? = null
    @Transient private var deviceKeyCache: PrivateKey? = null
    @Transient private var agreementKeyCache: PrivateKey? = null

    val me: Member? get() = roster.firstOrNull { it.id == myId }
    val myIdBytes: ByteArray get() = GroupCrypto.unb64(myId, ID_BYTES)
    val deviceIdBytes: ByteArray get() = GroupCrypto.unb64(deviceId, ID_BYTES)

    /** The member's identity signing key, which vouches for its devices. */
    val signingKey: PrivateKey
        get() = signingKeyCache ?: GroupCrypto.privateKey(GroupCrypto.unb64(signingPrivate)).also { signingKeyCache = it }
    val deviceSigningKey: PrivateKey
        get() = deviceKeyCache ?: GroupCrypto.privateKey(GroupCrypto.unb64(deviceSigningPrivate)).also { deviceKeyCache = it }
    val agreementKey: PrivateKey
        get() = agreementKeyCache ?: GroupCrypto.privateKey(GroupCrypto.unb64(agreementPrivate)).also { agreementKeyCache = it }
    val agreementPublicBytes: ByteArray get() = GroupCrypto.unb64(agreementPublic)
    val device: DeviceSecret? get() = deviceSecret?.let { DeviceSecret(GroupCrypto.unb64(it, SECRET_BYTES)) }
    val inbox: InboxSecret? get() = inboxSecret?.let { InboxSecret(GroupCrypto.unb64(it, SECRET_BYTES)) }
    val secret: GroupSecret? get() = groupSecret?.let { GroupSecret(GroupCrypto.unb64(it, SECRET_BYTES)) }

    /** Signs what this device sends. */
    val signer: Envelopes.Signer get() = Envelopes.Signer(myIdBytes, deviceIdBytes, deviceSigningKey)

    fun member(id: String): Member? = roster.firstOrNull { it.id == id }

    /** The other partner, shown as "Paired with [name]" (R11.5a). */
    val otherPartner: Member? get() = roster.firstOrNull { it.role == Role.Partner && it.id != myId }

    /** Open invites that haven't expired, as of [now]. */
    fun liveInvites(now: Long): List<OpenInvite> = invites.filter { it.expiresAt > now }

    /** This team as the account's keyring holds it. */
    fun keyringTeam(): KeyringTeam =
        KeyringTeam(
            group = group,
            server = group.server,
            role = role,
            memberId = myId,
            secret = groupSecret,
            epoch = epoch,
            earlierSecrets = if (role == Role.Partner) earlierSecrets else emptyList()
        )

    /** The previous epoch's secret, while it is still looked for over Wi-Fi. */
    fun previous(now: Long): GroupSecret? =
        previousSecret?.takeIf { previousUntil > now }?.let { GroupSecret(GroupCrypto.unb64(it, SECRET_BYTES)) }
}

/** Why a device stopped syncing with its team. */
@Serializable
enum class EndReason {
    /** A partner removed this member (a viewer's key was then forgotten: 401), or the member left on another device. */
    Removed,
    /**
     * The group mailbox is gone (404) and no new secret came: this member
     * was removed (the old mailbox is deleted), or the team's data was
     * deleted from the server (R12.7e). The device can't tell which.
     */
    Gone,
    /** This device was signed out of its account (R12.4e). */
    SignedOut,
    /** The member left on this device. */
    Left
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
 * @property readers the reader id registered on the new mailbox for each
 *   remaining member's devices: by member id, then by device id.
 * @property created the new mailbox exists, with grants and readers.
 * @property rekeys the inbox messages sent so far, by member id, base64url.
 * @property switched this phone has moved to the new epoch.
 * @property cloudUploaded the team cloud, for the new epoch, is on the new mailbox.
 * @property cloudMoved the old mailbox's team cloud backups are moved to the new one.
 * @property announced the rekey bundle is on the new mailbox.
 */
@Serializable
data class PendingRemoval(
    val removed: List<String>,
    val oldSecret: String,
    val secret: String,
    val epoch: Int,
    val roster: List<Member>,
    val readers: Map<String, Map<String, String>>,
    val created: Boolean = false,
    val rekeys: Map<String, String> = emptyMap(),
    val switched: Boolean = false,
    val cloudUploaded: Boolean = false,
    val cloudMoved: Boolean = false,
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
 * A join in progress on the joining device, kept so it survives the app
 * closing while the inviter decides (R11.2d: either phone can repeat its step).
 *
 * @property accountId the joiner's account; null for a viewer.
 * @property request the exact encrypted join request bytes, base64url, so a
 *   repeat sends the same bytes and both phones keep the same code.
 */
@Serializable
data class PendingJoin(
    val server: String,
    val secret: String,
    val role: Role,
    val name: String,
    val myId: String,
    val deviceId: String,
    val signingPrivate: String,
    val signingPublic: String,
    val agreementPrivate: String,
    val agreementPublic: String,
    val deviceSigningPrivate: String,
    val deviceSigningPublic: String,
    val accountId: String? = null,
    val deviceSecret: String,
    val inboxSecret: String,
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
    /** This device's id (16 bytes, base64url), which it stamps its own changes with. */
    suspend fun deviceId(): String

    /**
     * Changes made on this phone after change number [afterSeq], and the
     * current wedding date.
     */
    suspend fun localChanges(afterSeq: Long): LocalChanges

    /** The whole plan, with its tombstones: for the team cloud and Wi-Fi snapshots. */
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

    /**
     * The member's own name from the team, for a phone that has none yet:
     * a new phone signed in to an account already in a team (R12.4b).
     */
    suspend fun fillMyName(name: String) {}
}

/** @property upToSeq the newest change number included. */
class LocalChanges(val changes: List<ItemChange>, val weddingDate: WeddingDateValue?, val upToSeq: Long)
