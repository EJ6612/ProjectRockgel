// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync.group

import kotlinx.serialization.Serializable
import java.security.PrivateKey

/**
 * This device's account (SRS R12): who it is signed in as, its own device
 * secrets, and the account's keyring. Stored encrypted with a Keystore key
 * on Android.
 *
 * @property accountId the server's id for the account, base64url.
 * @property deviceId this device's id, base64url; the same id stamps its
 *   changes and names it in the roster and on the server.
 * @property deviceSecret `P`, whose device key is this device's access.
 * @property deviceSigningPrivate this device's own signing key (PKCS#8), not the member's.
 * @property accountKey `A`, which encrypts the keyring.
 */
@Serializable
data class AccountState(
    val server: String,
    val username: String,
    val accountId: String,
    val deviceId: String,
    val deviceName: String,
    val deviceSecret: String,
    val deviceSigningPrivate: String,
    val deviceSigningPub: String,
    val accountKey: String,
    val keyring: Keyring,
    val keyringVersion: Long
) {
    val device: DeviceSecret get() = DeviceSecret(GroupCrypto.unb64(deviceSecret, SECRET_BYTES))
    val key: ByteArray get() = device.deviceKey
    val deviceSigningKey: PrivateKey get() = GroupCrypto.privateKey(GroupCrypto.unb64(deviceSigningPrivate))
    val identitySigningKey: PrivateKey get() = GroupCrypto.privateKey(GroupCrypto.unb64(keyring.identity.signingPrivate))
}

/**
 * A device's new secrets, made before it signs in: the device secret and
 * signing key pair ("Device ids, keys and certificates").
 */
class NewDevice(val id: String, val name: String) {
    val secret: DeviceSecret = DeviceSecret.generate()
    private val signing = GroupCrypto.newKeyPair()
    val signingPrivate: String = GroupCrypto.b64(signing.private.encoded)
    val signingPub: String = GroupCrypto.b64(signing.public.encoded)

    val body: CloudApi.DeviceBody
        get() = CloudApi.DeviceBody(id, GroupCrypto.b64(secret.deviceKeyHash), name.trim().take(MAX_DEVICE_NAME_CHARS))

    companion object {
        const val MAX_DEVICE_NAME_CHARS = 40
    }
}

/**
 * Creating accounts, signing in and keeping the keyring (docs/cloud-api.md,
 * "Accounts"; docs/sync-protocol.md, "Accounts and devices"). Network calls
 * block, and the password steps take about a second each, so call these
 * from a background thread.
 */
object Accounts {

    /**
     * Creates an account on [server] with [device] as its first device: a
     * few seconds of proof of work, then a new account key, keyring and
     * wrapped keys.
     *
     * @param recoveryCode the recovery code to show the user (R12.3c), made
     *   with [AccountCrypto.generateRecoveryCode].
     * @throws ServerException 409 if the username is taken.
     */
    fun create(
        server: String, username: String, password: String, recoveryCode: String, device: NewDevice,
        iterations: Int = AccountCrypto.ITERATIONS, cancelled: () -> Boolean = { false }
    ): AccountState {
        val api = CloudApi(server)
        val passwordKeys = AccountCrypto.passwordKeys(username, password, iterations)
        val recoveryKeys = AccountCrypto.recoveryKeys(username, recoveryCode, iterations)
        val accountKey = GroupCrypto.randomBytes(SECRET_BYTES)
        val keyring = Keyring.generate()
        val sealed = AccountCrypto.sealKeyring(accountKey, keyring)

        var attempt = 0
        while (true) {
            val challenge = api.challenge()
            val challengeBytes = GroupCrypto.unb64(challenge.challenge)
            val counter = AccountCrypto.solveProofOfWork(challengeBytes, challenge.bits, cancelled)
            try {
                val (accountId, version) = api.createAccount(
                    username = username,
                    challenge = challengeBytes,
                    counter = counter,
                    loginKeyHash = passwordKeys.loginHash,
                    recoveryKeyHash = recoveryKeys.loginHash,
                    wrappedByPassword = AccountCrypto.wrapByPassword(passwordKeys.unlock, accountKey),
                    wrappedByRecovery = AccountCrypto.wrapByRecovery(recoveryKeys.unlock, accountKey),
                    keyring = sealed,
                    device = device.body
                )
                return state(server, username, accountId, device, accountKey, keyring, version)
            } catch (e: ServerException) {
                // The challenge ran out while the work was done on a slow phone: once more.
                if (e.status != 403 || attempt++ >= 1) throw e
            }
        }
    }

    /** Where signing in is up to. */
    sealed interface SignInProgress {
        class Done(val account: AccountState) : SignInProgress
        /** Show [code] and wait for a signed-in device to approve (R12.5). */
        class NeedsApproval(val pending: PendingSignIn) : SignInProgress
    }

    /**
     * A sign-in waiting for approval. Kept only in memory: it holds the
     * unlock key, and an approval lasts 10 minutes.
     */
    class PendingSignIn internal constructor(
        val server: String,
        val username: String,
        val device: NewDevice,
        internal val unlock: ByteArray,
        internal val approval: ByteArray,
        val code: String,
        val expiresAt: String
    )

    /**
     * Signs [device] in with the password, or with the recovery code if
     * [recovery] (which needs no approval; the app then asks for a new password).
     *
     * @throws ServerException 401 for a wrong username, password or code.
     * @throws WrongPasswordException if the server's wrapped key doesn't open.
     */
    fun signIn(
        server: String, username: String, secret: String, recovery: Boolean, device: NewDevice,
        iterations: Int = AccountCrypto.ITERATIONS
    ): SignInProgress {
        val keys = if (recovery) AccountCrypto.recoveryKeys(username, secret, iterations)
        else AccountCrypto.passwordKeys(username, secret, iterations)
        return when (val answer = CloudApi(server).signIn(username, keys.login, recovery, device.body)) {
            is CloudApi.SignIn.Done -> SignInProgress.Done(open(server, username, device, keys.unlock, recovery, answer))
            is CloudApi.SignIn.NeedsApproval -> SignInProgress.NeedsApproval(
                PendingSignIn(server, username, device, keys.unlock, answer.approval, answer.code, answer.expiresAt)
            )
        }
    }

    /**
     * Checks a sign-in waiting for approval: the account once approved, null while waiting.
     *
     * @throws ServerException 410 if it was declined or expired.
     */
    fun poll(pending: PendingSignIn): AccountState? {
        val done = CloudApi(pending.server).waitForApproval(pending.approval) ?: return null
        return open(pending.server, pending.username, pending.device, pending.unlock, recovery = false, answer = done)
    }

    private fun open(
        server: String, username: String, device: NewDevice, unlock: ByteArray, recovery: Boolean, answer: CloudApi.SignIn.Done
    ): AccountState {
        val accountKey = try {
            if (recovery) AccountCrypto.unwrapByRecovery(unlock, answer.wrappedKey)
            else AccountCrypto.unwrapByPassword(unlock, answer.wrappedKey)
        } catch (e: GroupProtocolException) {
            // The server accepted the login key, so this shouldn't happen; sign out again.
            runCatching { CloudApi(server).signOut(device.secret.deviceKey) }
            throw WrongPasswordException()
        }
        val keyring = AccountCrypto.openKeyring(accountKey, answer.keyring)
        return state(server, username, answer.accountId, device, accountKey, keyring, answer.keyringVersion)
    }

    private fun state(
        server: String, username: String, accountId: ByteArray, device: NewDevice,
        accountKey: ByteArray, keyring: Keyring, version: Long
    ) = AccountState(
        server = server,
        username = username,
        accountId = GroupCrypto.b64(accountId),
        deviceId = device.id,
        deviceName = device.body.name,
        deviceSecret = GroupCrypto.b64(device.secret.bytes),
        deviceSigningPrivate = device.signingPrivate,
        deviceSigningPub = device.signingPub,
        accountKey = GroupCrypto.b64(accountKey),
        keyring = keyring,
        keyringVersion = version
    )

    /** The keyring as the server has it now. */
    fun refreshKeyring(account: AccountState): AccountState {
        val (sealed, version) = CloudApi(account.server).keyring(account.key)
        if (version == account.keyringVersion) return account
        val keyring = AccountCrypto.openKeyring(GroupCrypto.unb64(account.accountKey, SECRET_BYTES), sealed)
        return account.copy(keyring = keyring, keyringVersion = version)
    }

    /**
     * Changes the keyring with [change] and writes it back. If another
     * device changed it first, reads the newer one and applies [change] to
     * that instead, so neither device's change is lost.
     */
    fun updateKeyring(account: AccountState, change: (Keyring) -> Keyring): AccountState {
        val api = CloudApi(account.server)
        val accountKey = GroupCrypto.unb64(account.accountKey, SECRET_BYTES)
        var current = account
        repeat(KEYRING_RETRIES) {
            val next = change(current.keyring)
            if (next == current.keyring) return current
            try {
                val version = api.putKeyring(current.key, AccountCrypto.sealKeyring(accountKey, next), current.keyringVersion)
                return current.copy(keyring = next, keyringVersion = version)
            } catch (e: ServerException) {
                if (!e.isConflict) throw e
                current = refreshKeyring(current)
            }
        }
        throw ServerException(409)
    }

    /**
     * Changes the password. [proof] is the current password, or the
     * recovery code if [recovery]. The account key stays the same, so the
     * other devices stay signed in (R12.6).
     */
    fun changePassword(account: AccountState, proof: String, recovery: Boolean, newPassword: String, iterations: Int = AccountCrypto.ITERATIONS) {
        val proofKeys = if (recovery) AccountCrypto.recoveryKeys(account.username, proof, iterations)
        else AccountCrypto.passwordKeys(account.username, proof, iterations)
        val newKeys = AccountCrypto.passwordKeys(account.username, newPassword, iterations)
        val wrapped = AccountCrypto.wrapByPassword(newKeys.unlock, GroupCrypto.unb64(account.accountKey, SECRET_BYTES))
        CloudApi(account.server).changePassword(account.key, proofKeys.login, recovery, newKeys.loginHash, wrapped)
    }

    /** Replaces the recovery code with [newCode], proven by the password. */
    fun changeRecoveryCode(account: AccountState, password: String, newCode: String, iterations: Int = AccountCrypto.ITERATIONS) {
        val passwordKeys = AccountCrypto.passwordKeys(account.username, password, iterations)
        val recoveryKeys = AccountCrypto.recoveryKeys(account.username, newCode, iterations)
        val wrapped = AccountCrypto.wrapByRecovery(recoveryKeys.unlock, GroupCrypto.unb64(account.accountKey, SECRET_BYTES))
        CloudApi(account.server).changeRecovery(account.key, passwordKeys.login, recoveryKeys.loginHash, wrapped)
    }

    /** The login key for [password], for the calls that ask for it again. */
    fun loginKey(account: AccountState, password: String, iterations: Int = AccountCrypto.ITERATIONS): ByteArray =
        AccountCrypto.passwordKeys(account.username, password, iterations).login

    private const val KEYRING_RETRIES = 5
}

/** The account key didn't open with the password or recovery code given. */
class WrongPasswordException : Exception("Wrong password")
