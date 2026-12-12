// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync.group

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.time.Instant

/**
 * One device's side of a server-first sync group (SRS R11, R12): inviting
 * and approving members, online sync, the member's other devices, and
 * removing members. Follows docs/sync-protocol.md, version 2.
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

    /** Changes the state outside the protocol, e.g. noting that the team is in the keyring. */
    suspend fun edit(change: (GroupState) -> GroupState) = mutex.withLock { update(change(state)) }

    /** This device's server access. */
    private val key: ByteArray get() = (state.device ?: throw IllegalStateException("No device secret")).deviceKey
    private val inbox: InboxSecret get() = state.inbox ?: throw IllegalStateException("No inbox secret")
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
        val expiresAt = parseTime(api.createInvite(key, secret.token)) ?: (now() + INVITE_TTL_MS)
        val mine = MyInvite(GroupCrypto.b64(secret.bytes), role, expiresAt, vendorId)
        val open = OpenInvite(mine.id, role, vendorId, expiresAt)
        try {
            sendToGroup(InvitePayload(InvitePayload.OPEN, open.id, role, vendorId, expiresAt))
        } catch (e: IOException) {
            runCatching { api.cancelInvite(key, secret.token) }
            throw e
        }
        update(s.copy(myInvites = s.myInvites + mine, invites = s.invites + open))
        InviteLink(s.group.server, role, secret)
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
            api.inviteStatus(key, mine.inviteSecret.token)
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
     * the code (R11.2d). Gives the joiner's account (or a viewer's device
     * key) its access, sends the sealed welcome, tells the group, and sends
     * the joiner a snapshot.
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
        val status = api.inviteStatus(key, token)
        val request = status.joinRequest ?: throw IllegalStateException("Nobody has asked to join yet")
        val joinRequest = readJoinRequest(mine, request)

        if (mine.welcome == null && roleIsFull(state, mine.role, mine.vendorId, exceptInvite = mine.id)) {
            runCatching { api.declineInvite(key, token) }
            closeInvite(mine)
            throw InviteNotAllowedException(InviteNotAllowedException.Reason.RoleFull)
        }

        val member = memberFromRequest(joinRequest, mine)
        val device = member.devices.single()
        val mailbox = groupSecret.mailboxId
        val accountId = member.accountId
        when (mine.role) {
            Role.Partner, Role.Coordinator -> api.grantAccount(key, mailbox, accountId!!, groupRole(mine.role)!!)
            Role.Viewer -> api.grantKey(key, mailbox, GroupCrypto.unb64(member.deviceKeyHash!!, 32), "reader")
            Role.Vendor -> throw InviteNotAllowedException(InviteNotAllowedException.Reason.NotYetSupported)
        }

        // A reader id for the joiner's device, registered now so it gets every
        // message sent from here on, even before it first syncs.
        val reader = mine.reader?.let { GroupCrypto.unb64(it, ID_BYTES) } ?: GroupCrypto.randomBytes(ID_BYTES)
        registerReader(mailbox, reader, member, device.id)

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

        api.approveInvite(key, token, welcome)
        mine = mine.copy(member = member)
        replaceInvite(mine)
        update(state.copy(roster = roster))
        finishApproval(mine, plan)
        member
    }

    /**
     * The roster entry a join request describes. Partners and the
     * coordinator must come with an account and a device its identity key
     * vouches for (R12.1a); a viewer with its device key's hash.
     */
    private fun memberFromRequest(request: JoinRequest, mine: MyInvite): Member {
        val base = Member(
            id = request.memberId,
            role = mine.role,
            name = request.name.take(MAX_NAME_CHARS),
            signingPub = request.identitySigningPub,
            agreementPub = request.identityAgreementPub,
            inboxId = request.inboxId,
            inboxSendKey = request.inboxSendKey,
            vendorId = mine.vendorId
        )
        runCatching { GroupCrypto.unb64(request.memberId, ID_BYTES) }.getOrNull()
            ?: throw GroupProtocolException("Bad member id")
        return if (mine.role == Role.Viewer) {
            val hash = request.deviceKeyHash?.takeIf { runCatching { GroupCrypto.unb64(it, 32) }.isSuccess }
                ?: throw GroupProtocolException("The join request has no device key")
            base.copy(deviceKeyHash = hash, devices = listOf(MemberDevice(request.memberId, request.identitySigningPub)))
        } else {
            val accountId = request.accountId ?: throw GroupProtocolException("The join request has no account")
            val device = request.device ?: throw GroupProtocolException("The join request has no device")
            val member = base.copy(accountId = accountId, devices = listOf(device))
            if (device.cert == null || !device.isValidFor(member)) throw GroupProtocolException("Bad device certificate")
            member
        }
    }

    /** Declines the join request on an invite, which ends it (R11.2d). */
    suspend fun declineInvite(inviteId: String) = mutex.withLock {
        val mine = state.myInvites.firstOrNull { it.id == inviteId } ?: return@withLock
        try {
            api.declineInvite(key, mine.inviteSecret.token)
        } catch (e: ServerException) {
            if (!e.isGone) throw e
        }
        closeInvite(mine)
    }

    /** Cancels one of this phone's invites (R11.2b). */
    suspend fun cancelInvite(inviteId: String) = mutex.withLock {
        val mine = state.myInvites.firstOrNull { it.id == inviteId } ?: return@withLock
        try {
            api.cancelInvite(key, mine.inviteSecret.token)
        } catch (e: ServerException) {
            if (!e.isGone) throw e
        }
        closeInvite(mine)
    }

    // ---- Syncing (R11.4) ----

    /** What one sync did. @property applied how many items changed on this phone. */
    data class SyncResult(val applied: Int, val sent: Int)

    /**
     * One online sync ("A sync"): sends this device's changes, then fetches,
     * checks and applies everyone else's, from the inbox and the group
     * mailbox, acknowledging as it goes. On a partner's device it then
     * checks the server's member list for signed-out devices and deleted accounts.
     *
     * @throws DeviceSignedOutException if this device's account key no longer works.
     */
    suspend fun sync(plan: PlanData): SyncResult = mutex.withLock { syncLocked(plan) }

    private suspend fun syncLocked(plan: PlanData, retried: Boolean = false): SyncResult {
        if (state.removed) return SyncResult(0, 0)
        var applied = 0
        var sent = 0
        try {
            // A removal this phone started and didn't finish.
            state.removal?.let { continueRemoval(it, plan) }
            // A device new to the team says so first ("Signing in on a new device").
            if (!state.deviceAnnounced) announceDevice()
            // The inbox first: it may hold a new group secret ("Removing a member").
            applied += fetchInbox(plan)
            // Approvals a dropped connection interrupted.
            state.myInvites.filter { it.member != null }.forEach { finishApproval(it, plan) }
            dropExpiredInvites()
            if (state.role.canEdit) {
                sent = sendOwnChanges(plan)
                shareOwnName(plan)
            }
            // Until the roster arrives in a snapshot, nothing on the group mailbox can be checked.
            if (state.roster.isNotEmpty()) applied += fetchGroup(plan)
            // A new phone takes the member's own name from the roster.
            state.member(state.myId)?.name?.let { plan.fillMyName(it) }
            if (state.role == Role.Partner && state.roster.isNotEmpty()) {
                checkServerMembers(plan)
                removeLeavers(plan)
            }
        } catch (e: GroupMailboxGoneException) {
            // The group mailbox is gone or shut to this device: either the
            // group moved to a new secret, whose rekey is now in the inbox
            // (sent before the old mailbox was deleted), or this member was
            // removed, or the team's data was deleted (R12.7e).
            val epoch = state.epoch
            try {
                applied += fetchInbox(plan)
            } catch (inboxError: ServerException) {
                if (inboxError.isUnauthorized) return signedOutOrRemoved()
                throw inboxError
            }
            if (state.epoch != epoch && !retried) return syncLocked(plan, retried = true)
            end(if (e.status == 404) EndReason.Gone else EndReason.Removed)
            return SyncResult(applied, sent)
        } catch (e: ServerException) {
            if (e.isUnauthorized) return signedOutOrRemoved()
            throw e
        }
        update(state.copy(lastSyncAt = now()))
        return SyncResult(applied, sent)
    }

    // 401: the server no longer knows this device's key. An account's device
    // was signed out; a viewer's key went with its last mailbox.
    private fun signedOutOrRemoved(): SyncResult {
        if (state.accountId != null) {
            end(EndReason.SignedOut)
            throw DeviceSignedOutException()
        }
        end(EndReason.Removed)
        return SyncResult(0, 0)
    }

    private fun end(reason: EndReason) = update(state.copy(removed = true, endReason = reason))

    /**
     * Tells the team about this device, which signed in to an account that
     * is already in it: a certificate from the member's identity key, a
     * `device-add` on the group mailbox, and readers on the group mailbox and
     * the inbox. A snapshot then arrives in the inbox.
     */
    private fun announceDevice() {
        val s = state
        val mailbox = groupSecret.mailboxId
        val groupReader = s.groupReader?.let { GroupCrypto.unb64(it, ID_BYTES) } ?: GroupCrypto.randomBytes(ID_BYTES)
        val inboxReader = s.inboxReader?.let { GroupCrypto.unb64(it, ID_BYTES) } ?: GroupCrypto.randomBytes(ID_BYTES)
        // Saved before the server calls, so a repeat uses the same ids.
        update(s.copy(groupReader = GroupCrypto.b64(groupReader), inboxReader = GroupCrypto.b64(inboxReader)))
        val groupAfter = groupCall { api.addReader(key, mailbox, groupReader) }
        val inboxAfter = api.addReader(key, inbox.inboxId, inboxReader)
        val device = MemberDevice.certified(s.myId, s.deviceId, s.deviceSigningPublic, s.signingKey, now())
        sendToGroup(RosterPayload.deviceAdd(s.myId, device))
        update(
            state.copy(
                deviceAnnounced = true,
                groupAfter = maxOf(state.groupAfter, groupAfter),
                inboxAfter = maxOf(state.inboxAfter, inboxAfter)
            )
        )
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
        sendToGroup(RosterPayload.of(RosterPayload.UPDATE, updated))
        update(state.copy(roster = state.roster.map { if (it.id == me.id) updated else it }))
    }

    private suspend fun fetchGroup(plan: PlanData): Int {
        val secret = groupSecret
        val reader = state.groupReader?.let { GroupCrypto.unb64(it, ID_BYTES) }
        var applied = 0
        while (true) {
            val page = groupCall { api.fetch(key, secret.mailboxId, state.groupAfter) }
            for (message in page.messages) {
                applied += handle(plan, message.body, viaInbox = false)
                // A rekey can't arrive here, but a snapshot after one can
                // carry on into the next page safely: stop if the epoch moved.
                if (state.secret?.mailboxId?.contentEquals(secret.mailboxId) != true) return applied
            }
            val last = page.messages.lastOrNull()?.seq ?: break
            if (reader != null) groupCall { api.ack(key, secret.mailboxId, reader, last) }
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
        val inbox = inbox
        val reader = state.inboxReader?.let { GroupCrypto.unb64(it, ID_BYTES) }
        var applied = 0
        while (true) {
            val page = api.fetch(key, inbox.inboxId, state.inboxAfter)
            for (message in page.messages) {
                applied += handle(plan, message.body, viaInbox = true)
            }
            val last = page.messages.lastOrNull()?.seq ?: break
            if (reader != null) api.ack(key, inbox.inboxId, reader, last)
            update(state.copy(inboxAfter = last))
            if (!page.more) break
        }
        return applied
    }

    /**
     * Checks one message and applies it. A message that doesn't decrypt,
     * isn't signed by one of a member's devices, is from another epoch, or
     * that the sender's role may not send, is dropped (R11.6e).
     *
     * @return how many items it changed.
     */
    private suspend fun handle(plan: PlanData, body: ByteArray, viaInbox: Boolean): Int {
        val s = state
        val opened = try {
            if (viaInbox) {
                Envelopes.openInbox(body, inbox.inboxId, s.agreementKey, s.agreementPublicBytes)
            } else {
                Envelopes.openMailbox(body, groupSecret.mailboxId, groupSecret.encryptKey)
            }
        } catch (e: GroupProtocolException) {
            return 0
        }
        if (opened.epoch != s.epoch) return 0
        val payload = try {
            decodePayload(opened.inner)
        } catch (e: GroupProtocolException) {
            null
        } ?: return 0

        // A device that signed in and has no roster yet: its first snapshot.
        if (s.roster.isEmpty()) {
            if (viaInbox && payload is SnapshotPayload) acceptFirstSnapshot(opened, payload, plan)?.let { return it }
            return 0
        }

        val sender = s.member(opened.fromId) ?: return 0
        val signingKey = if (payload is RosterPayload && payload.action == RosterPayload.DEVICE_ADD) {
            // Signed by the new device itself, which its certificate vouches for.
            val device = payload.addedDevice ?: return 0
            if (viaInbox || payload.memberId != sender.id || device.id != opened.deviceId) return 0
            if (device.cert == null || !device.isValidFor(sender)) return 0
            GroupCrypto.unb64(device.signingPub)
        } else {
            sender.deviceSigningKey(opened.deviceId) ?: return 0
        }
        if (!opened.verifiedBy(signingKey)) return 0

        return when (payload) {
            is ChangesPayload -> {
                if (!sender.role.canEdit || viaInbox) return 0
                // A device can only send its own changes.
                val own = payload.changes.filter { it.stamp.deviceId == opened.deviceId }
                val date = payload.weddingDate?.takeIf { it.stamp.deviceId == opened.deviceId }
                date?.let { update(state.copy(weddingDateSent = maxOf(state.weddingDateSent, it.stamp.wallMillis))) }
                plan.apply(own, date)
            }
            is SnapshotPayload -> {
                if (!sender.role.canEdit) return 0
                val known = state.roster.map { it.id }.toSet()
                val added = payload.roster.filter { it.id !in known }
                if (added.isNotEmpty()) update(state.copy(roster = state.roster + added))
                applySnapshotPlan(payload, plan)
            }
            is RosterPayload -> {
                if (!viaInbox) applyRoster(sender, opened.deviceId, payload, plan)
                updatePartnerName(plan)
                0
            }
            is InvitePayload -> {
                if (!viaInbox && sender.role.canEdit) applyInviteMessage(payload)
                0
            }
            is SyncExtendPayload -> 0 // Sync ending after the wedding comes later.
            is RekeyPayload -> {
                if (viaInbox) applyRekey(sender, payload, plan)
                0
            }
            // Kept for passing on over Wi-Fi, which comes with Wi-Fi sync (R13.5c).
            is RekeyBundlePayload -> 0
        }
    }

    private suspend fun applySnapshotPlan(payload: SnapshotPayload, plan: PlanData): Int {
        payload.weddingDate?.let {
            update(state.copy(weddingDateSent = maxOf(state.weddingDateSent, it.stamp.wallMillis)))
        }
        return plan.apply(payload.changes, payload.weddingDate).also { updatePartnerName(plan) }
    }

    /**
     * The first snapshot on a device that signed in to an account already in
     * the team. It has no roster to check the sender against, so it trusts
     * the snapshot's own roster only if that lists this member with this
     * device's identity keys, and the sender is this member (on another
     * device its identity key vouches for), a partner or the coordinator,
     * signing with a device the roster vouches for.
     *
     * @return the items changed, or null if the snapshot isn't trusted.
     */
    private suspend fun acceptFirstSnapshot(opened: OpenedEnvelope, payload: SnapshotPayload, plan: PlanData): Int? {
        val s = state
        if (payload.epoch != s.epoch || payload.group.method != s.group.method) return null
        val me = payload.roster.firstOrNull { it.id == s.myId } ?: return null
        if (me.signingPub != s.signingPublic || me.agreementPub != s.agreementPublic) return null
        val sender = payload.roster.firstOrNull { it.id == opened.fromId } ?: return null
        if (sender.id != me.id && !sender.role.canEdit) return null
        val signingKey = sender.deviceSigningKey(opened.deviceId) ?: return null
        if (!opened.verifiedBy(signingKey)) return null
        update(state.copy(roster = payload.roster, role = me.role))
        plan.fillMyName(me.name)
        return applySnapshotPlan(payload, plan)
    }

    private suspend fun applyRoster(sender: Member, senderDevice: String, change: RosterPayload, plan: PlanData) {
        when (change.action) {
            RosterPayload.ADD -> {
                val member = change.memberEntry ?: return
                if (member.id == state.myId) return
                // Partners add anyone; the coordinator adds vendor accounts only (R11.1c).
                val allowed = sender.role == Role.Partner ||
                        (sender.role == Role.Coordinator && member.role == Role.Vendor)
                if (!allowed) return
                update(state.copy(roster = state.roster.filterNot { it.id == member.id } + member))
            }
            RosterPayload.UPDATE -> {
                // A member changes only their own name and inbox send key.
                val member = change.memberEntry ?: return
                if (member.id != sender.id) return
                update(state.copy(roster = state.roster.map {
                    if (it.id == member.id) it.copy(name = member.name.take(MAX_NAME_CHARS), inboxSendKey = member.inboxSendKey) else it
                }))
            }
            RosterPayload.REMOVE -> {
                // A member saying they leave ("Leaving"); a partner's device then
                // removes them with a new group secret (removeLeavers).
                val member = change.memberEntry ?: return
                if (member.id != sender.id || member.id in state.left) return
                update(state.copy(left = state.left + member.id))
            }
            RosterPayload.DEVICE_ADD -> {
                // Checked in handle(): signed by the new device, certified by the member.
                val device = change.addedDevice ?: return
                if (!sender.role.canEdit) return
                update(state.copy(roster = state.roster.map {
                    if (it.id == sender.id) it.copy(devices = it.devices.filterNot { d -> d.id == device.id } + device) else it
                }))
                if (shouldSendSnapshotFor(sender.id, device.id)) state.member(sender.id)?.let { sendSnapshot(it, plan) }
            }
            RosterPayload.DEVICE_REMOVE -> {
                // The member's own other device, or a partner's for a device the server no longer lists.
                val memberId = change.memberId ?: return
                val deviceId = change.removedDeviceId ?: return
                if (memberId != sender.id && sender.role != Role.Partner) return
                if (deviceId == senderDevice) return
                update(state.copy(roster = state.roster.map {
                    if (it.id == memberId) it.copy(devices = it.devices.filterNot { d -> d.id == deviceId }) else it
                }))
            }
        }
    }

    /**
     * After a `device-add`, every other device that can edit sends the plan
     * to the member's inbox: the member's own devices, the partners' and the
     * coordinator's. Waiting on one chosen device could wait forever: a
     * reinstalled app's old install stays in the roster but never syncs.
     * The new device keeps the first snapshot it trusts; later ones change
     * nothing it already has.
     */
    private fun shouldSendSnapshotFor(memberId: String, newDevice: String): Boolean =
        newDevice != state.deviceId && (memberId == state.myId || state.role.canEdit)

    private fun applyInviteMessage(invite: InvitePayload) {
        val others = state.invites.filterNot { it.id == invite.id }
        val next = if (invite.state == InvitePayload.OPEN) {
            others + OpenInvite(invite.id, invite.role, invite.vendorId, invite.expiresAt)
        } else {
            others
        }
        update(state.copy(invites = next))
    }

    // "Paired with [name]" comes from the other partner's own devices (R11.5a).
    private suspend fun updatePartnerName(plan: PlanData) {
        if (state.role != Role.Partner) return
        state.otherPartner?.name?.takeIf { it.isNotBlank() }?.let { plan.setPartnerName(it) }
    }

    // ---- Signed-out devices and deleted accounts (R12.4e, R12.7) ----

    /**
     * Compares the roster with the group mailbox's member list ("A sync",
     * step 7). A device the server no longer lists was signed out; an
     * account it no longer lists was deleted. One partner's device acts:
     * it sends `device-remove` for each such device, then replaces the group
     * secret without the deleted accounts' members, keeping everyone else.
     */
    private suspend fun checkServerMembers(plan: PlanData) {
        if (state.removal != null) return
        val members = groupCall { api.members(key, groupSecret.mailboxId) }
        val devicesByAccount = members.accounts.associate { it.accountId to it.devices.toSet() }
        val goneMembers = state.roster.filter { it.accountId != null && it.accountId !in devicesByAccount && it.id != state.myId }
        val goneDevices = state.roster.filter { it.accountId in devicesByAccount }.flatMap { member ->
            val listed = devicesByAccount[member.accountId].orEmpty()
            member.devices.filter { it.id !in listed }.map { member.id to it.id }
        }
        if (goneMembers.isEmpty() && goneDevices.isEmpty()) return
        if (!isActingPartner(goneMembers.map { it.id }.toSet(), devicesByAccount)) return
        for ((memberId, deviceId) in goneDevices) {
            sendToGroup(RosterPayload.deviceRemove(memberId, deviceId))
            update(state.copy(roster = state.roster.map {
                if (it.id == memberId) it.copy(devices = it.devices.filterNot { d -> d.id == deviceId }) else it
            }))
        }
        // The signed-out devices still hold G; deleted accounts' members leave.
        startRemoval(goneMembers.map { it.id }, plan)
    }

    /**
     * True if this device is the one that acts for the partners: of the
     * partners not leaving, the one with the lowest member id, and of that
     * partner's devices the server still lists, the lowest id. Only one
     * device may make a new group secret at a time.
     */
    private fun isActingPartner(leaving: Set<String>, devicesByAccount: Map<String, Set<String>>? = null): Boolean {
        val partner = state.roster.filter { it.role == Role.Partner && it.id !in leaving }.minByOrNull { it.id } ?: return false
        if (partner.id != state.myId) return false
        val listed = devicesByAccount?.get(partner.accountId)
        val device = partner.devices.filter { listed == null || it.id in listed }.minByOrNull { it.id }?.id
        return device == state.deviceId
    }

    // ---- Removing and leaving (R11.6f) ----

    /**
     * Removes [memberId] from the group: a new group secret, a new group
     * mailbox the removed member can't use, and the old one deleted
     * ("Removing a member"). Partners remove partners, the coordinator and
     * viewers. Safe to repeat if it fails partway: the next sync finishes it.
     */
    suspend fun removeMember(memberId: String, plan: PlanData) = mutex.withLock {
        if (state.role != Role.Partner) throw InviteNotAllowedException(InviteNotAllowedException.Reason.NotAllowed)
        require(memberId != state.myId) { "To leave, use leave()" }
        // Up to date first, so the snapshot for the new mailbox is complete.
        syncLocked(plan)
        if (state.removed || state.removal != null) return@withLock
        val target = state.member(memberId) ?: return@withLock
        if (target.role == Role.Vendor) {
            throw InviteNotAllowedException(InviteNotAllowedException.Reason.NotYetSupported)
        }
        startRemoval(listOf(memberId), plan)
    }

    /**
     * Leaves the group ("Leaving"). A partner or coordinator tells the group
     * first, so a partner's device removes them; a viewer can't send, so a
     * partner removes them from the Sharing screen. Then this device stops
     * reading the group mailbox; a viewer's inbox is deleted. The caller
     * then takes the team out of the keyring and forgets its keys.
     *
     * @throws IOException if the group couldn't be told; nothing was changed.
     */
    suspend fun leave(plan: PlanData) = mutex.withLock {
        if (!state.removed) {
            // Send this device's last changes; not needed to leave.
            try {
                syncLocked(plan)
            } catch (e: IOException) {
                // Leaving is told below, or fails there (a signed-out device can't tell anyone).
            }
        }
        if (!state.removed) {
            val me = state.me
            if (state.roster.size <= 1) {
                // The only member: the group ends with this device.
                runCatching { api.deleteMailbox(key, groupSecret.mailboxId) }
            } else if (state.role.canEdit && me != null) {
                sendToGroup(RosterPayload.of(RosterPayload.REMOVE, me))
            }
            state.groupReader?.let { reader ->
                runCatching { api.removeReader(key, groupSecret.mailboxId, GroupCrypto.unb64(reader, ID_BYTES)) }
            }
            state.myInvites.forEach { runCatching { api.cancelInvite(key, it.inviteSecret.token) } }
        }
        // A viewer's inbox, and with it its device key; an account keeps its inbox.
        if (state.accountId == null && state.endReason != EndReason.SignedOut) {
            runCatching { api.deleteMailbox(key, inbox.inboxId) }
        } else {
            state.inboxReader?.let { reader ->
                runCatching { api.removeReader(key, inbox.inboxId, GroupCrypto.unb64(reader, ID_BYTES)) }
            }
        }
        update(state.copy(removed = true, endReason = state.endReason ?: EndReason.Left))
    }

    // ---- A team no phone has the plan of (R12.4b) ----

    /**
     * The other accounts the server lists on the team's group mailbox, for a
     * device still waiting for its first snapshot: whoever might yet have
     * the plan. Their usernames come from the server, not the roster, which
     * this device doesn't have.
     */
    fun otherAccounts(): List<CloudApi.MemberAccount> =
        groupCall { api.members(key, groupSecret.mailboxId) }.accounts.filter { it.accountId != state.accountId }

    /**
     * Gives up waiting for a plan that no phone has, so the account can start
     * the team again ("Starting again"). With nobody else on the server's
     * member list, the old team is deleted from the server; otherwise only
     * this device's readers go: the account stays on the old team's member
     * list, and a partner can remove it there. This device then forgets
     * the team; the caller takes it out of the keyring.
     */
    suspend fun abandon() = mutex.withLock {
        if (state.removed) return@withLock
        val others = try {
            otherAccounts()
        } catch (e: GroupMailboxGoneException) {
            emptyList() // Already gone, or shut to this device.
        }
        if (others.isEmpty()) {
            runCatching { api.deleteMailbox(key, groupSecret.mailboxId) }
        } else {
            state.groupReader?.let { reader ->
                runCatching { api.removeReader(key, groupSecret.mailboxId, GroupCrypto.unb64(reader, ID_BYTES)) }
            }
        }
        // The account's inbox stays: a new team uses it too.
        state.inboxReader?.let { reader ->
            runCatching { api.removeReader(key, inbox.inboxId, GroupCrypto.unb64(reader, ID_BYTES)) }
        }
        update(state.copy(removed = true, endReason = EndReason.Left))
    }

    // Members who said they leave are removed by one partner's device, so two don't do it at once.
    private suspend fun removeLeavers(plan: PlanData) {
        if (state.role != Role.Partner || state.removal != null) return
        val leavers = state.left.filter { state.member(it) != null }
        if (leavers.isEmpty()) return
        if (isActingPartner(leavers.toSet())) startRemoval(leavers, plan)
    }

    private suspend fun startRemoval(memberIds: List<String>, plan: PlanData) {
        val roster = state.roster.filterNot { it.id in memberIds }
        val readers = roster.filter { it.role != Role.Vendor }.associate { member ->
            member.id to member.devices.associate { it.id to GroupCrypto.b64(GroupCrypto.randomBytes(ID_BYTES)) }
        }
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
        val newSecret = GroupSecret(GroupCrypto.unb64(r.secret, SECRET_BYTES))
        val oldSecret = GroupSecret(GroupCrypto.unb64(r.oldSecret, SECRET_BYTES))
        fun save(next: PendingRemoval) {
            r = next
            update(state.copy(removal = next))
        }

        // 1–2. The new mailbox, with each remaining member's access, and a reader for each of their devices.
        if (!r.created) {
            api.createMailbox(key, newSecret.mailboxId, "group")
            for (member in r.roster) {
                if (member.id == state.myId) continue
                val accountId = member.accountId
                val role = groupRole(member.role) ?: continue
                when {
                    accountId != null -> api.grantAccount(key, newSecret.mailboxId, accountId, role)
                    member.deviceKeyHash != null ->
                        api.grantKey(key, newSecret.mailboxId, GroupCrypto.unb64(member.deviceKeyHash, 32), role)
                }
            }
            for ((memberId, devices) in r.readers) {
                val member = r.roster.firstOrNull { it.id == memberId } ?: continue
                for ((deviceId, reader) in devices) {
                    try {
                        registerReader(newSecret.mailboxId, GroupCrypto.unb64(reader, ID_BYTES), member, deviceId)
                    } catch (e: ServerException) {
                        // That device lost its access meanwhile (signed out): it gets no reader.
                        if (!e.isConflict) throw e
                    }
                }
            }
            save(r.copy(created = true))
        }

        // 3. The new secret to each remaining member's inbox, signed in the old
        // epoch: this member's too, for its other devices.
        if (!r.switched) {
            for (member in r.roster) {
                if (member.role == Role.Vendor || member.id in r.rekeys) continue
                if (member.id == state.myId && member.devices.none { it.id != state.deviceId }) continue
                val inboxId = member.inboxId?.let { GroupCrypto.unb64(it, 32) }
                val sendKey = member.inboxSendKey?.let { GroupCrypto.unb64(it, 32) }
                if (inboxId == null || sendKey == null) {
                    save(r.copy(rekeys = r.rekeys + (member.id to "")))
                    continue
                }
                val body = Envelopes.forInbox(
                    encodePayload(RekeyPayload(r.secret, r.epoch, r.roster, r.readers[member.id].orEmpty())),
                    state.signer, state.epoch, inboxId, GroupCrypto.unb64(member.agreementPub)
                )
                try {
                    api.send(sendKey, inboxId, body)
                } catch (e: ServerException) {
                    // Their inbox is gone (e.g. a viewer who left): they get it over Wi-Fi, or never.
                    if (!(e.isUnauthorized || e.status == 403 || e.status == 404)) throw e
                }
                save(r.copy(rekeys = r.rekeys + (member.id to GroupCrypto.b64(body))))
            }

            // 4. This device moves to the new epoch.
            r = r.copy(switched = true)
            update(
                state.copy(
                    groupSecret = r.secret,
                    epoch = r.epoch,
                    roster = r.roster,
                    groupReader = r.readers[state.myId]?.get(state.deviceId),
                    groupAfter = 0,
                    invites = emptyList(),
                    left = state.left - r.removed.toSet(),
                    removal = r
                )
            )
        }

        // 5. The plan and the rekeys on the new mailbox; this phone's open invites again.
        if (!r.announced) {
            snapshotPayloads(plan).forEach(::sendToGroup)
            sendToGroup(
                RekeyBundlePayload(
                    r.epoch,
                    r.rekeys.filterValues { it.isNotEmpty() }.map { (id, body) -> SealedRekey(id, body) }
                )
            )
            announceMyInvites()
            replaceInboxSendKey()
            save(r.copy(announced = true))
        }

        // 6. The old mailbox goes, and with it the removed members' access.
        try {
            api.deleteMailbox(key, oldSecret.mailboxId)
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
        val reader = rekey.readers[state.deviceId]?.let { runCatching { GroupCrypto.unb64(it, ID_BYTES) }.getOrNull() }
            ?: GroupCrypto.randomBytes(ID_BYTES).also { api.addReader(key, newSecret.mailboxId, it) }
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
        // send this device's from the last 30 days again (duplicates are harmless).
        if (state.role.canEdit) {
            val since = now() - RESEND_MS
            val recent = plan.localChanges(0).changes.filter { it.stamp.wallMillis >= since }
            chunk(recent).forEach { sendToGroup(ChangesPayload(it)) }
        }
        announceMyInvites()
        replaceInboxSendKey()
        updatePartnerName(plan)
    }

    /**
     * After a move to a new epoch, the first of the member's devices to move
     * replaces the inbox send key with the new epoch's, so a removed member
     * can no longer send to the inbox. Viewers can't send the roster change,
     * so theirs stays.
     */
    private fun replaceInboxSendKey() {
        val me = state.me ?: return
        if (!state.role.canEdit) return
        val inbox = inbox
        val newKey = inbox.sendKey(state.epoch)
        if (me.inboxSendKey == GroupCrypto.b64(newKey)) return
        api.grantKey(key, inbox.inboxId, GroupCrypto.sha256(newKey), "sender")
        me.inboxSendKey?.let { old ->
            runCatching { api.revokeKey(key, inbox.inboxId, GroupCrypto.sha256(GroupCrypto.unb64(old))) }
        }
        val updated = me.copy(inboxSendKey = GroupCrypto.b64(newKey))
        sendToGroup(RosterPayload.of(RosterPayload.UPDATE, updated))
        update(state.copy(roster = state.roster.map { if (it.id == me.id) updated else it }))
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

    /** Registers [reader] on [mailbox] for [member]'s device [deviceId]: this device's own, or another's. */
    private fun registerReader(mailbox: ByteArray, reader: ByteArray, member: Member, deviceId: String) {
        when {
            member.id == state.myId && deviceId == state.deviceId -> api.addReader(key, mailbox, reader)
            member.accountId != null -> api.addReader(key, mailbox, reader, forAccount = member.accountId, forDevice = deviceId)
            member.deviceKeyHash != null ->
                api.addReader(key, mailbox, reader, forKeyHash = GroupCrypto.unb64(member.deviceKeyHash, 32))
        }
    }

    /** The server role on the group mailbox for each team role. */
    private fun groupRole(role: Role): String? = when (role) {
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
        sendToGroup(RosterPayload.of(RosterPayload.ADD, member))
        sendSnapshot(member, plan)
        closeInvite(mine)
    }

    /** Sends [member] the whole plan and roster in its inbox, so it needn't wait for history. */
    private suspend fun sendSnapshot(member: Member, plan: PlanData) {
        val inboxId = member.inboxId?.let { GroupCrypto.unb64(it, 32) } ?: return
        val sendKey = member.inboxSendKey?.let { GroupCrypto.unb64(it, 32) } ?: return
        for (payload in snapshotPayloads(plan)) {
            val body = Envelopes.forInbox(
                encodePayload(payload), state.signer, state.epoch, inboxId, GroupCrypto.unb64(member.agreementPub)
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
        val body = Envelopes.forMailbox(encodePayload(payload), state.signer, state.epoch, secret.mailboxId, secret.encryptKey)
        groupCall { api.send(key, secret.mailboxId, body) }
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
         * Creates a server-first group on [account]'s server, with this
         * device's member as its first partner (R11.1a, R11.1e, R12.1a): the
         * account's inbox if it has none, the group mailbox, and a reader
         * on each. The caller then adds the team to the keyring.
         *
         * @param sentUpToSeq this device's current change number: its plan
         *   reaches joiners in their snapshot, so it isn't sent again.
         */
        fun createServerGroup(account: AccountState, name: String, sentUpToSeq: Long, now: Long = System.currentTimeMillis()): GroupState {
            val api = CloudApi(account.server)
            val memberId = GroupCrypto.b64(GroupCrypto.randomBytes(ID_BYTES))
            val identity = account.keyring.identity
            val inbox = account.keyring.inbox
            val secret = GroupSecret.generate()

            val inboxReader = openInbox(api, account.key, inbox, epoch = 1)
            api.createMailbox(account.key, secret.mailboxId, "group")
            val groupReader = GroupCrypto.randomBytes(ID_BYTES)
            api.addReader(account.key, secret.mailboxId, groupReader)

            val device = MemberDevice.certified(memberId, account.deviceId, account.deviceSigningPub, account.identitySigningKey, now)
            val me = Member(
                id = memberId,
                role = Role.Partner,
                name = name.trim().take(MAX_NAME_CHARS),
                signingPub = identity.signingPub,
                agreementPub = identity.agreementPub,
                devices = listOf(device),
                accountId = account.accountId,
                inboxId = GroupCrypto.b64(inbox.inboxId),
                inboxSendKey = GroupCrypto.b64(inbox.sendKey(1))
            )
            return GroupState(
                group = GroupRecord(SyncMethod.ServerFirst, account.server, now),
                myId = memberId,
                deviceId = account.deviceId,
                role = Role.Partner,
                signingPrivate = identity.signingPrivate,
                signingPublic = identity.signingPub,
                agreementPrivate = identity.agreementPrivate,
                agreementPublic = identity.agreementPub,
                deviceSigningPrivate = account.deviceSigningPrivate,
                deviceSigningPublic = account.deviceSigningPub,
                accountId = account.accountId,
                deviceSecret = account.deviceSecret,
                inboxSecret = account.keyring.inboxSecret,
                groupSecret = GroupCrypto.b64(secret.bytes),
                roster = listOf(me),
                groupReader = GroupCrypto.b64(groupReader),
                inboxReader = GroupCrypto.b64(inboxReader),
                sentUpToSeq = sentUpToSeq
            )
        }

        /**
         * The team [team] from the keyring, on a device that just signed in
         * to an account already in it ("Signing in on a new device"). It has
         * no roster yet: at its first sync it sends `device-add`, and the
         * plan and roster then come in a snapshot to the member's inbox.
         */
        fun fromKeyring(account: AccountState, team: KeyringTeam): GroupState {
            val identity = account.keyring.identity
            return GroupState(
                group = team.group,
                myId = team.memberId,
                deviceId = account.deviceId,
                role = team.role,
                signingPrivate = identity.signingPrivate,
                signingPublic = identity.signingPub,
                agreementPrivate = identity.agreementPrivate,
                agreementPublic = identity.agreementPub,
                deviceSigningPrivate = account.deviceSigningPrivate,
                deviceSigningPublic = account.deviceSigningPub,
                accountId = account.accountId,
                deviceSecret = account.deviceSecret,
                inboxSecret = account.keyring.inboxSecret,
                groupSecret = team.secret,
                epoch = team.epoch,
                deviceAnnounced = false,
                inKeyring = true
            )
        }

        /**
         * Creates the member's personal inbox if there is none, lets holders
         * of the send key for [epoch] send to it, and registers a reader for
         * this device ("The request", step 5).
         *
         * @param key the device key: an account's device, or a viewer's.
         * @return the reader id.
         */
        internal fun openInbox(api: CloudApi, key: ByteArray, inbox: InboxSecret, epoch: Int): ByteArray {
            api.createMailbox(key, inbox.inboxId, "inbox")
            api.grantKey(key, inbox.inboxId, GroupCrypto.sha256(inbox.sendKey(epoch)), "sender")
            val reader = GroupCrypto.randomBytes(ID_BYTES)
            api.addReader(key, inbox.inboxId, reader)
            return reader
        }
    }
}

/**
 * The group mailbox answered 401, 403 or 404: the group moved to a new
 * secret, or this member is no longer in it, or the team's data was deleted.
 */
class GroupMailboxGoneException(val status: Int) : IOException("The group mailbox answered $status")

/** This device was signed out of its account: the server no longer knows its key (R12.4e). */
class DeviceSignedOutException : IOException("This device was signed out")

/** This member may not make that invite. */
class InviteNotAllowedException(val reason: Reason) : Exception(reason.name) {
    enum class Reason {
        /** Only partners invite; the coordinator invites vendors only (R11.1c). */
        NotAllowed,
        /** That role is full, counting open invites (R11.1b). */
        RoleFull,
        /** Vendor accounts come in a later step of this feature. */
        NotYetSupported
    }
}
