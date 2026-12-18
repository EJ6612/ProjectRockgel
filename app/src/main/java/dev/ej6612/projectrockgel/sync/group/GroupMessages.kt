// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync.group

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/*
 * The JSON that group sync's phones exchange (docs/sync-protocol.md,
 * "Message formats"). Binary values are unpadded base64url. Unknown fields
 * are ignored, and a message of an unknown type is skipped, so a newer app
 * can add to them.
 */

/** Lenient JSON shared by every group sync message. */
val groupJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
    classDiscriminator = "type"
}

/** A member's role in the group (SRS R11.1a). */
@Serializable
enum class Role {
    @SerialName("partner") Partner,
    @SerialName("coordinator") Coordinator,
    @SerialName("viewer") Viewer,
    @SerialName("vendor") Vendor;

    /** Partners and the Day-of Coordinator edit the plan; viewers and vendors only read it (R11.1d). */
    val canEdit: Boolean get() = this == Partner || this == Coordinator
}

/** The group's sync method, fixed when it is created (R11.1e). */
@Serializable
enum class SyncMethod {
    /** Online sync through the server, with Wi-Fi sync as a backup. */
    @SerialName("server") ServerFirst,
    /** Wi-Fi sync only; never uses a server. */
    @SerialName("wifi") WifiOnly
}

/**
 * The group record, carried by every welcome and snapshot. Nothing can
 * change it once the group exists.
 *
 * @property server the group's server; null for a Wi-Fi-only group.
 * @property createdAt milliseconds since 1970.
 */
@Serializable
data class GroupRecord(
    val method: SyncMethod,
    val server: String? = null,
    val createdAt: Long
)

/**
 * One entry of the roster, the group's member list ("The roster").
 *
 * @property id the member id, 16 bytes.
 * @property signingPub its identity ECDSA P-256 public key, X.509 DER.
 * @property agreementPub its identity ECDH P-256 public key, X.509 DER.
 * @property devices its devices; for a member with no account, one device
 *   whose id is the member id and whose key is the identity key. Empty for a vendor.
 * @property accountId its account on the server (partners, coordinator, vendors).
 * @property deviceKeyHash SHA-256 of a viewer's device key.
 * @property inboxId its personal inbox (server-first groups, not vendors).
 * @property inboxSendKey lets other members send to that inbox, for the current epoch.
 * @property vendorId for a vendor account, the vendor in Vendors it is linked to, if any (R11.3a).
 */
@Serializable
data class Member(
    val id: String,
    val role: Role,
    val name: String,
    val signingPub: String,
    val agreementPub: String,
    val devices: List<MemberDevice> = emptyList(),
    val accountId: String? = null,
    val deviceKeyHash: String? = null,
    val inboxId: String? = null,
    val inboxSendKey: String? = null,
    val vendorId: String? = null
) {
    fun device(id: String): MemberDevice? = devices.firstOrNull { it.id == id }

    /**
     * The signing key of device [deviceId], if it is one of this member's
     * and is vouched for: by a certificate made with the member's identity
     * key, or, with no certificate, by being the member's own single device.
     */
    fun deviceSigningKey(deviceId: String): ByteArray? {
        val device = device(deviceId) ?: return null
        return if (device.isValidFor(this)) GroupCrypto.unb64(device.signingPub) else null
    }
}

/**
 * One of a member's devices ("Device ids, keys and certificates").
 *
 * @property cert the certificate's exact JSON bytes, base64url ([DeviceCert]).
 * @property certSig ECDSA(identity signing key, "rockgel/device-cert/v1" || cert bytes), base64url.
 */
@Serializable
data class MemberDevice(
    val id: String,
    val signingPub: String,
    val cert: String? = null,
    val certSig: String? = null
) {
    /** True if [member]'s identity key vouches for this device. */
    fun isValidFor(member: Member): Boolean {
        if (cert == null || certSig == null) return id == member.id && signingPub == member.signingPub
        return try {
            val bytes = GroupCrypto.unb64(cert)
            val parsed = bytes.fromJsonBytes(DeviceCert.serializer())
            parsed.member == member.id && parsed.device == id && parsed.signingPub == signingPub &&
                    GroupCrypto.verify(GroupCrypto.unb64(member.signingPub), DeviceCert.LABEL + bytes, GroupCrypto.unb64(certSig))
        } catch (e: GroupProtocolException) {
            false
        }
    }

    companion object {
        /** A device of [memberId], with a certificate signed by the member's identity key. */
        fun certified(
            memberId: String, deviceId: String, signingPub: String, identityKey: java.security.PrivateKey, issued: Long
        ): MemberDevice {
            val cert = DeviceCert(memberId, deviceId, signingPub, issued).toJsonBytes(DeviceCert.serializer())
            val sig = GroupCrypto.sign(identityKey, DeviceCert.LABEL + cert)
            return MemberDevice(deviceId, signingPub, GroupCrypto.b64(cert), GroupCrypto.b64(sig))
        }
    }
}

/** A device certificate: ties device [device] and its signing key to member [member]. @property issued milliseconds since 1970. */
@Serializable
data class DeviceCert(val member: String, val device: String, val signingPub: String, val issued: Long) {
    companion object {
        val LABEL = "rockgel/device-cert/v1".toByteArray(Charsets.US_ASCII)
    }
}

/**
 * A hybrid logical clock stamp, `[wallMillis, counter, deviceId]` on the
 * wire, compared in that order ("Changes and conflicts"). The larger stamp
 * wins, so every phone keeps the same version of an item (R11.4e). The
 * member who made the change is the owner of [deviceId].
 */
@Serializable(with = StampSerializer::class)
data class Stamp(val wallMillis: Long, val counter: Long, val deviceId: String) : Comparable<Stamp> {
    override fun compareTo(other: Stamp): Int =
        compareValuesBy(this, other, Stamp::wallMillis, Stamp::counter, Stamp::deviceId)
}

/** Writes a [Stamp] as the JSON array `[wallMillis, counter, "memberId"]`. */
object StampSerializer : KSerializer<Stamp> {
    private val delegate = ListSerializer(JsonElement.serializer())
    override val descriptor: SerialDescriptor = delegate.descriptor

    override fun serialize(encoder: Encoder, value: Stamp) {
        val json = encoder as? JsonEncoder ?: throw SerializationException("JSON only")
        json.encodeJsonElement(
            JsonArray(listOf(JsonPrimitive(value.wallMillis), JsonPrimitive(value.counter), JsonPrimitive(value.deviceId)))
        )
    }

    override fun deserialize(decoder: Decoder): Stamp {
        val json = decoder as? JsonDecoder ?: throw SerializationException("JSON only")
        val array = json.decodeJsonElement() as? JsonArray ?: throw SerializationException("A stamp is an array")
        if (array.size != 3) throw SerializationException("A stamp has 3 parts")
        return try {
            Stamp(
                array[0].jsonPrimitive.long,
                array[1].jsonPrimitive.long,
                array[2].jsonPrimitive.contentOrNull ?: throw SerializationException("No device id")
            )
        } catch (e: IllegalArgumentException) {
            throw SerializationException("Bad stamp", e)
        }
    }
}

/**
 * One item's latest state.
 *
 * @property op "upsert" with the complete [row], or "delete".
 * @property table the item's type, e.g. "events".
 * @property key its id, or its columns joined with "|" for a link or a checklist date.
 * @property row its fields, in the backup format (docs/backup-format.md); null for a delete.
 */
@Serializable
data class ItemChange(
    val op: String,
    val table: String,
    val key: String,
    val stamp: Stamp,
    val row: JsonObject? = null
) {
    val deleted: Boolean get() = op == OP_DELETE

    companion object {
        const val OP_UPSERT = "upsert"
        const val OP_DELETE = "delete"
    }
}

/** The wedding date and when it last changed (R11.4e). @property date ISO, e.g. "2027-04-17". */
@Serializable
data class WeddingDateValue(val date: String?, val stamp: Stamp)

/** What a group message carries ("Message types"). */
@Serializable
sealed interface Payload

/** A batch of item changes, and the wedding date if it changed. */
@Serializable
@SerialName("changes")
data class ChangesPayload(
    val changes: List<ItemChange> = emptyList(),
    val weddingDate: WeddingDateValue? = null
) : Payload

/**
 * A roster change ("The roster").
 *
 * @property action "add", "update" (a member's own name or inbox send key),
 *   "remove", "device-add" or "device-remove". A member removing themselves
 *   is leaving ("Leaving"): the next partner's phone to sync then removes
 *   them with a new group secret.
 * @property member the member, for "add", "update" and "remove"; for the
 *   device changes, the member id.
 * @property device for "device-add", the new device; for "device-remove", its id.
 */
@Serializable
@SerialName("roster")
data class RosterPayload(val action: String, val member: JsonElement, val device: JsonElement? = null) : Payload {

    /** The member, for "add", "update" and "remove". */
    val memberEntry: Member? get() = runCatching { groupJson.decodeFromJsonElement(Member.serializer(), member) }.getOrNull()

    /** The member id, for the device changes. */
    val memberId: String? get() = (member as? JsonPrimitive)?.takeIf { it.isString }?.content

    val addedDevice: MemberDevice? get() =
        device?.let { runCatching { groupJson.decodeFromJsonElement(MemberDevice.serializer(), it) }.getOrNull() }

    val removedDeviceId: String? get() = (device as? JsonPrimitive)?.takeIf { it.isString }?.content

    companion object {
        const val ADD = "add"
        const val UPDATE = "update"
        const val REMOVE = "remove"
        const val DEVICE_ADD = "device-add"
        const val DEVICE_REMOVE = "device-remove"

        fun of(action: String, member: Member) =
            RosterPayload(action, groupJson.encodeToJsonElement(Member.serializer(), member))

        fun deviceAdd(memberId: String, device: MemberDevice) =
            RosterPayload(DEVICE_ADD, JsonPrimitive(memberId), groupJson.encodeToJsonElement(MemberDevice.serializer(), device))

        fun deviceRemove(memberId: String, deviceId: String) =
            RosterPayload(DEVICE_REMOVE, JsonPrimitive(memberId), JsonPrimitive(deviceId))
    }
}

/**
 * The whole plan and roster: the team cloud's content (R11.7), and sent
 * over Wi-Fi to a member that has been away a long time (R13.4).
 *
 * @property items every item, as an `upsert`.
 * @property tombstones the deletions still kept, as a `delete`.
 * @property changes an older app's single list of both, still read.
 */
@Serializable
@SerialName("snapshot")
data class SnapshotPayload(
    val group: GroupRecord,
    val epoch: Int,
    val roster: List<Member>,
    val items: List<ItemChange> = emptyList(),
    val tombstones: List<ItemChange> = emptyList(),
    val weddingDate: WeddingDateValue? = null,
    val changes: List<ItemChange>? = null
) : Payload {
    /** Every item and tombstone. */
    val allChanges: List<ItemChange> get() = items + tombstones + changes.orEmpty()

    companion object {
        /** A snapshot of [changes], split into items and tombstones. */
        fun of(group: GroupRecord, epoch: Int, roster: List<Member>, changes: List<ItemChange>, weddingDate: WeddingDateValue?) =
            SnapshotPayload(
                group = group,
                epoch = epoch,
                roster = roster,
                items = changes.filterNot { it.deleted },
                tombstones = changes.filter { it.deleted },
                weddingDate = weddingDate
            )
    }
}

/**
 * A partner restored a team cloud backup (R11.7f): every member loads team
 * cloud [version], which replaces their plan.
 *
 * @property day the backup's day, e.g. "2026-12-17", to show.
 */
@Serializable
@SerialName("restore")
data class RestorePayload(val day: String, val version: Long) : Payload

/**
 * An invite opened or closed, so it counts toward the role limits (R11.1b).
 *
 * @property state "open" or "closed".
 * @property id the invite id, HKDF(S, "rockgel/invite/id").
 * @property expiresAt milliseconds since 1970.
 */
@Serializable
@SerialName("invite")
data class InvitePayload(
    val state: String,
    val id: String,
    val role: Role,
    val vendorId: String? = null,
    val expiresAt: Long
) : Payload {
    companion object {
        const val OPEN = "open"
        const val CLOSED = "closed"
    }
}

/**
 * A new group secret after a member was removed (R11.6f, "Removing a
 * member"), sent to each remaining member's inbox, signed by the remover.
 *
 * @property secret `G'`, base64url.
 * @property epoch the new epoch.
 * @property roster the new member list.
 * @property readers the reader id the remover registered on the new group
 *   mailbox for each of the recipient's devices, by device id, so they miss
 *   nothing sent there before they switch.
 */
@Serializable
@SerialName("rekey")
data class RekeyPayload(
    val secret: String,
    val epoch: Int,
    val roster: List<Member>,
    val readers: Map<String, String> = emptyMap()
) : Payload

/**
 * Every remaining member's `rekey`, as the exact inbox message sent to them,
 * on the new group mailbox: kept for passing on over Wi-Fi to a member who
 * missed theirs (R13.5c).
 */
@Serializable
@SerialName("rekey-bundle")
data class RekeyBundlePayload(val epoch: Int, val rekeys: List<SealedRekey>) : Payload

/** @property sealed the inbox message sent to [member], base64url. */
@Serializable
data class SealedRekey(val member: String, val sealed: String)

/** A partner's choice to keep online sync on for 30 more days (R11.4f). */
@Serializable
@SerialName("sync-extend")
data class SyncExtendPayload(val stamp: Stamp) : Payload

/**
 * Reads a payload. Null for a type this app doesn't know, which a newer app
 * may send; the message is then skipped.
 *
 * @throws GroupProtocolException if it isn't valid JSON or a known type is malformed.
 */
fun decodePayload(bytes: ByteArray): Payload? {
    val element = try {
        groupJson.parseToJsonElement(bytes.decodeToString())
    } catch (e: SerializationException) {
        throw GroupProtocolException("Not JSON", e)
    }
    val type = (element as? JsonObject)?.get("type")?.jsonPrimitive?.contentOrNull
        ?: throw GroupProtocolException("No type")
    if (type !in KNOWN_TYPES) return null
    return try {
        groupJson.decodeFromJsonElement(Payload.serializer(), element)
    } catch (e: SerializationException) {
        throw GroupProtocolException("Bad $type message", e)
    } catch (e: IllegalArgumentException) {
        throw GroupProtocolException("Bad $type message", e)
    }
}

fun encodePayload(payload: Payload): ByteArray =
    groupJson.encodeToString(Payload.serializer(), payload).toByteArray(Charsets.UTF_8)

private val KNOWN_TYPES = setOf("changes", "roster", "snapshot", "restore", "invite", "sync-extend", "rekey", "rekey-bundle")

// ---- Joining ----

/**
 * What a joining device sends, encrypted with the invite key
 * (docs/sync-protocol.md, "The request"). For an account, [accountId] and
 * [device]; for a viewer, [deviceKeyHash]. The device key itself never
 * leaves the device.
 */
@Serializable
data class JoinRequest(
    val name: String,
    val memberId: String,
    val identitySigningPub: String,
    val identityAgreementPub: String,
    val accountId: String? = null,
    val deviceKeyHash: String? = null,
    val device: MemberDevice? = null,
    val inboxId: String? = null,
    val inboxSendKey: String? = null
)

/**
 * The welcome, sealed to the joiner's agreement key ("The answer").
 *
 * @property secret `G`, for a partner, coordinator or viewer.
 * @property epoch the group's current epoch.
 * @property roster the member list, the joiner included.
 * @property reader the reader id the inviter registered for the joiner on
 *   the group mailbox, so no message is lost before the joiner first syncs.
 */
@Serializable
data class Welcome(
    val role: Role,
    val group: GroupRecord,
    val server: String? = null,
    val secret: String? = null,
    val epoch: Int = 1,
    val roster: List<Member> = emptyList(),
    val reader: String? = null
)

/** Encodes any of these messages as UTF-8 JSON. */
fun <T> T.toJsonBytes(serializer: KSerializer<T>): ByteArray =
    groupJson.encodeToString(serializer, this).toByteArray(Charsets.UTF_8)

/** @throws GroupProtocolException if [this] isn't a valid message of that kind. */
fun <T> ByteArray.fromJsonBytes(serializer: KSerializer<T>): T = try {
    groupJson.decodeFromString(serializer, decodeToString())
} catch (e: SerializationException) {
    throw GroupProtocolException("Bad message", e)
} catch (e: IllegalArgumentException) {
    throw GroupProtocolException("Bad message", e)
}
