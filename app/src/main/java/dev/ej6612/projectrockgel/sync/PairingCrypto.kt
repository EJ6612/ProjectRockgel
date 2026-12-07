package dev.ej6612.projectrockgel.sync

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.KeyAgreement

/**
 * Pairing two phones (see docs/sync-protocol.md): the phones agree on a key
 * over the network, then both show the same 6-digit **comparison code**,
 * worked out from that key. If the two partners see the same code, nobody
 * else on the network is in the middle, and the phones can safely swap the
 * long secret they will sync with.
 *
 * This is the "numeric comparison" method Bluetooth uses:
 * - ECDH on the P-256 curve, built into every Android and iOS version.
 * - The phone that answers (the server) first sends a hash of its key (a
 *   commitment), and only shows the key after seeing the other phone's.
 *   So an attacker in the middle can't try many keys until the codes match:
 *   it gets one guess, a 1-in-a-million chance, and a wrong guess shows
 *   different codes.
 */
object PairingCrypto {

    /** Written first on a pairing connection. */
    val MAGIC = "RGP1".toByteArray(Charsets.US_ASCII)
    private const val MAX_KEY_BYTES = 256

    /**
     * The result of the pairing handshake.
     *
     * @property comparisonCode six digits to show, e.g. "482913". Only trust
     *   [channel] once the user has confirmed both phones show the same code.
     * @property channel encrypted with the agreed key.
     */
    class Result(val comparisonCode: String, val channel: SecureChannel)

    /**
     * Runs the handshake on a new pairing connection.
     *
     * @param isClient true on the phone that connected.
     * @throws IOException if the other side isn't pairing, or its key doesn't match its commitment.
     */
    fun handshake(input: InputStream, output: OutputStream, isClient: Boolean): Result {
        val dataIn = DataInputStream(input)
        val dataOut = DataOutputStream(output)

        val keyPair = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        val myKey = keyPair.public.encoded // X.509 SubjectPublicKeyInfo (DER)
        val myNonce = SyncCrypto.newNonce()

        val clientKey: ByteArray
        val serverKey: ByteArray
        val clientNonce: ByteArray
        val serverNonce: ByteArray

        if (isClient) {
            dataOut.write(MAGIC)
            dataOut.flush()
            // 1. The server's commitment.
            val commitment = ByteArray(32).also(dataIn::readFully)
            // 2. Our key and nonce.
            writeBlock(dataOut, myKey)
            dataOut.write(myNonce)
            dataOut.flush()
            // 3. The server's key and nonce, which must match its commitment.
            serverKey = readBlock(dataIn)
            serverNonce = ByteArray(SyncCrypto.NONCE_BYTES).also(dataIn::readFully)
            if (!MessageDigest.isEqual(commitment, commit(serverKey, serverNonce))) {
                throw IOException("The other phone's key doesn't match its commitment")
            }
            clientKey = myKey
            clientNonce = myNonce
        } else {
            val magic = ByteArray(MAGIC.size).also(dataIn::readFully)
            if (!magic.contentEquals(MAGIC)) throw IOException("Not a pairing connection")
            dataOut.write(commit(myKey, myNonce))
            dataOut.flush()
            clientKey = readBlock(dataIn)
            clientNonce = ByteArray(SyncCrypto.NONCE_BYTES).also(dataIn::readFully)
            writeBlock(dataOut, myKey)
            dataOut.write(myNonce)
            dataOut.flush()
            serverKey = myKey
            serverNonce = myNonce
        }

        val theirKey = if (isClient) serverKey else clientKey
        val shared = KeyAgreement.getInstance("ECDH").run {
            init(keyPair.private)
            doPhase(decodePublicKey(theirKey), true)
            generateSecret()
        }

        // Everything both phones saw, in a fixed order.
        val transcript = MessageDigest.getInstance("SHA-256").run {
            update(clientKey); update(serverKey); update(clientNonce); update(serverNonce)
            digest()
        }
        val code = comparisonCode(shared, transcript)
        val clientToServer = SyncCrypto.hkdf(shared, transcript, "pairing client to server".toByteArray(), 32)
        val serverToClient = SyncCrypto.hkdf(shared, transcript, "pairing server to client".toByteArray(), 32)

        val channel = if (isClient) {
            SecureChannel(dataIn, dataOut, sendKey = clientToServer, receiveKey = serverToClient, aad = MAGIC)
        } else {
            SecureChannel(dataIn, dataOut, sendKey = serverToClient, receiveKey = clientToServer, aad = MAGIC)
        }
        return Result(code, channel)
    }

    /** SHA-256 of a key and nonce. */
    fun commit(key: ByteArray, nonce: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").run {
            update(key); update(nonce)
            digest()
        }

    /** Six digits from the shared key: the first 4 bytes of an HMAC, as a number, mod 1,000,000. */
    fun comparisonCode(shared: ByteArray, transcript: ByteArray): String {
        val mac = SyncCrypto.hmac(shared, "comparison code".toByteArray() + transcript)
        val number = ((mac[0].toLong() and 0xFF) shl 24) or ((mac[1].toLong() and 0xFF) shl 16) or
                ((mac[2].toLong() and 0xFF) shl 8) or (mac[3].toLong() and 0xFF)
        return "%06d".format(number % 1_000_000)
    }

    private fun decodePublicKey(encoded: ByteArray): PublicKey =
        try {
            KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(encoded))
        } catch (e: Exception) {
            throw IOException("Bad key", e)
        }

    // A 2-byte length, then the bytes.
    private fun writeBlock(out: DataOutputStream, bytes: ByteArray) {
        out.writeShort(bytes.size)
        out.write(bytes)
    }

    private fun readBlock(input: DataInputStream): ByteArray {
        val size = input.readUnsignedShort()
        if (size == 0 || size > MAX_KEY_BYTES) throw IOException("Bad key size")
        return ByteArray(size).also(input::readFully)
    }
}
