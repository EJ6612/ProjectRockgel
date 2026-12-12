// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.backup

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupCryptoTest {

    // Few rounds keep the tests quick; the real default is much higher.
    private val iterations = 1_000

    @Test
    fun recoveryCode_isTheRightLengthAndAlphabet() {
        repeat(50) {
            val code = BackupCrypto.generateRecoveryCode()
            assertEquals(BackupCrypto.CODE_LENGTH, code.length)
            assertTrue(BackupCrypto.isValidRecoveryCode(code))
            assertFalse(code.any { it in "01OI" })
        }
    }

    @Test
    fun recoveryCode_formattingAndTypingAreForgiving() {
        val code = "ABCDEFGHJKLMNPQRSTUVWXYZ"
        assertEquals("ABCD-EFGH-JKLM-NPQR-STUV-WXYZ", BackupCrypto.formatRecoveryCode(code))
        assertEquals(code, BackupCrypto.normalizeRecoveryCode(" abcd-efgh jklm-NPQR-stuv-wxyz "))
        assertTrue(BackupCrypto.isValidRecoveryCode("abcd efgh jklm npqr stuv wxyz"))
        assertFalse(BackupCrypto.isValidRecoveryCode("ABCD-EFGH"))
        assertFalse(BackupCrypto.isValidRecoveryCode("0BCD-EFGH-JKLM-NPQR-STUV-WXYZ"))
    }

    @Test
    fun encryptThenDecrypt_givesBackTheData() {
        val code = BackupCrypto.generateRecoveryCode()
        val salt = BackupCrypto.newSalt()
        val plain = "Hello, wedding 💍".toByteArray()

        val sealed = BackupCrypto.encrypt(plain, code, salt, iterations)
        assertNotEquals(plain.toList(), sealed.toList())
        // 12-byte nonce + data + 16-byte tag.
        assertEquals(12 + plain.size + 16, sealed.size)

        // The code can be typed in any style.
        val typed = BackupCrypto.formatRecoveryCode(code).lowercase()
        assertArrayEquals(plain, BackupCrypto.decrypt(sealed, typed, salt, iterations))
    }

    @Test(expected = WrongRecoveryCodeException::class)
    fun decrypt_withTheWrongCode_fails() {
        val salt = BackupCrypto.newSalt()
        val sealed = BackupCrypto.encrypt("data".toByteArray(), BackupCrypto.generateRecoveryCode(), salt, iterations)
        BackupCrypto.decrypt(sealed, BackupCrypto.generateRecoveryCode(), salt, iterations)
    }

    @Test(expected = WrongRecoveryCodeException::class)
    fun decrypt_changedData_fails() {
        val code = BackupCrypto.generateRecoveryCode()
        val salt = BackupCrypto.newSalt()
        val sealed = BackupCrypto.encrypt("data".toByteArray(), code, salt, iterations)
        sealed[sealed.size / 2] = (sealed[sealed.size / 2].toInt() xor 1).toByte()
        BackupCrypto.decrypt(sealed, code, salt, iterations)
    }
}
