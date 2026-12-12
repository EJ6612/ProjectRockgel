// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.viewmodel

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ej6612.projectrockgel.data.preferences.UserPreferencesRepository
import dev.ej6612.projectrockgel.sync.group.AccountState
import dev.ej6612.projectrockgel.sync.sharing.AccountManager
import dev.ej6612.projectrockgel.sync.sharing.AccountStatus
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** Drives the account screens (SRS R12). The work itself is done by [AccountManager]. */
class AccountViewModel(application: Application) : ViewModel() {

    private val manager = AccountManager.getInstance(application)

    val account: StateFlow<AccountState?> = manager.account
    val status: StateFlow<AccountStatus> = manager.status
    val defaultDeviceName: String get() = manager.defaultDeviceName
    val server: String get() = manager.server

    /** The server to sign in to while signed out (R11.11a). */
    val chosenServer: StateFlow<String> = manager.chosenServer

    /** True while cloud backup is on (SRS R11.7): the account then holds a copy of the plan. */
    val cloudBackupOn: StateFlow<Boolean> = UserPreferencesRepository.getInstance(application).backupPreferences
        .map { it.cloudBackupOn }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    fun loadServerInfo() = manager.loadServerInfo()
    fun chooseServer(address: String) = manager.chooseServer(address)
    fun useDefaultServer() = manager.useDefaultServer()
    fun createAccount(username: String, password: String, deviceName: String) =
        manager.createAccount(username, password, deviceName)
    fun signIn(username: String, secret: String, recovery: Boolean, deviceName: String) =
        manager.signIn(username, secret, recovery, deviceName)
    fun cancelSignIn() = manager.cancelSignIn()
    fun recoveryCodeSaved() = manager.recoveryCodeSaved()
    fun setNewPassword(password: String) = manager.setNewPassword(password)
    fun refresh() = manager.refresh()
    fun answerApproval(id: String, approve: Boolean) = manager.answerApproval(id, approve)
    fun renameDevice(name: String) = manager.renameDevice(name)
    fun signOutDevice(id: String, password: String) = manager.signOutDevice(id, password)
    fun setRequireApproval(on: Boolean, password: String?) = manager.setRequireApproval(on, password)
    fun changePassword(current: String, new: String) = manager.changePassword(current, new)
    fun newRecoveryCode(password: String) = manager.newRecoveryCode(password)
    fun signOut() = manager.signOut()
    fun deleteAccount(password: String) = manager.deleteAccount(password)
    fun dismissProblem() = manager.dismissProblem()
}

class AccountViewModelFactory(private val application: Application) : ViewModelProvider.Factory {

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(AccountViewModel::class.java)) {
            return AccountViewModel(application) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
