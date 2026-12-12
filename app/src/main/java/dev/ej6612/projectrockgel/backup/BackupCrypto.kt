// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.backup

import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Encrypts and decrypts backups with a recovery code (SRS R10.5).
 *
 * Uses only the encryption built into Android (javax.crypto), with standard
 * methods any platform has, so another app (such as a future iOS version
 * using CryptoKit and CommonCrypto) can read the same files:
 * - The recovery code is turned into a 256-bit key with PBKDF2-HMAC-SHA256
 *   and a random salt.
 * - The data is encrypted with AES-256-GCM, which also detects a wrong code
 *   or a damaged file.
 *
 * See docs/backup-format.md for the exact layout.
 */
object BackupCrypto {

    /** The letters a recovery code uses: no 0/O or 1/I, which are easy to mix up. */
    private const val CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

    /** 24 characters from 32 choices: 120 bits, far too many to guess. */
    const val CODE_LENGTH = 24

    /**
     * PBKDF2 rounds. The code is random rather than a password a person
     * chose, so it doesn't rely on a slow key derivation to be safe; this
     * still keeps unlocking quick on older phones.
     */
    const val DEFAULT_ITERATIONS = 100_000

    private const val SALT_BYTES = 16
    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128
    private const val KEY_BITS = 256

    /**
     * Extra text checked by GCM but not stored, so a file can't be passed
     * off as a different format version.
     */
    private val ASSOCIATED_DATA = "rockgel-backup-v1".toByteArray(Charsets.US_ASCII)

    private val random = SecureRandom()

    /** Makes a new random recovery code, without dashes. */
    fun generateRecoveryCode(): String =
        buildString {
            repeat(CODE_LENGTH) { append(CODE_ALPHABET[random.nextInt(CODE_ALPHABET.length)]) }
        }

    /**
     * Shows a code in groups of four, e.g. "ABCD-EFGH-…", so it is easier to
     * read and copy out by hand.
     */
    fun formatRecoveryCode(code: String): String = normalizeRecoveryCode(code).chunked(4).joinToString("-")

    /**
     * Turns what the user typed into the code itself: capital letters, with
     * spaces and dashes removed. Doesn't check that it is valid.
     */
    fun normalizeRecoveryCode(input: String): String =
        input.uppercase().filterNot { it == '-' || it.isWhitespace() }

    /** True if [input] could be a recovery code (after [normalizeRecoveryCode]). */
    fun isValidRecoveryCode(input: String): Boolean {
        val code = normalizeRecoveryCode(input)
        return code.length == CODE_LENGTH && code.all { it in CODE_ALPHABET }
    }

    /** A new random salt for one backup. */
    fun newSalt(): ByteArray = ByteArray(SALT_BYTES).also(random::nextBytes)

    /** Encrypts [plain] with [code]. Returns nonce (12 bytes) + ciphertext + tag (16 bytes). */
    fun encrypt(plain: ByteArray, code: String, salt: ByteArray, iterations: Int): ByteArray =
        seal(plain, deriveKey(code, salt, iterations))

    /**
     * Encrypts [plain] with a 32-byte key used as it is: the account's
     * backup key, for cloud backups (SRS R11.7h). Same layout as [encrypt].
     */
    fun encryptWithKey(plain: ByteArray, key: ByteArray): ByteArray = seal(plain, aesKey(key))

    /**
     * Decrypts what [encryptWithKey] made.
     *
     * @throws WrongRecoveryCodeException if the key is wrong or the data was changed.
     */
    fun decryptWithKey(sealed: ByteArray, key: ByteArray): ByteArray = open(sealed, aesKey(key))

    private fun aesKey(key: ByteArray): SecretKeySpec {
        require(key.size == KEY_BITS / 8) { "A backup key is 32 bytes" }
        return SecretKeySpec(key, "AES")
    }

    private fun seal(plain: ByteArray, key: SecretKeySpec): ByteArray {
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(ASSOCIATED_DATA)
        return nonce + cipher.doFinal(plain)
    }

    /**
     * Decrypts what [encrypt] made.
     *
     * @throws WrongRecoveryCodeException if the code is wrong or the data was changed;
     *   GCM can't tell the two apart.
     */
    fun decrypt(sealed: ByteArray, code: String, salt: ByteArray, iterations: Int): ByteArray {
        if (sealed.size < NONCE_BYTES + TAG_BITS / 8) throw WrongRecoveryCodeException()
        return open(sealed, deriveKey(code, salt, iterations))
    }

    private fun open(sealed: ByteArray, key: SecretKeySpec): ByteArray {
        if (sealed.size < NONCE_BYTES + TAG_BITS / 8) throw WrongRecoveryCodeException()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            key,
            GCMParameterSpec(TAG_BITS, sealed, 0, NONCE_BYTES)
        )
        cipher.updateAAD(ASSOCIATED_DATA)
        return try {
            cipher.doFinal(sealed, NONCE_BYTES, sealed.size - NONCE_BYTES)
        } catch (_: AEADBadTagException) {
            throw WrongRecoveryCodeException()
        }
    }

    /** PBKDF2-HMAC-SHA256 over the normalized code (as ASCII), giving an AES-256 key. */
    private fun deriveKey(code: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(normalizeRecoveryCode(code).toCharArray(), salt, iterations, KEY_BITS)
        try {
            val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            return SecretKeySpec(bytes, "AES")
        } finally {
            spec.clearPassword()
        }
    }
}

/** The recovery code doesn't open this backup (or the encrypted data was changed). */
class WrongRecoveryCodeException : Exception("Wrong recovery code")
