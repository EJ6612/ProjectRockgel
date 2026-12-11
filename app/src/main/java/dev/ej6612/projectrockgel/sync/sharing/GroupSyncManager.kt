package dev.ej6612.projectrockgel.sync.sharing

import android.content.Context
import dev.ej6612.projectrockgel.data.local.AppDatabase
import dev.ej6612.projectrockgel.data.preferences.UserPreferencesRepository
import dev.ej6612.projectrockgel.sync.SyncEngine
import dev.ej6612.projectrockgel.sync.group.CloudApi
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
import java.io.IOException
import java.time.LocalDate
import kotlin.coroutines.cancellation.CancellationException

/**
 * What the Sharing screen shows besides the group itself.
 *
 * @property busy a step is under way (creating, inviting, approving, syncing…).
 * @property problem the last step's problem, in words for the user; null if none.
 * @property invites where each of this phone's invites is up to, by invite id.
 */
data class SharingStatus(
    val busy: Boolean = false,
    val problem: String? = null,
    val invites: Map<String, GroupClient.InviteProgress> = emptyMap(),
    val lastSyncChanges: Int? = null
)

/**
 * Sharing the plan with the wedding team through the Rockgel server (SRS
 * R11): creating a group, inviting, joining and syncing. One per app, for
 * the Sharing screen and the wedding-day background job ([GroupSyncWorker]).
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

    // One step at a time: the group's state is saved after every server call.
    private val steps = Mutex()
    private var client: GroupClient? = null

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

    private fun clientFor(state: GroupState): GroupClient =
        client?.takeIf { it.state.myId == state.myId && it.state.group == state.group }
            ?: GroupClient(state, save = store::saveGroup).also { client = it }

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

    fun dismissProblem() = _status.update { it.copy(problem = null) }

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

    /** Creates a server-first group on [server], with this phone as its first partner. */
    fun createGroup(server: String = DEFAULT_SERVER) = launchStep {
        if (store.group.value != null) return@launchStep
        checkServer(server)
        val name = plan.myName()
        val state = GroupClient.createServerGroup(
            server = server,
            memberId = plan.memberId(),
            name = name,
            // This phone's plan so far reaches joiners in their snapshot.
            sentUpToSeq = database.syncDao().latestSeq()
        )
        store.saveGroup(state)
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
        return InviteLink(state.group.server, mine.inviteSecret).toLink()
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
        val pending = try {
            GroupJoin.start(link, name?.trim()?.takeIf { it.isNotEmpty() } ?: plan.myName(), plan.memberId())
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
                // The snapshot is waiting in this phone's inbox.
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

    fun syncNow() = launchStep { syncOnce() }

    private suspend fun syncOnce() {
        val client = currentClient() ?: return
        val result = client.sync(plan)
        _status.update { it.copy(lastSyncChanges = result.applied) }
    }

    /** For [GroupSyncWorker]: one sync, without touching the screen's problem line. */
    suspend fun syncInBackground(): Boolean {
        if (store.group.value == null) return true
        return steps.withLock {
            try {
                currentClient()?.sync(plan)
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
        }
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
        store.clearGroup()
        this.client = null
        _status.value = SharingStatus()
    }

    // ---- While the Sharing screen is open ----

    /**
     * While the Sharing screen is open, checks every few seconds for a join
     * request (inviter) or an answer (joiner), so the code shows promptly.
     */
    fun onSharingScreenShown(shown: Boolean) {
        watching?.cancel()
        if (!shown) return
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
