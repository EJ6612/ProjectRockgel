// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync.group

import java.security.PrivateKey
import kotlinx.serialization.Serializable

/**
 * Every message on a mailbox is an envelope (docs/sync-protocol.md,
 * "Envelopes"):
 *
 * ```
 * inner  = JSON payload
 * signed = JSON { from, device, epoch, payload: base64url(inner),
 *                 sig: base64url(ECDSA(device signing key, "rockgel/msg/v1" || mailboxId || inner)) }
 * body   = 0x01 || nonce || AES-GCM(mailboxKey, nonce, signed, aad = "rockgel/v1" || mailboxId)
 * ```
 *
 * Messages to a personal inbox are sealed to the inbox owner instead of
 * encrypted with a mailbox key. The signature covers the exact `inner`
 * bytes, so the apps never need to produce identical JSON, and the same
 * body can be relayed unchanged over Wi-Fi (SRS R13.4b).
 */
object Envelopes {

    private val SIGN_LABEL = "rockgel/msg/v1".toByteArray(Charsets.US_ASCII)
    private val AAD_LABEL = "rockgel/v1".toByteArray(Charsets.US_ASCII)

    @Serializable
    private data class Signed(val from: String, val device: String, val epoch: Int, val payload: String, val sig: String)

    /** Who signs: a member's device, with that device's signing key. */
    class Signer(val memberId: ByteArray, val deviceId: ByteArray, val signingKey: PrivateKey)

    /** Signs [inner] as [signer] for [mailboxId]: the `signed` bytes. */
    fun sign(inner: ByteArray, signer: Signer, epoch: Int, mailboxId: ByteArray): ByteArray {
        val sig = GroupCrypto.sign(signer.signingKey, SIGN_LABEL + mailboxId + inner)
        return Signed(GroupCrypto.b64(signer.memberId), GroupCrypto.b64(signer.deviceId), epoch, GroupCrypto.b64(inner), GroupCrypto.b64(sig))
            .toJsonBytes(Signed.serializer())
    }

    /** An envelope for a shared mailbox (the group's or a vendor's). */
    fun forMailbox(inner: ByteArray, signer: Signer, epoch: Int, mailboxId: ByteArray, mailboxKey: ByteArray): ByteArray =
        GroupCrypto.encrypt(mailboxKey, sign(inner, signer, epoch, mailboxId), AAD_LABEL + mailboxId)

    /** An envelope for one member's personal inbox, sealed to their identity agreement key. */
    fun forInbox(inner: ByteArray, signer: Signer, epoch: Int, inboxId: ByteArray, recipientAgreementPub: ByteArray): ByteArray =
        GroupCrypto.seal(recipientAgreementPub, sign(inner, signer, epoch, inboxId))

    /** @throws GroupProtocolException if [body] doesn't decrypt or isn't an envelope. */
    fun openMailbox(body: ByteArray, mailboxId: ByteArray, mailboxKey: ByteArray): OpenedEnvelope =
        parse(GroupCrypto.decrypt(mailboxKey, body, AAD_LABEL + mailboxId), mailboxId)

    /** Opens an envelope sent to this phone's inbox. */
    fun openInbox(body: ByteArray, inboxId: ByteArray, agreementKey: PrivateKey, agreementPub: ByteArray): OpenedEnvelope =
        parse(GroupCrypto.open(agreementKey, agreementPub, body), inboxId)

    private fun parse(signed: ByteArray, mailboxId: ByteArray): OpenedEnvelope {
        val envelope = signed.fromJsonBytes(Signed.serializer())
        return OpenedEnvelope(
            from = GroupCrypto.unb64(envelope.from, ID_BYTES),
            device = GroupCrypto.unb64(envelope.device, ID_BYTES),
            epoch = envelope.epoch,
            inner = GroupCrypto.unb64(envelope.payload),
            signature = GroupCrypto.unb64(envelope.sig),
            mailboxId = mailboxId
        )
    }

    internal fun signedData(mailboxId: ByteArray, inner: ByteArray) = SIGN_LABEL + mailboxId + inner
}

/**
 * An envelope that decrypted. Not yet trusted: check [verifiedBy] against
 * the roster's key for device [device] of member [from] before using [inner].
 */
class OpenedEnvelope(
    val from: ByteArray,
    val device: ByteArray,
    val epoch: Int,
    val inner: ByteArray,
    val signature: ByteArray,
    private val mailboxId: ByteArray
) {
    /** The sender's member id, as the roster writes it. */
    val fromId: String get() = GroupCrypto.b64(from)

    /** The signing device's id, as the roster writes it. */
    val deviceId: String get() = GroupCrypto.b64(device)

    /** True if [signingPub] (X.509 DER) made the signature. */
    fun verifiedBy(signingPub: ByteArray): Boolean =
        GroupCrypto.verify(signingPub, Envelopes.signedData(mailboxId, inner), signature)
}
