// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.backup

import android.content.Context
import dev.ej6612.projectrockgel.data.preferences.UserPreferencesRepository
import dev.ej6612.projectrockgel.sync.group.AccountState
import dev.ej6612.projectrockgel.sync.group.CloudApi
import dev.ej6612.projectrockgel.sync.group.GroupCrypto
import dev.ej6612.projectrockgel.sync.group.ServerException
import dev.ej6612.projectrockgel.sync.group.serverHost
import dev.ej6612.projectrockgel.sync.sharing.AccountManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.IOException
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.coroutines.cancellation.CancellationException

/**
 * Cloud backups (SRS R11.7): backups of the whole app kept on the server of
 * the signed-in account, so a new phone can get the plan back by signing in
 * and restoring one.
 *
 * The plan itself never reaches the server readably. Each backup is the usual
 * backup file (docs/backup-format.md), encrypted on this phone with the
 * account's backup key from its keyring, which the server never has (R11.7h).
 * The server keeps the account's newest three (R11.9a).
 *
 * Every call needs a signed-in account; a 401 means this phone was signed
 * out elsewhere, which [AccountManager] is told about.
 */
class CloudBackupRepository private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val accounts = AccountManager.getInstance(appContext)
    private val backups = BackupRepository.getInstance(appContext)
    private val preferences = UserPreferencesRepository.getInstance(appContext)

    /**
     * Backs up everything to the account's server now, and records the result.
     *
     * @throws CloudBackupException with a message for the user.
     */
    suspend fun backUpNow(): CloudApi.BackupInfo = withContext(Dispatchers.IO) {
        val account = signedIn()
        try {
            val file = backups.cloudBackup(backupKey(account))
            if (file.size > CloudApi.MAX_BACKUP_BYTES) {
                throw CloudBackupException("Your plan is too large for a cloud backup. Back up to a file instead.")
            }
            val info = call(account) { it.uploadBackup(account.key, file, BACKUP_FORMAT_VERSION) }
            preferences.recordCloudBackup(succeededAt = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString())
            info
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            preferences.recordCloudBackup(succeededAt = null)
            throw e as? CloudBackupException ?: CloudBackupException("Couldn't make the cloud backup. Try again later.", e)
        }
    }

    /** The account's cloud backups, newest first. */
    suspend fun list(): List<CloudApi.BackupInfo> = withContext(Dispatchers.IO) {
        val account = signedIn()
        call(account) { it.listBackups(account.key) }
    }

    /**
     * Downloads one backup and reads it, without changing anything. It is then
     * restored like a file (SRS R11.7c): [BackupRepository.decode] opens it with
     * the account's key.
     *
     * @throws RestoreException if it isn't a backup this app can read.
     */
    suspend fun open(id: String): OpenedBackup = withContext(Dispatchers.IO) {
        val account = signedIn()
        val (bytes, _) = call(account) { it.downloadBackup(account.key, id) }
        BackupArchive.read(ByteArrayInputStream(bytes))
    }

    /** Deletes all of the account's cloud backups (SRS R11.7d). */
    suspend fun deleteAll() = withContext(Dispatchers.IO) {
        val account = signedIn()
        call(account) { it.deleteAllBackups(account.key) }
    }

    private fun signedIn(): AccountState =
        accounts.account.value ?: throw CloudBackupException("Sign in to your account to use cloud backups.")

    private fun backupKey(account: AccountState): ByteArray =
        GroupCrypto.unb64(account.keyring.backupKey, BACKUP_KEY_BYTES)

    /** Runs one server call, turning its errors into messages for the user. */
    private fun <T> call(account: AccountState, block: (CloudApi) -> T): T = try {
        block(CloudApi(account.server))
    } catch (e: ServerException) {
        when {
            e.isUnauthorized -> {
                accounts.onSignedOutElsewhere()
                throw CloudBackupException("This phone was signed out of your account. Sign in again to use cloud backups.", e)
            }
            e.status == 404 -> throw CloudBackupException("That backup is no longer on the server.", e)
            e.status == 413 -> throw CloudBackupException("Your plan is too large for a cloud backup. Back up to a file instead.", e)
            e.status == 507 -> throw CloudBackupException("The server is full right now. Try again later.", e)
            e.isTooManyRequests -> throw CloudBackupException("Too many tries. Wait a minute, then try again.", e)
            else -> throw CloudBackupException("The server couldn't do that (${e.status}). Try again later.", e)
        }
    } catch (e: CloudBackupException) {
        throw e
    } catch (e: IOException) {
        throw CloudBackupException("Couldn't reach ${serverHost(account.server)}. Check your connection and try again.", e)
    } catch (e: IllegalArgumentException) {
        // An answer that isn't what the API describes, e.g. JSON that doesn't parse.
        throw CloudBackupException("${serverHost(account.server)} gave an answer this app couldn't read. Try again later.", e)
    }


    companion object {
        private const val BACKUP_KEY_BYTES = 32

        @Volatile
        private var instance: CloudBackupRepository? = null

        fun getInstance(context: Context): CloudBackupRepository =
            instance ?: synchronized(this) {
                instance ?: CloudBackupRepository(context).also { instance = it }
            }

        /** The signed-in account's backup key, which opens its cloud backups; null if signed out. */
        fun accountBackupKey(context: Context): ByteArray? =
            AccountManager.getInstance(context).account.value?.let { GroupCrypto.unb64(it.keyring.backupKey, BACKUP_KEY_BYTES) }
    }
}

/** A cloud backup step failed; [message] says why, for the user. */
class CloudBackupException(message: String, cause: Throwable? = null) : Exception(message, cause)
