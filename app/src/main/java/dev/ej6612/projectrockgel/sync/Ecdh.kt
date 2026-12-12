// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.KeyAgreement

/**
 * Elliptic-curve Diffie-Hellman on P-256 (secp256r1), built into Android
 * and iOS. Two phones each make a throwaway key pair, swap the public
 * halves, and both get the same 32-byte secret that nobody watching can work out.
 * Used by pairing and by every sync connection.
 */
internal object Ecdh {

    private const val MAX_KEY_BYTES = 256

    fun newKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()

    /** The shared secret, from this phone's private key and the other phone's public key (X.509 DER). */
    fun agree(myPrivate: PrivateKey, theirPublic: ByteArray): ByteArray {
        val publicKey = try {
            KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(theirPublic))
        } catch (e: Exception) {
            throw IOException("Bad key", e)
        }
        return try {
            KeyAgreement.getInstance("ECDH").run {
                init(myPrivate)
                doPhase(publicKey, true)
                generateSecret()
            }
        } catch (e: Exception) {
            throw IOException("Bad key", e) // e.g. a point not on the curve
        }
    }

    /** SHA-256 over the parts, in order: what both phones saw. */
    fun transcript(vararg parts: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").run {
            parts.forEach(::update)
            digest()
        }

    /** A 2-byte big-endian length, then the bytes. */
    fun writeBlock(out: DataOutputStream, bytes: ByteArray) {
        out.writeShort(bytes.size)
        out.write(bytes)
    }

    fun readBlock(input: DataInputStream): ByteArray {
        val size = input.readUnsignedShort()
        if (size == 0 || size > MAX_KEY_BYTES) throw IOException("Bad key size")
        return ByteArray(size).also(input::readFully)
    }
}
