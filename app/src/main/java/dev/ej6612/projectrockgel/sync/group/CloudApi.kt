// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync.group

import kotlinx.serialization.Serializable
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * The Rockgel server's API, version 2 (docs/cloud-api.md in the server
 * repository; SRS R11.8, R12): accounts, mailboxes and invites. Every call
 * is one HTTPS request, blocking, so call it from a background thread.
 *
 * `key` is always a device key ("Device keys"): an account device's, or a
 * viewer's.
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
        val maxMessageBytes: Int = 0,
        val maxCloudBytes: Long = 0,
        val portal: String? = null,
        val privacyPolicy: String? = null,
        val termsOfUse: String? = null
    )

    @Serializable
    private data class KindBody(val kind: String)

    @Serializable
    private data class RoleBody(val role: String)

    @Serializable
    private data class SeqBody(val seq: Long = 0)

    @Serializable
    private data class AckedBody(val ackedSeq: Long = 0)

    @Serializable
    private data class AckBody(val reader: String, val upTo: Long)

    @Serializable
    private data class ReaderFor(val accountId: String? = null, val deviceId: String? = null, val keyHash: String? = null)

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
    fun info(): Info = call("GET", "/v2/info").json(Info.serializer())

    // ---- Accounts (R12) ----

    @Serializable
    data class Challenge(val challenge: String, val bits: Int, val expiresAt: String = "")

    /** A device as it signs in: its id, `SHA-256` of its device key, a name and the platform. */
    @Serializable
    data class DeviceBody(val id: String, val keyHash: String, val name: String, val platform: String = "android")

    @Serializable
    private data class CreateBody(
        val username: String,
        val challenge: String,
        val counter: String,
        val loginKeyHash: String,
        val recoveryKeyHash: String,
        val wrappedByPassword: String,
        val wrappedByRecovery: String,
        val keyring: String,
        val device: DeviceBody
    )

    @Serializable
    private data class CreatedBody(val accountId: String, val keyringVersion: Long = 1)

    @Serializable
    private data class SignInBody(
        val username: String,
        val loginKey: String? = null,
        val recoveryLoginKey: String? = null,
        val device: DeviceBody
    )

    @Serializable
    private data class SignedInBody(
        val accountId: String = "",
        val wrappedByPassword: String? = null,
        val wrappedByRecovery: String? = null,
        val keyring: String = "",
        val keyringVersion: Long = 0,
        val approval: String? = null,
        val code: String? = null,
        val expiresAt: String? = null
    )

    /** What signing in gives back. */
    sealed interface SignIn {
        /**
         * Signed in: [wrappedKey] is the account key wrapped by the password,
         * or by the recovery code if that was used.
         */
        class Done(val accountId: ByteArray, val wrappedKey: ByteArray, val keyring: ByteArray, val keyringVersion: Long) : SignIn

        /** Waiting for a signed-in device to approve (R12.5): show [code], then poll with [approval]. */
        class NeedsApproval(val approval: ByteArray, val code: String, val expiresAt: String) : SignIn
    }

    fun challenge(): Challenge = call("GET", "/v2/accounts/challenge").json(Challenge.serializer())

    /** Creates an account with [device] as its first device. @return the account id and keyring version. */
    fun createAccount(
        username: String, challenge: ByteArray, counter: ByteArray, loginKeyHash: ByteArray, recoveryKeyHash: ByteArray,
        wrappedByPassword: ByteArray, wrappedByRecovery: ByteArray, keyring: ByteArray, device: DeviceBody
    ): Pair<ByteArray, Long> {
        val body = CreateBody(
            username, b(challenge), b(counter), b(loginKeyHash), b(recoveryKeyHash),
            b(wrappedByPassword), b(wrappedByRecovery), b(keyring), device
        )
        val created = call("POST", "/v2/accounts", body = json(body, CreateBody.serializer())).json(CreatedBody.serializer())
        return GroupCrypto.unb64(created.accountId) to created.keyringVersion
    }

    /** Signs [device] in with the password's login key, or the recovery code's ([recovery]). */
    fun signIn(username: String, loginKey: ByteArray, recovery: Boolean, device: DeviceBody): SignIn {
        val body = SignInBody(
            username,
            loginKey = if (recovery) null else b(loginKey),
            recoveryLoginKey = if (recovery) b(loginKey) else null,
            device = device
        )
        return signInAnswer(call("POST", "/v2/sessions", body = json(body, SignInBody.serializer())))
    }

    /** Checks a sign-in waiting for approval: null while waiting. @throws ServerException 410 if declined or expired. */
    fun waitForApproval(approval: ByteArray): SignIn.Done? {
        val response = call("GET", "/v2/sessions/${b(approval)}")
        if (response.status == HttpURLConnection.HTTP_ACCEPTED) return null
        return signInAnswer(response) as? SignIn.Done
    }

    private fun signInAnswer(response: Response): SignIn {
        val body = response.json(SignedInBody.serializer())
        if (response.status == HttpURLConnection.HTTP_ACCEPTED && body.approval != null) {
            return SignIn.NeedsApproval(GroupCrypto.unb64(body.approval), body.code.orEmpty(), body.expiresAt.orEmpty())
        }
        val wrapped = body.wrappedByPassword ?: body.wrappedByRecovery
            ?: throw IOException("The server's answer couldn't be read")
        return SignIn.Done(GroupCrypto.unb64(body.accountId), GroupCrypto.unb64(wrapped), GroupCrypto.unb64(body.keyring), body.keyringVersion)
    }

    /** Signs this device out: its key stops working at once. */
    fun signOut(key: ByteArray) {
        call("DELETE", "/v2/sessions/self", key)
    }

    @Serializable
    data class AccountDevice(
        val id: String,
        val name: String = "",
        val platform: String = "",
        val signedInAt: String = "",
        val lastUsed: String = "",
        val current: Boolean = false
    )

    @Serializable
    data class SignInRecord(val at: String = "", val ip: String = "", val via: String = "")

    @Serializable
    data class Account(
        val accountId: String = "",
        val username: String = "",
        val createdAt: String = "",
        val requireApproval: Boolean = false,
        val devices: List<AccountDevice> = emptyList(),
        val signIns: List<SignInRecord> = emptyList()
    )

    fun account(key: ByteArray): Account = call("GET", "/v2/account", key).json(Account.serializer())

    @Serializable
    private data class KeyringBody(val keyring: String, val keyringVersion: Long = 0)

    @Serializable
    private data class PutKeyringBody(val keyring: String, val baseVersion: Long)

    @Serializable
    private data class KeyringVersionBody(val keyringVersion: Long = 0)

    /** The sealed keyring and its version. */
    fun keyring(key: ByteArray): Pair<ByteArray, Long> {
        val body = call("GET", "/v2/account/keyring", key).json(KeyringBody.serializer())
        return GroupCrypto.unb64(body.keyring) to body.keyringVersion
    }

    /**
     * Replaces the keyring, if it is still at [baseVersion].
     *
     * @return the new version.
     * @throws ServerException 409 if another device changed it first.
     */
    fun putKeyring(key: ByteArray, sealed: ByteArray, baseVersion: Long): Long =
        call("PUT", "/v2/account/keyring", key, json(PutKeyringBody(b(sealed), baseVersion), PutKeyringBody.serializer()))
            .json(KeyringVersionBody.serializer()).keyringVersion

    @Serializable
    private data class PasswordBody(
        val currentLoginKey: String? = null,
        val recoveryLoginKey: String? = null,
        val newLoginKeyHash: String,
        val wrappedByPassword: String
    )

    /** Changes the password, proven by the current password's login key or the recovery code's ([recovery]). */
    fun changePassword(key: ByteArray, proof: ByteArray, recovery: Boolean, newLoginKeyHash: ByteArray, wrappedByPassword: ByteArray) {
        val body = PasswordBody(
            currentLoginKey = if (recovery) null else b(proof),
            recoveryLoginKey = if (recovery) b(proof) else null,
            newLoginKeyHash = b(newLoginKeyHash),
            wrappedByPassword = b(wrappedByPassword)
        )
        call("PUT", "/v2/account/password", key, json(body, PasswordBody.serializer()))
    }

    @Serializable
    private data class RecoveryBody(val currentLoginKey: String, val recoveryKeyHash: String, val wrappedByRecovery: String)

    fun changeRecovery(key: ByteArray, currentLoginKey: ByteArray, recoveryKeyHash: ByteArray, wrappedByRecovery: ByteArray) {
        val body = RecoveryBody(b(currentLoginKey), b(recoveryKeyHash), b(wrappedByRecovery))
        call("PUT", "/v2/account/recovery", key, json(body, RecoveryBody.serializer()))
    }

    @Serializable
    private data class SettingsBody(val requireApproval: Boolean, val currentLoginKey: String? = null)

    /** Turning approval off needs [currentLoginKey]; turning it on doesn't. */
    fun setRequireApproval(key: ByteArray, on: Boolean, currentLoginKey: ByteArray?) {
        call("PUT", "/v2/account/settings", key, json(SettingsBody(on, currentLoginKey?.let(::b)), SettingsBody.serializer()))
    }

    @Serializable
    private data class NameBody(val name: String)

    fun renameDevice(key: ByteArray, name: String) {
        call("PUT", "/v2/account/devices/self", key, json(NameBody(name), NameBody.serializer()))
    }

    @Serializable
    private data class ProofBody(val currentLoginKey: String)

    /** Signs out another device of the account (R12.4e). */
    fun signOutDevice(key: ByteArray, deviceId: String, currentLoginKey: ByteArray) {
        call("DELETE", "/v2/account/devices/$deviceId", key, json(ProofBody(b(currentLoginKey)), ProofBody.serializer()))
    }

    /** Deletes the account at once, with everything it has on the server (R12.7). */
    fun deleteAccount(key: ByteArray, currentLoginKey: ByteArray) {
        call("DELETE", "/v2/account", key, json(ProofBody(b(currentLoginKey)), ProofBody.serializer()))
    }

    @Serializable
    data class Approval(
        val id: String,
        val kind: String = "device",
        val name: String = "",
        val ip: String = "",
        val code: String = "",
        val expiresAt: String = ""
    )

    @Serializable
    private data class ApprovalList(val approvals: List<Approval> = emptyList())

    @Serializable
    private data class ApproveBody(val approve: Boolean)

    /** Sign-ins waiting for this account's approval (R12.5). */
    fun approvals(key: ByteArray): List<Approval> =
        call("GET", "/v2/account/approvals", key).json(ApprovalList.serializer()).approvals

    fun answerApproval(key: ByteArray, id: String, approve: Boolean) {
        call("POST", "/v2/account/approvals/$id", key, json(ApproveBody(approve), ApproveBody.serializer()))
    }

    // ---- Mailboxes ----

    /** Creates a mailbox of [kind] ("group", "vendor" or "inbox") owned by the caller. Already owning it is fine. */
    fun createMailbox(key: ByteArray, mailbox: ByteArray, kind: String) {
        call("PUT", "/v2/mailboxes/${b(mailbox)}", key, json(KindBody(kind), KindBody.serializer()))
    }

    fun deleteMailbox(key: ByteArray, mailbox: ByteArray) {
        call("DELETE", "/v2/mailboxes/${b(mailbox)}", key)
    }

    /** Gives an account a role on [mailbox] (owner only). */
    fun grantAccount(key: ByteArray, mailbox: ByteArray, accountId: String, role: String) {
        call("PUT", "/v2/mailboxes/${b(mailbox)}/grants/accounts/$accountId", key, json(RoleBody(role), RoleBody.serializer()))
    }

    fun revokeAccount(key: ByteArray, mailbox: ByteArray, accountId: String) {
        call("DELETE", "/v2/mailboxes/${b(mailbox)}/grants/accounts/$accountId", key)
    }

    /** Gives the key whose SHA-256 is [keyHash] a role on [mailbox] (owner only). */
    fun grantKey(key: ByteArray, mailbox: ByteArray, keyHash: ByteArray, role: String) {
        call("PUT", "/v2/mailboxes/${b(mailbox)}/grants/keys/${b(keyHash)}", key, json(RoleBody(role), RoleBody.serializer()))
    }

    fun revokeKey(key: ByteArray, mailbox: ByteArray, keyHash: ByteArray) {
        call("DELETE", "/v2/mailboxes/${b(mailbox)}/grants/keys/${b(keyHash)}", key)
    }

    @Serializable
    data class MemberAccount(val accountId: String, val username: String = "", val role: String = "", val devices: List<String> = emptyList())

    @Serializable
    data class MemberKey(val keyHash: String, val role: String = "")

    /** Who may use a mailbox, as the server knows it. */
    @Serializable
    data class Members(val accounts: List<MemberAccount> = emptyList(), val keys: List<MemberKey> = emptyList())

    fun members(key: ByteArray, mailbox: ByteArray): Members =
        call("GET", "/v2/mailboxes/${b(mailbox)}/members", key).json(Members.serializer())

    /**
     * Registers a reader id; returns the last sequence number it is treated
     * as having. With no [forAccount] or [forKeyHash], the reader is this
     * device's; an owner can register one for another member's device.
     */
    fun addReader(
        key: ByteArray, mailbox: ByteArray, reader: ByteArray,
        forAccount: String? = null, forDevice: String? = null, forKeyHash: ByteArray? = null
    ): Long {
        val body = when {
            forAccount != null -> json(ReaderFor(accountId = forAccount, deviceId = forDevice), ReaderFor.serializer())
            forKeyHash != null -> json(ReaderFor(keyHash = b(forKeyHash)), ReaderFor.serializer())
            else -> null
        }
        return call("PUT", "/v2/mailboxes/${b(mailbox)}/readers/${b(reader)}", key, body).json(AckedBody.serializer()).ackedSeq
    }

    fun removeReader(key: ByteArray, mailbox: ByteArray, reader: ByteArray) {
        call("DELETE", "/v2/mailboxes/${b(mailbox)}/readers/${b(reader)}", key)
    }

    /** Sends one encrypted message; returns its sequence number. */
    fun send(key: ByteArray, mailbox: ByteArray, body: ByteArray): Long =
        call("POST", "/v2/mailboxes/${b(mailbox)}/messages", key, Body(body, OCTET)).json(SeqBody.serializer()).seq

    /** Messages after [after], oldest first. */
    fun fetch(key: ByteArray, mailbox: ByteArray, after: Long, limit: Int = 100): Page {
        val list = call("GET", "/v2/mailboxes/${b(mailbox)}/messages?after=$after&limit=$limit", key)
            .json(MessageList.serializer())
        return Page(list.messages.map { Message(it.seq, GroupCrypto.unb64(it.body)) }, list.more)
    }

    /** Records that [reader] has every message up to [upTo]. */
    fun ack(key: ByteArray, mailbox: ByteArray, reader: ByteArray, upTo: Long) {
        call("POST", "/v2/mailboxes/${b(mailbox)}/ack", key, json(AckBody(b(reader), upTo), AckBody.serializer()))
    }

    // ---- Invites ----

    /** Opens an invite for 72 hours (account device keys only); returns when it expires (ISO 8601). */
    fun createInvite(key: ByteArray, token: ByteArray): String =
        call("POST", "/v2/invites", key, json(TokenBody(b(token)), TokenBody.serializer()))
            .json(ExpiresBody.serializer()).expiresAt

    /** The joiner's encrypted join request. Repeating the same bytes is safe. */
    fun requestInvite(token: ByteArray, request: ByteArray) {
        call("POST", "/v2/invites/${b(token)}/request", body = Body(request, OCTET))
    }

    fun inviteStatus(key: ByteArray, token: ByteArray): InviteStatus {
        val status = call("GET", "/v2/invites/${b(token)}", key).json(InviteStatusBody.serializer())
        return InviteStatus(status.state, status.joinRequest?.let(GroupCrypto::unb64))
    }

    /** Stores the sealed welcome. Repeating the same bytes is safe. */
    fun approveInvite(key: ByteArray, token: ByteArray, welcome: ByteArray) {
        call("POST", "/v2/invites/${b(token)}/approve", key, Body(welcome, OCTET))
    }

    fun declineInvite(key: ByteArray, token: ByteArray) {
        call("POST", "/v2/invites/${b(token)}/decline", key)
    }

    fun cancelInvite(key: ByteArray, token: ByteArray) {
        call("DELETE", "/v2/invites/${b(token)}", key)
    }

    /** The joiner checks for the answer. */
    fun inviteResponse(token: ByteArray): InviteAnswer {
        val response = call("GET", "/v2/invites/${b(token)}/response")
        return if (response.status == HttpURLConnection.HTTP_OK) {
            InviteAnswer.Approved(response.body)
        } else {
            InviteAnswer.Waiting(response.json(StateBody.serializer()).state)
        }
    }

    /** The joiner has stored the welcome: the invite is used and deleted. */
    fun confirmResponse(token: ByteArray) {
        call("DELETE", "/v2/invites/${b(token)}/response")
    }

    // ---- Team cloud (R11.7) ----

    /** The team cloud as the server has it: the encrypted copy, its version and the epoch it is encrypted for. */
    class CloudCopy(val body: ByteArray, val version: Long, val epoch: Int)

    /** One daily backup of a team cloud (R11.7e): the UTC day it shows the end of, e.g. "2026-12-17". */
    @Serializable
    data class CloudBackup(
        val id: String,
        val day: String = "",
        val version: Long = 0,
        val epoch: Int = 0,
        val sizeBytes: Long = 0
    )

    @Serializable
    private data class CloudBackupList(val backups: List<CloudBackup> = emptyList())

    @Serializable
    private data class CloudSaved(val version: Long = 0, val sizeBytes: Long = 0)

    @Serializable
    private data class MoveBody(val from: String)

    /**
     * The group mailbox's team cloud, or null if nobody has uploaded one yet.
     * Partners, the coordinator and viewers can read it.
     */
    fun getCloud(key: ByteArray, mailbox: ByteArray): CloudCopy? {
        val response = try {
            call("GET", "/v2/mailboxes/${b(mailbox)}/cloud", key, transfer = cloudTransfer(download = true))
        } catch (e: ServerException) {
            if (e.status == HttpURLConnection.HTTP_NOT_FOUND && e.error == NO_CLOUD_YET) return null
            throw e
        }
        return response.cloudCopy()
    }

    /**
     * Replaces the team cloud with [body], encrypted for [epoch], if the
     * server's copy is still version [base] (0 if there is none yet).
     *
     * @return the new version.
     * @throws ServerException 409 if the copy has changed since [base]: read it, merge and try again.
     */
    fun putCloud(key: ByteArray, mailbox: ByteArray, body: ByteArray, base: Long, epoch: Int): Long =
        call(
            "PUT", "/v2/mailboxes/${b(mailbox)}/cloud", key, Body(body, OCTET),
            cloudTransfer(mapOf(CLOUD_BASE_HEADER to base.toString(), CLOUD_EPOCH_HEADER to epoch.toString()))
        ).json(CloudSaved.serializer()).version

    /** The team cloud's daily backups, newest first (R11.7f). */
    fun listCloudBackups(key: ByteArray, mailbox: ByteArray): List<CloudBackup> =
        call("GET", "/v2/mailboxes/${b(mailbox)}/cloud/backups", key).json(CloudBackupList.serializer()).backups

    /** Downloads one backup, still encrypted for the epoch it was made in. */
    fun downloadCloudBackup(key: ByteArray, mailbox: ByteArray, id: String): CloudCopy =
        call("GET", "/v2/mailboxes/${b(mailbox)}/cloud/backups/${encodePath(id)}", key, transfer = cloudTransfer(download = true))
            .cloudCopy()

    /**
     * A partner restores backup [from]: [body] is the restored plan,
     * encrypted for the current [epoch] (R11.7f). Only owners (partners) may.
     *
     * @return the new version.
     */
    fun restoreCloud(key: ByteArray, mailbox: ByteArray, body: ByteArray, base: Long, epoch: Int, from: String): Long =
        call(
            "POST", "/v2/mailboxes/${b(mailbox)}/cloud/restore", key, Body(body, OCTET),
            cloudTransfer(
                mapOf(
                    CLOUD_BASE_HEADER to base.toString(),
                    CLOUD_EPOCH_HEADER to epoch.toString(),
                    RESTORE_FROM_HEADER to from
                )
            )
        ).json(CloudSaved.serializer()).version

    /**
     * Moves the backups of the old group mailbox [from] to [mailbox], after
     * the group secret was replaced (R11.7d). The caller's account must own both.
     */
    fun moveCloud(key: ByteArray, mailbox: ByteArray, from: ByteArray) {
        call("POST", "/v2/mailboxes/${b(mailbox)}/cloud/move", key, json(MoveBody(b(from)), MoveBody.serializer()))
    }

    private fun cloudTransfer(headers: Map<String, String> = emptyMap(), download: Boolean = false) = Transfer(
        headers = if (download) headers + ("Accept" to OCTET) else headers,
        readTimeoutMs = CLOUD_TIMEOUT_MS,
        maxResponseBytes = if (download) MAX_CLOUD_BYTES else MAX_RESPONSE_BYTES
    )

    private fun Response.cloudCopy(): CloudCopy {
        val version = headers[CLOUD_VERSION_HEADER.lowercase()]?.toLongOrNull()
        val epoch = headers[CLOUD_EPOCH_HEADER.lowercase()]?.toLongOrNull()
        if (version == null || epoch == null || epoch !in 1..Int.MAX_VALUE.toLong()) {
            throw UnreadableAnswerException(IllegalStateException("No team cloud version or epoch"))
        }
        return CloudCopy(body, version, epoch.toInt())
    }

    // A backup id is the server's; keep it to the characters a path allows.
    private fun encodePath(id: String): String = java.net.URLEncoder.encode(id, "UTF-8").replace("+", "%20")

    // ---- HTTP ----

    private class Body(val bytes: ByteArray, val contentType: String)

    /** How a request is sent: ordinary calls, or a backup's larger, slower transfer. */
    private class Transfer(
        val headers: Map<String, String> = emptyMap(),
        val readTimeoutMs: Int = READ_TIMEOUT_MS,
        val maxResponseBytes: Int = MAX_RESPONSE_BYTES
    )

    private class Response(val status: Int, val body: ByteArray, val headers: Map<String, String> = emptyMap()) {
        fun <T> json(serializer: kotlinx.serialization.KSerializer<T>): T = try {
            groupJson.decodeFromString(serializer, body.decodeToString())
        } catch (e: Exception) {
            throw UnreadableAnswerException(e)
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
     * once the next minute starts, up to twice. Calls with no key (signing
     * in, joining) have longer limits by IP address and username, so a
     * refusal there is reported at once.
     */
    private fun call(
        method: String, path: String, key: ByteArray? = null, body: Body? = null, transfer: Transfer = Transfer()
    ): Response {
        var attempt = 0
        while (true) {
            try {
                return callOnce(method, path, key, body, transfer)
            } catch (e: ServerException) {
                if (!e.isTooManyRequests || key == null || attempt++ >= RATE_LIMIT_RETRIES) throw e
                Thread.sleep(MINUTE_MS - System.currentTimeMillis() % MINUTE_MS + CLOCK_MARGIN_MS)
            }
        }
    }

    private fun callOnce(method: String, path: String, key: ByteArray?, body: Body?, transfer: Transfer): Response {
        val connection = URL(server + path).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = transfer.readTimeoutMs
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("Accept", JSON)
            transfer.headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            key?.let { connection.setRequestProperty("Authorization", "Bearer ${b(it)}") }
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", body.contentType)
                connection.setFixedLengthStreamingMode(body.bytes.size)
                connection.outputStream.use { it.write(body.bytes) }
            }
            val status = connection.responseCode
            val stream: InputStream? = if (status in 200..299) connection.inputStream else connection.errorStream
            val bytes = stream?.use { it.readLimited(transfer.maxResponseBytes) } ?: ByteArray(0)
            if (status !in 200..299) throw ServerException(status, errorMessage(bytes))
            val headers = connection.headerFields.orEmpty()
                .filterKeys { it != null }
                .mapNotNull { (name, values) -> values.firstOrNull()?.let { name.lowercase() to it } }
                .toMap()
            return Response(status, bytes, headers)
        } finally {
            connection.disconnect()
        }
    }

    @Serializable
    private data class ErrorBody(val error: String? = null)

    // The server's short reason, {"error": "..."}, if the answer has one.
    private fun errorMessage(bytes: ByteArray): String? =
        runCatching { groupJson.decodeFromString(ErrorBody.serializer(), bytes.decodeToString()).error }.getOrNull()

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
        const val API_VERSION = 2
        const val SERVICE = "rockgel-server"
        private const val JSON = "application/json"
        private const val OCTET = "application/octet-stream"
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 60_000
        private const val MAX_RESPONSE_BYTES = 8 * 1024 * 1024
        /** The server refuses a larger team cloud (R11.8d). */
        const val MAX_CLOUD_BYTES = 32 * 1024 * 1024
        // A transfer of the team cloud may take up to 15 minutes (docs/cloud-api.md).
        private const val CLOUD_TIMEOUT_MS = 15 * 60_000
        private const val CLOUD_VERSION_HEADER = "Rockgel-Cloud-Version"
        private const val CLOUD_BASE_HEADER = "Rockgel-Cloud-Base"
        private const val CLOUD_EPOCH_HEADER = "Rockgel-Cloud-Epoch"
        private const val RESTORE_FROM_HEADER = "Rockgel-Restore-From"
        private const val NO_CLOUD_YET = "no team cloud yet"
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
class ServerException(val status: Int, val error: String? = null) : IOException("The server answered $status") {
    val isConflict: Boolean get() = status == 409
    val isGone: Boolean get() = status == 410
    val isUnauthorized: Boolean get() = status == 401
    val isTooManyRequests: Boolean get() = status == 429
}

/** The server answered, but not as the API describes: e.g. a web page that isn't a Rockgel server. */
class UnreadableAnswerException(cause: Throwable) : IOException("The server's answer couldn't be read", cause)
