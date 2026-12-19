// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync.group

import kotlinx.serialization.Serializable

/**
 * An account's keyring (docs/sync-protocol.md, "The keyring"): everything
 * a newly signed-in device needs except the plan. Stored on the server
 * encrypted with the account key `A`, which the server never has.
 *
 * Binary values are base64url. Unknown fields are ignored, so a newer app
 * can add to it; a device that writes the keyring back keeps what it read.
 *
 * @property inboxSecret `I`, which sets the account's personal inbox.
 * @property teams one entry per team the account is in; at most one for now (S10).
 */
@Serializable
data class Keyring(
    val version: Int = 1,
    val identity: Identity,
    val inboxSecret: String,
    val teams: List<KeyringTeam> = emptyList()
) {
    val inbox: InboxSecret get() = InboxSecret(GroupCrypto.unb64(inboxSecret, SECRET_BYTES))

    /** The team on [server] with member id [memberId], if the keyring has it. */
    fun team(server: String?, memberId: String): KeyringTeam? =
        teams.firstOrNull { it.server == server && it.memberId == memberId }

    /**
     * Adds or replaces [team]. A team the keyring already holds at a later
     * epoch (another device moved on first) is kept as it is.
     */
    fun withTeam(team: KeyringTeam): Keyring {
        val current = team(team.server, team.memberId)
        if (current != null && current.epoch > team.epoch) return this
        return copy(teams = teams.filterNot { it.server == team.server && it.memberId == team.memberId } + team)
    }

    fun withoutTeam(server: String?, memberId: String): Keyring =
        copy(teams = teams.filterNot { it.server == server && it.memberId == memberId })

    companion object {
        /**
         * A new account's keyring: new identity keys and inbox secret. There is
         * no backup key: the team's plan is in its team cloud (R11.7).
         */
        fun generate(): Keyring {
            val signing = GroupCrypto.newKeyPair()
            val agreement = GroupCrypto.newKeyPair()
            return Keyring(
                identity = Identity(
                    signingPrivate = GroupCrypto.b64(signing.private.encoded),
                    agreementPrivate = GroupCrypto.b64(agreement.private.encoded),
                    signingPub = GroupCrypto.b64(signing.public.encoded),
                    agreementPub = GroupCrypto.b64(agreement.public.encoded)
                ),
                inboxSecret = GroupCrypto.b64(GroupCrypto.randomBytes(SECRET_BYTES))
            )
        }
    }
}

/**
 * A member's identity keys (PKCS#8 and X.509 DER, base64url). The public
 * halves are kept too, since a PKCS#8 key doesn't always carry its own.
 */
@Serializable
data class Identity(
    val signingPrivate: String,
    val agreementPrivate: String,
    val signingPub: String,
    val agreementPub: String
)

/**
 * One team in the keyring.
 *
 * @property secret `G` for [epoch]; null for a vendor.
 * @property earlierSecrets on a partner's account, earlier group secrets
 *   with their epoch's roster, kept while a team cloud backup from that
 *   epoch exists, so it can still be restored (R11.7g).
 * @property vendorSecrets each vendor account's `V`, by its member id.
 */
@Serializable
data class KeyringTeam(
    val group: GroupRecord,
    val server: String?,
    val role: Role,
    val memberId: String,
    val secret: String? = null,
    val epoch: Int = 1,
    val earlierSecrets: List<EarlierSecret> = emptyList(),
    val vendorSecrets: Map<String, String> = emptyMap()
)

/** An earlier epoch's group secret and roster, for restoring a backup from it (R11.7g). */
@Serializable
data class EarlierSecret(val epoch: Int, val secret: String, val roster: List<Member>)
