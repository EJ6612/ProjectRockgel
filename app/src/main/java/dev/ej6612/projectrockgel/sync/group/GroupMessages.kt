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
 * @property signingPub its ECDSA P-256 public key, X.509 DER.
 * @property agreementPub its ECDH P-256 public key, X.509 DER.
 * @property phoneKeyHash SHA-256 of its phone key (server-first groups).
 * @property inboxId its personal inbox (server-first groups, not vendors).
 * @property inboxSendKey lets other members send to that inbox.
 * @property vendorId for a vendor account, the vendor in Vendors it is linked to, if any (R11.3a).
 */
@Serializable
data class Member(
    val id: String,
    val role: Role,
    val name: String,
    val signingPub: String,
    val agreementPub: String,
    val phoneKeyHash: String? = null,
    val inboxId: String? = null,
    val inboxSendKey: String? = null,
    val vendorId: String? = null
)

/**
 * A hybrid logical clock stamp, `[wallMillis, counter, memberId]` on the
 * wire, compared in that order ("Changes and conflicts"). The larger stamp
 * wins, so every phone keeps the same version of an item (R11.4e).
 */
@Serializable(with = StampSerializer::class)
data class Stamp(val wallMillis: Long, val counter: Long, val memberId: String) : Comparable<Stamp> {
    override fun compareTo(other: Stamp): Int =
        compareValuesBy(this, other, Stamp::wallMillis, Stamp::counter, Stamp::memberId)
}

/** Writes a [Stamp] as the JSON array `[wallMillis, counter, "memberId"]`. */
object StampSerializer : KSerializer<Stamp> {
    private val delegate = ListSerializer(JsonElement.serializer())
    override val descriptor: SerialDescriptor = delegate.descriptor

    override fun serialize(encoder: Encoder, value: Stamp) {
        val json = encoder as? JsonEncoder ?: throw SerializationException("JSON only")
        json.encodeJsonElement(
            JsonArray(listOf(JsonPrimitive(value.wallMillis), JsonPrimitive(value.counter), JsonPrimitive(value.memberId)))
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
                array[2].jsonPrimitive.contentOrNull ?: throw SerializationException("No member id")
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
 * @property action "add", "update" (a member's own name or inbox send key) or
 *   "remove". A member removing themselves is leaving ("Leaving"): the next
 *   partner's phone to sync then removes them with a new group secret.
 */
@Serializable
@SerialName("roster")
data class RosterPayload(val action: String, val member: Member) : Payload {
    companion object {
        const val ADD = "add"
        const val UPDATE = "update"
        const val REMOVE = "remove"
    }
}

/** The whole plan and roster, so a new member doesn't wait for the group's history. */
@Serializable
@SerialName("snapshot")
data class SnapshotPayload(
    val group: GroupRecord,
    val epoch: Int,
    val roster: List<Member>,
    val changes: List<ItemChange>,
    val weddingDate: WeddingDateValue? = null,
    val part: Int = 1,
    val parts: Int = 1
) : Payload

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
 * @property reader the reader id the remover registered for the recipient
 *   on the new group mailbox, so it misses nothing sent there before it
 *   switches.
 */
@Serializable
@SerialName("rekey")
data class RekeyPayload(
    val secret: String,
    val epoch: Int,
    val roster: List<Member>,
    val reader: String? = null
) : Payload

/**
 * Every remaining member's `rekey`, as the exact inbox message sent to them,
 * on the new group mailbox: kept for passing on over Wi-Fi to a member who
 * missed theirs (R12.5c).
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

private val KNOWN_TYPES = setOf("changes", "roster", "snapshot", "invite", "sync-extend", "rekey", "rekey-bundle")

// ---- Joining ----

/**
 * What a joining phone sends, encrypted with the invite key (docs/sync-protocol.md, "The request").
 * The phone key itself never leaves the phone: only its hash.
 */
@Serializable
data class JoinRequest(
    val name: String,
    val memberId: String,
    val signingPub: String,
    val agreementPub: String,
    val phoneKeyHash: String? = null,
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
