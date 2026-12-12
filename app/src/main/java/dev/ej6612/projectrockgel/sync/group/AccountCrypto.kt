// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync.group

import java.text.Normalizer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The cryptography of accounts (docs/cloud-api.md in the server repository,
 * "Keys made from the password", "The keyring", "Proof of work"; SRS R12.3).
 * The password and the recovery code never leave the phone: they become a
 * login key, which is sent, and an unlock key, which opens the account key
 * `A`, which opens the keyring.
 *
 * The web portal and the iPhone app make the same bytes, so nothing here may
 * change without changing the API.
 *
 * Plain JVM code (no Android classes), so it is unit-tested on a computer.
 */
object AccountCrypto {

    const val ITERATIONS = 600_000

    private val KEYRING_AAD = "rockgel/keyring/v1".toByteArray(Charsets.US_ASCII)
    private val PASSWORD_AAD = "rockgel/account-key/password".toByteArray(Charsets.US_ASCII)
    private val RECOVERY_AAD = "rockgel/account-key/recovery".toByteArray(Charsets.US_ASCII)

    /** The two keys made from a password or a recovery code. */
    class Keys(val login: ByteArray, val unlock: ByteArray) {
        val loginHash: ByteArray get() = GroupCrypto.sha256(login)
    }

    /**
     * The keys made from [password] for [username] (slow: about a second).
     * The password is used in Unicode NFC, so the same password typed on any
     * keyboard gives the same keys.
     */
    fun passwordKeys(username: String, password: String, iterations: Int = ITERATIONS): Keys {
        val salt = GroupCrypto.sha256(("rockgel/account/v1/" + username.lowercase()).toByteArray(Charsets.UTF_8))
        val nfc = Normalizer.normalize(password, Normalizer.Form.NFC).toByteArray(Charsets.UTF_8)
        val master = pbkdf2(nfc, salt, iterations)
        return Keys(
            GroupCrypto.derive(master, "rockgel/account/login"),
            GroupCrypto.derive(master, "rockgel/account/unlock")
        )
    }

    /** The keys made from a recovery code (in any form the user typed it) for [username]. */
    fun recoveryKeys(username: String, code: String, iterations: Int = ITERATIONS): Keys {
        val salt = GroupCrypto.sha256(("rockgel/account/recovery/v1/" + username.lowercase()).toByteArray(Charsets.UTF_8))
        val master = pbkdf2(normalizeRecoveryCode(code).toByteArray(Charsets.US_ASCII), salt, iterations)
        return Keys(
            GroupCrypto.derive(master, "rockgel/account/recovery-login"),
            GroupCrypto.derive(master, "rockgel/account/recovery-unlock")
        )
    }

    fun wrapByPassword(unlock: ByteArray, accountKey: ByteArray) = GroupCrypto.encrypt(unlock, accountKey, PASSWORD_AAD)
    fun wrapByRecovery(unlock: ByteArray, accountKey: ByteArray) = GroupCrypto.encrypt(unlock, accountKey, RECOVERY_AAD)

    /** @throws GroupProtocolException if [unlock] doesn't open it (a wrong password, in practice). */
    fun unwrapByPassword(unlock: ByteArray, wrapped: ByteArray) = GroupCrypto.decrypt(unlock, wrapped, PASSWORD_AAD)
    fun unwrapByRecovery(unlock: ByteArray, wrapped: ByteArray) = GroupCrypto.decrypt(unlock, wrapped, RECOVERY_AAD)

    fun sealKeyring(accountKey: ByteArray, keyring: Keyring): ByteArray =
        GroupCrypto.encrypt(accountKey, keyring.toJsonBytes(Keyring.serializer()), KEYRING_AAD)

    fun openKeyring(accountKey: ByteArray, sealed: ByteArray): Keyring =
        GroupCrypto.decrypt(accountKey, sealed, KEYRING_AAD).fromJsonBytes(Keyring.serializer())

    // ---- Proof of work ----

    /**
     * The smallest counter for which SHA-256("rockgel/account/pow" ||
     * [challenge] || counter) starts with [bits] zero bits: a few seconds of
     * work before creating an account (R12.2c).
     *
     * @return the counter as 8 big-endian bytes.
     */
    fun solveProofOfWork(challenge: ByteArray, bits: Int, cancelled: () -> Boolean = { false }): ByteArray {
        require(bits in 0..64)
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val prefix = "rockgel/account/pow".toByteArray(Charsets.US_ASCII) + challenge
        var counter = 0L
        while (true) {
            val bytes = GroupCrypto.long8(counter)
            digest.update(prefix)
            val hash = digest.digest(bytes)
            if (leadingZeroBits(hash) >= bits) return bytes
            counter++
            if (counter and 0xFFFF == 0L && cancelled()) throw InterruptedException("Cancelled")
        }
    }

    internal fun leadingZeroBits(hash: ByteArray): Int {
        var count = 0
        for (b in hash) {
            val v = b.toInt() and 0xFF
            if (v == 0) {
                count += 8
                continue
            }
            return count + Integer.numberOfLeadingZeros(v) - 24
        }
        return count
    }

    // ---- PBKDF2-HMAC-SHA256 ----

    /**
     * PBKDF2-HMAC-SHA256 (RFC 8018) with a 32-byte output, over the exact
     * [password] bytes. Written out rather than taken from
     * SecretKeyFactory, whose handling of non-ASCII passwords differs
     * between Android versions.
     */
    fun pbkdf2(password: ByteArray, salt: ByteArray, iterations: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        // HMAC with an empty key isn't allowed by SecretKeySpec; HMAC pads
        // short keys with zeros, so one zero byte gives the same result.
        mac.init(SecretKeySpec(if (password.isEmpty()) ByteArray(1) else password, "HmacSHA256"))
        mac.update(salt)
        mac.update(byteArrayOf(0, 0, 0, 1))
        var u = mac.doFinal()
        val result = u.copyOf()
        for (i in 1 until iterations) {
            u = mac.doFinal(u)
            for (j in result.indices) result[j] = (result[j].toInt() xor u[j].toInt()).toByte()
        }
        return result
    }

    // ---- Usernames, passwords and recovery codes ----

    private val USERNAME = Regex("^[A-Za-z0-9_]{3,30}$")

    /** 3 to 30 letters, digits and "_" (cloud-api.md, "Conventions"). */
    fun isValidUsername(username: String): Boolean = USERNAME.matches(username)

    const val MIN_PASSWORD_CHARS = 10

    /** Why a new password isn't allowed (R12.2a); null if it is. */
    fun passwordProblem(username: String, password: String): PasswordProblem? = when {
        password.codePointCount(0, password.length) < MIN_PASSWORD_CHARS -> PasswordProblem.TooShort
        password.lowercase() in COMMON_PASSWORDS || password.lowercase().contains(username.lowercase()) ||
                password.toSet().size <= 2 -> PasswordProblem.TooCommon
        else -> null
    }

    enum class PasswordProblem { TooShort, TooCommon }

    private const val CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    const val RECOVERY_CODE_CHARS = 24

    /** A new account recovery code, 24 characters, in the form of a backup recovery code (R12.3c, R10.5a). */
    fun generateRecoveryCode(): String {
        val random = java.security.SecureRandom()
        return buildString { repeat(RECOVERY_CODE_CHARS) { append(CODE_ALPHABET[random.nextInt(CODE_ALPHABET.length)]) } }
    }

    /** Upper case, with spaces and dashes removed. */
    fun normalizeRecoveryCode(input: String): String = input.uppercase().filterNot { it == '-' || it.isWhitespace() }

    fun isValidRecoveryCode(input: String): Boolean {
        val code = normalizeRecoveryCode(input)
        return code.length == RECOVERY_CODE_CHARS && code.all { it in CODE_ALPHABET }
    }

    /** "ABCD-EFGH-…", easier to copy out by hand. */
    fun formatRecoveryCode(code: String): String = normalizeRecoveryCode(code).chunked(4).joinToString("-")

    /** Passwords of 10 or more characters that are among the most often used. */
    private val COMMON_PASSWORDS = setOf(
        "1234567890", "12345678910", "123456789a", "0123456789", "0987654321", "1111111111", "1234512345",
        "qwertyuiop", "qwertyuiop1", "1q2w3e4r5t", "1qaz2wsx3edc", "qazwsxedcrfv", "asdfghjkl1", "zxcvbnm123",
        "password12", "password123", "password1234", "passw0rd123", "iloveyou12", "iloveyou123", "princess12",
        "football12", "baseball12", "basketball", "superman12", "sunshine12", "welcome123", "letmein123",
        "trustno123", "dragon1234", "monkey1234", "starwars12", "whatever12", "michael123", "jennifer12",
        "abcdefghij", "abc1234567", "abcd123456", "a123456789", "q123456789", "admin12345", "administrator",
        "changeme12", "qwerty1234", "qwerty12345", "qwerty123456", "1234qwerty", "computer12", "internet12",
        "liverpool1", "chelsea123", "arsenal123", "manchester", "elizabeth1", "christopher", "jessica123",
        "babygirl12", "lovely1234", "loveyou123", "mylove1234", "wedding123", "wedding2026", "wedding2027",
        "wedding2028", "bride12345", "groom12345", "ourwedding", "justmarried", "mrandmrs123", "happilyeverafter",
        "rockgel123", "rockgel1234", "summer2026", "summer2027", "spring2027", "autumn2027", "winter2027",
        "november11", "september1", "december12", "1234567891", "9876543210", "1122334455", "1212121212",
        "1q2w3e4r5t6y", "zaq12wsxcde", "pa55word12", "p@ssw0rd12", "p@ssword123", "secret1234", "mustang123",
        "shadow1234", "master1234", "hello12345", "freedom123", "flower1234", "cookie1234", "pokemon123"
    )
}
