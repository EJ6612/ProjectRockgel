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
 * @param log the group envelopes of the last 30 days and the outbox ("The log").
 */
class GroupClient(
    initial: GroupState,
    private val save: (GroupState) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
    val log: EnvelopeLog = EnvelopeLog()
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
     * key) its access, sends the sealed welcome, tells the group, and
     * updates the team cloud, from which the joiner loads the plan.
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
            // The plan from the team cloud, after joining, signing in or a new epoch (R11.7c).
            if (state.cloudToLoad) applied += loadCloud(plan)
            if (state.rekeyFollowUp) followUpRekey()
            // Approvals a dropped connection interrupted.
            state.myInvites.filter { it.member != null }.forEach { finishApproval(it, plan) }
            dropExpiredInvites()
            if (state.role.canEdit) {
                // 1. The outbox: this phone's changes, and any it made for Wi-Fi sync.
                sent = queueOwnChanges(plan)
                if (sendWaiting(mineOnly = true) > 0) markCloudPending()
                shareOwnName(plan)
            }
            // 2–4. Until the roster arrives (from the team cloud), nothing on the group mailbox can be checked.
            if (state.roster.isNotEmpty()) applied += fetchGroup(plan)
            // A cloud signed by a member this device has only just heard of, or a restore.
            if (state.cloudToLoad && state.roster.isNotEmpty()) applied += loadCloud(plan)
            // 5. What this phone received over Wi-Fi and the mailbox doesn't have yet (R13.4c).
            if (state.role.canEdit && sendWaiting(mineOnly = false) > 0) markCloudPending()
            // A new phone takes the member's own name from the roster.
            state.member(state.myId)?.name?.let { plan.fillMyName(it) }
            // 7.
            if (state.role == Role.Partner && state.roster.isNotEmpty()) {
                checkServerMembers(plan)
                removeLeavers(plan)
                if (now() - state.earlierCheckedAt >= DAY_MS) checkEarlierSecrets()
            }
            // 8. The team cloud, if this phone sent changes, or there is none yet.
            if (state.role.canEdit && state.roster.isNotEmpty() && (state.cloudPending || state.cloudVersion == 0L)) {
                updateCloud(plan)
            }
            log.prune(state.epoch, now() - EnvelopeLog.KEEP_MS)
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
     * the inbox. The plan and roster then come from the team cloud.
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

    /**
     * Puts this phone's changes not yet sent into the outbox ([log]), as
     * envelopes: sent to the group mailbox at the next online sync, and
     * over Wi-Fi meanwhile.
     *
     * @return how many changes.
     */
    private suspend fun queueOwnChanges(plan: PlanData): Int {
        val local = plan.localChanges(state.sentUpToSeq)
        val date = local.weddingDate?.takeIf { it.stamp.wallMillis > state.weddingDateSent }
        val parts = chunk(local.changes)
        if (parts.isEmpty() && date != null) {
            queueToGroup(ChangesPayload(emptyList(), date))
        }
        parts.forEachIndexed { index, part ->
            queueToGroup(ChangesPayload(part, if (index == 0) date else null))
        }
        update(
            state.copy(
                sentUpToSeq = maxOf(state.sentUpToSeq, local.upToSeq),
                weddingDateSent = maxOf(state.weddingDateSent, date?.stamp?.wallMillis ?: 0)
            )
        )
        return local.changes.size
    }

    // The user changed their own name: tell the group (R11.5a). Only a
    // change counts: the name typed when joining may differ from this
    // phone's own.
    private suspend fun shareOwnName(plan: PlanData) {
        val me = state.me ?: return
        val name = plan.myName().trim().take(MAX_NAME_CHARS)
        if (name.isEmpty() || name == state.profileName) return
        if (state.profileName == null || name == me.name) {
            update(state.copy(profileName = name))
            return
        }
        val updated = me.copy(name = name)
        sendToGroup(RosterPayload.of(RosterPayload.UPDATE, updated))
        update(state.copy(roster = state.roster.map { if (it.id == me.id) updated else it }, profileName = name))
    }

    private suspend fun fetchGroup(plan: PlanData): Int {
        val secret = groupSecret
        val epoch = state.epoch
        val reader = state.groupReader?.let { GroupCrypto.unb64(it, ID_BYTES) }
        var applied = 0
        var gapChecked = false
        while (true) {
            val page = groupCall { api.fetch(key, secret.mailboxId, state.groupAfter) }
            val first = page.messages.firstOrNull()
            if (!gapChecked && first != null && state.groupAfter > 0 && first.seq > state.groupAfter + 1) {
                // Messages this device never fetched have expired (R11.9b):
                // the team cloud has what they changed.
                gapChecked = true
                update(state.copy(cloudToLoad = true))
                applied += loadCloud(plan)
            }
            for (message in page.messages) {
                // One that came over Wi-Fi first was applied then ("The log").
                val logged = log.entry(EnvelopeLog.idOf(message.body))
                if (logged?.received != true) applied += handle(plan, message.body, viaInbox = false)
                log.add(message.body, epoch, now(), onMailbox = true)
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
    private suspend fun handle(plan: PlanData, body: ByteArray, viaInbox: Boolean, viaWifi: Boolean = false): Int {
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
        // Only the server has checked that a new device is signed in to its account.
        if (viaWifi && payload is RosterPayload && payload.action == RosterPayload.DEVICE_ADD) return NOT_OVER_WIFI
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
                noteSeen(own)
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
            // Kept for passing on over Wi-Fi to a member who missed their rekey (R13.5c).
            is RekeyBundlePayload -> {
                if (!viaInbox && sender.role == Role.Partner && payload.epoch == state.epoch) {
                    update(state.copy(rekeyBundle = payload))
                }
                0
            }
            // A partner restored a backup: the plan is replaced from the team cloud, loaded online (R11.7f).
            is RestorePayload -> {
                if (!viaInbox && sender.role == Role.Partner) {
                    update(state.copy(cloudToLoad = true, restoredDay = payload.day))
                }
                0
            }
        }
    }

    // The largest stamp applied from the group, for the Wi-Fi hello.
    private fun noteSeen(changes: List<ItemChange>) {
        val newest = changes.maxOfOrNull { it.stamp } ?: return
        val seen = state.lastSeen
        if (seen == null || newest > seen) update(state.copy(lastSeen = newest))
    }

    private suspend fun applySnapshotPlan(payload: SnapshotPayload, plan: PlanData): Int {
        payload.weddingDate?.let {
            update(state.copy(weddingDateSent = maxOf(state.weddingDateSent, it.stamp.wallMillis)))
        }
        val changes = payload.allChanges
        noteSeen(changes)
        return plan.apply(changes, payload.weddingDate).also { updatePartnerName(plan) }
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

    // ---- Wi-Fi sync (R13) ----

    /**
     * The tags for a Wi-Fi sync now: the one this phone announces, with its
     * key, and those it looks for, each with the key to connect with: the
     * current epoch's, and for 30 days after a new one, the previous
     * epoch's, to pass the new secret on to members who missed it.
     */
    class WifiKeys(val announce: String, val key: ByteArray, val lookFor: Map<String, ByteArray>)

    /** Null if this phone can't sync over Wi-Fi: no team, or no group secret. */
    fun wifiKeys(): WifiKeys? {
        val s = state
        if (s.removed || s.roster.isEmpty() || s.role == Role.Vendor) return null
        val t = now()
        val current = s.secret?.wifiKey ?: return null
        val lookFor = linkedMapOf<String, ByteArray>()
        WifiTags.around(current, t).forEach { lookFor[it] = current }
        s.previous(t)?.wifiKey?.let { previous -> WifiTags.around(previous, t).forEach { lookFor[it] = previous } }
        return WifiKeys(WifiTags.tag(current, WifiTags.hour(t)), current, lookFor)
    }

    /**
     * Before a Wi-Fi sync: this phone's changes go into the outbox as
     * envelopes, so they travel over Wi-Fi now and to the mailbox later.
     */
    suspend fun prepareWifi(plan: PlanData) = mutex.withLock {
        if (!state.removed && state.role.canEdit && state.roster.isNotEmpty()) queueOwnChanges(plan)
    }

    /** This phone's `hello` for the connection with [transcript]. */
    internal fun wifiHello(transcript: ByteArray): WifiHello {
        val s = state
        val name = s.me?.name.orEmpty()
        val sig = GroupCrypto.sign(s.deviceSigningKey, WIFI_HELLO_LABEL + transcript)
        return WifiHello(WifiExchange.PROTOCOL, s.myId, s.deviceId, s.epoch, name, s.role, s.lastSeen, GroupCrypto.b64(sig))
    }

    /**
     * Checks another phone's `hello`: its member is in this phone's current
     * roster with that role, the device is that member's, and the signature
     * of this connection's transcript verifies (R13.6b). A vendor's is refused:
     * vendors come in a later update.
     *
     * @return the member, or null.
     */
    internal fun checkWifiHello(hello: WifiHello, transcript: ByteArray): Member? {
        val s = state
        if (hello.memberId == s.myId && hello.device == s.deviceId) return null
        val member = s.member(hello.memberId) ?: return null
        if (member.role != hello.role || member.role == Role.Vendor) return null
        val key = member.deviceSigningKey(hello.device) ?: return null
        val sig = runCatching { GroupCrypto.unb64(hello.sig) }.getOrNull() ?: return null
        return member.takeIf { GroupCrypto.verify(key, WIFI_HELLO_LABEL + transcript, sig) }
    }

    /** [memberId]'s sealed rekey from the bundle, for 30 days after this phone moved to a new epoch. */
    internal fun sealedRekeyFor(memberId: String): String? {
        val s = state
        if (s.previousUntil <= now()) return null
        return s.rekeyBundle?.takeIf { it.epoch == s.epoch }?.rekeys?.firstOrNull { it.member == memberId }?.sealed
    }

    /** True if a member whose newest applied change is [lastSeen] needs the whole plan: away more than 30 days. */
    internal fun needsWifiSnapshot(lastSeen: Stamp?): Boolean =
        state.role.canEdit && (lastSeen == null || lastSeen.wallMillis < now() - EnvelopeLog.KEEP_MS)

    /** The whole plan as an envelope signed by this phone, sent over Wi-Fi only; null if this phone can't send one. */
    internal fun wifiSnapshot(): ByteArray? = wifiSnapshotCache?.takeIf { it.epoch == state.epoch }?.let(::groupEnvelope)

    // Taken once, before connecting, under the lock that every use of the plan takes.
    @Volatile private var wifiSnapshotCache: SnapshotPayload? = null

    /** Takes the snapshot a Wi-Fi sync may send, before it connects. */
    suspend fun prepareWifiSnapshot(plan: PlanData) = mutex.withLock {
        wifiSnapshotCache = if (state.role.canEdit && state.roster.isNotEmpty()) snapshotPayload(plan) else null
    }

    /** What one Wi-Fi connection changed here. */
    data class WifiResult(val applied: Int, val movedEpoch: Boolean)

    /**
     * Applies what a Wi-Fi connection brought: each envelope once, checked
     * exactly as one from the group mailbox, and added to the log, so a
     * partner's or the coordinator's phone sends it on at its next online
     * sync (R13.4c); the other phone's name (R13.5a); or a rekey this phone
     * missed (R13.5c).
     */
    suspend fun finishWifi(outcome: WifiExchange.Outcome, plan: PlanData): WifiResult = mutex.withLock {
        when (outcome) {
            is WifiExchange.Outcome.Synced -> {
                var applied = 0
                val epoch = state.epoch
                for (body in outcome.received) {
                    if (state.epoch != epoch || state.removed) break
                    if (log.entry(EnvelopeLog.idOf(body)) != null) continue
                    // A snapshot is for this connection only: applied, never logged or sent on.
                    if (isSnapshot(body)) {
                        applied += handle(plan, body, viaInbox = false, viaWifi = true).coerceAtLeast(0)
                        continue
                    }
                    val result = handle(plan, body, viaInbox = false, viaWifi = true)
                    // One not accepted over Wi-Fi is applied when it comes from the
                    // mailbox. It is already there (the other phone fetched it), so
                    // it isn't sent on: the server, not this phone, vouches for it.
                    val refused = result == NOT_OVER_WIFI
                    log.add(body, epoch, now(), received = !refused, onMailbox = refused)
                    applied += result.coerceAtLeast(0)
                }
                updateWifiName(outcome.member, outcome.name, plan)
                WifiResult(applied, movedEpoch = false)
            }
            is WifiExchange.Outcome.GotRekey -> {
                val before = state.epoch
                val body = runCatching { GroupCrypto.unb64(outcome.sealed) }.getOrNull() ?: return@withLock WifiResult(0, false)
                if (state.inbox != null) handle(plan, body, viaInbox = true)
                WifiResult(0, movedEpoch = state.epoch > before)
            }
            else -> WifiResult(0, false)
        }
    }

    private fun isSnapshot(body: ByteArray): Boolean = try {
        val secret = groupSecret
        decodePayload(Envelopes.openMailbox(body, secret.mailboxId, secret.encryptKey).inner) is SnapshotPayload
    } catch (e: GroupProtocolException) {
        false
    }

    // Each hello updates the sender's name, as in R11.5 (R13.5a).
    private suspend fun updateWifiName(member: Member, name: String, plan: PlanData) {
        val trimmed = name.trim().take(MAX_NAME_CHARS)
        val current = state.member(member.id) ?: return
        if (trimmed.isEmpty() || trimmed == current.name) return
        update(state.copy(roster = state.roster.map { if (it.id == member.id) it.copy(name = trimmed) else it }))
        updatePartnerName(plan)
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
        // Up to date first, so the team cloud for the new mailbox is complete.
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
     * device that found no team cloud to load: whoever might yet have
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
            val old = state
            update(
                old.copy(
                    groupSecret = r.secret,
                    epoch = r.epoch,
                    roster = r.roster,
                    groupReader = r.readers[old.myId]?.get(old.deviceId),
                    groupAfter = 0,
                    invites = emptyList(),
                    left = old.left - r.removed.toSet(),
                    removal = r,
                    cloudVersion = 0,
                    cloudPending = true,
                    cloudToLoad = false,
                    earlierSecrets = old.earlierSecrets + EarlierSecret(old.epoch, r.oldSecret, old.roster),
                    previousSecret = r.oldSecret,
                    previousUntil = now() + EnvelopeLog.KEEP_MS,
                    rekeyBundle = null
                )
            )
            log.prune(state.epoch, now() - EnvelopeLog.KEEP_MS)
        }

        // 5. The team cloud for the new epoch on the new mailbox, and the
        // old mailbox's backups moved there (R11.7d); the removed member
        // can read neither.
        if (!r.cloudUploaded) {
            if (!updateCloud(plan)) throw IOException("The team cloud couldn't be uploaded")
            save(r.copy(cloudUploaded = true))
        }
        if (!r.cloudMoved) {
            try {
                api.moveCloud(key, newSecret.mailboxId, oldSecret.mailboxId)
            } catch (e: ServerException) {
                // The old mailbox is already gone (step 6 ran before): nothing to move.
                if (e.status != 404) throw e
            }
            save(r.copy(cloudMoved = true))
        }
        // The rekeys on the new mailbox, for passing on over Wi-Fi; this phone's open invites again.
        if (!r.announced) {
            val bundle = RekeyBundlePayload(
                r.epoch,
                r.rekeys.filterValues { it.isNotEmpty() }.map { (id, body) -> SealedRekey(id, body) }
            )
            sendToGroup(bundle)
            update(state.copy(rekeyBundle = bundle))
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
        val old = state
        update(
            old.copy(
                groupSecret = rekey.secret,
                epoch = rekey.epoch,
                roster = rekey.roster,
                role = me.role,
                groupReader = GroupCrypto.b64(reader),
                groupAfter = 0,
                invites = emptyList(),
                left = old.left.filter { id -> rekey.roster.any { it.id == id } },
                // The new mailbox's team cloud is loaded at the next online sync (R11.7c).
                cloudVersion = 0,
                cloudPending = false,
                cloudToLoad = true,
                // A partner keeps the old secret while a backup from its epoch exists (R11.7g).
                earlierSecrets = if (me.role == Role.Partner && old.groupSecret != null) {
                    old.earlierSecrets + EarlierSecret(old.epoch, old.groupSecret, old.roster)
                } else {
                    emptyList()
                },
                earlierCheckedAt = 0,
                previousSecret = old.groupSecret,
                previousUntil = now() + EnvelopeLog.KEEP_MS,
                rekeyBundle = null,
                rekeyFollowUp = true
            )
        )
        log.prune(state.epoch, now() - EnvelopeLog.KEEP_MS)
        // Changes sent to the old mailbox may not have reached the remover:
        // send this device's from the last 30 days again (duplicates are harmless).
        if (state.role.canEdit) {
            val since = now() - RESEND_MS
            val recent = plan.localChanges(0).changes.filter { it.stamp.wallMillis >= since }
            chunk(recent).forEach { queueToGroup(ChangesPayload(it)) }
        }
        updatePartnerName(plan)
    }

    // The rest of moving to a new epoch, online.
    private fun followUpRekey() {
        announceMyInvites()
        replaceInboxSendKey()
        update(state.copy(rekeyFollowUp = false))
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
    // group, update the team cloud so its roster has the joiner, close the invite.
    private suspend fun finishApproval(mine: MyInvite, plan: PlanData) {
        val member = mine.member ?: return
        sendToGroup(RosterPayload.of(RosterPayload.ADD, member))
        markCloudPending()
        updateCloud(plan)
        closeInvite(mine)
    }

    /** The whole plan and roster: the team cloud's content. */
    internal suspend fun snapshotPayload(plan: PlanData): SnapshotPayload {
        val snapshot = plan.snapshot()
        return SnapshotPayload.of(state.group, state.epoch, state.roster, snapshot.changes, snapshot.weddingDate)
    }

    /** [payload] as an envelope on the group mailbox of the current epoch. */
    internal fun groupEnvelope(payload: Payload): ByteArray {
        val secret = groupSecret
        return Envelopes.forMailbox(encodePayload(payload), state.signer, state.epoch, secret.mailboxId, secret.encryptKey)
    }

    private fun sendToGroup(payload: Payload) {
        val secret = groupSecret
        val body = groupEnvelope(payload)
        groupCall { api.send(key, secret.mailboxId, body) }
        log.add(body, state.epoch, now(), mine = true, onMailbox = true)
    }

    /** Puts [payload] in the outbox, for the group mailbox at the next online sync and for Wi-Fi meanwhile. */
    private fun queueToGroup(payload: Payload) {
        log.add(groupEnvelope(payload), state.epoch, now(), mine = true)
    }

    /**
     * Sends the envelopes waiting in the outbox, exactly as they are: with
     * [mineOnly], this phone's own; otherwise also those it received over Wi-Fi.
     *
     * @return how many were sent.
     */
    private fun sendWaiting(mineOnly: Boolean): Int {
        val secret = groupSecret
        var sent = 0
        for (entry in log.waiting(state.epoch, mineOnly)) {
            val body = log.body(entry.id) ?: continue
            groupCall { api.send(key, secret.mailboxId, body) }
            log.markOnMailbox(entry.id)
            sent++
        }
        return sent
    }

    private fun markCloudPending() {
        if (!state.cloudPending) update(state.copy(cloudPending = true))
    }

    // ---- The team cloud (R11.7) ----

    /**
     * Loads the team cloud and merges it into the plan by stamp, then clears
     * [GroupState.cloudToLoad] (R11.7c). A copy that can't be checked yet
     * (signed by a member this device hasn't heard of) is tried again after
     * the group mailbox. With no copy yet, a partner's or the coordinator's
     * device uploads one; other devices keep looking.
     *
     * @return how many items changed.
     */
    private suspend fun loadCloud(plan: PlanData): Int {
        val copy = groupCall { api.getCloud(key, groupSecret.mailboxId) }
        if (copy == null) {
            if (state.role.canEdit && state.roster.isNotEmpty()) update(state.copy(cloudToLoad = false))
            return 0
        }
        val applied = mergeCloud(copy, plan) ?: return 0
        update(state.copy(cloudToLoad = false, cloudVersion = copy.version))
        return applied
    }

    /**
     * Merges a copy of the team cloud into the plan, after checking it
     * ("Format"). A device with only the keyring (no roster yet) trusts the
     * copy's own roster if it lists this member with this device's identity
     * keys and a partner's or coordinator's device it certifies signed it.
     *
     * @return how many items changed, or null if the copy wasn't used.
     */
    private suspend fun mergeCloud(copy: CloudApi.CloudCopy, plan: PlanData): Int? {
        val s = state
        if (copy.epoch != s.epoch) return null
        val opened = try {
            TeamCloud.open(copy.body, groupSecret)
        } catch (e: GroupProtocolException) {
            return null
        }
        val snapshot = opened.snapshot
        if (snapshot.group.method != s.group.method) return null
        if (s.roster.isEmpty()) {
            val me = snapshot.roster.firstOrNull { it.id == s.myId } ?: return null
            if (me.signingPub != s.signingPublic || me.agreementPub != s.agreementPublic) return null
            if (!opened.signedByEditorIn(snapshot.roster)) return null
            update(state.copy(roster = snapshot.roster, role = me.role))
            plan.fillMyName(me.name)
        } else {
            if (!opened.signedByEditorIn(s.roster)) return null
            // Members added that this device hasn't heard of yet.
            val known = s.roster.map { it.id }.toSet()
            val added = snapshot.roster.filter { it.id !in known && it.id !in s.left }
            if (added.isNotEmpty()) update(state.copy(roster = state.roster + added))
        }
        return applySnapshotPlan(snapshot, plan)
    }

    /**
     * Uploads the team cloud from this device's plan, which holds every
     * change it has fetched ("Keeping it up to date"). On `409` it merges the
     * newer copy and tries again. If it can't (offline), the pending flag
     * stays for the next sync.
     *
     * @return true if the team cloud now has this device's plan.
     */
    private suspend fun updateCloud(plan: PlanData): Boolean {
        if (!state.role.canEdit || state.roster.isEmpty()) return false
        markCloudPending()
        repeat(CLOUD_ATTEMPTS) {
            val secret = groupSecret
            val body = TeamCloud.seal(snapshotPayload(plan), state.signer, state.epoch, secret)
            try {
                val version = groupCall { api.putCloud(key, secret.mailboxId, body, state.cloudVersion, state.epoch) }
                update(state.copy(cloudVersion = version, cloudPending = false))
                return true
            } catch (e: ServerException) {
                // Too large (413) stays pending; a changed copy (409) is merged below.
                if (!e.isConflict) return if (e.status == 413) false else throw e
            } catch (e: GroupMailboxGoneException) {
                throw e
            } catch (e: IOException) {
                return false // no connection: tried again at the next sync
            }
            val copy = try {
                groupCall { api.getCloud(key, secret.mailboxId) }
            } catch (e: GroupMailboxGoneException) {
                throw e
            } catch (e: ServerException) {
                throw e
            } catch (e: IOException) {
                return false
            }
            // A copy this device can't check is replaced by its own.
            copy?.let { mergeCloud(it, plan) }
            update(state.copy(cloudVersion = copy?.version ?: 0))
        }
        return false
    }

    /** The team cloud's daily backups, newest first (R11.7f). */
    suspend fun cloudBackups(): List<CloudApi.CloudBackup> = mutex.withLock {
        groupCall { api.listCloudBackups(key, groupSecret.mailboxId) }
    }

    /** True if this device has the group secret that opens [backup]: its epoch's, now or kept (R11.7g). */
    fun canOpen(backup: CloudApi.CloudBackup): Boolean =
        backup.epoch == state.epoch || state.earlierSecrets.any { it.epoch == backup.epoch }

    /**
     * Restores a team cloud backup for the whole team ("Restoring a
     * backup", R11.7f). Only a partner can; the app first says that it
     * replaces the plan for everyone, and asks to confirm.
     *
     * @throws CloudRestoreException if the backup can't be opened or checked; nothing changed.
     * @throws InviteNotAllowedException if this member isn't a partner.
     */
    suspend fun restoreBackup(backup: CloudApi.CloudBackup, plan: PlanData) = mutex.withLock {
        if (state.role != Role.Partner) throw InviteNotAllowedException(InviteNotAllowedException.Reason.NotAllowed)
        // Up to date first, so every item now in the plan gets its tombstone.
        syncLocked(plan)
        if (state.removed) return@withLock
        val (secret, roster) = if (backup.epoch == state.epoch) {
            groupSecret to state.roster
        } else {
            val earlier = state.earlierSecrets.firstOrNull { it.epoch == backup.epoch }
                ?: throw CloudRestoreException(CloudRestoreException.Reason.NoKey)
            GroupSecret(GroupCrypto.unb64(earlier.secret, SECRET_BYTES)) to earlier.roster
        }
        // 1. Download, open with that epoch's secret, and check the signer against that epoch's roster.
        val copy = groupCall { api.downloadCloudBackup(key, groupSecret.mailboxId, backup.id) }
        val opened = try {
            TeamCloud.open(copy.body, secret)
        } catch (e: GroupProtocolException) {
            throw CloudRestoreException(CloudRestoreException.Reason.Unreadable)
        }
        if (opened.epoch != backup.epoch || !opened.signedByEditorIn(roster)) {
            throw CloudRestoreException(CloudRestoreException.Reason.Unreadable)
        }

        // 2. The restored plan, with fresh stamps that win on every device:
        // every item in the backup, and a tombstone for each current item it lacks.
        val current = plan.snapshot()
        val deviceId = plan.deviceId()
        val newest = (current.changes + opened.snapshot.allChanges).maxOfOrNull { it.stamp.wallMillis } ?: 0
        val newestDate = maxOf(current.weddingDate?.stamp?.wallMillis ?: 0, opened.snapshot.weddingDate?.stamp?.wallMillis ?: 0)
        val stamp = Stamp(maxOf(now(), newest + 1, newestDate + 1), 0, deviceId)
        val fromBackup = opened.snapshot.allChanges.associateBy { it.table to it.key }
        val restored = fromBackup.values.map { it.copy(stamp = stamp) } +
                current.changes
                    .filter { !it.deleted && (it.table to it.key) !in fromBackup }
                    .map { ItemChange(ItemChange.OP_DELETE, it.table, it.key, stamp) }
        val date = (opened.snapshot.weddingDate ?: current.weddingDate)?.copy(stamp = stamp)
        // Tombstones the backup doesn't have are kept, so deleted items stay deleted.
        val keptTombstones = current.changes.filter { it.deleted && (it.table to it.key) !in fromBackup }
        val snapshot = SnapshotPayload.of(state.group, state.epoch, state.roster, restored + keptTombstones, date)

        // 3. Encrypted for the current epoch, it replaces the team cloud.
        val body = TeamCloud.seal(snapshot, state.signer, state.epoch, groupSecret)
        var version: Long? = null
        repeat(CLOUD_ATTEMPTS) {
            if (version != null) return@repeat
            try {
                version = groupCall {
                    api.restoreCloud(key, groupSecret.mailboxId, body, state.cloudVersion, state.epoch, backup.id)
                }
            } catch (e: ServerException) {
                if (!e.isConflict) throw e
                // Changed meanwhile: the restore replaces it all the same.
                update(state.copy(cloudVersion = groupCall { api.getCloud(key, groupSecret.mailboxId) }?.version ?: 0))
            }
        }
        val restoredVersion = version ?: throw ServerException(409)
        update(state.copy(cloudVersion = restoredVersion, cloudPending = false))
        plan.apply(restored, date)
        noteSeen(restored)

        // 4. Everyone else loads it.
        sendToGroup(RestorePayload(backup.day, restoredVersion))
    }

    /** The day of the backup a partner restored, once, for the app to say so. */
    suspend fun takeRestoredDay(): String? = mutex.withLock {
        state.restoredDay?.also { update(state.copy(restoredDay = null)) }
    }

    /**
     * Drops earlier group secrets that no team cloud backup needs any more
     * (R11.7g): after each new epoch, and once a day. Only once the server
     * keeps its full set of backups, none from an epoch, is that epoch's
     * surely gone; until then, its secret stays.
     */
    private fun checkEarlierSecrets() {
        val t = now()
        if (state.earlierSecrets.isEmpty()) {
            update(state.copy(earlierCheckedAt = t))
            return
        }
        val backups = groupCall { api.listCloudBackups(key, groupSecret.mailboxId) }
        val epochs = backups.map { it.epoch }.toSet()
        val keep = if (backups.size >= CLOUD_BACKUPS_KEPT) {
            state.earlierSecrets.filter { it.epoch in epochs }
        } else {
            state.earlierSecrets
        }
        update(state.copy(earlierSecrets = keep, earlierCheckedAt = t))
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
        private const val DAY_MS = 24 * 3_600_000L
        /** Tries to update the team cloud when it keeps changing meanwhile. */
        private const val CLOUD_ATTEMPTS = 3
        /** The server keeps a team cloud's 3 newest daily backups (cloudBackupsKept). */
        private const val CLOUD_BACKUPS_KEPT = 3
        private val WIFI_HELLO_LABEL = "rockgel/wifi/hello/v1".toByteArray(Charsets.US_ASCII)
        /** [handle]'s answer for a message that is only accepted from the group mailbox. */
        private const val NOT_OVER_WIFI = -1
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
         *   reaches joiners in the team cloud, so it isn't sent again.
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
                sentUpToSeq = sentUpToSeq,
                // The first team cloud (base 0) goes up at the first sync, with the plan.
                cloudPending = true
            )
        }

        /**
         * The team [team] from the keyring, on a device that just signed in
         * to an account already in it ("Signing in on a new device"). It has
         * no roster yet: at its first sync it sends `device-add`, and the
         * plan and roster then come from the team cloud (R12.4b).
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
                inKeyring = true,
                cloudToLoad = true,
                earlierSecrets = if (team.role == Role.Partner) team.earlierSecrets else emptyList()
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

/** A team cloud backup couldn't be restored; nothing changed (R10.3, R10.4). */
class CloudRestoreException(val reason: Reason) : Exception(reason.name) {
    enum class Reason {
        /** The group secret of the backup's epoch is no longer kept. */
        NoKey,
        /** It doesn't decrypt, or isn't signed by a partner's or the coordinator's device. */
        Unreadable
    }
}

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
