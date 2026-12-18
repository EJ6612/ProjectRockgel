// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync.group

import kotlinx.serialization.Serializable
import java.nio.ByteBuffer

/**
 * The team cloud's format (docs/sync-protocol.md, "The team cloud", R11.7):
 *
 * ```
 * inner  = the snapshot payload
 * signed = JSON { from, device, epoch, payload: b64(inner),
 *                 sig: b64(ECDSA(device signing key, "rockgel/cloud/v1" || epoch || inner)) }
 * body   = 0x01 || epoch || nonce || AES-GCM(HKDF(G, "rockgel/group/cloud"), nonce, signed,
 *                                            aad = "rockgel/cloud/v1" || epoch)
 * ```
 *
 * `epoch` is 4 bytes, big-endian, and is outside the encryption so a device
 * can tell which group secret opens a copy.
 */
object TeamCloud {

    private val LABEL = "rockgel/cloud/v1".toByteArray(Charsets.US_ASCII)
    private const val HEADER_BYTES = 5

    @Serializable
    private data class Signed(val from: String, val device: String, val epoch: Int, val payload: String, val sig: String)

    /** Encrypts and signs [snapshot] for [epoch] with [secret], that epoch's group secret. */
    fun seal(snapshot: SnapshotPayload, signer: Envelopes.Signer, epoch: Int, secret: GroupSecret): ByteArray {
        val inner = encodePayload(snapshot)
        val epochBytes = epochBytes(epoch)
        val sig = GroupCrypto.sign(signer.signingKey, LABEL + epochBytes + inner)
        val signed = Signed(
            GroupCrypto.b64(signer.memberId), GroupCrypto.b64(signer.deviceId), epoch,
            GroupCrypto.b64(inner), GroupCrypto.b64(sig)
        ).toJsonBytes(Signed.serializer())
        // GroupCrypto.encrypt gives 0x01 || nonce || ciphertext: the epoch goes after the format byte.
        val sealed = GroupCrypto.encrypt(secret.cloudKey, signed, LABEL + epochBytes)
        return byteArrayOf(sealed[0]) + epochBytes + sealed.copyOfRange(1, sealed.size)
    }

    /**
     * The epoch a copy is encrypted for, read without opening it.
     *
     * @throws GroupProtocolException if it isn't a team cloud this app can read.
     */
    fun epochOf(body: ByteArray): Int {
        if (body.isEmpty() || body[0] != GroupCrypto.FORMAT) throw UnknownFormatException()
        if (body.size < HEADER_BYTES) throw GroupProtocolException("Too short")
        val epoch = ByteBuffer.wrap(body, 1, 4).int.toLong() and 0xFFFF_FFFFL
        if (epoch < 1 || epoch > Int.MAX_VALUE) throw GroupProtocolException("Bad epoch")
        return epoch.toInt()
    }

    /**
     * Decrypts a copy with [secret], the group secret of its epoch. The
     * signature isn't checked here: see [Opened.signedByEditorIn].
     *
     * @throws GroupProtocolException if it doesn't decrypt or isn't a snapshot.
     */
    fun open(body: ByteArray, secret: GroupSecret): Opened {
        val epoch = epochOf(body)
        val epochBytes = epochBytes(epoch)
        val sealed = byteArrayOf(body[0]) + body.copyOfRange(HEADER_BYTES, body.size)
        val signed = GroupCrypto.decrypt(secret.cloudKey, sealed, LABEL + epochBytes).fromJsonBytes(Signed.serializer())
        if (signed.epoch != epoch) throw GroupProtocolException("Epoch doesn't match")
        val inner = GroupCrypto.unb64(signed.payload)
        val snapshot = decodePayload(inner) as? SnapshotPayload ?: throw GroupProtocolException("Not a snapshot")
        if (snapshot.epoch != epoch) throw GroupProtocolException("Epoch doesn't match")
        return Opened(
            fromId = GroupCrypto.b64(GroupCrypto.unb64(signed.from, ID_BYTES)),
            deviceId = GroupCrypto.b64(GroupCrypto.unb64(signed.device, ID_BYTES)),
            epoch = epoch,
            snapshot = snapshot,
            signedData = LABEL + epochBytes + inner,
            signature = GroupCrypto.unb64(signed.sig)
        )
    }

    private fun epochBytes(epoch: Int): ByteArray = ByteBuffer.allocate(4).putInt(epoch).array()

    /** An opened copy. */
    class Opened(
        val fromId: String,
        val deviceId: String,
        val epoch: Int,
        val snapshot: SnapshotPayload,
        private val signedData: ByteArray,
        private val signature: ByteArray
    ) {
        /**
         * True if a partner's or the coordinator's device in [roster], the
         * roster of the copy's epoch, signed it (R11.6e).
         */
        fun signedByEditorIn(roster: List<Member>): Boolean {
            val sender = roster.firstOrNull { it.id == fromId } ?: return false
            if (!sender.role.canEdit) return false
            val key = sender.deviceSigningKey(deviceId) ?: return false
            return GroupCrypto.verify(key, signedData, signature)
        }
    }
}
