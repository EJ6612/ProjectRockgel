// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync.group

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files

/** The team cloud's format, the envelope log and the Wi-Fi connection, without a server. */
class TeamCloudAndWifiTest {

    private val group = GroupRecord(SyncMethod.ServerFirst, "https://example.org", 1)

    private fun partner(): Pair<Member, Envelopes.Signer> {
        val keys = GroupCrypto.newKeyPair()
        val id = GroupCrypto.randomBytes(ID_BYTES)
        val member = Member(
            GroupCrypto.b64(id), Role.Partner, "Alice", GroupCrypto.b64(keys.public.encoded), GroupCrypto.b64(keys.public.encoded),
            devices = listOf(MemberDevice(GroupCrypto.b64(id), GroupCrypto.b64(keys.public.encoded)))
        )
        return member to Envelopes.Signer(id, id, keys.private)
    }

    @Test
    fun teamCloud_opensOnlyWithItsEpochsSecretAndChecksTheSigner() {
        val (alice, signer) = partner()
        val secret = GroupSecret.generate()
        val change = ItemChange(ItemChange.OP_UPSERT, "events", "e1", Stamp(5, 0, alice.id))
        val gone = ItemChange(ItemChange.OP_DELETE, "events", "e2", Stamp(6, 0, alice.id))
        val snapshot = SnapshotPayload.of(group, 3, listOf(alice), listOf(change, gone), null)
        assertEquals(listOf(change), snapshot.items)
        assertEquals(listOf(gone), snapshot.tombstones)

        val body = TeamCloud.seal(snapshot, signer, 3, secret)
        // 0x01, then the epoch in clear, big-endian.
        assertArrayEquals(byteArrayOf(1, 0, 0, 0, 3), body.copyOf(5))
        assertEquals(3, TeamCloud.epochOf(body))
        val opened = TeamCloud.open(body, secret)
        assertEquals(snapshot, opened.snapshot)
        assertTrue(opened.signedByEditorIn(listOf(alice)))
        assertFalse(opened.signedByEditorIn(listOf(alice.copy(role = Role.Viewer))))
        assertFalse(opened.signedByEditorIn(listOf(partner().first)))

        // Another epoch's secret, a changed epoch byte, or a changed byte anywhere: refused.
        for (bad in listOf(
            { TeamCloud.open(body, GroupSecret.generate()) },
            { TeamCloud.open(body.copyOf().also { it[4] = 4 }, secret) },
            { TeamCloud.open(body.copyOf().also { it[body.size - 1] = (it[body.size - 1] + 1).toByte() }, secret) }
        )) {
            try {
                bad()
                fail("opened a bad copy")
            } catch (e: GroupProtocolException) {
                // expected
            }
        }
    }

    @Test
    fun snapshot_readsAnOlderAppsSingleList() {
        val (alice, _) = partner()
        val change = ItemChange(ItemChange.OP_UPSERT, "events", "e1", Stamp(5, 0, alice.id))
        val old = """{"type":"snapshot","group":{"method":"server","createdAt":1},"epoch":1,"roster":[],
            |"changes":[${groupJson.encodeToString(ItemChange.serializer(), change)}],"part":1,"parts":1}""".trimMargin()
        val payload = decodePayload(old.toByteArray()) as SnapshotPayload
        assertEquals(listOf(change), payload.allChanges)
        // A new one writes items and tombstones, not the old list.
        assertFalse(encodePayload(SnapshotPayload.of(group, 1, emptyList(), listOf(change), null)).decodeToString().contains("\"changes\""))
        assertEquals(RestorePayload("2026-12-17", 4), decodePayload(encodePayload(RestorePayload("2026-12-17", 4))))
    }

    @Test
    fun envelopeLog_keepsEnvelopesAcrossRestartsAndPrunes() {
        val dir = Files.createTempDirectory("log").toFile()
        try {
            val log = EnvelopeLog(dir)
            val a = log.add(byteArrayOf(1, 2, 3), epoch = 1, at = 1_000, mine = true)
            log.add(byteArrayOf(4), epoch = 1, at = 2_000, received = true)
            log.add(byteArrayOf(1, 2, 3), epoch = 1, at = 3_000, onMailbox = true)
            assertEquals(EnvelopeLog.idOf(byteArrayOf(1, 2, 3)), a.id)

            val reopened = EnvelopeLog(dir)
            assertEquals(2, reopened.entries(1).size)
            assertTrue(reopened.entry(a.id)!!.let { it.mine && it.onMailbox })
            assertEquals(listOf(EnvelopeLog.idOf(byteArrayOf(4))), reopened.waiting(1, mineOnly = false).map { it.id })
            assertTrue(reopened.waiting(1, mineOnly = true).isEmpty())
            assertArrayEquals(byteArrayOf(4), reopened.body(EnvelopeLog.idOf(byteArrayOf(4))))
            assertEquals(22, EnvelopeLog.shortId(a.id).length) // 16 bytes, base64url

            reopened.prune(epoch = 1, since = 1_500)
            assertEquals(1, reopened.entries(1).size)
            reopened.prune(epoch = 2, since = 0)
            assertTrue(EnvelopeLog(dir).entries(1).isEmpty())
            assertEquals(listOf("log.json"), dir.list()!!.toList())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun wifiTags_change_everyHour() {
        val key = GroupSecret.generate().wifiKey
        val now = 1_800_000_000_000L
        val tag = WifiTags.tag(key, WifiTags.hour(now))
        assertTrue(tag.matches(Regex("[0-9a-f]{16}")))
        assertEquals(tag, WifiTags.around(key, now)[1])
        assertEquals(tag, WifiTags.tag(key, WifiTags.hour(now + 1)))
        assertNotEquals(tag, WifiTags.tag(key, WifiTags.hour(now) + 1))
        assertNotEquals(tag, WifiTags.tag(GroupSecret.generate().wifiKey, WifiTags.hour(now)))
    }

    @Test
    fun wifiChannel_carriesFramesAndNeedsTheKey() = runBlocking {
        val key = GroupSecret.generate().wifiKey
        val tag = WifiTags.tag(key, 1)
        // The same key: frames go both ways, and both sides have the same transcript.
        connect(key, key, tag) { client, server ->
            client.send(WifiHave(listOf("a")))
            assertEquals(WifiHave(listOf("a")), server.receive())
            server.send(WifiDone)
            assertEquals(WifiDone, client.receive())
            client.send(WifiDone)
            assertEquals(WifiDone, server.receive())
            assertArrayEquals(client.transcript, server.transcript)
        }
        // Another team's key: the first frame doesn't decrypt.
        connect(key, GroupSecret.generate().wifiKey, tag) { client, server ->
            client.send(WifiDone)
            try {
                server.receive()
                fail("a frame from another key decrypted")
            } catch (e: WifiProtocolException) {
                // expected
            }
        }
        // A first frame over 4 KiB is refused before it is read.
        connect(key, key, tag) { client, server ->
            client.send(WifiEnvelopes(listOf("x".repeat(5000))))
            try {
                server.receive(WifiChannel.FIRST_FRAME_BYTES)
                fail("a large first frame was read")
            } catch (e: WifiProtocolException) {
                // expected
            }
        }
    }

    private suspend fun connect(clientKey: ByteArray, serverKey: ByteArray, tag: String, use: (WifiChannel, WifiChannel) -> Unit) {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
            kotlinx.coroutines.coroutineScope {
                val accepted = async(Dispatchers.IO) { listener.accept() }
                val socket = Socket(InetAddress.getLoopbackAddress(), listener.localPort)
                val incoming = accepted.await()
                socket.use {
                    incoming.use {
                        val server = async(Dispatchers.IO) { WifiChannel.server(incoming, serverKey, tag) }
                        val client = WifiChannel.client(socket, clientKey, tag)
                        use(client, server.await())
                    }
                }
            }
        }
    }
}
