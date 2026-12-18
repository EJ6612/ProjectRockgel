// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync.group

/**
 * Joining a server-first group from an invite link, on the joining device
 * (docs/sync-protocol.md, "Joining"; SRS R11.2). Network calls block, so
 * call these from a background thread.
 *
 * 1. [start]: makes sure the member's inbox exists and sends the encrypted
 *    join request. Both phones then show the same code (R11.2d).
 * 2. [poll], until the inviter approves or declines.
 * 3. Once the app has saved the new group, [confirm], which deletes the invite.
 *
 * Each step can be repeated with the same bytes if a connection drops.
 */
object GroupJoin {

    /** Where a join is up to. */
    sealed interface Progress {
        /** The inviter hasn't answered yet. */
        data object Waiting : Progress
        /** Approved: save [state], then call [confirm]. */
        class Approved(val state: GroupState) : Progress
        /** Declined, cancelled, expired, or used by someone else. */
        data object Gone : Progress
    }

    /**
     * Asks to join with [link] (a server-first group's invite) as [name].
     *
     * @param account the account to join with; required for a partner,
     *   coordinator or vendor invite (R12.1a). Null for a viewer, who joins
     *   with this device alone.
     * @param deviceId this device's id (16 bytes, base64url); a viewer's
     *   member id too.
     * @throws ServerException with status 410 if the invite is gone.
     */
    fun start(link: InviteLink, name: String, deviceId: String, account: AccountState?, now: Long = System.currentTimeMillis()): PendingJoin {
        val server = link.server ?: throw IllegalArgumentException("Not a server invite")
        require(account == null || account.server == server) { "The account is on another server" }
        require(account != null || !link.needsAccount) { "This invite needs an account" }
        val api = CloudApi(server)
        val secret = link.secret

        // An account member: identity and inbox from the keyring, a new member id
        // for this team. A viewer: everything new, on this device only.
        val memberId: String
        val identity: Identity
        val deviceSecret: DeviceSecret
        val inboxSecret: InboxSecret
        val deviceSigningPrivate: String
        val deviceSigningPublic: String
        val device: MemberDevice
        if (account != null) {
            memberId = GroupCrypto.b64(GroupCrypto.randomBytes(ID_BYTES))
            identity = account.keyring.identity
            deviceSecret = account.device
            inboxSecret = account.keyring.inbox
            deviceSigningPrivate = account.deviceSigningPrivate
            deviceSigningPublic = account.deviceSigningPub
            device = MemberDevice.certified(memberId, account.deviceId, account.deviceSigningPub, account.identitySigningKey, now)
        } else {
            memberId = deviceId
            val signing = GroupCrypto.newKeyPair()
            val agreement = GroupCrypto.newKeyPair()
            identity = Identity(
                signingPrivate = GroupCrypto.b64(signing.private.encoded),
                agreementPrivate = GroupCrypto.b64(agreement.private.encoded),
                signingPub = GroupCrypto.b64(signing.public.encoded),
                agreementPub = GroupCrypto.b64(agreement.public.encoded)
            )
            deviceSecret = DeviceSecret.generate()
            inboxSecret = deviceSecret.viewerInboxSecret
            deviceSigningPrivate = identity.signingPrivate
            deviceSigningPublic = identity.signingPub
            device = MemberDevice(memberId, identity.signingPub)
        }

        val inboxReader = GroupClient.openInbox(api, deviceSecret.deviceKey, inboxSecret, epoch = 1)
        val request = JoinRequest(
            name = name.trim().take(GroupClient.MAX_NAME_CHARS),
            memberId = memberId,
            identitySigningPub = identity.signingPub,
            identityAgreementPub = identity.agreementPub,
            accountId = account?.accountId,
            deviceKeyHash = if (account == null) GroupCrypto.b64(deviceSecret.deviceKeyHash) else null,
            device = if (account != null) device else null,
            inboxId = GroupCrypto.b64(inboxSecret.inboxId),
            inboxSendKey = GroupCrypto.b64(inboxSecret.sendKey(1))
        )
        val bytes = GroupCrypto.encrypt(secret.key, request.toJsonBytes(JoinRequest.serializer()))
        val pending = PendingJoin(
            server = server,
            secret = GroupCrypto.b64(secret.bytes),
            role = link.role,
            name = request.name,
            myId = memberId,
            deviceId = if (account != null) account.deviceId else memberId,
            signingPrivate = identity.signingPrivate,
            signingPublic = identity.signingPub,
            agreementPrivate = identity.agreementPrivate,
            agreementPublic = identity.agreementPub,
            deviceSigningPrivate = deviceSigningPrivate,
            deviceSigningPublic = deviceSigningPublic,
            accountId = account?.accountId,
            deviceSecret = GroupCrypto.b64(deviceSecret.bytes),
            inboxSecret = GroupCrypto.b64(inboxSecret.bytes),
            inboxReader = GroupCrypto.b64(inboxReader),
            request = GroupCrypto.b64(bytes),
            code = secret.code(bytes)
        )
        try {
            api.requestInvite(secret.token, bytes)
        } catch (e: ServerException) {
            abandon(pending)
            throw e
        }
        return pending
    }

    /** Sends the same join request again, e.g. after a dropped connection. */
    fun resend(pending: PendingJoin) {
        CloudApi(pending.server).requestInvite(pending.inviteSecret.token, GroupCrypto.unb64(pending.request))
    }

    /** Checks for the inviter's answer. */
    fun poll(pending: PendingJoin): Progress {
        val api = CloudApi(pending.server)
        val answer = try {
            api.inviteResponse(pending.inviteSecret.token)
        } catch (e: ServerException) {
            if (e.isGone) return Progress.Gone
            throw e
        }
        return when (answer) {
            is CloudApi.InviteAnswer.Waiting -> Progress.Waiting
            is CloudApi.InviteAnswer.Approved -> Progress.Approved(openWelcome(pending, answer.welcome))
        }
    }

    /** The welcome is saved: deletes the invite (R11.9c). A repeat that finds it gone is fine. */
    fun confirm(pending: PendingJoin) {
        try {
            CloudApi(pending.server).confirmResponse(pending.inviteSecret.token)
        } catch (e: ServerException) {
            if (!e.isGone) throw e
        }
    }

    /**
     * Joining didn't happen: a viewer's inbox is deleted from the server,
     * and with it the viewer's device key. An account keeps its inbox.
     */
    fun abandon(pending: PendingJoin) {
        if (pending.accountId != null) return
        val device = DeviceSecret(GroupCrypto.unb64(pending.deviceSecret, SECRET_BYTES))
        val inbox = InboxSecret(GroupCrypto.unb64(pending.inboxSecret, SECRET_BYTES))
        runCatching { CloudApi(pending.server).deleteMailbox(device.deviceKey, inbox.inboxId) }
    }

    private fun openWelcome(pending: PendingJoin, sealed: ByteArray): GroupState {
        val agreementKey = GroupCrypto.privateKey(GroupCrypto.unb64(pending.agreementPrivate))
        val welcome = GroupCrypto.open(agreementKey, GroupCrypto.unb64(pending.agreementPublic), sealed)
            .fromJsonBytes(Welcome.serializer())
        if (welcome.group.method != SyncMethod.ServerFirst) throw GroupProtocolException("Not a server-first group")
        if (welcome.roster.none { it.id == pending.myId }) throw GroupProtocolException("Not in the roster")
        if (welcome.role != Role.Vendor && welcome.secret == null) throw GroupProtocolException("No group secret")
        // Partners, the coordinator and vendors have accounts (R12.1a).
        if (welcome.role != Role.Viewer && pending.accountId == null) throw GroupProtocolException("No account")
        return GroupState(
            // The group's server is the one this device joined through (R11.11d).
            group = welcome.group.copy(server = pending.server),
            myId = pending.myId,
            deviceId = pending.deviceId,
            role = welcome.role,
            signingPrivate = pending.signingPrivate,
            signingPublic = pending.signingPublic,
            agreementPrivate = pending.agreementPrivate,
            agreementPublic = pending.agreementPublic,
            deviceSigningPrivate = pending.deviceSigningPrivate,
            deviceSigningPublic = pending.deviceSigningPublic,
            accountId = pending.accountId,
            deviceSecret = pending.deviceSecret,
            inboxSecret = pending.inboxSecret,
            groupSecret = welcome.secret,
            epoch = welcome.epoch,
            roster = welcome.roster,
            groupReader = welcome.reader,
            inboxReader = pending.inboxReader,
            // The plan comes from the team cloud ("The answer", step 11).
            cloudToLoad = true
        )
    }
}
