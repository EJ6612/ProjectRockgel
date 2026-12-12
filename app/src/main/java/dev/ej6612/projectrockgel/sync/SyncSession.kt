// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync

import java.io.IOException

/**
 * One sync between two paired phones, over an already-encrypted channel.
 * Doesn't care how the phones are connected (local Wi-Fi today; a relay
 * server could carry the same messages later).
 *
 * The phone that connected (the client) speaks first at each step, so the
 * two never both wait to send:
 * 1. Hello: who each phone is, and the last change it received from the other.
 * 2. Changes: what changed since then, plus the profile.
 * 3. Each phone saves the other's newer changes and remembers how far it got.
 */
class SyncSession(
    private val engine: SyncEngine,
    private val store: SyncPairingStore,
    private val deviceName: String
) {
    /**
     * @param onTrusted called once the other phone has proved it has the
     *   pairing secret (its first message decrypted), e.g. to allow longer waits.
     * @return how many rows changed on this phone.
     */
    suspend fun run(channel: SecureChannel, isClient: Boolean, onTrusted: () -> Unit = {}): Int {
        val pairing = store.pairing.value ?: throw IOException("Not paired")
        val myId = engine.deviceId()
        val myHello = SyncHello(
            deviceId = myId,
            deviceName = deviceName.take(MAX_NAME_CHARS),
            userName = engine.yourName().take(MAX_NAME_CHARS),
            sinceSeq = pairing.lastReceivedSeq
        )

        val peerHello: SyncHello
        // Until its Hello decrypts, the other phone could be anyone: only a small message is accepted.
        if (isClient) {
            channel.send(myHello.encode())
            peerHello = channel.receive(SyncCrypto.MAX_UNTRUSTED_FRAME_BYTES).decodeHello()
        } else {
            peerHello = channel.receive(SyncCrypto.MAX_UNTRUSTED_FRAME_BYTES).decodeHello()
            channel.send(myHello.encode())
        }

        if (peerHello.deviceId == myId) throw WrongPhoneException("Connected to itself")
        if (peerHello.deviceId != pairing.partnerDeviceId) {
            throw WrongPhoneException("A different phone has this pairing secret")
        }
        // Its Hello decrypted and names the partner: it is the partner.
        onTrusted()
        // Checked after trusting it, so the user is told to update rather
        // than that the partner's phone couldn't be found.
        if (peerHello.protocol != SYNC_PROTOCOL_VERSION) throw ProtocolVersionException()

        // The partner changed their name or renamed their phone. Their own
        // name also replaces the partner name typed on this phone.
        val partner = PartnerNames(peerHello.userName, peerHello.deviceName)
        if (pairing.partner != partner) store.setPartner(partner)
        engine.applyPartnersOwnName(peerHello.userName)

        val mine = engine.collectChanges(peerHello.sinceSeq, peerHello.deviceId)
        val theirs: SyncChangeSet
        if (isClient) {
            channel.send(mine.encode())
            theirs = channel.receive().decodeChanges()
        } else {
            theirs = channel.receive().decodeChanges()
            channel.send(mine.encode())
        }

        val applied = engine.applyChanges(theirs)
        store.recordSync(receivedUpToSeq = theirs.upToSeq, at = System.currentTimeMillis())
        return applied
    }

    private fun SyncHello.encode() = syncJson.encodeToString(SyncHello.serializer(), this).toByteArray()
    private fun SyncChangeSet.encode() = syncJson.encodeToString(SyncChangeSet.serializer(), this).toByteArray()

    private fun ByteArray.decodeHello(): SyncHello =
        runCatching { syncJson.decodeFromString(SyncHello.serializer(), decodeToString()) }
            .getOrElse { throw IOException("Bad hello", it) }

    private fun ByteArray.decodeChanges(): SyncChangeSet =
        runCatching { syncJson.decodeFromString(SyncChangeSet.serializer(), decodeToString()) }
            .getOrElse { throw IOException("Bad changes", it) }
}
