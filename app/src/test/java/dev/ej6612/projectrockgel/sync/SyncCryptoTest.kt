// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.PipedInputStream
import java.io.PipedOutputStream
import kotlin.concurrent.thread

class SyncCryptoTest {

    private fun hex(text: String) = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun hkdf_matchesRfc5869TestCase1() {
        val okm = SyncCrypto.hkdf(
            secret = hex("0b".repeat(22)),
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
    fun masterKey_ignoresHowTheCodeIsTyped() {
        val code = SyncCrypto.newPairingCode()
        assertArrayEquals(
            SyncCrypto.masterKey(code),
            SyncCrypto.masterKey(dev.ej6612.projectrockgel.backup.BackupCrypto.formatRecoveryCode(code).lowercase())
        )
        assertNotEquals(
            SyncCrypto.discoveryTag(SyncCrypto.masterKey(code), 0),
            SyncCrypto.discoveryTag(SyncCrypto.masterKey(SyncCrypto.newPairingCode()), 0)
        )
    }

    @Test
    fun discoveryTag_changesEveryHour() {
        val key = SyncCrypto.masterKey(SyncCrypto.newPairingCode())
        val hour = SyncCrypto.currentHour()
        assertEquals(SyncCrypto.discoveryTag(key, hour), SyncCrypto.discoveryTag(key, hour))
        assertNotEquals(SyncCrypto.discoveryTag(key, hour), SyncCrypto.discoveryTag(key, hour + 1))
        assertEquals(16, SyncCrypto.discoveryTag(key, hour).length)
        assertEquals(1L, SyncCrypto.currentHour(3_600_000L + 59_999L))
    }

    @Test
    fun receive_refusesFramesOverTheLimitBeforeReadingThem() {
        val key = SyncCrypto.masterKey(SyncCrypto.newPairingCode())
        val link = Link()
        var serverError: Throwable? = null

        val server = thread {
            try {
                val channel = SyncCrypto.handshake(link.clientToServer, link.serverOut, key, isClient = false)
                channel.receive(SyncCrypto.MAX_UNTRUSTED_FRAME_BYTES)
            } catch (e: Throwable) {
                serverError = e
            }
        }
        val client = SyncCrypto.handshake(link.serverToClient, link.clientOut, key, isClient = true)
        client.send(ByteArray(SyncCrypto.MAX_UNTRUSTED_FRAME_BYTES + 1))
        server.join()
        assertTrue(serverError is java.io.IOException)
    }

    /** Two ends of a connection, as two pipes. */
    private class Link {
        val clientToServer = PipedInputStream(1 shl 16)
        val serverToClient = PipedInputStream(1 shl 16)
        val clientOut = PipedOutputStream(clientToServer)
        val serverOut = PipedOutputStream(serverToClient)
    }

    @Test
    fun samePairingCode_messagesGetThrough() {
        val key = SyncCrypto.masterKey(SyncCrypto.newPairingCode())
        val link = Link()
        var serverGot: ByteArray? = null

        val server = thread {
            val channel = SyncCrypto.handshake(link.clientToServer, link.serverOut, key, isClient = false)
            serverGot = channel.receive()
            channel.send("pong".toByteArray())
        }
        val client = SyncCrypto.handshake(link.serverToClient, link.clientOut, key, isClient = true)
        client.send("ping 💍".toByteArray())
        assertEquals("pong", client.receive().decodeToString())
        server.join()
        assertEquals("ping 💍", serverGot?.decodeToString())
    }

    @Test
    fun differentPairingCodes_areRefused() {
        val link = Link()
        var serverError: Throwable? = null
        var serverGot: ByteArray? = null

        val server = thread {
            try {
                val channel = SyncCrypto.handshake(
                    link.clientToServer, link.serverOut,
                    SyncCrypto.masterKey(SyncCrypto.newPairingCode()), isClient = false
                )
                serverGot = channel.receive()
            } catch (e: Throwable) {
                serverError = e
            }
        }
        val client = SyncCrypto.handshake(
            link.serverToClient, link.clientOut,
            SyncCrypto.masterKey(SyncCrypto.newPairingCode()), isClient = true
        )
        client.send("hello".toByteArray())
        server.join()
        assertNull(serverGot)
        assertEquals(NotPairedException::class.java, serverError?.javaClass)
    }

    @Test
    fun pairing_bothPhonesShowTheSameCode_andCanTalk() {
        val link = Link()
        var serverResult: PairingCrypto.Result? = null
        var serverGot: String? = null

        val server = thread {
            serverResult = PairingCrypto.handshake(link.clientToServer, link.serverOut, isClient = false)
            serverGot = serverResult!!.channel.receive().decodeToString()
        }
        val client = PairingCrypto.handshake(link.serverToClient, link.clientOut, isClient = true)
        client.channel.send("hello".toByteArray())
        server.join()

        assertEquals(6, client.comparisonCode.length)
        assertTrue(client.comparisonCode.all { it.isDigit() })
        assertEquals(client.comparisonCode, serverResult?.comparisonCode)
        assertEquals("hello", serverGot)
    }

    @Test
    fun comparisonCode_isSixDigitsWithLeadingZeros() {
        repeat(200) {
            val code = PairingCrypto.comparisonCode(SyncCrypto.newNonce(), SyncCrypto.newNonce())
            assertTrue(code, code.length == 6 && code.all { it.isDigit() })
        }
    }
}
