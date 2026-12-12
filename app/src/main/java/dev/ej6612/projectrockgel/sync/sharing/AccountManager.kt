// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync.sharing

import android.content.Context
import android.os.Build
import dev.ej6612.projectrockgel.backup.CloudBackupWorker
import dev.ej6612.projectrockgel.data.preferences.UserPreferencesRepository
import dev.ej6612.projectrockgel.sync.group.AccountCrypto
import dev.ej6612.projectrockgel.sync.group.AccountState
import dev.ej6612.projectrockgel.sync.group.Accounts
import dev.ej6612.projectrockgel.sync.group.CloudApi
import dev.ej6612.projectrockgel.sync.group.GroupProtocolException
import dev.ej6612.projectrockgel.sync.group.InviteLink
import dev.ej6612.projectrockgel.sync.group.NewDevice
import dev.ej6612.projectrockgel.sync.group.ServerException
import dev.ej6612.projectrockgel.sync.group.UnknownFormatException
import dev.ej6612.projectrockgel.sync.group.UnreadableAnswerException
import dev.ej6612.projectrockgel.sync.group.WrongPasswordException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.net.ssl.SSLException
import kotlin.coroutines.cancellation.CancellationException

/**
 * What the account screens show besides the account itself.
 *
 * @property working what is under way, in words, e.g. "Checking your password…"; null if nothing.
 * @property info the account as the server describes it: devices, sign-ins, the approval setting.
 * @property approvals sign-ins waiting for this account's approval (R12.5).
 * @property waitingCode the code to show while this device waits for approval.
 * @property recoveryCode a new recovery code to show once, until the user says it's saved.
 * @property needsNewPassword signed in with the recovery code: ask for a new password (R12.3c).
 * @property serverInfo the server's description, for the consent screen's links (R14.5).
 * @property notice something to tell the user that isn't a problem, e.g. "Signed out".
 */
data class AccountStatus(
    val working: String? = null,
    val problem: String? = null,
    val info: CloudApi.Account? = null,
    val approvals: List<CloudApi.Approval> = emptyList(),
    val waitingCode: String? = null,
    val recoveryCode: String? = null,
    val needsNewPassword: Boolean = false,
    val serverInfo: CloudApi.Info? = null,
    val notice: String? = null
) {
    val busy: Boolean get() = working != null
}

/**
 * The account on this device (SRS R12): creating one, signing in and out,
 * approvals, devices, the password and recovery code, and deleting it. One
 * per app. The account's teams are synced by [GroupSyncManager].
 *
 * The password never leaves the device, and isn't kept: each step that
 * needs it asks for it again.
 */
class AccountManager private constructor(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val store = AccountStore(context)
    private val steps = Mutex()

    /** The signed-in account, or null. */
    val account: StateFlow<AccountState?> = store.account

    private val _status = MutableStateFlow(AccountStatus())
    val status: StateFlow<AccountStatus> = _status.asStateFlow()

    private val groups: GroupSyncManager get() = GroupSyncManager.getInstance(context)

    private var pendingSignIn: Accounts.PendingSignIn? = null
    private var waiting: Job? = null
    // Only while asking for a new password after signing in with it.
    private var usedRecoveryCode: String? = null

    /** A suggested name for this device, e.g. "Pixel 8". */
    val defaultDeviceName: String
        get() = Build.MODEL?.trim()?.takeIf { it.isNotEmpty() }?.take(NewDevice.MAX_DEVICE_NAME_CHARS) ?: "Android phone"

    private val serverPrefs = context.getSharedPreferences(SERVER_PREFS, Context.MODE_PRIVATE)
    private val _chosenServer = MutableStateFlow(
        serverPrefs.getString(KEY_SERVER, null)?.let { InviteLink.normalizeServer(it) } ?: GroupSyncManager.DEFAULT_SERVER
    )

    /**
     * The server to sign in to or create an account on while signed out:
     * the Rockgel server, or the user's own (R11.11a). Signed in, the
     * account's server is used instead, see [server].
     */
    val chosenServer: StateFlow<String> = _chosenServer.asStateFlow()

    /** The server everything online uses: the account's, or the chosen one while signed out (R11.11d). */
    val server: String get() = account.value?.server ?: _chosenServer.value

    /** Runs [work] as one step, showing [working] and turning a failure into a problem. */
    private fun launchStep(working: String, work: suspend () -> Unit) {
        scope.launch {
            steps.withLock {
                _status.update { it.copy(working = working, problem = null, notice = null) }
                try {
                    work()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _status.update { it.copy(problem = describe(e)) }
                } finally {
                    _status.update { it.copy(working = null) }
                }
            }
        }
    }

    fun dismissProblem() = _status.update { it.copy(problem = null, notice = null) }

    /** Fetches the server's description for the consent screen's links. */
    fun loadServerInfo() {
        if (_status.value.serverInfo != null) return
        val server = server
        scope.launch {
            val info = runCatching { CloudApi(server).info() }.getOrNull() ?: return@launch
            // Not if another server was chosen meanwhile.
            if (this@AccountManager.server == server) _status.update { it.copy(serverInfo = info) }
        }
    }

    private suspend fun newDevice(name: String): NewDevice =
        NewDevice(groups.deviceId(), name.trim().ifEmpty { defaultDeviceName })

    // ---- Creating an account and signing in (R12.2, R12.4) ----

    /**
     * Creates an account, after the user agreed to the server's privacy
     * policy and terms of use. The recovery code is then shown once.
     */
    fun createAccount(username: String, password: String, deviceName: String, server: String = this.server) =
        launchStep("Creating your account… This takes a few seconds.") {
            checkServer(server)
            val code = AccountCrypto.generateRecoveryCode()
            val account = withContext(Dispatchers.Default) {
                Accounts.create(server, username.trim(), password, code, newDevice(deviceName))
            }
            store.save(account)
            _status.update { it.copy(recoveryCode = code) }
            afterSignIn(account)
        }

    /** The user has written down the new recovery code. */
    fun recoveryCodeSaved() = _status.update { it.copy(recoveryCode = null) }

    /**
     * Signs in with the password, or the recovery code if [recovery]. With
     * the account's approval setting on, this device then shows a code and
     * waits for a signed-in device to approve (R12.5).
     */
    fun signIn(username: String, secret: String, recovery: Boolean, deviceName: String, server: String = this.server) =
        launchStep("Checking your password…") {
            checkServer(server)
            val progress = withContext(Dispatchers.Default) {
                Accounts.signIn(server, username.trim(), secret, recovery, newDevice(deviceName))
            }
            when (progress) {
                is Accounts.SignInProgress.Done -> {
                    store.save(progress.account)
                    if (recovery) {
                        usedRecoveryCode = secret
                        _status.update { it.copy(needsNewPassword = true) }
                    }
                    afterSignIn(progress.account)
                }
                is Accounts.SignInProgress.NeedsApproval -> {
                    pendingSignIn = progress.pending
                    _status.update { it.copy(waitingCode = progress.pending.code) }
                    waitForApproval()
                }
            }
        }

    private fun waitForApproval() {
        waiting?.cancel()
        waiting = scope.launch {
            while (isActive) {
                delay(APPROVAL_POLL_MS)
                val pending = pendingSignIn ?: return@launch
                val done = try {
                    Accounts.poll(pending)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ServerException) {
                    if (e.isGone) {
                        pendingSignIn = null
                        _status.update {
                            it.copy(waitingCode = null, problem = "The sign-in wasn't approved in time, or was declined. Try again.")
                        }
                        return@launch
                    }
                    null
                } catch (e: IOException) {
                    null // Tried again in a moment.
                } ?: continue
                pendingSignIn = null
                store.save(done)
                _status.update { it.copy(waitingCode = null) }
                steps.withLock { runCatching { afterSignIn(done) } }
                return@launch
            }
        }
    }

    /** Stops waiting for approval. */
    fun cancelSignIn() {
        waiting?.cancel()
        pendingSignIn = null
        _status.update { it.copy(waitingCode = null) }
    }

    /** Sets a new password after signing in with the recovery code (R12.3c). */
    fun setNewPassword(newPassword: String) = launchStep("Saving your new password…") {
        val account = account.value ?: return@launchStep
        val code = usedRecoveryCode ?: return@launchStep
        withContext(Dispatchers.Default) { Accounts.changePassword(account, code, true, newPassword) }
        usedRecoveryCode = null
        _status.update { it.copy(needsNewPassword = false, notice = "Your password was changed.") }
    }

    // A team already in the keyring comes to this device too (R12.4b).
    private suspend fun afterSignIn(account: AccountState) {
        groups.adoptKeyring(account)
        refreshLocked()
    }

    // ---- Choosing the server (R11.11) ----

    /**
     * Chooses the server to sign in to or create an account on, after
     * checking that it is a Rockgel server over HTTPS with an API this
     * version of the app speaks (R11.11b). An account stays on its server,
     * so this is only while signed out.
     */
    fun chooseServer(address: String) = launchStep("Checking the server…") {
        if (account.value != null) throw Problem("Sign out first: an account stays on the server it was created on.")
        val typed = address.trim()
        val server = InviteLink.normalizeServer(if ("://" in typed) typed else "https://$typed")
            ?: throw Problem("Enter the server's address, such as https://rockgel.example.com. Rockgel only uses servers over HTTPS.")
        checkServer(server)
        saveServer(server)
    }

    /** Goes back to the Rockgel server. */
    fun useDefaultServer() {
        if (account.value != null) return
        saveServer(GroupSyncManager.DEFAULT_SERVER)
        _status.update { it.copy(serverInfo = null, problem = null) }
        loadServerInfo()
    }

    /**
     * Signs in on the server an invite is for (R11.11d), while signed out:
     * the account the invite needs must be on that server.
     */
    fun useServerOf(link: InviteLink) {
        val server = link.server ?: return
        if (account.value != null || server == _chosenServer.value) return
        saveServer(server)
        _status.update { it.copy(serverInfo = null) }
        loadServerInfo()
    }

    private fun saveServer(server: String) {
        if (server == GroupSyncManager.DEFAULT_SERVER) {
            serverPrefs.edit().remove(KEY_SERVER).apply()
        } else {
            serverPrefs.edit().putString(KEY_SERVER, server).apply()
        }
        _chosenServer.value = server
    }

    private fun checkServer(server: String) {
        val info = try {
            CloudApi(server).info()
        } catch (e: SSLException) {
            throw Problem("Couldn't connect to that server securely. Its HTTPS certificate isn't trusted by this phone.")
        } catch (e: ServerException) {
            throw Problem("That address isn't a Rockgel server.")
        } catch (e: UnreadableAnswerException) {
            throw Problem("That address isn't a Rockgel server.")
        } catch (e: IOException) {
            throw Problem("Couldn't reach that server. Check the address and your internet connection.")
        } catch (e: IllegalArgumentException) {
            // Not JSON, or not the info the API describes.
            throw Problem("That address isn't a Rockgel server.")
        }
        if (info.service != CloudApi.SERVICE) throw Problem("That address isn't a Rockgel server.")
        if (info.apiVersion != CloudApi.API_VERSION) {
            throw Problem("That server needs a different version of Rockgel. Check for an update.")
        }
        _status.update { it.copy(serverInfo = info) }
    }

    // ---- The account (R12.4–R12.6) ----

    /** Reloads the account's devices, sign-ins and waiting approvals. */
    fun refresh() = launchStep("Loading your account…") { refreshLocked() }

    /** Checks quietly for sign-ins waiting for approval, e.g. when the app comes on screen (R12.5). */
    fun checkApprovals() {
        val account = account.value ?: return
        scope.launch {
            val approvals = try {
                CloudApi(account.server).approvals(account.key)
            } catch (e: ServerException) {
                if (e.isUnauthorized) onSignedOutElsewhere()
                return@launch
            } catch (e: IOException) {
                return@launch
            }
            _status.update { it.copy(approvals = approvals) }
        }
    }

    private suspend fun refreshLocked() {
        val account = account.value ?: return
        val api = CloudApi(account.server)
        try {
            val info = api.account(account.key)
            val approvals = api.approvals(account.key)
            _status.update { it.copy(info = info, approvals = approvals) }
        } catch (e: ServerException) {
            if (e.isUnauthorized) onSignedOutElsewhere() else throw e
        }
    }

    /** Approves or declines a sign-in, once the user compared the code (R12.5). */
    fun answerApproval(id: String, approve: Boolean) = launchStep(if (approve) "Approving…" else "Declining…") {
        val account = account.value ?: return@launchStep
        try {
            CloudApi(account.server).answerApproval(account.key, id, approve)
        } catch (e: ServerException) {
            if (!e.isGone) throw e
        }
        refreshLocked()
    }

    fun renameDevice(name: String) = launchStep("Renaming…") {
        val account = account.value ?: return@launchStep
        val trimmed = name.trim().take(NewDevice.MAX_DEVICE_NAME_CHARS)
        if (trimmed.isEmpty()) return@launchStep
        CloudApi(account.server).renameDevice(account.key, trimmed)
        store.save(account.copy(deviceName = trimmed))
        refreshLocked()
    }

    /** Signs out another of the account's devices (R12.4e). The team then moves to a new key. */
    fun signOutDevice(deviceId: String, password: String) = launchStep("Signing that device out…") {
        val account = account.value ?: return@launchStep
        val loginKey = withContext(Dispatchers.Default) { Accounts.loginKey(account, password) }
        CloudApi(account.server).signOutDevice(account.key, deviceId, loginKey)
        refreshLocked()
        // The team replaces its key at a partner's next sync.
        groups.syncSoon()
    }

    /** Turns the approval setting on or off; off needs the password (R12.5). */
    fun setRequireApproval(on: Boolean, password: String?) = launchStep("Saving…") {
        val account = account.value ?: return@launchStep
        val loginKey = if (on || password == null) null else withContext(Dispatchers.Default) { Accounts.loginKey(account, password) }
        CloudApi(account.server).setRequireApproval(account.key, on, loginKey)
        refreshLocked()
    }

    /** Changes the password, proven by the current one (R12.6). Other devices stay signed in. */
    fun changePassword(current: String, newPassword: String) = launchStep("Changing your password… This takes a few seconds.") {
        val account = account.value ?: return@launchStep
        withContext(Dispatchers.Default) { Accounts.changePassword(account, current, false, newPassword) }
        _status.update { it.copy(notice = "Your password was changed.") }
    }

    /** Makes a new recovery code, proven by the password; the old one stops working (R12.3c). */
    fun newRecoveryCode(password: String) = launchStep("Making a new recovery code…") {
        val account = account.value ?: return@launchStep
        val code = AccountCrypto.generateRecoveryCode()
        withContext(Dispatchers.Default) { Accounts.changeRecoveryCode(account, password, code) }
        _status.update { it.copy(recoveryCode = code) }
    }

    /**
     * Signs this device out (R12.4e). Its keys for the account and its team
     * are deleted; the plan stays on it. The team removes the device at a
     * partner's next sync.
     */
    fun signOut() = launchStep("Signing out…") {
        val account = account.value ?: return@launchStep
        try {
            CloudApi(account.server).signOut(account.key)
        } catch (e: ServerException) {
            if (!e.isUnauthorized) throw e
        }
        forget("You're signed out. The plan stays on this phone.")
    }

    /**
     * Deletes the account at once (R12.7). The team doesn't need telling:
     * partners' devices see the account gone from the server's member list
     * and remove the member ("Leaving"). Nothing changes here until the
     * server has accepted the password, so a mistyped one leaves the team alone.
     */
    fun deleteAccount(password: String) = launchStep("Deleting your account…") {
        val account = account.value ?: return@launchStep
        val loginKey = withContext(Dispatchers.Default) { Accounts.loginKey(account, password) }
        CloudApi(account.server).deleteAccount(account.key, loginKey)
        forget("Your account was deleted. The plan stays on this phone.")
    }

    /** The server no longer knows this device's key: it was signed out from elsewhere. */
    fun onSignedOutElsewhere() {
        if (account.value == null) return
        scope.launch { forget("This phone was signed out of your account. The plan stays on this phone.") }
    }

    private suspend fun forget(notice: String) {
        groups.forgetAccountTeam()
        store.clear()
        // Cloud backup needs the account (R11.7a): it stops with it.
        val preferences = UserPreferencesRepository.getInstance(context)
        preferences.setCloudBackupOn(false)
        preferences.clearCloudBackupRecord()
        CloudBackupWorker.schedule(context, on = false, frequency = preferences.backupPreferences.first().cloudBackupFrequency)
        _status.value = AccountStatus(notice = notice)
    }

    /** Saves a newer copy of the account (a changed keyring), for [GroupSyncManager]. */
    internal fun saveAccount(account: AccountState) {
        if (this.account.value?.accountId == account.accountId) store.save(account)
    }

    /** True if [link] needs an account (R12.1a) and this device has none on its server. */
    fun needsAccountFor(link: InviteLink): Boolean {
        if (!link.needsAccount) return false
        val account = account.value ?: return true
        return account.server != link.server
    }

    private class Problem(message: String) : Exception(message)

    private fun describe(e: Exception): String = when (e) {
        is Problem -> e.message.orEmpty()
        is WrongPasswordException -> "That password doesn't open your account."
        is ServerException -> when {
            e.isUnauthorized -> "Wrong username or password."
            e.isConflict -> "That username is taken, or the account already has 20 devices."
            e.isTooManyRequests -> "Too many tries. Wait a while, then try again."
            e.status == 403 -> "The server refused that. Try again."
            e.status == 400 -> "The server couldn't accept that username or name."
            e.status == 507 -> "The server is full. Try again later."
            e.status >= 500 -> "The server had a problem. Try again later."
            else -> "The server refused that (error ${e.status})."
        }
        is UnknownFormatException -> "Update Rockgel to use this account."
        is GroupProtocolException -> "Your account's keys couldn't be read."
        is IOException -> "Couldn't reach the server. Check your internet connection."
        else -> "Something went wrong: ${e.message ?: e.javaClass.simpleName}"
    }

    companion object {
        private const val APPROVAL_POLL_MS = 3_000L
        private const val SERVER_PREFS = "account_server"
        private const val KEY_SERVER = "server"

        @Volatile
        private var instance: AccountManager? = null

        fun getInstance(context: Context): AccountManager =
            instance ?: synchronized(this) {
                instance ?: AccountManager(context.applicationContext).also { instance = it }
            }
    }
}
