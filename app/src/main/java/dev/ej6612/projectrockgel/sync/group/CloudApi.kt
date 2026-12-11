package dev.ej6612.projectrockgel.sync.group

import kotlinx.serialization.Serializable
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * The Rockgel server's sync API (docs/cloud-api.md in the server repository;
 * SRS R11.8): mailboxes and invites. Every call is one HTTPS request,
 * blocking, so call it from a background thread.
 *
 * Plain JVM code (HttpURLConnection), so it is tested against a real server
 * on a computer.
 *
 * @param server the server's address, e.g. https://rockgel.ej6612.dev, with no final "/".
 */
class CloudApi(val server: String) {

    @Serializable
    data class Info(
        val service: String = "",
        val apiVersion: Int = 0,
        val serverVersion: String = "",
        val maxMessageBytes: Int = 0
    )

    @Serializable
    private data class RoleBody(val role: String)

    @Serializable
    private data class SeqBody(val seq: Long = 0)

    @Serializable
    private data class AckedBody(val ackedSeq: Long = 0)

    @Serializable
    private data class AckBody(val reader: String, val upTo: Long)

    @Serializable
    private data class TokenBody(val token: String)

    @Serializable
    private data class ExpiresBody(val expiresAt: String = "")

    @Serializable
    private data class StateBody(val state: String = "")

    @Serializable
    private data class MessageBody(val seq: Long, val body: String)

    @Serializable
    private data class MessageList(val messages: List<MessageBody> = emptyList(), val more: Boolean = false)

    @Serializable
    private data class InviteStatusBody(val state: String, val expiresAt: String = "", val joinRequest: String? = null)

    /** A message fetched from a mailbox. */
    class Message(val seq: Long, val body: ByteArray)

    /** A page of messages; [more] if further ones are waiting. */
    class Page(val messages: List<Message>, val more: Boolean)

    /** The inviter's view of an invite: "open", "requested" or "approved", and the join request if any. */
    class InviteStatus(val state: String, val joinRequest: ByteArray?)

    /** What a joiner waiting for the inviter gets. */
    sealed interface InviteAnswer {
        /** Still waiting: "open" or "requested". */
        data class Waiting(val state: String) : InviteAnswer
        /** The sealed welcome. */
        class Approved(val welcome: ByteArray) : InviteAnswer
    }

    /** The server's description; check it before saving an address (R11.11b). */
    fun info(): Info = call("GET", "/v1/info").json(Info.serializer())

    // ---- Mailboxes ----

    /** Creates a mailbox owned by [key]. Already owning it is fine. */
    fun createMailbox(key: ByteArray, mailbox: ByteArray) {
        call("PUT", "/v1/mailboxes/${b(mailbox)}", key)
    }

    fun deleteMailbox(key: ByteArray, mailbox: ByteArray) {
        call("DELETE", "/v1/mailboxes/${b(mailbox)}", key)
    }

    /** Gives the key whose SHA-256 is [keyHash] a role on [mailbox] (owner only). */
    fun grant(key: ByteArray, mailbox: ByteArray, keyHash: ByteArray, role: String) {
        call("PUT", "/v1/mailboxes/${b(mailbox)}/grants/${b(keyHash)}", key, json(RoleBody(role), RoleBody.serializer()))
    }

    fun revoke(key: ByteArray, mailbox: ByteArray, keyHash: ByteArray) {
        call("DELETE", "/v1/mailboxes/${b(mailbox)}/grants/${b(keyHash)}", key)
    }

    /** Registers this phone's reader id; returns the last sequence number it is treated as having. */
    fun addReader(key: ByteArray, mailbox: ByteArray, reader: ByteArray): Long =
        call("PUT", "/v1/mailboxes/${b(mailbox)}/readers/${b(reader)}", key).json(AckedBody.serializer()).ackedSeq

    fun removeReader(key: ByteArray, mailbox: ByteArray, reader: ByteArray) {
        call("DELETE", "/v1/mailboxes/${b(mailbox)}/readers/${b(reader)}", key)
    }

    /** Sends one encrypted message; returns its sequence number. */
    fun send(key: ByteArray, mailbox: ByteArray, body: ByteArray): Long =
        call("POST", "/v1/mailboxes/${b(mailbox)}/messages", key, Body(body, OCTET)).json(SeqBody.serializer()).seq

    /** Messages after [after], oldest first. */
    fun fetch(key: ByteArray, mailbox: ByteArray, after: Long, limit: Int = 100): Page {
        val list = call("GET", "/v1/mailboxes/${b(mailbox)}/messages?after=$after&limit=$limit", key)
            .json(MessageList.serializer())
        return Page(list.messages.map { Message(it.seq, GroupCrypto.unb64(it.body)) }, list.more)
    }

    /** Records that [reader] has every message up to [upTo]. */
    fun ack(key: ByteArray, mailbox: ByteArray, reader: ByteArray, upTo: Long) {
        call("POST", "/v1/mailboxes/${b(mailbox)}/ack", key, json(AckBody(b(reader), upTo), AckBody.serializer()))
    }

    // ---- Invites ----

    /** Opens an invite for 72 hours; returns when it expires (ISO 8601). */
    fun createInvite(key: ByteArray, token: ByteArray): String =
        call("POST", "/v1/invites", key, json(TokenBody(b(token)), TokenBody.serializer()))
            .json(ExpiresBody.serializer()).expiresAt

    /** The joiner's encrypted join request. Repeating the same bytes is safe. */
    fun requestInvite(token: ByteArray, request: ByteArray) {
        call("POST", "/v1/invites/${b(token)}/request", body = Body(request, OCTET))
    }

    fun inviteStatus(key: ByteArray, token: ByteArray): InviteStatus {
        val status = call("GET", "/v1/invites/${b(token)}", key).json(InviteStatusBody.serializer())
        return InviteStatus(status.state, status.joinRequest?.let(GroupCrypto::unb64))
    }

    /** Stores the sealed welcome. Repeating the same bytes is safe. */
    fun approveInvite(key: ByteArray, token: ByteArray, welcome: ByteArray) {
        call("POST", "/v1/invites/${b(token)}/approve", key, Body(welcome, OCTET))
    }

    fun declineInvite(key: ByteArray, token: ByteArray) {
        call("POST", "/v1/invites/${b(token)}/decline", key)
    }

    fun cancelInvite(key: ByteArray, token: ByteArray) {
        call("DELETE", "/v1/invites/${b(token)}", key)
    }

    /** The joiner checks for the answer. */
    fun inviteResponse(token: ByteArray): InviteAnswer {
        val response = call("GET", "/v1/invites/${b(token)}/response")
        return if (response.status == HttpURLConnection.HTTP_OK) {
            InviteAnswer.Approved(response.body)
        } else {
            InviteAnswer.Waiting(response.json(StateBody.serializer()).state)
        }
    }

    /** The joiner has stored the welcome: the invite is used and deleted. */
    fun confirmResponse(token: ByteArray) {
        call("DELETE", "/v1/invites/${b(token)}/response")
    }

    // ---- HTTP ----

    private class Body(val bytes: ByteArray, val contentType: String)

    private class Response(val status: Int, val body: ByteArray) {
        fun <T> json(serializer: kotlinx.serialization.KSerializer<T>): T = try {
            groupJson.decodeFromString(serializer, body.decodeToString())
        } catch (e: Exception) {
            throw IOException("The server's answer couldn't be read", e)
        }
    }

    private fun <T> json(value: T, serializer: kotlinx.serialization.KSerializer<T>) =
        Body(groupJson.encodeToString(serializer, value).toByteArray(), JSON)

    private fun b(bytes: ByteArray) = GroupCrypto.b64(bytes)

    /**
     * Makes one request. A 2xx answer is returned; anything else throws
     * [ServerException], and no answer at all throws [IOException].
     *
     * The server allows each key 60 requests a minute, counted in whole
     * minutes (R11.8d). A burst, such as removing a member from a large
     * group, can go over: a refused request did nothing, so it is sent again
     * once the next minute starts, up to twice.
     */
    private fun call(method: String, path: String, key: ByteArray? = null, body: Body? = null): Response {
        var attempt = 0
        while (true) {
            try {
                return callOnce(method, path, key, body)
            } catch (e: ServerException) {
                if (!e.isTooManyRequests || attempt++ >= RATE_LIMIT_RETRIES) throw e
                Thread.sleep(MINUTE_MS - System.currentTimeMillis() % MINUTE_MS + CLOCK_MARGIN_MS)
            }
        }
    }

    private fun callOnce(method: String, path: String, key: ByteArray?, body: Body?): Response {
        val connection = URL(server + path).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("Accept", JSON)
            key?.let { connection.setRequestProperty("Authorization", "Bearer ${b(it)}") }
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", body.contentType)
                connection.setFixedLengthStreamingMode(body.bytes.size)
                connection.outputStream.use { it.write(body.bytes) }
            }
            val status = connection.responseCode
            val stream: InputStream? = if (status in 200..299) connection.inputStream else connection.errorStream
            val bytes = stream?.use { it.readLimited(MAX_RESPONSE_BYTES) } ?: ByteArray(0)
            if (status !in 200..299) throw ServerException(status)
            return Response(status, bytes)
        } finally {
            connection.disconnect()
        }
    }

    // Reads at most [limit] bytes: a fetch page is about 1 MiB, a single message at most 4 MiB.
    private fun InputStream.readLimited(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val n = read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
            if (out.size() > limit) throw IOException("The server's answer is too large")
        }
        return out.toByteArray()
    }

    companion object {
        /** The API versions this app speaks. */
        const val API_VERSION = 1
        const val SERVICE = "rockgel-server"
        private const val JSON = "application/json"
        private const val OCTET = "application/octet-stream"
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 60_000
        private const val MAX_RESPONSE_BYTES = 8 * 1024 * 1024
        private const val RATE_LIMIT_RETRIES = 2
        private const val MINUTE_MS = 60_000L
        // The phone's clock and the server's may differ a little.
        private const val CLOCK_MARGIN_MS = 2_000L
    }
}

/**
 * The server answered with an error status (docs/cloud-api.md): e.g. 401
 * for a key it doesn't know, 410 for an invite that is gone.
 */
class ServerException(val status: Int) : IOException("The server answered $status") {
    val isGone: Boolean get() = status == 410
    val isUnauthorized: Boolean get() = status == 401
    val isTooManyRequests: Boolean get() = status == 429
}
