package dev.ej6612.projectrockgel.sync.group

/**
 * Joining a server-first group from an invite link, on the joining phone
 * (docs/sync-protocol.md, "Joining"; SRS R11.2). Network calls block, so
 * call these from a background thread.
 *
 * 1. [start]: creates this phone's inbox and sends the encrypted join
 *    request. Both phones then show the same code (R11.2d).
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
     * @param memberId this phone's member id (16 bytes, base64url).
     * @throws ServerException with status 410 if the invite is gone.
     */
    fun start(link: InviteLink, name: String, memberId: String): PendingJoin {
        val server = link.server ?: throw IllegalArgumentException("Not a server invite")
        val api = CloudApi(server)
        val secret = link.secret
        val signing = GroupCrypto.newKeyPair()
        val agreement = GroupCrypto.newKeyPair()
        val phone = PhoneSecret.generate()

        val inboxReader = GroupClient.openInbox(api, phone)
        val request = JoinRequest(
            name = name.trim().take(GroupClient.MAX_NAME_CHARS),
            memberId = memberId,
            signingPub = GroupCrypto.b64(signing.public.encoded),
            agreementPub = GroupCrypto.b64(agreement.public.encoded),
            phoneKeyHash = GroupCrypto.b64(phone.phoneKeyHash),
            inboxId = GroupCrypto.b64(phone.inboxId),
            inboxSendKey = GroupCrypto.b64(phone.inboxSendKey)
        )
        val bytes = GroupCrypto.encrypt(secret.key, request.toJsonBytes(JoinRequest.serializer()))
        val pending = PendingJoin(
            server = server,
            secret = GroupCrypto.b64(secret.bytes),
            name = request.name,
            myId = memberId,
            signingPrivate = GroupCrypto.b64(signing.private.encoded),
            signingPublic = request.signingPub,
            agreementPrivate = GroupCrypto.b64(agreement.private.encoded),
            agreementPublic = request.agreementPub,
            phoneSecret = GroupCrypto.b64(phone.bytes),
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

    /** Joining didn't happen: deletes this phone's inbox from the server. */
    fun abandon(pending: PendingJoin) {
        val phone = PhoneSecret(GroupCrypto.unb64(pending.phoneSecret, SECRET_BYTES))
        runCatching { CloudApi(pending.server).deleteMailbox(phone.inboxKey, phone.inboxId) }
    }

    private fun openWelcome(pending: PendingJoin, sealed: ByteArray): GroupState {
        val agreementKey = GroupCrypto.privateKey(GroupCrypto.unb64(pending.agreementPrivate))
        val welcome = GroupCrypto.open(agreementKey, GroupCrypto.unb64(pending.agreementPublic), sealed)
            .fromJsonBytes(Welcome.serializer())
        if (welcome.group.method != SyncMethod.ServerFirst) throw GroupProtocolException("Not a server-first group")
        if (welcome.roster.none { it.id == pending.myId }) throw GroupProtocolException("Not in the roster")
        if (welcome.role != Role.Vendor && welcome.secret == null) throw GroupProtocolException("No group secret")
        return GroupState(
            // The group's server is the one this phone joined through (R11.11d).
            group = welcome.group.copy(server = pending.server),
            myId = pending.myId,
            role = welcome.role,
            signingPrivate = pending.signingPrivate,
            signingPublic = pending.signingPublic,
            agreementPrivate = pending.agreementPrivate,
            agreementPublic = pending.agreementPublic,
            phoneSecret = pending.phoneSecret,
            groupSecret = welcome.secret,
            epoch = welcome.epoch,
            roster = welcome.roster,
            groupReader = welcome.reader,
            inboxReader = pending.inboxReader
        )
    }
}
