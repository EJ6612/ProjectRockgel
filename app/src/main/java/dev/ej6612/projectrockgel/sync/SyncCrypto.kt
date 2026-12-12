// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync

import dev.ej6612.projectrockgel.backup.BackupCrypto
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The cryptography of partner sync. See docs/sync-protocol.md.
 *
 * The two phones share one random **pairing secret**, agreed during pairing
 * (see PairingCrypto) and kept on each phone. Every connection derives
 * fresh keys from it, so only the two paired phones can read or send sync
 * messages, whatever network carries them: today the local Wi-Fi, later
 * possibly a relay server that only sees encrypted data.
 *
 * Uses only standard methods (HMAC-SHA256, HKDF, AES-256-GCM) that every
 * platform has built in.
 */
object SyncCrypto {

    /** Written first on every connection: the protocol and its version. */
    val MAGIC = "RGS1".toByteArray(Charsets.US_ASCII)
    const val NONCE_BYTES = 16

    /** No sync message is larger than this; anything bigger is refused. */
    const val MAX_FRAME_BYTES = 32 * 1024 * 1024

    /** The largest message accepted before the other phone has proved itself. */
    const val MAX_UNTRUSTED_FRAME_BYTES = 4 * 1024

    private val random = SecureRandom()

    /** Makes a new pairing secret: 24 random characters, 120 bits. */
    fun newPairingCode(): String = BackupCrypto.generateRecoveryCode()

    /** The 32-byte master key from a pairing secret. */
    fun masterKey(secret: String): ByteArray =
        hkdf(
            secret = BackupCrypto.normalizeRecoveryCode(secret).toByteArray(Charsets.US_ASCII),
            salt = "rockgel-sync-v1".toByteArray(),
            info = "master".toByteArray(),
            length = 32
        )

    /**
     * A short label both paired phones advertise on the network, so they can
     * find each other among other phones. Made from the pairing secret and
     * the current hour (UTC), so it means nothing to anyone else, and changes
     * every hour: someone on the same network can't recognise the pair's
     * phones from one day, or one network, to the next.
     *
     * @param hour hours since 1970, see [currentHour].
     */
    fun discoveryTag(masterKey: ByteArray, hour: Long): String =
        hmac(masterKey, "discovery".toByteArray() + ByteBuffer.allocate(8).putLong(hour).array())
            .copyOf(8).toHex()

    /** Hours since 1970 (UTC). */
    fun currentHour(nowMillis: Long = System.currentTimeMillis()): Long = nowMillis / 3_600_000L

    fun newNonce(): ByteArray = ByteArray(NONCE_BYTES).also(random::nextBytes)

    fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(data)
        }

    /** HKDF with SHA-256 (RFC 5869). */
    fun hkdf(secret: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val prk = hmac(salt, secret)
        val out = ByteArray(length)
        var previous = ByteArray(0)
        var written = 0
        var counter = 1
        while (written < length) {
            previous = hmac(prk, previous + info + byteArrayOf(counter.toByte()))
            val count = minOf(previous.size, length - written)
            previous.copyInto(out, written, 0, count)
            written += count
            counter++
        }
        return out
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

    /**
     * Opens an encrypted channel over a connection that has just been made.
     *
     * Each phone sends MAGIC, a random nonce and a new P-256 public key (the
     * client first). The session keys mix the pairing secret's master key
     * with a fresh ECDH secret, so:
     * - only a phone with the pairing secret can read or send messages (the
     *   first message from a phone without it fails to decrypt), and
     * - recorded traffic stays unreadable even if the pairing secret is
     *   stolen later (forward secrecy), because the ECDH keys are thrown away.
     *
     * Nothing here proves the other phone has the secret yet: treat it as a
     * stranger until its first message decrypts.
     *
     * @param isClient true on the phone that connected, false on the one that answered.
     * @throws IOException if the other side isn't speaking this protocol.
     */
    fun handshake(input: InputStream, output: OutputStream, masterKey: ByteArray, isClient: Boolean): SecureChannel {
        val dataIn = DataInputStream(input)
        val dataOut = DataOutputStream(output)
        val myNonce = newNonce()
        val myKeys = Ecdh.newKeyPair()
        val myPublic = myKeys.public.encoded

        fun send() {
            dataOut.write(MAGIC)
            dataOut.write(myNonce)
            Ecdh.writeBlock(dataOut, myPublic)
            dataOut.flush()
        }
        fun receive(): Pair<ByteArray, ByteArray> {
            val magic = ByteArray(MAGIC.size).also(dataIn::readFully)
            if (!magic.contentEquals(MAGIC)) throw IOException("Not a sync connection")
            val nonce = ByteArray(NONCE_BYTES).also(dataIn::readFully)
            return nonce to Ecdh.readBlock(dataIn)
        }

        val (theirNonce, theirPublic) = if (isClient) {
            send(); receive()
        } else {
            receive().also { send() }
        }

        val shared = Ecdh.agree(myKeys.private, theirPublic)
        val transcript = if (isClient) {
            Ecdh.transcript(myNonce, theirNonce, myPublic, theirPublic)
        } else {
            Ecdh.transcript(theirNonce, myNonce, theirPublic, myPublic)
        }
        val ikm = masterKey + shared
        val clientToServer = hkdf(ikm, transcript, "client to server".toByteArray(), 32)
        val serverToClient = hkdf(ikm, transcript, "server to client".toByteArray(), 32)

        return if (isClient) {
            SecureChannel(dataIn, dataOut, sendKey = clientToServer, receiveKey = serverToClient)
        } else {
            SecureChannel(dataIn, dataOut, sendKey = serverToClient, receiveKey = clientToServer)
        }
    }
}

/** The other phone doesn't have the same pairing secret, or a message was changed. */
class NotPairedException : IOException("The other phone isn't paired with this one")

/** The other phone has the pairing secret but isn't the partner (or is this phone itself). */
class WrongPhoneException(message: String) : IOException(message)

/** The partner's phone speaks a different sync protocol version: one of the apps needs updating. */
class ProtocolVersionException : IOException("The partner's app speaks a different sync version")

/**
 * Sends and receives whole messages, each encrypted with AES-256-GCM.
 *
 * On the wire each message is a 4-byte length, then the encrypted message
 * and its 16-byte tag. The GCM nonce isn't sent: it is a counter, separate
 * for each direction, so a message that is dropped, repeated or reordered
 * fails to decrypt.
 */
class SecureChannel internal constructor(
    private val input: DataInputStream,
    private val output: DataOutputStream,
    sendKey: ByteArray,
    receiveKey: ByteArray,
    /** Checked with every message: the protocol's MAGIC, so sync and pairing messages can't be swapped. */
    private val aad: ByteArray = SyncCrypto.MAGIC
) {
    private val sendKey = SecretKeySpec(sendKey, "AES")
    private val receiveKey = SecretKeySpec(receiveKey, "AES")
    private var sendCounter = 0L
    private var receiveCounter = 0L

    fun send(message: ByteArray) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, sendKey, GCMParameterSpec(128, nonce(sendCounter++)))
        cipher.updateAAD(aad)
        val sealed = cipher.doFinal(message)
        output.writeInt(sealed.size)
        output.write(sealed)
        output.flush()
    }

    /**
     * @param maxBytes the largest message accepted. Keep it small until the
     *   other phone has proved itself (its first message decrypted).
     * @throws NotPairedException if the message can't be decrypted.
     * @throws EOFException if the other phone closed the connection.
     */
    fun receive(maxBytes: Int = SyncCrypto.MAX_FRAME_BYTES): ByteArray {
        val size = input.readInt()
        // Checked before any memory is set aside, so a stranger can't make
        // the phone allocate a large buffer.
        if (size < 16 || size > maxBytes) throw IOException("Bad message size")
        val sealed = ByteArray(size).also(input::readFully)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, receiveKey, GCMParameterSpec(128, nonce(receiveCounter++)))
        cipher.updateAAD(aad)
        return try {
            cipher.doFinal(sealed)
        } catch (_: AEADBadTagException) {
            throw NotPairedException()
        }
    }

    // 12 bytes: four zeros, then the counter.
    private fun nonce(counter: Long): ByteArray =
        ByteBuffer.allocate(12).putInt(0).putLong(counter).array()
}
