package dev.ej6612.projectrockgel.sync.group

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class GroupCryptoTest {

    private fun hex(text: String) = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun hkdf_matchesRfc5869TestCase1() {
        val okm = GroupCrypto.hkdf(
            ikm = hex("0b".repeat(22)),
            salt = hex("000102030405060708090a0b0c"),
            info = hex("f0f1f2f3f4f5f6f7f8f9"),
            length = 42
        )
        assertArrayEquals(
            hex("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865"),
            okm
        )
    }

    @Test
    fun derive_usesZeroSalt() {
        // RFC 5869 test case 3: no salt means 32 zero bytes, like the protocol's HKDF(k, label).
        val okm = GroupCrypto.hkdf(hex("0b".repeat(22)), ByteArray(32), ByteArray(0), 42)
        assertArrayEquals(
            hex("8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d9d201395faa4b61a96c8"),
            okm
        )
    }

    @Test
    fun seal_opensOnlyForTheRecipient() {
        val recipient = GroupCrypto.newKeyPair()
        val other = GroupCrypto.newKeyPair()
        val sealed = GroupCrypto.seal(recipient.public.encoded, "welcome".toByteArray())
        assertEquals(GroupCrypto.FORMAT, sealed[0])
        assertEquals("welcome", GroupCrypto.open(recipient.private, recipient.public.encoded, sealed).decodeToString())
        try {
            GroupCrypto.open(other.private, other.public.encoded, sealed)
            fail("opened by the wrong phone")
        } catch (e: GroupProtocolException) {
            // expected
        }
    }

    @Test
    fun decrypt_refusesAnUnknownVersion() {
        val key = GroupCrypto.randomBytes(32)
        val sealed = GroupCrypto.encrypt(key, "x".toByteArray())
        sealed[0] = 2
        try {
            GroupCrypto.decrypt(key, sealed)
            fail()
        } catch (e: UnknownFormatException) {
            // expected: "Update Rockgel to keep syncing"
        }
    }

    @Test
    fun envelope_roundTripsAndChecksTheSigner() {
        val secret = GroupSecret.generate()
        val alice = GroupCrypto.newKeyPair()
        val bob = GroupCrypto.newKeyPair()
        val id = GroupCrypto.randomBytes(ID_BYTES)
        val inner = """{"type":"changes","changes":[]}""".toByteArray()
        val body = Envelopes.forMailbox(inner, id, 1, alice.private, secret.mailboxId, secret.encryptKey)

        val opened = Envelopes.openMailbox(body, secret.mailboxId, secret.encryptKey)
        assertArrayEquals(id, opened.from)
        assertEquals(1, opened.epoch)
        assertArrayEquals(inner, opened.inner)
        assertTrue(opened.verifiedBy(alice.public.encoded))
        assertFalse(opened.verifiedBy(bob.public.encoded))

        // Another mailbox's key doesn't open it.
        val other = GroupSecret.generate()
        try {
            Envelopes.openMailbox(body, other.mailboxId, other.encryptKey)
            fail()
        } catch (e: GroupProtocolException) {
            // expected
        }
    }

    @Test
    fun inboxEnvelope_opensWithTheAgreementKey() {
        val phone = PhoneSecret.generate()
        val recipient = GroupCrypto.newKeyPair()
        val sender = GroupCrypto.newKeyPair()
        val body = Envelopes.forInbox(
            "hi".toByteArray(), GroupCrypto.randomBytes(ID_BYTES), 3, sender.private,
            phone.inboxId, recipient.public.encoded
        )
        val opened = Envelopes.openInbox(body, phone.inboxId, recipient.private, recipient.public.encoded)
        assertEquals("hi", opened.inner.decodeToString())
        assertTrue(opened.verifiedBy(sender.public.encoded))
    }

    @Test
    fun inviteCode_isSixDigitsAndDependsOnTheRequest() {
        val secret = InviteSecret.generate()
        val code = secret.code("request".toByteArray())
        assertEquals(6, code.length)
        assertTrue(code.all(Char::isDigit))
        assertEquals(code, secret.code("request".toByteArray()))
        assertNotSameCodeForMostRequests(secret)
    }

    private fun assertNotSameCodeForMostRequests(secret: InviteSecret) {
        val codes = (1..20).map { secret.code("request $it".toByteArray()) }.toSet()
        assertTrue(codes.size > 15)
    }

    @Test
    fun inviteLink_roundTripsInEveryForm() {
        val secret = InviteSecret.generate()
        val link = InviteLink("https://rockgel.ej6612.dev", secret)
        val text = link.toLink()
        assertTrue(text.startsWith("https://rockgel.ej6612.dev/join#v1."))

        for (form in listOf(text, link.toAppLink(), "  $text\n", text.chunked(20).joinToString("\n"))) {
            val parsed = InviteLink.parse(form)
            assertNotNull(form, parsed)
            assertEquals("https://rockgel.ej6612.dev", parsed!!.server)
            assertArrayEquals(secret.bytes, parsed.secret.bytes)
        }

        // A server with a path keeps it.
        val withPath = InviteLink.parse("https://example.org/rockgel/join#v1." + GroupCrypto.b64(secret.bytes))
        assertEquals("https://example.org/rockgel", withPath!!.server)

        // Wi-Fi-only: no server.
        val wifi = InviteLink.parse(InviteLink(null, secret).toLink())
        assertNotNull(wifi)
        assertNull(wifi!!.server)
    }

    @Test
    fun inviteLink_refusesOtherLinks() {
        val s = GroupCrypto.b64(InviteSecret.generate().bytes)
        listOf(
            "http://example.org/join#v1.$s", // not https (R11.11b)
            "https://example.org/join#v2.$s",
            "https://example.org/join#v1.short",
            "https://example.org/other#v1.$s",
            "https://example.org/join",
            "rockgel://join/v1?server=http%3A%2F%2Fexample.org&s=$s",
            "rockgel://other?s=$s",
            "not a link"
        ).forEach { assertNull(it, InviteLink.parse(it)) }
    }

    @Test
    fun normalizeServer() {
        assertEquals("https://rockgel.ej6612.dev", InviteLink.normalizeServer(" https://Rockgel.EJ6612.dev/ "))
        assertNull(InviteLink.normalizeServer("http://rockgel.ej6612.dev"))
        assertNull(InviteLink.normalizeServer("rockgel.ej6612.dev"))
    }

    @Test
    fun payloads_roundTripAndUnknownTypesAreSkipped() {
        val stamp = Stamp(1_765_000_000_000, 0, "AAAAAAAAAAAAAAAAAAAAAA")
        val payload = ChangesPayload(
            listOf(ItemChange(ItemChange.OP_DELETE, "events", "e1", stamp)),
            WeddingDateValue("2027-04-17", stamp)
        )
        val bytes = encodePayload(payload)
        val text = bytes.decodeToString()
        assertTrue(text, text.contains("\"type\":\"changes\""))
        assertTrue(text, text.contains("[1765000000000,0,\"AAAAAAAAAAAAAAAAAAAAAA\"]"))
        assertEquals(payload, decodePayload(bytes))

        assertNull(decodePayload("""{"type":"from-the-future","x":1}""".toByteArray()))
        assertEquals(
            ChangesPayload(),
            decodePayload("""{"type":"changes","newField":true}""".toByteArray())
        )
    }

    @Test
    fun stamps_compareInOrder() {
        val a = Stamp(10, 0, "B")
        assertTrue(Stamp(11, 0, "A") > a)
        assertTrue(Stamp(10, 1, "A") > a)
        assertTrue(Stamp(10, 0, "C") > a)
    }

    @Test
    fun chunk_keepsPartsSmall() {
        val stamp = Stamp(1, 0, "m")
        val big = kotlinx.serialization.json.JsonObject(
            mapOf("notes" to kotlinx.serialization.json.JsonPrimitive("x".repeat(600_000)))
        )
        val changes = (1..10).map { ItemChange(ItemChange.OP_UPSERT, "checklists", "c$it", stamp, big) }
        val parts = GroupClient.chunk(changes)
        assertTrue(parts.size >= 3)
        assertEquals(changes, parts.flatten())
        assertTrue(GroupClient.chunk(emptyList()).isEmpty())
    }
}
