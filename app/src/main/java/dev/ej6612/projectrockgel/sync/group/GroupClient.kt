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
        val grantRole = grantRole(mine.role)
            ?: throw InviteNotAllowedException(InviteNotAllowedException.Reason.NotYetSupported)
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
    suspend fun sync(plan: PlanData): SyncResult = mutex.withLock { syncLocked(plan) }

    private suspend fun syncLocked(plan: PlanData, retried: Boolean = false): SyncResult {
        if (state.removed) return SyncResult(0, 0)
        var applied = 0
        var sent = 0
        try {
            // A removal this phone started and didn't finish.
            state.removal?.let { continueRemoval(it, plan) }
            // The inbox first: it may hold a new group secret ("Removing a member").
            applied += fetchInbox(plan)
            // Approvals a dropped connection interrupted.
            state.myInvites.filter { it.member != null }.forEach { finishApproval(it, plan) }
            dropExpiredInvites()
            if (state.role.canEdit) {
                sent = sendOwnChanges(plan)
                shareOwnName(plan)
            }
            applied += fetchGroup(plan)
            removeLeavers(plan)
        } catch (e: GroupMailboxGoneException) {
            // The group mailbox is gone or shut to this phone: either the
            // group moved to a new secret, whose rekey is now in the inbox
            // (sent before the old mailbox was deleted), or this phone was removed.
            val epoch = state.epoch
            applied += fetchInbox(plan)
            if (state.epoch != epoch && !retried) return syncLocked(plan, retried = true)
            update(state.copy(removed = true))
            return SyncResult(applied, sent)
        }
        update(state.copy(lastSyncAt = now()))
        return SyncResult(applied, sent)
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
            val page = groupCall { api.fetch(phone.phoneKey, secret.mailboxId, state.groupAfter) }
            for (message in page.messages) {
                applied += handle(plan, message.body, viaInbox = false)
                // A rekey can't arrive here, but a snapshot after one can
                // carry on into the next page safely: stop if the epoch moved.
                if (state.secret?.mailboxId?.contentEquals(secret.mailboxId) != true) return applied
            }
            val last = page.messages.lastOrNull()?.seq ?: break
            if (reader != null) groupCall { api.ack(phone.phoneKey, secret.mailboxId, reader, last) }
            update(state.copy(groupAfter = last))
            if (!page.more) break
        }
        return applied
    }

    /** Runs a call on the group mailbox, turning "gone" answers into [GroupMailboxGoneException]. */
    private inline fun <T> groupCall(call: () -> T): T = try {
        call()
    } catch (e: ServerException) {
        if (e.isUnauthorized || e.status == 403 || e.status == 404) throw GroupMailboxGoneException(e.status)
        throw e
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
            is RekeyPayload -> {
                if (viaInbox) applyRekey(sender, payload, plan)
                0
            }
            // Kept for passing on over Wi-Fi, which comes with Wi-Fi sync (R12.5c).
            is RekeyBundlePayload -> 0
        }
    }

    private fun applyRoster(sender: Member, change: RosterPayload) {
        val member = change.member
        if (member.id == state.myId) return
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
            RosterPayload.REMOVE -> {
                // A member saying they leave ("Leaving"); a partner's phone then
                // removes them with a new group secret (removeLeavers).
                if (member.id != sender.id || member.id in state.left) return
                update(state.copy(left = state.left + member.id))
            }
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

    // ---- Removing and leaving (R11.6f) ----

    /**
     * Removes [memberId] from the group: a new group secret, a new group
     * mailbox the removed phone can't use, and the old one deleted
     * ("Removing a member"). Partners remove partners, the coordinator and
     * viewers. Safe to repeat if it fails partway: the next sync finishes it.
     */
    suspend fun removeMember(memberId: String, plan: PlanData) = mutex.withLock {
        if (state.role != Role.Partner) throw InviteNotAllowedException(InviteNotAllowedException.Reason.NotAllowed)
        require(memberId != state.myId) { "To leave, use leave()" }
        // Up to date first, so the snapshot for the new mailbox is complete.
        syncLocked(plan)
        if (state.removed) return@withLock
        val target = state.member(memberId) ?: return@withLock
        if (target.role == Role.Vendor) {
            throw InviteNotAllowedException(InviteNotAllowedException.Reason.NotYetSupported)
        }
        startRemoval(listOf(memberId), plan)
    }

    /**
     * Leaves the group ("Leaving"). A partner or coordinator tells the group
     * first, so a partner's phone removes them; a viewer can't send, so a
     * partner removes them from the Sharing screen. Then this phone stops
     * reading the group mailbox and deletes its inbox. The caller then
     * forgets the group's keys.
     *
     * @throws IOException if the group couldn't be told; nothing was changed.
     */
    suspend fun leave(plan: PlanData) = mutex.withLock {
        val phone = phone
        if (!state.removed) {
            // Send this phone's last changes; not needed to leave.
            try {
                syncLocked(plan)
            } catch (e: IOException) {
                // Leaving is told below, or fails there.
            }
        }
        if (!state.removed) {
            val me = state.me
            if (state.roster.size <= 1) {
                // The only member: the group ends with this phone.
                runCatching { api.deleteMailbox(phone.phoneKey, groupSecret.mailboxId) }
            } else if (state.role.canEdit && me != null) {
                sendToGroup(RosterPayload(RosterPayload.REMOVE, me))
            }
            state.groupReader?.let { reader ->
                runCatching { api.removeReader(phone.phoneKey, groupSecret.mailboxId, GroupCrypto.unb64(reader, ID_BYTES)) }
            }
            state.myInvites.forEach { runCatching { api.cancelInvite(phone.phoneKey, it.inviteSecret.token) } }
        }
        runCatching { api.deleteMailbox(phone.inboxKey, phone.inboxId) }
        update(state.copy(removed = true))
    }

    // Members who said they leave are removed by one partner's phone: the
    // remaining partner with the lowest member id, so two don't do it at once.
    private suspend fun removeLeavers(plan: PlanData) {
        if (state.role != Role.Partner || state.removal != null) return
        val leavers = state.left.filter { state.member(it) != null }
        if (leavers.isEmpty()) return
        val remover = state.roster.filter { it.role == Role.Partner && it.id !in leavers }.minByOrNull { it.id }
        if (remover?.id == state.myId) startRemoval(leavers, plan)
    }

    private suspend fun startRemoval(memberIds: List<String>, plan: PlanData) {
        val roster = state.roster.filterNot { it.id in memberIds }
        val readers = roster.filter { it.role != Role.Vendor }
            .associate { it.id to GroupCrypto.b64(GroupCrypto.randomBytes(ID_BYTES)) }
        val removal = PendingRemoval(
            removed = memberIds,
            oldSecret = state.groupSecret ?: throw IllegalStateException("No group secret"),
            secret = GroupCrypto.b64(GroupSecret.generate().bytes),
            epoch = state.epoch + 1,
            roster = roster,
            readers = readers
        )
        update(state.copy(removal = removal))
        continueRemoval(removal, plan)
    }

    private suspend fun continueRemoval(start: PendingRemoval, plan: PlanData) {
        var r = start
        val phone = phone
        val newSecret = GroupSecret(GroupCrypto.unb64(r.secret, SECRET_BYTES))
        val oldSecret = GroupSecret(GroupCrypto.unb64(r.oldSecret, SECRET_BYTES))
        fun save(next: PendingRemoval) {
            r = next
            update(state.copy(removal = next))
        }

        // 1. The new mailbox, with each remaining member's access and reader.
        if (!r.created) {
            api.createMailbox(phone.phoneKey, newSecret.mailboxId)
            for (member in r.roster) {
                if (member.id == state.myId) continue
                val hash = member.phoneKeyHash?.let { GroupCrypto.unb64(it, 32) } ?: continue
                api.grant(phone.phoneKey, newSecret.mailboxId, hash, grantRole(member.role) ?: continue)
            }
            r.readers.values.forEach { api.addReader(phone.phoneKey, newSecret.mailboxId, GroupCrypto.unb64(it, ID_BYTES)) }
            save(r.copy(created = true))
        }

        // 2. The new secret to each remaining member's inbox, signed in the old epoch.
        if (!r.switched) {
            for (member in r.roster) {
                if (member.id == state.myId || member.role == Role.Vendor || member.id in r.rekeys) continue
                val inboxId = member.inboxId?.let { GroupCrypto.unb64(it, 32) }
                val sendKey = member.inboxSendKey?.let { GroupCrypto.unb64(it, 32) }
                if (inboxId == null || sendKey == null) {
                    save(r.copy(rekeys = r.rekeys + (member.id to "")))
                    continue
                }
                val body = Envelopes.forInbox(
                    encodePayload(RekeyPayload(r.secret, r.epoch, r.roster, r.readers[member.id])),
                    state.myIdBytes, state.epoch, state.signingKey, inboxId, GroupCrypto.unb64(member.agreementPub)
                )
                try {
                    api.send(sendKey, inboxId, body)
                } catch (e: ServerException) {
                    // Their inbox is gone (e.g. a viewer who left): they get it over Wi-Fi, or never.
                    if (!(e.isUnauthorized || e.status == 403 || e.status == 404)) throw e
                }
                save(r.copy(rekeys = r.rekeys + (member.id to GroupCrypto.b64(body))))
            }

            // 3. This phone moves to the new epoch.
            r = r.copy(switched = true)
            update(
                state.copy(
                    groupSecret = r.secret,
                    epoch = r.epoch,
                    roster = r.roster,
                    groupReader = r.readers[state.myId],
                    groupAfter = 0,
                    invites = emptyList(),
                    left = state.left - r.removed.toSet(),
                    removal = r
                )
            )
        }

        // 4. The plan and the rekeys on the new mailbox; this phone's open invites again.
        if (!r.announced) {
            snapshotPayloads(plan).forEach(::sendToGroup)
            sendToGroup(
                RekeyBundlePayload(
                    r.epoch,
                    r.rekeys.filterValues { it.isNotEmpty() }.map { (id, body) -> SealedRekey(id, body) }
                )
            )
            announceMyInvites()
            save(r.copy(announced = true))
        }

        // 5. The old mailbox goes, and with it the removed phones' access.
        try {
            api.deleteMailbox(phone.phoneKey, oldSecret.mailboxId)
        } catch (e: ServerException) {
            if (e.status != 404) throw e
        }
        update(state.copy(removal = null))
    }

    /** A remaining member's side of a removal: move to the new secret and mailbox. */
    private suspend fun applyRekey(sender: Member, rekey: RekeyPayload, plan: PlanData) {
        // Only partners remove partners, the coordinator and viewers (R11.1c).
        if (sender.role != Role.Partner || rekey.epoch <= state.epoch) return
        val me = rekey.roster.firstOrNull { it.id == state.myId } ?: return
        val newSecret = try {
            GroupSecret(GroupCrypto.unb64(rekey.secret, SECRET_BYTES))
        } catch (e: GroupProtocolException) {
            return
        }
        val reader = rekey.reader?.let { runCatching { GroupCrypto.unb64(it, ID_BYTES) }.getOrNull() }
            ?: GroupCrypto.randomBytes(ID_BYTES).also { api.addReader(phone.phoneKey, newSecret.mailboxId, it) }
        update(
            state.copy(
                groupSecret = rekey.secret,
                epoch = rekey.epoch,
                roster = rekey.roster,
                role = me.role,
                groupReader = GroupCrypto.b64(reader),
                groupAfter = 0,
                invites = emptyList(),
                left = state.left.filter { id -> rekey.roster.any { it.id == id } }
            )
        )
        // Changes sent to the old mailbox may not have reached the remover:
        // send this phone's from the last 30 days again (duplicates are harmless).
        if (state.role.canEdit) {
            val since = now() - RESEND_MS
            val recent = plan.localChanges(0).changes.filter { it.stamp.wallMillis >= since }
            chunk(recent).forEach { sendToGroup(ChangesPayload(it)) }
        }
        announceMyInvites()
        updatePartnerName(plan)
    }

    // After a move to a new epoch, the group hears again about this phone's open invites.
    private fun announceMyInvites() {
        val t = now()
        val open = state.myInvites.filter { it.member == null && it.expiresAt > t }
        for (mine in open) {
            sendToGroup(InvitePayload(InvitePayload.OPEN, mine.id, mine.role, mine.vendorId, mine.expiresAt))
        }
        update(state.copy(invites = state.invites + open.map { OpenInvite(it.id, it.role, it.vendorId, it.expiresAt) }))
    }

    private fun grantRole(role: Role): String? = when (role) {
        Role.Partner -> "owner"
        Role.Coordinator -> "writer"
        Role.Viewer -> "reader"
        Role.Vendor -> null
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
        for (payload in snapshotPayloads(plan)) {
            val body = Envelopes.forInbox(
                encodePayload(payload), state.myIdBytes, state.epoch, state.signingKey,
                inboxId, GroupCrypto.unb64(member.agreementPub)
            )
            api.send(sendKey, inboxId, body)
        }
    }

    /** The whole plan and roster, in parts small enough for one message each. */
    private suspend fun snapshotPayloads(plan: PlanData): List<SnapshotPayload> {
        val snapshot = plan.snapshot()
        val parts = chunk(snapshot.changes).ifEmpty { listOf(emptyList()) }
        return parts.mapIndexed { index, part ->
            SnapshotPayload(
                group = state.group,
                epoch = state.epoch,
                roster = state.roster,
                changes = part,
                weddingDate = if (index == 0) snapshot.weddingDate else null,
                part = index + 1,
                parts = parts.size
            )
        }
    }

    private fun sendToGroup(payload: Payload) {
        val secret = groupSecret
        val body = Envelopes.forMailbox(
            encodePayload(payload), state.myIdBytes, state.epoch, state.signingKey,
            secret.mailboxId, secret.encryptKey
        )
        groupCall { api.send(phone.phoneKey, secret.mailboxId, body) }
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
        /** After a new group secret, a member sends its changes from this long ago again. */
        private const val RESEND_MS = 30 * 24 * 3_600_000L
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

/**
 * The group mailbox answered 401, 403 or 404: the group moved to a new
 * secret, or this phone is no longer in it.
 */
class GroupMailboxGoneException(val status: Int) : IOException("The group mailbox answered $status")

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
