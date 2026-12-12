// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync.group

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The cryptography of group sync, exactly as the sync protocol defines it
 * (docs/sync-protocol.md in the server repository, "Cryptography"; SRS
 * R11.6). Both apps must produce the same bytes, so nothing here may change
 * without changing the protocol.
 *
 * Only primitives that both javax.crypto (Android 9+) and CryptoKit have:
 * AES-256-GCM, HKDF-SHA256, ECDSA and ECDH on P-256, SHA-256.
 *
 * Plain JVM code (no Android classes), so it is unit-tested on a computer.
 */
object GroupCrypto {

    /** The first byte of every encrypted value: the format version. */
    const val FORMAT: Byte = 0x01

    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128
    private val random = SecureRandom()

    fun randomBytes(count: Int): ByteArray = ByteArray(count).also(random::nextBytes)

    fun sha256(vararg parts: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").run {
            parts.forEach(::update)
            digest()
        }

    fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(data)
        }

    /** HKDF-SHA256 (RFC 5869). */
    fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int = 32): ByteArray {
        val prk = hmac(if (salt.isEmpty()) ByteArray(32) else salt, ikm)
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

    /**
     * `HKDF(k, "label")` in the protocol: HKDF-SHA256 with [key] as input,
     * a salt of 32 zero bytes, the UTF-8 [label] as info, 32 bytes out.
     */
    fun derive(key: ByteArray, label: String): ByteArray =
        hkdf(key, ByteArray(32), label.toByteArray(Charsets.UTF_8))

    // ---- P-256 keys ----

    fun newKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    /** A public key from its X.509 SubjectPublicKeyInfo DER encoding. */
    fun publicKey(der: ByteArray): PublicKey = try {
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(der))
    } catch (e: GeneralSecurityException) {
        throw GroupProtocolException("Bad public key", e)
    }

    /** A private key from its PKCS#8 DER encoding, as this app stores it. */
    fun privateKey(der: ByteArray): PrivateKey =
        KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(der))

    /** ECDSA P-256 with SHA-256; the signature is DER-encoded. */
    fun sign(key: PrivateKey, data: ByteArray): ByteArray =
        Signature.getInstance("SHA256withECDSA").run {
            initSign(key)
            update(data)
            sign()
        }

    /** False for a bad signature or a key that can't be read. */
    fun verify(publicKeyDer: ByteArray, data: ByteArray, signature: ByteArray): Boolean = try {
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(publicKey(publicKeyDer))
            update(data)
            verify(signature)
        }
    } catch (e: GeneralSecurityException) {
        false
    } catch (e: GroupProtocolException) {
        false
    }

    fun ecdh(myPrivate: PrivateKey, theirPublicDer: ByteArray): ByteArray = try {
        KeyAgreement.getInstance("ECDH").run {
            init(myPrivate)
            doPhase(publicKey(theirPublicDer), true)
            generateSecret()
        }
    } catch (e: GeneralSecurityException) {
        throw GroupProtocolException("Bad key", e) // e.g. a point not on the curve
    }

    // ---- AES-256-GCM ----

    /** `0x01 || nonce || AES-GCM(key, nonce, plaintext, aad)`. */
    fun encrypt(key: ByteArray, plaintext: ByteArray, aad: ByteArray? = null): ByteArray {
        val nonce = randomBytes(NONCE_BYTES)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        aad?.let(cipher::updateAAD)
        return byteArrayOf(FORMAT) + nonce + cipher.doFinal(plaintext)
    }

    /** Reverses [encrypt]. @throws GroupProtocolException if it doesn't decrypt. */
    fun decrypt(key: ByteArray, sealed: ByteArray, aad: ByteArray? = null): ByteArray {
        if (sealed.isEmpty() || sealed[0] != FORMAT) throw UnknownFormatException()
        if (sealed.size < 1 + NONCE_BYTES + TAG_BITS / 8) throw GroupProtocolException("Too short")
        return decryptAt(key, sealed, 1, aad)
    }

    private fun decryptAt(key: ByteArray, data: ByteArray, nonceAt: Int, aad: ByteArray?): ByteArray = try {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"),
            GCMParameterSpec(TAG_BITS, data, nonceAt, NONCE_BYTES)
        )
        aad?.let(cipher::updateAAD)
        val start = nonceAt + NONCE_BYTES
        cipher.doFinal(data, start, data.size - start)
    } catch (e: GeneralSecurityException) {
        throw GroupProtocolException("Doesn't decrypt", e)
    }

    // ---- Sealing to one phone ----

    /**
     * Encrypts [plaintext] so only the holder of [recipientPublicDer]'s
     * private key can read it ("Sealing to one phone"):
     * `0x01 || len(e) (2 bytes) || e || nonce || AES-GCM(key, nonce, plaintext)`, where `e` is a
     * new ephemeral public key and key = HKDF(ECDH, salt = e || recipient, "rockgel/seal/v1").
     */
    fun seal(recipientPublicDer: ByteArray, plaintext: ByteArray): ByteArray {
        val ephemeral = newKeyPair()
        val ephemeralDer = ephemeral.public.encoded
        val key = sealKey(ecdh(ephemeral.private, recipientPublicDer), ephemeralDer, recipientPublicDer)
        val nonce = randomBytes(NONCE_BYTES)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        return ByteArrayOutputStream().apply {
            write(FORMAT.toInt())
            write(ephemeralDer.size shr 8)
            write(ephemeralDer.size and 0xFF)
            write(ephemeralDer)
            write(nonce)
            write(cipher.doFinal(plaintext))
        }.toByteArray()
    }

    /** Opens what [seal] made for this phone. @throws GroupProtocolException if it isn't for it. */
    fun open(myPrivate: PrivateKey, myPublicDer: ByteArray, sealed: ByteArray): ByteArray {
        if (sealed.isEmpty() || sealed[0] != FORMAT) throw UnknownFormatException()
        if (sealed.size < 3) throw GroupProtocolException("Too short")
        val length = ((sealed[1].toInt() and 0xFF) shl 8) or (sealed[2].toInt() and 0xFF)
        if (length == 0 || length > 256 || sealed.size < 3 + length + NONCE_BYTES + TAG_BITS / 8) {
            throw GroupProtocolException("Bad sealed value")
        }
        val ephemeralDer = sealed.copyOfRange(3, 3 + length)
        val key = sealKey(ecdh(myPrivate, ephemeralDer), ephemeralDer, myPublicDer)
        return decryptAt(key, sealed, 3 + length, null)
    }

    private fun sealKey(shared: ByteArray, ephemeralDer: ByteArray, recipientDer: ByteArray): ByteArray =
        hkdf(shared, ephemeralDer + recipientDer, "rockgel/seal/v1".toByteArray(Charsets.UTF_8))

    // ---- Encodings ----

    /** Unpadded base64url, the protocol's text form of binary values. */
    fun b64(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    /** Reverses [b64]. @throws GroupProtocolException if it isn't base64url. */
    fun unb64(text: String): ByteArray = try {
        Base64.getUrlDecoder().decode(text)
    } catch (e: IllegalArgumentException) {
        throw GroupProtocolException("Not base64url", e)
    }

    /** [b64] that also checks the length. */
    fun unb64(text: String, length: Int): ByteArray =
        unb64(text).also { if (it.size != length) throw GroupProtocolException("Wrong length") }

    /** A big-endian 8-byte integer. */
    fun long8(value: Long): ByteArray = ByteBuffer.allocate(8).putLong(value).array()
}

/** Data from another phone that doesn't follow the protocol, or doesn't decrypt or verify. */
open class GroupProtocolException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** A format version this app doesn't know: the other phone has a newer app ("Versioning"). */
class UnknownFormatException : GroupProtocolException("Unknown format version")
