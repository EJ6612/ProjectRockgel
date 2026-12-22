// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.viewmodel

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ej6612.projectrockgel.data.preferences.UserPreferencesRepository
import dev.ej6612.projectrockgel.sync.group.AccountState
import dev.ej6612.projectrockgel.sync.group.GroupState
import dev.ej6612.projectrockgel.sync.group.InviteLink
import dev.ej6612.projectrockgel.sync.group.PendingJoin
import dev.ej6612.projectrockgel.sync.group.Role
import dev.ej6612.projectrockgel.sync.sharing.AccountManager
import dev.ej6612.projectrockgel.sync.sharing.GroupSyncManager
import dev.ej6612.projectrockgel.sync.sharing.SharingStatus
import dev.ej6612.projectrockgel.sync.sharing.TeamWifiStatus
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** Drives the Sharing screen. The work itself is done by [GroupSyncManager]. */
class SharingViewModel(application: Application) : ViewModel() {

    private val manager = GroupSyncManager.getInstance(application)
    private val accounts = AccountManager.getInstance(application)

    /** The account this device is signed in to, or null: partners and the coordinator need one (R12.1a). */
    val account: StateFlow<AccountState?> = accounts.account

    val group: StateFlow<GroupState?> = manager.group
    val pendingJoin: StateFlow<PendingJoin?> = manager.pendingJoin
    val status: StateFlow<SharingStatus> = manager.status

    /** An invite link opened from outside the app, waiting to be used. */
    val incomingLink: StateFlow<String?> = manager.incomingLink

    /** This phone's own name, which the join box starts with. */
    val yourName: StateFlow<String> = UserPreferencesRepository.getInstance(application).profile
        .map { it.yourName }
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")

    fun createGroup() = manager.createGroup()

    /** True if joining with [link] needs this device to sign in first. */
    fun needsAccountFor(link: String): Boolean = InviteLink.parse(link)?.let(accounts::needsAccountFor) ?: false

    /** Before signing in to join with [link]: the account goes on the invite's server (R11.11d). */
    fun signInFor(link: String) {
        InviteLink.parse(link)?.let(accounts::useServerOf)
    }
    fun createInvite(role: Role) = manager.createInvite(role)
    fun inviteLink(inviteId: String): String? = manager.inviteLink(inviteId)
    fun approve(inviteId: String) = manager.approve(inviteId)
    fun decline(inviteId: String) = manager.decline(inviteId)
    fun cancelInvite(inviteId: String) = manager.cancelInvite(inviteId)

    /** Asks to join with [link]; [name] is shown to the inviter (null for the profile's name). */
    fun join(link: String, name: String? = null) {
        manager.incomingLinkUsed()
        manager.startJoin(link, name)
    }

    fun checkJoin() = manager.checkJoin()

    fun cancelJoin() = manager.cancelJoin()
    fun syncNow() {
        manager.syncNow()
    }

    /** Wi-Fi sync with the team's phones nearby, with no pairing (SRS R13). */
    val wifiStatus: StateFlow<TeamWifiStatus> = manager.wifiStatus
    fun syncOverWifi() = manager.syncOverWifi()
    fun stopWifiSync() = manager.stopWifiSync()
    fun dismissWifiResult() = manager.dismissWifiResult()
    fun removeMember(memberId: String) = manager.removeMember(memberId)
    fun leaveGroup() = manager.leaveGroup()
    suspend fun othersInWaitingTeam(): List<String>? = manager.othersInWaitingTeam()
    fun startTeamAgain() = manager.startTeamAgain()
    fun dismissProblem() = manager.dismissProblem()
    fun screenShown(shown: Boolean) = manager.onSharingScreenShown(shown)
}

class SharingViewModelFactory(private val application: Application) : ViewModelProvider.Factory {

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(SharingViewModel::class.java)) {
            return SharingViewModel(application) as T
        }

        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
