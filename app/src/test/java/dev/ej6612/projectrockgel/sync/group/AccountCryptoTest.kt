// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync.group

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Account keys, the keyring, proof of work and device certificates (docs/cloud-api.md, "Accounts"). */
class AccountCryptoTest {

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    @Test
    fun pbkdf2_matchesTheStandardTestVector() {
        val key = AccountCrypto.pbkdf2("password".toByteArray(), "salt".toByteArray(), 4096)
        assertEquals("c5e478d59288c841aa530db6845c4c8d962893a001ce4e11a4963873aa98134a", hex(key))
    }

    /** The same keys as Go's crypto/pbkdf2 and crypto/hkdf, which the server's tests and the portal match. */
    @Test
    fun passwordKeys_matchTheServerSide() {
        // "café" typed with a combining accent: the same keys as the precomposed form (NFC).
        val keys = AccountCrypto.passwordKeys("JaneDoe88", "café wedding", iterations = 1000)
        assertEquals("6e269785d254b98f17748f942e247803de9f4d7d1226206a029a0a782b80f5a0", hex(keys.login))
        assertEquals("1663275d8384f9aacafb2f00050dcce6321c481b9bb876c6b0c484fd84c969a1", hex(keys.unlock))
        // The username isn't case-sensitive.
        assertArrayEquals(keys.login, AccountCrypto.passwordKeys("janedoe88", "café wedding", iterations = 1000).login)

        val recovery = AccountCrypto.recoveryKeys("JaneDoe88", "abcd-efgh jklm-npqr-stuv-wxyz", iterations = 1000)
        assertEquals("a46193217f8b000783ae8bcdb6f40c22400609d02f4095cd31fac7c498c3103f", hex(recovery.login))
    }

    @Test
    fun accountKey_wrapsAndTheKeyringOpens() {
        val keys = AccountCrypto.passwordKeys("jane", "a long password", iterations = 10)
        val accountKey = GroupCrypto.randomBytes(32)
        val wrapped = AccountCrypto.wrapByPassword(keys.unlock, accountKey)
        assertArrayEquals(accountKey, AccountCrypto.unwrapByPassword(keys.unlock, wrapped))
        // The recovery wrapping uses other associated data, so the two can't be swapped.
        try {
            AccountCrypto.unwrapByRecovery(keys.unlock, wrapped)
            fail()
        } catch (e: GroupProtocolException) {
            // expected
        }

        val keyring = Keyring.generate()
        val sealed = AccountCrypto.sealKeyring(accountKey, keyring)
        assertEquals(keyring, AccountCrypto.openKeyring(accountKey, sealed))
    }

    @Test
    fun keyring_keepsTheNewestEpochOfATeam() {
        val record = GroupRecord(SyncMethod.ServerFirst, "https://example.org", 1)
        val team = KeyringTeam(record, "https://example.org", Role.Partner, "m1", "s3", epoch = 3)
        val keyring = Keyring.generate().withTeam(team)
        assertEquals(keyring, keyring.withTeam(team.copy(secret = "s2", epoch = 2)))
        assertEquals("s4", keyring.withTeam(team.copy(secret = "s4", epoch = 4)).teams.single().secret)
        assertTrue(keyring.withoutTeam("https://example.org", "m1").teams.isEmpty())
    }

    @Test
    fun proofOfWork_meetsTheBits() {
        val challenge = GroupCrypto.randomBytes(16)
        val counter = AccountCrypto.solveProofOfWork(challenge, 12)
        val hash = GroupCrypto.sha256("rockgel/account/pow".toByteArray() + challenge + counter)
        assertTrue(AccountCrypto.leadingZeroBits(hash) >= 12)
        assertEquals(8, AccountCrypto.leadingZeroBits(byteArrayOf(0, 0xFF.toByte())))
        assertEquals(9, AccountCrypto.leadingZeroBits(byteArrayOf(0, 0x7F)))
    }

    @Test
    fun usernamesPasswordsAndCodes() {
        assertTrue(AccountCrypto.isValidUsername("Jane_Doe88"))
        assertFalse(AccountCrypto.isValidUsername("jd"))
        assertFalse(AccountCrypto.isValidUsername("jane doe"))
        assertEquals(AccountCrypto.PasswordProblem.TooShort, AccountCrypto.passwordProblem("jane", "short"))
        assertEquals(AccountCrypto.PasswordProblem.TooCommon, AccountCrypto.passwordProblem("jane", "password123"))
        assertEquals(AccountCrypto.PasswordProblem.TooCommon, AccountCrypto.passwordProblem("jane", "jane's password"))
        assertNull(AccountCrypto.passwordProblem("jane", "purple tulips at noon"))
        val code = AccountCrypto.generateRecoveryCode()
        assertTrue(AccountCrypto.isValidRecoveryCode(AccountCrypto.formatRecoveryCode(code).lowercase()))
    }

    @Test
    fun deviceCertificates_tieADeviceToItsMember() {
        val identity = GroupCrypto.newKeyPair()
        val deviceKey = GroupCrypto.newKeyPair()
        val memberId = GroupCrypto.b64(GroupCrypto.randomBytes(ID_BYTES))
        val deviceId = GroupCrypto.b64(GroupCrypto.randomBytes(ID_BYTES))
        val device = MemberDevice.certified(memberId, deviceId, GroupCrypto.b64(deviceKey.public.encoded), identity.private, 1)
        val member = Member(
            memberId, Role.Partner, "Jane", GroupCrypto.b64(identity.public.encoded),
            GroupCrypto.b64(GroupCrypto.newKeyPair().public.encoded), devices = listOf(device)
        )
        assertTrue(device.isValidFor(member))
        assertArrayEquals(deviceKey.public.encoded, member.deviceSigningKey(deviceId))

        // Another member's identity, or another key in the entry, doesn't pass.
        assertFalse(device.isValidFor(member.copy(signingPub = GroupCrypto.b64(GroupCrypto.newKeyPair().public.encoded))))
        val swapped = device.copy(signingPub = GroupCrypto.b64(GroupCrypto.newKeyPair().public.encoded))
        assertNull(member.copy(devices = listOf(swapped)).deviceSigningKey(deviceId))

        // A member with no account: one device, the identity key, no certificate.
        val viewer = member.copy(devices = listOf(MemberDevice(memberId, member.signingPub)))
        assertArrayEquals(identity.public.encoded, viewer.deviceSigningKey(memberId))
        assertNull(member.copy(devices = listOf(MemberDevice(deviceId, member.signingPub))).deviceSigningKey(deviceId))
    }

    @Test
    fun rosterPayloads_roundTrip() {
        val identity = GroupCrypto.newKeyPair()
        val member = Member("m", Role.Coordinator, "Carol", GroupCrypto.b64(identity.public.encoded), "a")
        val add = decodePayload(encodePayload(RosterPayload.of(RosterPayload.ADD, member))) as RosterPayload
        assertEquals(member, add.memberEntry)

        val device = MemberDevice("d", "k", "c", "s")
        val text = encodePayload(RosterPayload.deviceAdd("m", device)).decodeToString()
        assertTrue(text, text.contains("\"member\":\"m\""))
        val deviceAdd = decodePayload(text.toByteArray()) as RosterPayload
        assertEquals("m", deviceAdd.memberId)
        assertEquals(device, deviceAdd.addedDevice)

        val remove = decodePayload(encodePayload(RosterPayload.deviceRemove("m", "d"))) as RosterPayload
        assertEquals("d", remove.removedDeviceId)
        assertNull(remove.memberEntry)
    }
}
