// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

/**
 * What a phone does with Wi-Fi frames it shouldn't accept: from someone on
 * the network, or changed, repeated or reordered on the way. Each case must
 * end the connection with an exception before the message is used.
 */
class SecureChannelTest {

    private fun newKey() = ByteArray(32).also(java.security.SecureRandom()::nextBytes)
    private val key = newKey()

    /** The bytes a phone sending with [key] puts on the wire for [messages]. */
    private fun wire(vararg messages: ByteArray, sendKey: ByteArray = key): ByteArray {
        val out = ByteArrayOutputStream()
        val channel = SecureChannel(DataInputStream(ByteArrayInputStream(ByteArray(0))), DataOutputStream(out), sendKey, ByteArray(32))
        messages.forEach(channel::send)
        return out.toByteArray()
    }

    /** The frames in [bytes], each with its 4-byte length. */
    private fun frames(bytes: ByteArray): List<ByteArray> {
        val input = DataInputStream(ByteArrayInputStream(bytes))
        val list = mutableListOf<ByteArray>()
        while (input.available() > 0) {
            val size = input.readInt()
            list += ByteArray(4 + size).also { frame ->
                frame[0] = (size ushr 24).toByte(); frame[1] = (size ushr 16).toByte()
                frame[2] = (size ushr 8).toByte(); frame[3] = size.toByte()
                input.readFully(frame, 4, size)
            }
        }
        return list
    }

    /** A phone receiving with [key] that reads [bytes]. */
    private fun receiver(bytes: ByteArray, receiveKey: ByteArray = key) =
        SecureChannel(DataInputStream(ByteArrayInputStream(bytes)), DataOutputStream(ByteArrayOutputStream()), ByteArray(32), receiveKey)

    /** Just a frame's 4-byte length, with no body. */
    private fun sizeOnly(size: Int): ByteArray =
        ByteArrayOutputStream().also { DataOutputStream(it).writeInt(size) }.toByteArray()

    @Test
    fun framesInOrder_getThrough() {
        val channel = receiver(wire("one".toByteArray(), "two".toByteArray()))
        assertEquals("one", channel.receive().decodeToString())
        assertEquals("two", channel.receive().decodeToString())
    }

    @Test
    fun aRepeatedFrame_isRefused() {
        val (first) = frames(wire("one".toByteArray()))
        val channel = receiver(first + first)
        assertEquals("one", channel.receive().decodeToString())
        assertThrows(NotPairedException::class.java) { channel.receive() }
    }

    @Test
    fun framesOutOfOrder_areRefused() {
        val (first, second) = frames(wire("one".toByteArray(), "two".toByteArray()))
        assertThrows(NotPairedException::class.java) { receiver(second + first).receive() }
    }

    @Test
    fun aDroppedFrame_isNoticed() {
        val (_, second) = frames(wire("one".toByteArray(), "two".toByteArray()))
        assertThrows(NotPairedException::class.java) { receiver(second).receive() }
    }

    @Test
    fun aChangedFrame_isRefused() {
        val frame = wire("pay the florist".toByteArray())
        for (index in listOf(4, frame.size / 2, frame.size - 1)) { // first byte, middle, and the tag
            val changed = frame.copyOf().also { it[index] = (it[index].toInt() xor 1).toByte() }
            assertThrows("byte $index", NotPairedException::class.java) { receiver(changed).receive() }
        }
    }

    @Test
    fun aFrameWithTheWrongKey_isRefused() {
        assertThrows(NotPairedException::class.java) { receiver(wire("hello".toByteArray(), sendKey = newKey())).receive() }
    }

    /** A phone's own frame sent back to it: each direction has its own key, so it doesn't decrypt. */
    @Test
    fun aReflectedFrame_isRefused() {
        val code = SyncCrypto.masterKey(SyncCrypto.newPairingCode())
        java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { listener ->
            var server: SecureChannel? = null
            var serverSocket: java.net.Socket? = null
            val t = kotlin.concurrent.thread {
                serverSocket = listener.accept()
                server = SyncCrypto.handshake(serverSocket!!.getInputStream(), serverSocket!!.getOutputStream(), code, isClient = false)
            }
            java.net.Socket(listener.inetAddress, listener.localPort).use { socket ->
                val tap = ByteArrayOutputStream()
                val client = SyncCrypto.handshake(socket.getInputStream(), TeeStream(socket.getOutputStream(), tap), code, isClient = true)
                t.join()
                val handshakeBytes = tap.size()
                client.send("mine".toByteArray())
                assertEquals("mine", server!!.receive().decodeToString())
                // The client's own frame, sent back to it by the other end.
                serverSocket!!.getOutputStream().apply { write(tap.toByteArray().copyOfRange(handshakeBytes, tap.size())); flush() }
                assertThrows(NotPairedException::class.java) { client.receive() }
            }
            serverSocket?.close()
        }
    }

    @Test
    fun badSizes_areRefusedBeforeReading() {
        // Shorter than a GCM tag, zero, negative, and over the limit: refused from the length alone, so the
        // phone never sets aside memory for them (the frames below have no body at all).
        for (size in listOf(15, 0, -1, Int.MIN_VALUE, SyncCrypto.MAX_FRAME_BYTES + 1)) {
            val e = assertThrows("size $size", IOException::class.java) { receiver(sizeOnly(size)).receive() }
            assertEquals("Bad message size", e.message)
        }
        // A stranger's first frame is held to the much smaller limit.
        val big = wire(ByteArray(SyncCrypto.MAX_UNTRUSTED_FRAME_BYTES))
        assertThrows(IOException::class.java) { receiver(big).receive(SyncCrypto.MAX_UNTRUSTED_FRAME_BYTES) }
        val small = wire(ByteArray(SyncCrypto.MAX_UNTRUSTED_FRAME_BYTES - 16))
        assertEquals(SyncCrypto.MAX_UNTRUSTED_FRAME_BYTES - 16, receiver(small).receive(SyncCrypto.MAX_UNTRUSTED_FRAME_BYTES).size)
    }

    @Test
    fun aFrameCutShort_endsTheConnection() {
        val frame = wire("hello".toByteArray())
        assertThrows(java.io.EOFException::class.java) { receiver(frame.copyOf(frame.size - 1)).receive() }
    }

    @Test
    fun aConnectionThatIsntRockgel_isRefusedInTheHandshake() {
        val code = SyncCrypto.masterKey(SyncCrypto.newPairingCode())
        fun handshakeWith(bytes: ByteArray) =
            SyncCrypto.handshake(ByteArrayInputStream(bytes), ByteArrayOutputStream(), code, isClient = false)
        val nonce = SyncCrypto.newNonce()
        val e = assertThrows(IOException::class.java) { handshakeWith("GET / HTTP/1.1\r\n\r\n".toByteArray()) }
        assertEquals("Not a sync connection", e.message)
        // The right magic, then a key block of size 0 or larger than any key.
        for (keySize in listOf(0, 0xFFFF)) {
            val bytes = SyncCrypto.MAGIC + nonce + byteArrayOf((keySize ushr 8).toByte(), keySize.toByte())
            assertEquals("Bad key size", assertThrows(IOException::class.java) { handshakeWith(bytes) }.message)
        }
        // A key block that isn't a P-256 public key.
        val junk = ByteArray(65) { 4 }
        val bytes = SyncCrypto.MAGIC + nonce + byteArrayOf(0, junk.size.toByte()) + junk
        assertThrows(Exception::class.java) { handshakeWith(bytes) }
    }

    /** Writes to [main] and keeps a copy in [copy]. */
    private class TeeStream(private val main: java.io.OutputStream, private val copy: java.io.OutputStream) : java.io.OutputStream() {
        override fun write(b: Int) { main.write(b); copy.write(b) }
        override fun write(b: ByteArray, off: Int, len: Int) { main.write(b, off, len); copy.write(b, off, len) }
        override fun flush() = main.flush()
    }
}
