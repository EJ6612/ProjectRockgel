// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync.group

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Socket
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/*
 * Wi-Fi sync between members of a team (docs/sync-protocol.md, "Wi-Fi sync",
 * SRS R13): the tags, the encrypted connection, the membership check and
 * the exchange of logged envelopes. Plain JVM code: finding the other
 * phones (DNS-SD) is the Android app's part.
 */

/** The tags phones announce and look for ("Wi-Fi keys and tags"). */
object WifiTags {
    private val LABEL = "rockgel/wifi/tag".toByteArray(Charsets.US_ASCII)
    const val HOUR_MS = 3_600_000L

    /** Whole hours since 1970-01-01 UTC. */
    fun hour(now: Long): Long = Math.floorDiv(now, HOUR_MS)

    /** `hex(first 8 bytes of HMAC-SHA256(k, "rockgel/wifi/tag" || h))`, 16 hex characters. */
    fun tag(key: ByteArray, hour: Long): String =
        GroupCrypto.hmac(key, LABEL + GroupCrypto.long8(hour)).copyOf(8).joinToString("") { "%02x".format(it) }

    /** The tags for [key] in the previous, current and next hour, allowing for clock differences. */
    fun around(key: ByteArray, now: Long): List<String> = (-1L..1L).map { tag(key, hour(now) + it) }
}

/** What a Wi-Fi connection carries after the handshake: UTF-8 JSON objects with a `type`. */
@Serializable
sealed interface WifiFrame

/** Proves membership ("Proving membership"). The client speaks first. */
@Serializable
@SerialName("hello")
data class WifiHello(
    val protocol: Int,
    val memberId: String,
    val device: String,
    val epoch: Int,
    val name: String,
    val role: Role,
    val lastSeen: Stamp? = null,
    val sig: String
) : WifiFrame

/** The first 16 bytes of each envelope id in the sender's log, base64url. */
@Serializable
@SerialName("have")
data class WifiHave(val ids: List<String>) : WifiFrame

/** Envelopes, byte for byte as on the group mailbox, base64url. */
@Serializable
@SerialName("envelopes")
data class WifiEnvelopes(val bodies: List<String>) : WifiFrame

@Serializable
@SerialName("done")
data object WifiDone : WifiFrame

/** A member's sealed `rekey` from the rekey bundle, for a phone that missed it (R13.5c). */
@Serializable
@SerialName("rekey")
data class WifiRekey(val sealed: String) : WifiFrame

/** The other phone broke the protocol, or isn't who it says: the connection is closed. */
class WifiProtocolException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * An encrypted Wi-Fi connection ("Connection"): fresh keys every time,
 * from an ephemeral ECDH and the key [k] for the matched tag.
 *
 * Frames are `length (4 bytes) || AES-256-GCM(key, nonce, plaintext, aad = "RGW1")`,
 * with nonce = 4 zero bytes and a 64-bit counter per direction.
 */
class WifiChannel private constructor(
    private val socket: Socket,
    private val sendKey: ByteArray,
    private val receiveKey: ByteArray,
    /** SHA-256(t || clientNonce || serverNonce || clientKey || serverKey), which each hello signs. */
    val transcript: ByteArray
) {
    private val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
    private val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
    private var sent = 0L
    private var received = 0L

    fun send(frame: WifiFrame) {
        val plaintext = groupJson.encodeToString(WifiFrame.serializer(), frame).toByteArray(Charsets.UTF_8)
        val sealed = crypt(Cipher.ENCRYPT_MODE, sendKey, sent++, plaintext)
        if (sealed.size > MAX_FRAME_BYTES) throw IOException("Frame too large")
        output.writeInt(sealed.size)
        output.write(sealed)
        output.flush()
    }

    /**
     * Reads one frame of at most [maxBytes], checked before anything is set aside.
     *
     * @throws WifiProtocolException if it doesn't decrypt or isn't a frame this app knows.
     */
    fun receive(maxBytes: Int = MAX_FRAME_BYTES): WifiFrame {
        val length = input.readInt()
        if (length < TAG_BYTES || length > maxBytes) throw WifiProtocolException("Bad frame length")
        val sealed = ByteArray(length)
        input.readFully(sealed)
        val plaintext = try {
            crypt(Cipher.DECRYPT_MODE, receiveKey, received++, sealed)
        } catch (e: GeneralSecurityException) {
            throw WifiProtocolException("A frame doesn't decrypt", e)
        }
        return try {
            groupJson.decodeFromString(WifiFrame.serializer(), plaintext.decodeToString())
        } catch (e: SerializationException) {
            throw WifiProtocolException("Not a frame this app knows", e)
        } catch (e: IllegalArgumentException) {
            throw WifiProtocolException("Not a frame this app knows", e)
        }
    }

    /** The other phone proved it is a member: reads may wait longer. */
    fun proven() {
        socket.soTimeout = PROVEN_TIMEOUT_MS
    }

    private fun crypt(mode: Int, key: ByteArray, counter: Long, data: ByteArray): ByteArray {
        val nonce = ByteArray(NONCE_BYTES)
        ByteBuffer.wrap(nonce, 4, 8).putLong(counter)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BYTES * 8, nonce))
        cipher.updateAAD(MAGIC)
        return cipher.doFinal(data)
    }

    companion object {
        private val MAGIC = "RGW1".toByteArray(Charsets.US_ASCII)
        private const val NONCE_BYTES = 12
        private const val TAG_BYTES = 16
        private const val RANDOM_BYTES = 16
        private const val MAX_KEY_BYTES = 256
        /** Frames are at most 32 MiB. */
        const val MAX_FRAME_BYTES = 32 * 1024 * 1024
        /** The first frame, the hello, is at most 4 KiB. */
        const val FIRST_FRAME_BYTES = 4 * 1024
        /** How long a read waits before the other phone has proved itself. */
        const val HANDSHAKE_TIMEOUT_MS = 5_000
        /** And once it has. */
        const val PROVEN_TIMEOUT_MS = 30_000

        /**
         * The connecting phone's side: sends its nonce and key first.
         *
         * @param serverTag the tag the other phone announced, `t` in the transcript.
         */
        fun client(socket: Socket, k: ByteArray, serverTag: String): WifiChannel {
            socket.soTimeout = HANDSHAKE_TIMEOUT_MS
            val ephemeral = GroupCrypto.newKeyPair()
            val nonce = GroupCrypto.randomBytes(RANDOM_BYTES)
            val myKey = ephemeral.public.encoded
            val out = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
            writeOpening(out, nonce, myKey)
            val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
            val (serverNonce, serverKey) = readOpening(input)
            val transcript = GroupCrypto.sha256(serverTag.toByteArray(Charsets.US_ASCII), nonce, serverNonce, myKey, serverKey)
            val (c2s, s2c) = keys(k, ephemeral.private, serverKey, transcript)
            return WifiChannel(socket, c2s, s2c, transcript)
        }

        /** The listening phone's side, for a connection to its announced tag [myTag] made with key [k]. */
        fun server(socket: Socket, k: ByteArray, myTag: String): WifiChannel {
            socket.soTimeout = HANDSHAKE_TIMEOUT_MS
            val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
            val (clientNonce, clientKey) = readOpening(input)
            val ephemeral = GroupCrypto.newKeyPair()
            val nonce = GroupCrypto.randomBytes(RANDOM_BYTES)
            val myKey = ephemeral.public.encoded
            writeOpening(DataOutputStream(BufferedOutputStream(socket.getOutputStream())), nonce, myKey)
            val transcript = GroupCrypto.sha256(myTag.toByteArray(Charsets.US_ASCII), clientNonce, nonce, clientKey, myKey)
            val (c2s, s2c) = keys(k, ephemeral.private, clientKey, transcript)
            return WifiChannel(socket, s2c, c2s, transcript)
        }

        private fun writeOpening(out: DataOutputStream, nonce: ByteArray, key: ByteArray) {
            out.write(MAGIC)
            out.write(nonce)
            out.writeShort(key.size)
            out.write(key)
            out.flush()
        }

        private fun readOpening(input: DataInputStream): Pair<ByteArray, ByteArray> {
            val magic = ByteArray(MAGIC.size).also(input::readFully)
            if (!magic.contentEquals(MAGIC)) throw WifiProtocolException("Not a Rockgel Wi-Fi sync")
            val nonce = ByteArray(RANDOM_BYTES).also(input::readFully)
            val length = input.readUnsignedShort()
            if (length == 0 || length > MAX_KEY_BYTES) throw WifiProtocolException("Bad key length")
            return nonce to ByteArray(length).also(input::readFully)
        }

        private fun keys(k: ByteArray, myPrivate: java.security.PrivateKey, theirKey: ByteArray, transcript: ByteArray): Pair<ByteArray, ByteArray> {
            val shared = try {
                GroupCrypto.ecdh(myPrivate, theirKey)
            } catch (e: GroupProtocolException) {
                throw WifiProtocolException("Bad key", e)
            }
            val ikm = k + shared
            return GroupCrypto.hkdf(ikm, transcript, "rockgel/wifi/c2s".toByteArray()) to
                    GroupCrypto.hkdf(ikm, transcript, "rockgel/wifi/s2c".toByteArray())
        }
    }
}

/**
 * One Wi-Fi sync with one other phone of the team ("Proving membership",
 * "Syncing with a member", "Passing on a new group secret"). The network
 * part reads the group's state but changes nothing; [GroupClient.finishWifi]
 * then applies the [Outcome] under the client's lock.
 */
class WifiExchange(private val client: GroupClient) {

    /** How one connection ended. */
    sealed interface Outcome {
        /** Synced with [member]: the envelopes it sent, still to apply. */
        class Synced(val member: Member, val device: String, val name: String, val received: List<ByteArray>) : Outcome
        /** The other phone was behind: it got its sealed rekey. */
        class PassedRekey(val member: Member) : Outcome
        /** This phone was behind: [sealed] is its rekey, still to open. */
        class GotRekey(val member: Member, val sealed: String) : Outcome
        /** A member on a newer app: "Update Rockgel on both phones". */
        class UpdateNeeded(val member: Member) : Outcome
        /** Not a member of this team now, or the check failed: not tried again in this sync (R13.6b). */
        data object Refused : Outcome
        /** Behind or ahead with nothing to pass on. */
        data object NothingToDo : Outcome
    }

    /** As the phone that connected, to a service that announced [serverTag], with the key for that tag. */
    suspend fun asClient(socket: Socket, k: ByteArray, serverTag: String): Outcome {
        val channel = WifiChannel.client(socket, k, serverTag)
        channel.send(client.wifiHello(channel.transcript))
        val theirs = channel.receive(WifiChannel.FIRST_FRAME_BYTES) as? WifiHello ?: return Outcome.Refused
        val member = client.checkWifiHello(theirs, channel.transcript) ?: return Outcome.Refused
        channel.proven()
        return afterHellos(channel, member, theirs, isClient = true)
    }

    /** As the phone that was connected to, on its announced tag [myTag] with key [k]. */
    suspend fun asServer(socket: Socket, k: ByteArray, myTag: String): Outcome {
        val channel = WifiChannel.server(socket, k, myTag)
        val theirs = channel.receive(WifiChannel.FIRST_FRAME_BYTES) as? WifiHello ?: return Outcome.Refused
        val member = client.checkWifiHello(theirs, channel.transcript) ?: return Outcome.Refused
        channel.send(client.wifiHello(channel.transcript))
        channel.proven()
        return afterHellos(channel, member, theirs, isClient = false)
    }

    private suspend fun afterHellos(channel: WifiChannel, member: Member, theirs: WifiHello, isClient: Boolean): Outcome {
        if (theirs.protocol != PROTOCOL) return Outcome.UpdateNeeded(member)
        val epoch = client.state.epoch
        return when {
            // The phone on the newer epoch passes on the other's rekey, then the connection ends.
            theirs.epoch < epoch -> {
                val sealed = client.sealedRekeyFor(member.id) ?: return Outcome.NothingToDo
                channel.send(WifiRekey(sealed))
                Outcome.PassedRekey(member)
            }
            theirs.epoch > epoch -> {
                val rekey = channel.receive() as? WifiRekey ?: throw WifiProtocolException("Expected a rekey")
                Outcome.GotRekey(member, rekey.sealed)
            }
            else -> Outcome.Synced(member, theirs.device, theirs.name, exchange(channel, theirs, isClient))
        }
    }

    // have → have → the server's envelopes → the client's envelopes → done → done.
    private suspend fun exchange(channel: WifiChannel, theirs: WifiHello, isClient: Boolean): List<ByteArray> {
        val log = client.log
        // Only envelopes this phone can still send: the other phone waits for each one it lacks.
        val mine = log.entries(theirs.epoch).filter { log.hasBody(it.id) }
        val myShort = mine.map { EnvelopeLog.shortId(it.id) }
        val theirShort: Set<String>
        if (isClient) {
            channel.send(WifiHave(myShort))
            theirShort = (channel.receive() as? WifiHave ?: throw WifiProtocolException("Expected have")).ids.toSet()
        } else {
            theirShort = (channel.receive() as? WifiHave ?: throw WifiProtocolException("Expected have")).ids.toSet()
            channel.send(WifiHave(myShort))
        }
        val toSend = mine.filter { EnvelopeLog.shortId(it.id) !in theirShort }.mapNotNull { log.body(it.id) }
        // A phone away for more than 30 days gets the whole plan first (R13.4).
        val snapshot = if (client.needsWifiSnapshot(theirs.lastSeen)) listOfNotNull(client.wifiSnapshot()) else emptyList()
        val expected = theirShort - myShort.toSet()

        val received: List<ByteArray>
        if (isClient) {
            received = receiveEnvelopes(channel, expected)
            sendEnvelopes(channel, snapshot + toSend)
            channel.send(WifiDone)
            if (channel.receive() != WifiDone) throw WifiProtocolException("Expected done")
        } else {
            sendEnvelopes(channel, snapshot + toSend)
            received = receiveEnvelopes(channel, expected)
            if (channel.receive() != WifiDone) throw WifiProtocolException("Expected done")
            channel.send(WifiDone)
        }
        return received
    }

    // In frames of at most 32 MiB; always at least one, so the other phone knows there is nothing.
    private fun sendEnvelopes(channel: WifiChannel, bodies: List<ByteArray>) {
        var batch = mutableListOf<String>()
        var size = 0
        for (body in bodies) {
            val encoded = GroupCrypto.b64(body)
            if (batch.isNotEmpty() && size + encoded.length > MAX_BATCH_CHARS) {
                channel.send(WifiEnvelopes(batch))
                batch = mutableListOf()
                size = 0
            }
            batch += encoded
            size += encoded.length + 3
        }
        channel.send(WifiEnvelopes(batch))
    }

    // Reads envelopes frames until every one the other phone has and this one lacks arrived.
    private fun receiveEnvelopes(channel: WifiChannel, expected: Set<String>): List<ByteArray> {
        val missing = expected.toMutableSet()
        val received = mutableListOf<ByteArray>()
        do {
            val frame = channel.receive() as? WifiEnvelopes ?: throw WifiProtocolException("Expected envelopes")
            for (encoded in frame.bodies) {
                val body = try {
                    GroupCrypto.unb64(encoded)
                } catch (e: GroupProtocolException) {
                    throw WifiProtocolException("Bad envelope", e)
                }
                // Arrived, even if too large to keep: waiting for it again would never end.
                missing -= EnvelopeLog.shortId(EnvelopeLog.idOf(body))
                if (body.size > MAX_ENVELOPE_BYTES) continue
                received += body
            }
            if (received.size > MAX_ENVELOPES) throw WifiProtocolException("Too many envelopes")
        } while (missing.isNotEmpty())
        return received
    }

    companion object {
        /** The Wi-Fi sync protocol this app speaks. */
        const val PROTOCOL = 2
        // Base64 makes a frame a third larger, and JSON adds a little.
        private const val MAX_BATCH_CHARS = 24 * 1024 * 1024
        /** A group mailbox message is at most 4 MiB. */
        private const val MAX_ENVELOPE_BYTES = 4 * 1024 * 1024
        private const val MAX_ENVELOPES = 100_000
    }
}
