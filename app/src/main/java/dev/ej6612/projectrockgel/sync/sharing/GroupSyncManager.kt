// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync.sharing

import android.content.Context
import dev.ej6612.projectrockgel.data.local.AppDatabase
import dev.ej6612.projectrockgel.data.preferences.UserPreferencesRepository
import dev.ej6612.projectrockgel.sync.SyncEngine
import dev.ej6612.projectrockgel.sync.SyncManager
import dev.ej6612.projectrockgel.sync.group.AccountState
import dev.ej6612.projectrockgel.sync.group.Accounts
import dev.ej6612.projectrockgel.sync.group.CloudApi
import dev.ej6612.projectrockgel.sync.group.CloudRestoreException
import dev.ej6612.projectrockgel.sync.group.DeviceSignedOutException
import dev.ej6612.projectrockgel.sync.group.EndReason
import dev.ej6612.projectrockgel.sync.group.EnvelopeLog
import dev.ej6612.projectrockgel.sync.group.GroupClient
import dev.ej6612.projectrockgel.sync.group.GroupJoin
import dev.ej6612.projectrockgel.sync.group.GroupProtocolException
import dev.ej6612.projectrockgel.sync.group.GroupState
import dev.ej6612.projectrockgel.sync.group.InviteLink
import dev.ej6612.projectrockgel.sync.group.InviteNotAllowedException
import dev.ej6612.projectrockgel.sync.group.PendingJoin
import dev.ej6612.projectrockgel.sync.group.Role
import dev.ej6612.projectrockgel.sync.group.ServerException
import dev.ej6612.projectrockgel.sync.group.UnknownFormatException
import dev.ej6612.projectrockgel.sync.group.serverHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.LocalDate
import kotlin.coroutines.cancellation.CancellationException

/**
 * What the Sharing screen shows besides the group itself.
 *
 * @property busy a step is under way (creating, inviting, approving, syncing…).
 * @property problem the last step's problem, in words for the user; null if none.
 * @property invites where each of this phone's invites is up to, by invite id.
 * @property notice something to tell the user that isn't a problem.
 */
data class SharingStatus(
    val busy: Boolean = false,
    val problem: String? = null,
    val notice: String? = null,
    val invites: Map<String, GroupClient.InviteProgress> = emptyMap(),
    val lastSyncChanges: Int? = null
)

/**
 * Sharing the plan with the wedding team through the Rockgel server (SRS
 * R11, R12): creating a group, inviting, joining and syncing. One per app,
 * for the Sharing screen and the wedding-day background job
 * ([GroupSyncWorker]). Partners and the coordinator take part with the
 * account in [AccountManager]; viewers with this device alone.
 *
 * The protocol itself is in the sync.group package, which has no Android
 * code; this connects it to the database, the encrypted store and the
 * screens.
 */
class GroupSyncManager private constructor(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val store = GroupStore(context)
    private val database = AppDatabase.getInstance(context)
    private val preferences = UserPreferencesRepository.getInstance(context)
    private val plan = RoomPlanData(SyncEngine(database, preferences), preferences)
    private val accounts: AccountManager get() = AccountManager.getInstance(context)

    // One step at a time: the group's state is saved after every server call.
    private val steps = Mutex()
    @Volatile private var client: GroupClient? = null

    private val _status = MutableStateFlow(SharingStatus())
    val status: StateFlow<SharingStatus> = _status.asStateFlow()

    /** This phone's group, or null. */
    val group: StateFlow<GroupState?> = store.group

    /** A join waiting for the inviter, or null. */
    val pendingJoin: StateFlow<PendingJoin?> = store.pendingJoin

    /**
     * True for a coordinator or viewer: their profile is just their own
     * name, because the couple's names and the date are the team's.
     */
    val nameOnly: StateFlow<Boolean> = store.group
        .map { isNameOnly(it) }
        .stateIn(scope, SharingStarted.Eagerly, isNameOnly(store.group.value))

    private fun isNameOnly(state: GroupState?) = state != null && state.role != Role.Partner

    private var watching: Job? = null

    private val _incomingLink = MutableStateFlow<String?>(null)

    /** An invite link opened from outside the app (rockgel://join), for the Sharing screen. */
    val incomingLink: StateFlow<String?> = _incomingLink.asStateFlow()

    fun openIncomingLink(link: String) {
        _incomingLink.value = link
    }

    fun incomingLinkUsed() {
        _incomingLink.value = null
    }

    // Synchronized: the Sync screen, the background sync and a Wi-Fi sync can
    // all ask at once, and two clients would each keep their own copy of the log.
    @Synchronized
    private fun clientFor(state: GroupState): GroupClient =
        client?.takeIf { it.state.myId == state.myId && it.state.group == state.group }
            ?: GroupClient(state, save = store::saveGroup, log = logFor(state)).also { client = it }

    // The envelope log ("The envelope log") of this phone's team, kept on
    // this phone only. A new team starts with an empty one.
    private val logDir = File(context.noBackupFilesDir, "group-log")

    // The one EnvelopeLog open on logDir, and the team it is for: a second
    // one on the same folder would overwrite the first one's index.
    private var openLog: Pair<String, EnvelopeLog>? = null

    @Synchronized
    private fun logFor(state: GroupState): EnvelopeLog {
        val team = "${state.group.server}|${state.group.createdAt}|${state.myId}"
        openLog?.takeIf { it.first == team }?.let { return it.second }
        val marker = File(context.noBackupFilesDir, "group-log.team")
        val log = openLog?.second ?: EnvelopeLog(logDir)
        if (runCatching { marker.readText() }.getOrNull() != team) {
            log.clear()
            marker.writeText(team)
        }
        openLog = team to log
        return log
    }

    private fun currentClient(): GroupClient? = store.group.value?.let(::clientFor)

    /**
     * Runs [work] as one step: marks the screen busy, and turns a failure
     * into a [SharingStatus.problem].
     *
     * @param quiet a check the screen makes by itself: not shown as busy,
     *   and a dropped connection isn't reported (the next check repeats it).
     * @return false if it failed.
     */
    private suspend fun step(quiet: Boolean = false, work: suspend () -> Unit): Boolean = steps.withLock {
        if (!quiet) _status.update { it.copy(busy = true, problem = null) }
        try {
            withContext(Dispatchers.IO) { work() }
            if (!quiet) _status.update { it.copy(busy = false) }
            true
        } catch (e: CancellationException) {
            if (!quiet) _status.update { it.copy(busy = false) }
            throw e
        } catch (e: Exception) {
            val report = !quiet || e is ProblemException
            _status.update { it.copy(busy = if (quiet) it.busy else false, problem = if (report) describe(e) else it.problem) }
            false
        }
    }

    private fun launchStep(work: suspend () -> Unit) {
        scope.launch { step(work = work) }
    }

    fun dismissProblem() = _status.update { it.copy(problem = null, notice = null) }

    /** This device's id (16 bytes, base64url): it stamps this device's changes, and names it to the server. */
    suspend fun deviceId(): String = plan.deviceId()

    // ---- Creating a group (R11.1a) ----

    /**
     * Checks that [server] is a Rockgel server this app can use, before the
     * user agrees to it (R11.11b).
     */
    private fun checkServer(server: String) {
        val info = CloudApi(server).info()
        if (info.service != CloudApi.SERVICE) throw ProblemException("That address isn't a Rockgel server.")
        if (info.apiVersion != CloudApi.API_VERSION) {
            throw ProblemException("That server needs a different version of Rockgel. Check for an update.")
        }
    }

    /**
     * Creates a server-first group on the account's server, with this
     * device's member as its first partner (R12.1a: partners have accounts).
     */
    fun createGroup() = launchStep { createGroupLocked() }

    private suspend fun createGroupLocked() {
        if (store.group.value != null) return
        val account = accounts.account.value ?: throw ProblemException("Sign in or create an account first.")
        checkServer(account.server)
        val name = plan.myName()
        val state = GroupClient.createServerGroup(
            account = account,
            name = name,
            // This phone's plan so far reaches joiners in their snapshot.
            sentUpToSeq = database.syncDao().latestSeq()
        )
        store.saveGroup(state)
        keepInKeyring()
    }

    // ---- Starting again: a team no phone has the plan of (R12.4b) ----

    /**
     * For a phone waiting for its team's plan: the usernames of the team's
     * other accounts, who might still have it. Null while the server can't
     * be reached.
     */
    suspend fun othersInWaitingTeam(): List<String>? = withContext(Dispatchers.IO) {
        val client = currentClient() ?: return@withContext null
        if (client.state.roster.isNotEmpty()) return@withContext null
        try {
            client.otherAccounts().map { it.username }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Gives up on a team whose plan no phone has, and starts it again on this
     * phone: the old team leaves the keyring, and a partner gets a new team
     * with this phone in it, to invite the others to again. A coordinator
     * needs a new invite instead, so is left with no team.
     */
    fun startTeamAgain() = launchStep {
        val client = currentClient() ?: return@launchStep
        val state = client.state
        if (state.roster.isNotEmpty()) return@launchStep // The plan came after all.
        val account = accounts.account.value ?: throw ProblemException("Sign in first.")
        client.abandon()
        accounts.saveAccount(Accounts.updateKeyring(account) { it.withoutTeam(state.group.server, state.myId) })
        forgetTeamHere()
        this.client = null
        _status.value = SharingStatus()
        if (state.role == Role.Partner) createGroupLocked()
    }

    // ---- Inviting (R11.2) ----

    /** Opens an invite for [role]; the screen shows its link from the group's state. */
    fun createInvite(role: Role) = launchStep {
        currentClient()?.createInvite(role)
    }

    /** Checks this phone's invites for join requests. */
    fun refreshInvites() = launchStep { checkInvites() }

    private suspend fun checkInvites() {
        val client = currentClient() ?: return
        val progress = client.state.myInvites.associate { it.id to client.checkInvite(it.id) }
            .filterValues { it != GroupClient.InviteProgress.Gone }
        _status.update { it.copy(invites = progress) }
    }

    /** Approves the join request on [inviteId], once the user compared the code (R11.2d). */
    fun approve(inviteId: String) = launchStep {
        currentClient()?.approveInvite(inviteId, plan)
        checkInvites()
    }

    fun decline(inviteId: String) = launchStep {
        currentClient()?.declineInvite(inviteId)
        checkInvites()
    }

    fun cancelInvite(inviteId: String) = launchStep {
        currentClient()?.cancelInvite(inviteId)
        checkInvites()
    }

    /** The link to share for one of this phone's invites. */
    fun inviteLink(inviteId: String): String? {
        val state = store.group.value ?: return null
        val mine = state.myInvites.firstOrNull { it.id == inviteId } ?: return null
        return InviteLink(state.group.server, mine.role, mine.inviteSecret).toLink()
    }

    // ---- Joining (R11.2c) ----

    /**
     * Asks to join with a pasted or opened invite link.
     *
     * @param name the name to show the inviter; null for the profile's.
     */
    fun startJoin(linkText: String, name: String? = null) = launchStep {
        if (store.group.value != null) throw ProblemException("This phone is already in a wedding team.")
        if (store.pendingJoin.value != null) return@launchStep
        val link = InviteLink.parse(linkText)
            ?: throw ProblemException("That isn't a Rockgel invite link. Copy the whole link and try again.")
        if (link.server == null) {
            throw ProblemException("Joining a Wi-Fi-only team comes in a later update of Rockgel.")
        }
        // Partners, the coordinator and vendors join with an account (R12.1a); viewers without.
        val account = if (link.needsAccount) {
            val signedIn = accounts.account.value
            if (signedIn != null && signedIn.server != link.server) {
                // An account stays on its server, and a team is on one server (R11.11d).
                throw ProblemException(
                    "This invite is for a team on ${hostOf(link.server)}, but your account is on " +
                            "${hostOf(signedIn.server)}. Sign out, then sign in or create an account on " +
                            "${hostOf(link.server)}."
                )
            }
            signedIn ?: throw ProblemException("This invite is for a ${roleWord(link.role)}: sign in or create an account first.")
        } else {
            null
        }
        if (account != null) {
            // The copy here may be out of date: the team may have been left, or joined, on another device.
            val fresh = Accounts.refreshKeyring(account)
            if (fresh !== account) accounts.saveAccount(fresh)
            if (fresh.keyring.teams.isNotEmpty()) {
                scope.launch { adoptKeyring(fresh) } // after this step: the team comes to this phone
                throw ProblemException("Your account is already in a wedding team, so it's being added to this phone.")
            }
        }
        val pending = try {
            GroupJoin.start(link, name?.trim()?.takeIf { it.isNotEmpty() } ?: plan.myName(), plan.deviceId(), account)
        } catch (e: ServerException) {
            if (e.isGone) throw ProblemException(GONE_INVITE)
            throw e
        }
        store.savePendingJoin(pending)
    }

    /** Checks whether the inviter answered; on approval, saves the group and syncs. */
    fun checkJoin() = launchStep { pollJoin() }

    private suspend fun pollJoin() {
        val pending = store.pendingJoin.value ?: return
        when (val progress = GroupJoin.poll(pending)) {
            GroupJoin.Progress.Waiting -> Unit
            GroupJoin.Progress.Gone -> {
                GroupJoin.abandon(pending)
                store.savePendingJoin(null)
                throw ProblemException(GONE_INVITE)
            }
            is GroupJoin.Progress.Approved -> {
                store.saveGroup(progress.state)
                store.savePendingJoin(null)
                GroupJoin.confirm(pending)
                keepInKeyring()
                // The snapshot is waiting in the member's inbox.
                syncOnce()
            }
        }
    }

    /** Gives up on a join that is waiting. */
    fun cancelJoin() = launchStep {
        val pending = store.pendingJoin.value ?: return@launchStep
        GroupJoin.abandon(pending)
        store.savePendingJoin(null)
    }

    // ---- Syncing (R11.4) ----

    /**
     * Syncs with the server. Where it can't be reached, such as at a venue
     * with no signal, the team's phones on the same Wi-Fi sync instead
     * (R13.3b), if the app may use the local network.
     */
    fun syncNow() = scope.launch {
        var offline = false
        step {
            try {
                syncOnce()
            } catch (e: IOException) {
                // A server that answered, or a signed-out device, isn't a reason to try Wi-Fi.
                if (e is ServerException || e is DeviceSignedOutException || !canUseWifi()) throw e
                offline = true
            }
            Unit
        }
        if (offline) {
            _status.update { it.copy(lastSyncChanges = null) }
            syncOverWifi(offline = true)
        }
    }

    // The team is gone from this phone: no more Wi-Fi syncs with it, and its envelopes go.
    private fun forgetTeamHere() {
        teamWifi.stop()
        store.clearGroup()
        runCatching { clearLog() }
    }

    @Synchronized
    private fun clearLog() {
        (openLog?.second ?: EnvelopeLog(logDir)).clear()
    }

    // ---- Wi-Fi sync with the team (R13), no pairing ----

    private val teamWifi = TeamWifiSync(context, scope, plan) { currentClient()?.takeIf { !it.state.removed } }

    /** What a Wi-Fi sync with the team is doing. */
    val wifiStatus: StateFlow<TeamWifiStatus> = teamWifi.status

    /** True if this app may use the local network (asked for on Android 17+). */
    fun canUseWifi(): Boolean = SyncManager.getInstance(context).hasNetworkPermission()

    /**
     * Looks for the team's phones on this Wi-Fi for up to a minute, and
     * syncs with each that is syncing too (R13.3). The others tap Sync over
     * Wi-Fi, or Sync now with no signal, at about the same time.
     */
    fun syncOverWifi(offline: Boolean = false) {
        if (store.group.value?.removed != false) return
        teamWifi.start(offline) { result ->
            if (result is TeamWifiStatus.Done) {
                // A new group secret received over Wi-Fi goes into the keyring, once the server can be reached.
                runCatching { steps.withLock { keepInKeyring() } }
                if (result.applied > 0) _status.update { it.copy(lastSyncChanges = result.applied) }
            }
        }
    }

    fun stopWifiSync() = teamWifi.stop()

    fun dismissWifiResult() = teamWifi.dismiss()

    // ---- The team cloud's backups (R11.7f, R11.7g) ----

    /** One of the team cloud's daily backups, and whether this phone has the key to open it. */
    data class TeamBackup(val backup: CloudApi.CloudBackup, val canOpen: Boolean)

    /**
     * The team cloud's backups, newest first; empty with no team or none
     * yet. Throws if the server can't be reached.
     */
    suspend fun cloudBackups(): List<TeamBackup> = withContext(Dispatchers.IO) {
        val client = currentClient()?.takeIf { !it.state.removed && it.state.roster.isNotEmpty() }
            ?: return@withContext emptyList()
        client.cloudBackups().map { TeamBackup(it, client.canOpen(it)) }
    }

    /** True if this phone's member may restore a backup for the team: partners only (R11.7f). */
    fun canRestoreBackups(): Boolean = store.group.value?.let { !it.removed && it.role == Role.Partner } == true

    /**
     * Restores [backup] for the whole team (R11.7f), after the user
     * confirmed. Problems show as the sharing status's problem.
     *
     * @return true if it was restored.
     */
    suspend fun restoreBackup(backup: CloudApi.CloudBackup): Boolean {
        val ok = step {
            val client = currentClient() ?: throw ProblemException("Join a wedding team first.")
            client.restoreBackup(backup, plan)
            keepInKeyring()
        }
        if (ok) _status.update { it.copy(notice = "The plan was restored from the backup of ${backup.day} for the whole team.") }
        return ok
    }

    // Says once that a partner restored the plan from a backup.
    private suspend fun noticeRestore() {
        val day = currentClient()?.takeRestoredDay() ?: return
        _status.update { it.copy(notice = "A partner restored the plan from the backup of $day.") }
    }

    private suspend fun syncOnce() {
        val client = currentClient() ?: return
        val result = try {
            client.sync(plan)
        } catch (e: DeviceSignedOutException) {
            accounts.onSignedOutElsewhere()
            throw e
        }
        _status.update { it.copy(lastSyncChanges = result.applied) }
        noticeRestore()
        keepInKeyring()
    }

    /** For [GroupSyncWorker]: one sync, without touching the screen's problem line. */
    suspend fun syncInBackground(): Boolean {
        if (store.group.value == null) return true
        return steps.withLock {
            try {
                currentClient()?.sync(plan)
                noticeRestore()
                keepInKeyring()
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: DeviceSignedOutException) {
                accounts.onSignedOutElsewhere()
                false
            } catch (e: Exception) {
                false
            }
        }
    }

    /** A sync soon, in the background, e.g. after signing out another device. */
    fun syncSoon() {
        scope.launch { syncInBackground() }
    }

    // ---- The account's keyring (docs/sync-protocol.md, "The keyring") ----

    /**
     * Keeps the account's keyring in step with the team: adds the team, or
     * its new group secret, and finds out whether the member left the team
     * on another device, which leaves it here too.
     */
    private suspend fun keepInKeyring() {
        val client = currentClient() ?: return
        val state = client.state
        val account = accounts.account.value ?: return
        if (state.accountId == null || state.accountId != account.accountId || state.removed) return
        val inKeyring = account.keyring.team(state.group.server, state.myId)
        val earlierDiffer = state.role == Role.Partner && inKeyring != null &&
                inKeyring.earlierSecrets.map { it.epoch }.toSet() != state.earlierSecrets.map { it.epoch }.toSet()
        if (!state.inKeyring || inKeyring == null || inKeyring.epoch < state.epoch || inKeyring.role != state.role ||
            (inKeyring.epoch == state.epoch && earlierDiffer)
        ) {
            if (state.inKeyring && inKeyring == null) {
                // Taken out of the keyring: check the server's copy before writing it back.
                val fresh = Accounts.refreshKeyring(account)
                accounts.saveAccount(fresh)
                if (fresh.keyring.team(state.group.server, state.myId) == null) return leftElsewhere(client)
            }
            val updated = Accounts.updateKeyring(accounts.account.value ?: return) { it.withTeam(state.keyringTeam()) }
            accounts.saveAccount(updated)
            if (!state.inKeyring) client.edit { it.copy(inKeyring = true) }
            return
        }
        // Another device may have left the team, or moved it on.
        val fresh = Accounts.refreshKeyring(account)
        if (fresh !== account) accounts.saveAccount(fresh)
        if (fresh.keyring.team(state.group.server, state.myId) == null) leftElsewhere(client)
    }

    // The member left the team on another device: this one forgets it too ("Leaving").
    private suspend fun leftElsewhere(client: GroupClient) {
        client.edit { it.copy(removed = true, endReason = EndReason.Left) }
        forgetTeamHere()
        this.client = null
        _status.value = SharingStatus(notice = "You left the wedding team on another device. The plan stays on this phone.")
    }

    /**
     * After signing in: a team the account is already in comes to this
     * device ("Signing in on a new device", R12.4b). It tells the team, and
     * the plan follows in a snapshot.
     */
    suspend fun adoptKeyring(account: AccountState) {
        steps.withLock {
            if (store.group.value != null || store.pendingJoin.value != null) return
            val team = account.keyring.teams.firstOrNull { it.server == account.server } ?: return
            store.saveGroup(GroupClient.fromKeyring(account, team))
            runCatching { withContext(Dispatchers.IO) { currentClient()?.sync(plan) } }
        }
    }

    /**
     * A device signed in before its account joined a team gets the team
     * when the app next opens: the keyring is read again while this device
     * has no team (R12.4b).
     */
    private fun checkKeyring() {
        val account = accounts.account.value ?: return
        if (store.group.value != null || store.pendingJoin.value != null) return
        scope.launch {
            val fresh = try {
                withContext(Dispatchers.IO) { Accounts.refreshKeyring(account) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ServerException) {
                if (e.isUnauthorized) accounts.onSignedOutElsewhere()
                return@launch
            } catch (e: Exception) {
                return@launch // offline, or unreadable: tried again next time
            }
            if (fresh !== account) accounts.saveAccount(fresh)
            adoptKeyring(fresh)
        }
    }

    /** Signed out or deleted: forget the account's team on this device; the plan stays. */
    suspend fun forgetAccountTeam() {
        val state = store.group.value ?: return
        if (state.accountId == null) return
        forgetTeamHere()
        client = null
        _status.value = SharingStatus()
    }

    /** Removes a member from the team, with a new group secret (R11.6f). Partners only. */
    fun removeMember(memberId: String) = launchStep {
        currentClient()?.removeMember(memberId, plan)
    }

    /**
     * Leaves the team ("Leaving"), or, once this phone was removed, tidies
     * up: the server forgets this phone's inbox, and this phone forgets the
     * team's keys. The plan itself stays on the phone.
     */
    fun leaveGroup() = launchStep {
        val client = currentClient() ?: return@launchStep
        client.leave(plan)
        val state = client.state
        // Leaving on one device leaves on all of them: the team leaves the keyring.
        val account = accounts.account.value
        if (account != null && state.accountId == account.accountId && state.endReason != EndReason.SignedOut) {
            runCatching {
                accounts.saveAccount(Accounts.updateKeyring(account) { it.withoutTeam(state.group.server, state.myId) })
            }
        }
        forgetTeamHere()
        this.client = null
        _status.value = SharingStatus()
    }

    // ---- While a team screen is open ----

    /** How many screens that watch the team are open (see [onSharingScreenShown]). */
    private var screensWatching = 0

    /**
     * While a screen that watches the team is open (Wedding team, Sync, or
     * the onboarding Team step), checks every few seconds for a join request
     * (inviter) or an answer (joiner), so the code shows promptly, and syncs
     * about once a minute.
     *
     * Each screen calls this with true when it starts and false when it
     * stops. Screens are counted, because when one opens another (Sync, then
     * Wedding team) the new one can start before the old one stops: the
     * checks go on until the last of them stops.
     */
    @Synchronized
    fun onSharingScreenShown(shown: Boolean) {
        screensWatching = if (shown) screensWatching + 1 else (screensWatching - 1).coerceAtLeast(0)
        watching?.cancel()
        watching = null
        if (screensWatching == 0) return
        checkKeyring()
        watching = scope.launch {
            var round = 0
            while (isActive) {
                val waitingForAnswer = store.pendingJoin.value != null
                val hasInvites = store.group.value?.myInvites?.isNotEmpty() == true
                if (!_status.value.busy && (waitingForAnswer || hasInvites)) {
                    step(quiet = true) {
                        if (waitingForAnswer) pollJoin() else checkInvites()
                    }
                }
                // Changes from the others, about once a minute while looking.
                if (++round % 12 == 0 && !_status.value.busy && store.group.value != null) {
                    step(quiet = true) { syncOnce() }
                }
                delay(POLL_MS)
            }
        }
    }

    /**
     * The app came on screen: sync, unless it did within the last minute
     * (switching apps back and forth). Away from the wedding day, this is
     * when the plan syncs.
     */
    fun onAppVisible() {
        // Sign-ins waiting for this account's approval show when the app opens (R12.5).
        accounts.checkApprovals()
        checkKeyring()
        val state = store.group.value ?: return
        scope.launch { updateBackgroundSync() }
        if (state.removed) return
        if (System.currentTimeMillis() - state.lastSyncAt > VISIBLE_SYNC_AFTER_MS) {
            scope.launch { syncInBackground() }
        }
    }

    // ---- Background syncs, on the wedding day only ----

    /** The wedding day while in a team, or null: when to sync in the background. */
    private fun backgroundSyncDay(): Flow<LocalDate?> =
        combine(
            store.group.map { it != null && !it.removed },
            preferences.profile.map { it.weddingDate }
        ) { inTeam, date -> if (inTeam) date else null }
            .distinctUntilChanged()

    /** True if today is the wedding day and this phone is in a team. */
    suspend fun isWeddingDay(): Boolean = backgroundSyncDay().first() == LocalDate.now()

    /** Starts, moves or stops the background syncs for today's date. */
    suspend fun updateBackgroundSync() {
        GroupSyncWorker.planFor(context, backgroundSyncDay().first())
    }

    init {
        // Joining, leaving, and a new wedding date (from the team too).
        scope.launch {
            backgroundSyncDay().collect { GroupSyncWorker.planFor(context, it) }
        }
    }

    private class ProblemException(message: String) : Exception(message)

    private fun describe(e: Exception): String = when (e) {
        is ProblemException -> e.message.orEmpty()
        is InviteNotAllowedException -> when (e.reason) {
            InviteNotAllowedException.Reason.RoleFull ->
                "That role is full: a wedding team has two partners and one coordinator, counting open invites."
            InviteNotAllowedException.Reason.NotAllowed -> "Only the couple can invite people to this role."
            InviteNotAllowedException.Reason.NotYetSupported -> "That comes in a later update of Rockgel."
        }
        is UnknownFormatException -> "Update Rockgel to keep syncing."
        is DeviceSignedOutException -> "This phone was signed out of your account. The plan stays on this phone."
        is CloudRestoreException -> when (e.reason) {
            CloudRestoreException.Reason.NoKey ->
                "This phone no longer has the key for that backup. It's from before someone left the team."
            CloudRestoreException.Reason.Unreadable ->
                "That backup couldn't be read or checked, so the plan wasn't changed."
        }
        is ServerException -> when {
            e.isTooManyRequests -> "The server is busy. Try again in a minute."
            e.isGone -> GONE_INVITE
            e.status == 507 -> "The server is full. Try again later."
            e.status >= 500 -> "The server had a problem. Try again later."
            else -> "The server refused that (error ${e.status})."
        }
        is IOException -> "Couldn't reach the server. Check your internet connection."
        is GroupProtocolException -> "Something sent from another phone couldn't be read."
        else -> "Something went wrong: ${e.message ?: e.javaClass.simpleName}"
    }

    private fun hostOf(server: String?): String =
        server?.let(::serverHost) ?: "another server"

    private fun roleWord(role: Role): String = when (role) {
        Role.Partner -> "partner"
        Role.Coordinator -> "Day-of Coordinator"
        Role.Viewer -> "viewer"
        Role.Vendor -> "vendor"
    }

    companion object {
        /** The Rockgel project's own server (R11.11a). */
        const val DEFAULT_SERVER = "https://rockgel.ej6612.dev"

        private const val GONE_INVITE = "That invite was declined, cancelled, used or has expired. Ask for a new one."
        private const val POLL_MS = 5_000L
        private const val VISIBLE_SYNC_AFTER_MS = 60_000L

        @Volatile
        private var instance: GroupSyncManager? = null

        fun getInstance(context: Context): GroupSyncManager =
            instance ?: synchronized(this) {
                instance ?: GroupSyncManager(context.applicationContext).also { instance = it }
            }
    }
}
