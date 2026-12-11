package dev.ej6612.projectrockgel.sync.group

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.time.Instant

/**
 * One phone's side of a server-first sync group (SRS R11): inviting and
 * approving members, and online sync. Follows docs/sync-protocol.md.
 *
 * Network calls block, so call these from a background thread. One call
 * runs at a time. Every change to [state] is saved through [save] before
 * the next server call, so a call interrupted at any point can be repeated.
 *
 * @param save stores the state; on Android, encrypted with a Keystore key.
 */
class GroupClient(
    initial: GroupState,
    private val save: (GroupState) -> Unit,
    private val now: () -> Long = System::currentTimeMillis
) {
    private val mutex = Mutex()

    @Volatile
    var state: GroupState = initial
        private set

    private val api: CloudApi
        get() = CloudApi(state.group.server ?: throw IllegalStateException("A Wi-Fi-only group has no server"))

    private fun update(next: GroupState) {
        save(next)
        state = next
    }

    private val phone: PhoneSecret get() = state.phone ?: throw IllegalStateException("No phone secret")
    private val groupSecret: GroupSecret get() = state.secret ?: throw IllegalStateException("No group secret")

    // ---- Inviting (R11.2) ----

    /**
     * Opens an invite for [role] and returns its link (R11.2b).
     *
     * @throws InviteNotAllowedException if this member may not invite that
     *   role, or the role is full, counting open invites (R11.1b, R11.1c).
     */
    suspend fun createInvite(role: Role, vendorId: String? = null): InviteLink = mutex.withLock {
        val s = state
        check(s.group.method == SyncMethod.ServerFirst)
        checkMayInvite(s, role)
        if (roleIsFull(s, role, vendorId)) throw InviteNotAllowedException(InviteNotAllowedException.Reason.RoleFull)

        val secret = InviteSecret.generate()
        val expiresAt = parseTime(api.createInvite(phone.phoneKey, secret.token)) ?: (now() + INVITE_TTL_MS)
        val mine = MyInvite(GroupCrypto.b64(secret.bytes), role, expiresAt, vendorId)
        val open = OpenInvite(mine.id, role, vendorId, expiresAt)
        try {
            sendToGroup(InvitePayload(InvitePayload.OPEN, open.id, role, vendorId, expiresAt))
        } catch (e: IOException) {
            runCatching { api.cancelInvite(phone.phoneKey, secret.token) }
            throw e
        }
        update(s.copy(myInvites = s.myInvites + mine, invites = s.invites + open))
        InviteLink(s.group.server, secret)
    }

    /** Where one of this phone's invites is up to. */
    sealed interface InviteProgress {
        /** Nobody has asked to join yet. */
        data object Waiting : InviteProgress
        /** Someone asked: show [name], the role and [code] (R11.2d). */
        data class Requested(val name: String, val code: String) : InviteProgress
        /** Approved; the joiner hasn't collected it yet. */
        data object Approved : InviteProgress
        /** Used, declined, cancelled or expired. */
        data object Gone : InviteProgress
    }

    /** Checks one of this phone's invites for a join request. */
    suspend fun checkInvite(inviteId: String): InviteProgress = mutex.withLock {
        val mine = state.myInvites.firstOrNull { it.id == inviteId } ?: return@withLock InviteProgress.Gone
        // Approved; the rest of approving is finished at the next sync.
        if (mine.member != null) return@withLock InviteProgress.Approved
        val status = try {
            api.inviteStatus(phone.phoneKey, mine.inviteSecret.token)
        } catch (e: ServerException) {
            if (e.isGone) {
                closeInvite(mine)
                return@withLock InviteProgress.Gone
            }
            throw e
        }
        when (status.state) {
            "requested" -> {
                val request = status.joinRequest ?: return@withLock InviteProgress.Waiting
                val joinRequest = readJoinRequest(mine, request)
                InviteProgress.Requested(joinRequest.name, mine.inviteSecret.code(request))
            }
            "approved" -> InviteProgress.Approved
            else -> InviteProgress.Waiting
        }
    }

    /**
     * Approves the join request on an invite, after the inviter compared
     * the code (R11.2d). Gives the joiner's phone key its access, sends the
     * sealed welcome, tells the group, and sends the joiner a snapshot.
     *
     * Safe to repeat if it fails partway: every step is.
     *
     * @return the new member.
     * @throws InviteNotAllowedException if the role filled up meanwhile; the request is then declined.
     */
    suspend fun approveInvite(inviteId: String, plan: PlanData): Member = mutex.withLock {
        var mine = state.myInvites.firstOrNull { it.id == inviteId } ?: throw ServerException(410)
        mine.member?.let {
            finishApproval(mine, plan)
            return@withLock it
        }
        val token = mine.inviteSecret.token
        val status = api.inviteStatus(phone.phoneKey, token)
        val request = status.joinRequest ?: throw IllegalStateException("Nobody has asked to join yet")
        val joinRequest = readJoinRequest(mine, request)

        if (mine.welcome == null && roleIsFull(state, mine.role, mine.vendorId, exceptInvite = mine.id)) {
            runCatching { api.declineInvite(phone.phoneKey, token) }
            closeInvite(mine)
            throw InviteNotAllowedException(InviteNotAllowedException.Reason.RoleFull)
        }

        val joinerKeyHash = joinRequest.phoneKeyHash?.let { GroupCrypto.unb64(it, 32) }
            ?: throw GroupProtocolException("The join request has no phone key")
        val grantRole = when (mine.role) {
            Role.Partner -> "owner"
            Role.Coordinator -> "writer"
            Role.Viewer -> "reader"
            Role.Vendor -> throw InviteNotAllowedException(InviteNotAllowedException.Reason.NotYetSupported)
        }
        val mailbox = groupSecret.mailboxId
        api.grant(phone.phoneKey, mailbox, joinerKeyHash, grantRole)

        // A reader id for the joiner, registered now so it gets every
        // message sent from here on, even before it first syncs.
        val reader = mine.reader?.let { GroupCrypto.unb64(it, ID_BYTES) } ?: GroupCrypto.randomBytes(ID_BYTES)
        api.addReader(phone.phoneKey, mailbox, reader)

        val member = Member(
            id = joinRequest.memberId,
            role = mine.role,
            name = joinRequest.name.take(MAX_NAME_CHARS),
            signingPub = joinRequest.signingPub,
            agreementPub = joinRequest.agreementPub,
            phoneKeyHash = joinRequest.phoneKeyHash,
            inboxId = joinRequest.inboxId,
            inboxSendKey = joinRequest.inboxSendKey,
            vendorId = mine.vendorId
        )
        val roster = state.roster.filterNot { it.id == member.id } + member
        val welcome = mine.welcome?.let(GroupCrypto::unb64) ?: GroupCrypto.seal(
            GroupCrypto.unb64(member.agreementPub),
            Welcome(
                role = mine.role,
                group = state.group,
                server = state.group.server,
                secret = state.groupSecret,
                epoch = state.epoch,
                roster = roster,
                reader = GroupCrypto.b64(reader)
            ).toJsonBytes(Welcome.serializer())
        )
        mine = mine.copy(reader = GroupCrypto.b64(reader), welcome = GroupCrypto.b64(welcome))
        replaceInvite(mine)

        api.approveInvite(phone.phoneKey, token, welcome)
        mine = mine.copy(member = member)
        replaceInvite(mine)
        update(state.copy(roster = roster))
        finishApproval(mine, plan)
        member
    }

    /** Declines the join request on an invite, which ends it (R11.2d). */
    suspend fun declineInvite(inviteId: String) = mutex.withLock {
        val mine = state.myInvites.firstOrNull { it.id == inviteId } ?: return@withLock
        try {
            api.declineInvite(phone.phoneKey, mine.inviteSecret.token)
        } catch (e: ServerException) {
            if (!e.isGone) throw e
        }
        closeInvite(mine)
    }

    /** Cancels one of this phone's invites (R11.2b). */
    suspend fun cancelInvite(inviteId: String) = mutex.withLock {
        val mine = state.myInvites.firstOrNull { it.id == inviteId } ?: return@withLock
        try {
            api.cancelInvite(phone.phoneKey, mine.inviteSecret.token)
        } catch (e: ServerException) {
            if (!e.isGone) throw e
        }
        closeInvite(mine)
    }

    // ---- Syncing (R11.4) ----

    /** What one sync did. @property applied how many items changed on this phone. */
    data class SyncResult(val applied: Int, val sent: Int)

    /**
     * One online sync ("A sync"): sends this phone's changes, then fetches,
     * checks and applies everyone else's, from the inbox and the group
     * mailbox, acknowledging as it goes.
     */
    suspend fun sync(plan: PlanData): SyncResult = mutex.withLock {
        // Approvals a dropped connection interrupted.
        state.myInvites.filter { it.member != null }.forEach { finishApproval(it, plan) }
        dropExpiredInvites()

        var sent = 0
        if (state.role.canEdit) {
            sent = sendOwnChanges(plan)
            shareOwnName(plan)
        }

        var applied = 0
        applied += fetchInbox(plan)
        applied += fetchGroup(plan)
        update(state.copy(lastSyncAt = now()))
        SyncResult(applied, sent)
    }

    private suspend fun sendOwnChanges(plan: PlanData): Int {
        val local = plan.localChanges(state.sentUpToSeq)
        val date = local.weddingDate?.takeIf { it.stamp.wallMillis > state.weddingDateSent }
        val parts = chunk(local.changes)
        if (parts.isEmpty() && date != null) {
            sendToGroup(ChangesPayload(emptyList(), date))
        }
        parts.forEachIndexed { index, part ->
            sendToGroup(ChangesPayload(part, if (index == 0) date else null))
        }
        update(
            state.copy(
                sentUpToSeq = maxOf(state.sentUpToSeq, local.upToSeq),
                weddingDateSent = maxOf(state.weddingDateSent, date?.stamp?.wallMillis ?: 0)
            )
        )
        return local.changes.size
    }

    // The user changed their own name: tell the group (R11.5a).
    private suspend fun shareOwnName(plan: PlanData) {
        val me = state.me ?: return
        val name = plan.myName().trim().take(MAX_NAME_CHARS)
        if (name.isEmpty() || name == me.name) return
        val updated = me.copy(name = name)
        sendToGroup(RosterPayload(RosterPayload.UPDATE, updated))
        update(state.copy(roster = state.roster.map { if (it.id == me.id) updated else it }))
    }

    private suspend fun fetchGroup(plan: PlanData): Int {
        val secret = groupSecret
        val reader = state.groupReader?.let { GroupCrypto.unb64(it, ID_BYTES) }
        var applied = 0
        while (true) {
            val page = api.fetch(phone.phoneKey, secret.mailboxId, state.groupAfter)
            for (message in page.messages) {
                applied += handle(plan, message.body, viaInbox = false)
            }
            val last = page.messages.lastOrNull()?.seq ?: break
            if (reader != null) api.ack(phone.phoneKey, secret.mailboxId, reader, last)
            update(state.copy(groupAfter = last))
            if (!page.more) break
        }
        return applied
    }

    private suspend fun fetchInbox(plan: PlanData): Int {
        val phone = phone
        val reader = state.inboxReader?.let { GroupCrypto.unb64(it, ID_BYTES) }
        var applied = 0
        while (true) {
            val page = api.fetch(phone.inboxKey, phone.inboxId, state.inboxAfter)
            for (message in page.messages) {
                applied += handle(plan, message.body, viaInbox = true)
            }
            val last = page.messages.lastOrNull()?.seq ?: break
            if (reader != null) api.ack(phone.inboxKey, phone.inboxId, reader, last)
            update(state.copy(inboxAfter = last))
            if (!page.more) break
        }
        return applied
    }

    /**
     * Checks one message and applies it. A message that doesn't decrypt,
     * isn't signed by a member, is from another epoch, or that the sender's
     * role may not send, is dropped (R11.6e).
     *
     * @return how many items it changed.
     */
    private suspend fun handle(plan: PlanData, body: ByteArray, viaInbox: Boolean): Int {
        val s = state
        val opened = try {
            if (viaInbox) {
                Envelopes.openInbox(body, phone.inboxId, s.agreementKey, s.agreementPublicBytes)
            } else {
                Envelopes.openMailbox(body, groupSecret.mailboxId, groupSecret.encryptKey)
            }
        } catch (e: GroupProtocolException) {
            return 0
        }
        val sender = s.member(opened.fromId) ?: return 0
        if (!opened.verifiedBy(GroupCrypto.unb64(sender.signingPub))) return 0
        if (opened.epoch != s.epoch) return 0
        val payload = try {
            decodePayload(opened.inner)
        } catch (e: GroupProtocolException) {
            null
        } ?: return 0

        return when (payload) {
            is ChangesPayload -> {
                if (!sender.role.canEdit || viaInbox) return 0
                // A member can only send their own changes.
                val own = payload.changes.filter { it.stamp.memberId == sender.id }
                val date = payload.weddingDate?.takeIf { it.stamp.memberId == sender.id }
                date?.let { update(state.copy(weddingDateSent = maxOf(state.weddingDateSent, it.stamp.wallMillis))) }
                plan.apply(own, date)
            }
            is SnapshotPayload -> {
                if (!sender.role.canEdit) return 0
                val known = state.roster.map { it.id }.toSet()
                val added = payload.roster.filter { it.id !in known }
                if (added.isNotEmpty()) update(state.copy(roster = state.roster + added))
                payload.weddingDate?.let {
                    update(state.copy(weddingDateSent = maxOf(state.weddingDateSent, it.stamp.wallMillis)))
                }
                plan.apply(payload.changes, payload.weddingDate).also { updatePartnerName(plan) }
            }
            is RosterPayload -> {
                if (!viaInbox) applyRoster(sender, payload)
                updatePartnerName(plan)
                0
            }
            is InvitePayload -> {
                if (!viaInbox && sender.role.canEdit) applyInviteMessage(payload)
                0
            }
            is SyncExtendPayload -> 0 // Phase 2: sync ending after the wedding.
        }
    }

    private fun applyRoster(sender: Member, change: RosterPayload) {
        val member = change.member
        if (member.id == state.myId && change.action != RosterPayload.REMOVE) return
        when (change.action) {
            RosterPayload.ADD -> {
                // Partners add anyone; the coordinator adds vendor accounts only (R11.1c).
                val allowed = sender.role == Role.Partner ||
                        (sender.role == Role.Coordinator && member.role == Role.Vendor)
                if (!allowed) return
                update(state.copy(roster = state.roster.filterNot { it.id == member.id } + member))
            }
            RosterPayload.UPDATE -> {
                // A member changes only their own entry, and not their role.
                if (member.id != sender.id) return
                update(state.copy(roster = state.roster.map {
                    if (it.id == member.id) member.copy(role = it.role, vendorId = it.vendorId) else it
                }))
            }
            // Removing a member, with its new group secret, is the next step of this feature.
        }
    }

    private fun applyInviteMessage(invite: InvitePayload) {
        val others = state.invites.filterNot { it.id == invite.id }
        val next = if (invite.state == InvitePayload.OPEN) {
            others + OpenInvite(invite.id, invite.role, invite.vendorId, invite.expiresAt)
        } else {
            others
        }
        update(state.copy(invites = next))
    }

    // "Paired with [name]" comes from the other partner's own phone (R11.5a).
    private suspend fun updatePartnerName(plan: PlanData) {
        if (state.role != Role.Partner) return
        state.otherPartner?.name?.takeIf { it.isNotBlank() }?.let { plan.setPartnerName(it) }
    }

    // ---- Helpers ----

    private fun checkMayInvite(s: GroupState, role: Role) {
        val allowed = when (s.role) {
            Role.Partner -> role != Role.Vendor
            else -> false
        }
        if (!allowed) {
            val reason = if (role == Role.Vendor) InviteNotAllowedException.Reason.NotYetSupported
            else InviteNotAllowedException.Reason.NotAllowed
            throw InviteNotAllowedException(reason)
        }
    }

    /**
     * True if [role] has no room left, counting the roster and open invites
     * (R11.1b): at most two partners, one coordinator, one vendor account per vendor.
     */
    fun roleIsFull(s: GroupState, role: Role, vendorId: String? = null, exceptInvite: String? = null): Boolean {
        val invites = s.liveInvites(now()).filter { it.id != exceptInvite }
        val count = s.roster.count { it.role == role && (role != Role.Vendor || it.vendorId == vendorId) } +
                invites.count { it.role == role && (role != Role.Vendor || it.vendorId == vendorId) }
        return when (role) {
            Role.Partner -> count >= MAX_PARTNERS
            Role.Coordinator -> count >= 1
            Role.Vendor -> vendorId != null && count >= 1
            Role.Viewer -> false
        }
    }

    private fun readJoinRequest(mine: MyInvite, request: ByteArray): JoinRequest =
        GroupCrypto.decrypt(mine.inviteSecret.key, request).fromJsonBytes(JoinRequest.serializer())

    // The rest of approving, once the server has the approval: tell the
    // group, send the joiner the plan, close the invite.
    private suspend fun finishApproval(mine: MyInvite, plan: PlanData) {
        val member = mine.member ?: return
        sendToGroup(RosterPayload(RosterPayload.ADD, member))
        sendSnapshot(member, plan)
        closeInvite(mine)
    }

    /** Sends [member] the whole plan and roster in its inbox, so it needn't wait for history. */
    private suspend fun sendSnapshot(member: Member, plan: PlanData) {
        val inboxId = member.inboxId?.let { GroupCrypto.unb64(it, 32) } ?: return
        val sendKey = member.inboxSendKey?.let { GroupCrypto.unb64(it, 32) } ?: return
        val snapshot = plan.snapshot()
        val parts = chunk(snapshot.changes).ifEmpty { listOf(emptyList()) }
        parts.forEachIndexed { index, part ->
            val payload = SnapshotPayload(
                group = state.group,
                epoch = state.epoch,
                roster = state.roster,
                changes = part,
                weddingDate = if (index == 0) snapshot.weddingDate else null,
                part = index + 1,
                parts = parts.size
            )
            val body = Envelopes.forInbox(
                encodePayload(payload), state.myIdBytes, state.epoch, state.signingKey,
                inboxId, GroupCrypto.unb64(member.agreementPub)
            )
            api.send(sendKey, inboxId, body)
        }
    }

    private fun sendToGroup(payload: Payload) {
        val secret = groupSecret
        val body = Envelopes.forMailbox(
            encodePayload(payload), state.myIdBytes, state.epoch, state.signingKey,
            secret.mailboxId, secret.encryptKey
        )
        api.send(phone.phoneKey, secret.mailboxId, body)
    }

    private fun replaceInvite(mine: MyInvite) {
        update(state.copy(myInvites = state.myInvites.map { if (it.id == mine.id) mine else it }))
    }

    // An invite of this phone's is done: forget it, and tell the group it no longer counts.
    private fun closeInvite(mine: MyInvite) {
        runCatching {
            sendToGroup(InvitePayload(InvitePayload.CLOSED, mine.id, mine.role, mine.vendorId, mine.expiresAt))
        }
        update(
            state.copy(
                myInvites = state.myInvites.filterNot { it.id == mine.id },
                invites = state.invites.filterNot { it.id == mine.id }
            )
        )
    }

    private fun dropExpiredInvites() {
        val t = now()
        // An approved invite is kept until its approval is finished.
        val expired = state.myInvites.filter { it.expiresAt <= t && it.member == null }
        expired.forEach(::closeInvite)
        if (state.invites.any { it.expiresAt <= t }) {
            update(state.copy(invites = state.invites.filter { it.expiresAt > t }))
        }
    }

    companion object {
        const val MAX_PARTNERS = 2
        const val MAX_NAME_CHARS = 100
        const val INVITE_TTL_MS = 72 * 3_600_000L
        /** The most payload bytes in one message; a server message is at most 4 MiB, and base64 adds a third. */
        private const val MAX_PART_BYTES = 2_000_000

        /**
         * Splits changes into parts small enough for one message each. A
         * single huge item still gets a part of its own.
         */
        fun chunk(changes: List<ItemChange>): List<List<ItemChange>> {
            val parts = mutableListOf<List<ItemChange>>()
            var current = mutableListOf<ItemChange>()
            var size = 0
            for (change in changes) {
                val bytes = groupJson.encodeToString(ItemChange.serializer(), change).length
                if (current.isNotEmpty() && size + bytes > MAX_PART_BYTES) {
                    parts += current
                    current = mutableListOf()
                    size = 0
                }
                current += change
                size += bytes + 1
            }
            if (current.isNotEmpty()) parts += current
            return parts
        }

        private fun parseTime(iso: String): Long? = runCatching { Instant.parse(iso).toEpochMilli() }.getOrNull()

        /**
         * Creates a server-first group on [server], with this phone as its
         * first partner (R11.1a, R11.1e): its inbox, the group mailbox, and
         * a reader id on each.
         *
         * @param sentUpToSeq this phone's current change number: its plan
         *   reaches joiners in their snapshot, so it isn't sent again.
         */
        fun createServerGroup(
            server: String, memberId: String, name: String, sentUpToSeq: Long,
            now: Long = System.currentTimeMillis()
        ): GroupState {
            val api = CloudApi(server)
            val signing = GroupCrypto.newKeyPair()
            val agreement = GroupCrypto.newKeyPair()
            val phone = PhoneSecret.generate()
            val secret = GroupSecret.generate()

            val inboxReader = openInbox(api, phone)
            api.createMailbox(phone.phoneKey, secret.mailboxId)
            val groupReader = GroupCrypto.randomBytes(ID_BYTES)
            api.addReader(phone.phoneKey, secret.mailboxId, groupReader)

            val me = Member(
                id = memberId,
                role = Role.Partner,
                name = name.trim().take(MAX_NAME_CHARS),
                signingPub = GroupCrypto.b64(signing.public.encoded),
                agreementPub = GroupCrypto.b64(agreement.public.encoded),
                phoneKeyHash = GroupCrypto.b64(phone.phoneKeyHash),
                inboxId = GroupCrypto.b64(phone.inboxId),
                inboxSendKey = GroupCrypto.b64(phone.inboxSendKey)
            )
            return GroupState(
                group = GroupRecord(SyncMethod.ServerFirst, server, now),
                myId = memberId,
                role = Role.Partner,
                signingPrivate = GroupCrypto.b64(signing.private.encoded),
                signingPublic = me.signingPub,
                agreementPrivate = GroupCrypto.b64(agreement.private.encoded),
                agreementPublic = me.agreementPub,
                phoneSecret = GroupCrypto.b64(phone.bytes),
                groupSecret = GroupCrypto.b64(secret.bytes),
                roster = listOf(me),
                groupReader = GroupCrypto.b64(groupReader),
                inboxReader = GroupCrypto.b64(inboxReader),
                sentUpToSeq = sentUpToSeq
            )
        }

        /**
         * Creates this phone's personal inbox, lets holders of its send key
         * send to it, and registers a reader ("The request", step 5).
         *
         * @return the reader id.
         */
        internal fun openInbox(api: CloudApi, phone: PhoneSecret): ByteArray {
            api.createMailbox(phone.inboxKey, phone.inboxId)
            api.grant(phone.inboxKey, phone.inboxId, GroupCrypto.sha256(phone.inboxSendKey), "sender")
            val reader = GroupCrypto.randomBytes(ID_BYTES)
            api.addReader(phone.inboxKey, phone.inboxId, reader)
            return reader
        }
    }
}

/** This member may not make that invite. */
class InviteNotAllowedException(val reason: Reason) : Exception(reason.name) {
    enum class Reason {
        /** Only partners invite; the coordinator invites vendors only (R11.1c). */
        NotAllowed,
        /** That role is full, counting open invites (R11.1b). */
        RoleFull,
        /** Vendor accounts come in the next step of this feature. */
        NotYetSupported
    }
}
