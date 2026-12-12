// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.backup

import android.content.Context
import android.database.SQLException
import android.net.Uri
import dev.ej6612.projectrockgel.data.local.AppDatabase
import dev.ej6612.projectrockgel.data.local.dao.DatabaseContents
import dev.ej6612.projectrockgel.data.preferences.UserPreferencesRepository
import dev.ej6612.projectrockgel.data.preferences.UserProfile
import dev.ej6612.projectrockgel.data.preferences.WeddingColour
import dev.ej6612.projectrockgel.ui.theme.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream
import java.time.Instant
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit

/**
 * Makes and restores backups (SRS R10): gathers everything in the app into a
 * backup file, and puts a backup's contents back.
 *
 * Files only go where the user sends them (a file they pick, or a folder
 * they chose for automatic backups), through Android's file picker. Cloud
 * backups, which the user turns on, go to their account's server through
 * [CloudBackupRepository], encrypted with the account's backup key (SRS R11.7).
 */
class BackupRepository(context: Context) {

    private val appContext = context.applicationContext
    private val database = AppDatabase.getInstance(appContext)
    private val preferences = UserPreferencesRepository.getInstance(appContext)
    private val codeStore = RecoveryCodeStore(appContext)

    /** This phone's recovery code, made the first time it is needed. */
    suspend fun recoveryCode(): String = withContext(Dispatchers.IO) { codeStore.getOrCreate() }

    /**
     * Writes a backup of everything to [output], encrypted if the user has
     * encryption on (the default). Closes [output].
     */
    suspend fun writeBackup(output: OutputStream) = withContext(Dispatchers.IO) {
        val encrypt = preferences.backupPreferences.first().encrypt
        val data = collectData()
        output.use {
            BackupArchive.write(
                output = it,
                data = data,
                appVersion = appVersion(),
                createdAt = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString(),
                recoveryCode = if (encrypt) codeStore.getOrCreate() else null
            )
        }
    }

    /**
     * A backup of everything for the cloud, encrypted with the account's
     * [backupKey] whether or not file backups are encrypted (SRS R11.7h).
     */
    suspend fun cloudBackup(backupKey: ByteArray): ByteArray = withContext(Dispatchers.IO) {
        val data = collectData()
        java.io.ByteArrayOutputStream().also {
            BackupArchive.write(
                output = it,
                data = data,
                appVersion = appVersion(),
                createdAt = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString(),
                recoveryCode = null,
                accountKey = backupKey
            )
        }.toByteArray()
    }

    /** Writes a backup to the file at [uri] (from the system's "save as" picker). */
    suspend fun writeBackup(uri: Uri) = withContext(Dispatchers.IO) {
        val output = appContext.contentResolver.openOutputStream(uri, "wt")
            ?: throw IOException("Can't open $uri")
        writeBackup(output)
    }

    /**
     * Reads the backup file at [uri], without changing anything.
     *
     * @throws RestoreException if it isn't a backup this app can read.
     */
    suspend fun open(uri: Uri): OpenedBackup = withContext(Dispatchers.IO) {
        val input = try {
            appContext.contentResolver.openInputStream(uri)
        } catch (e: FileNotFoundException) {
            throw RestoreException(RestoreProblem.Damaged, e)
        } catch (e: SecurityException) {
            // The app that holds the file no longer lets us read it.
            throw RestoreException(RestoreProblem.Damaged, e)
        } ?: throw RestoreException(RestoreProblem.Damaged)
        input.use(BackupArchive::read)
    }

    /**
     * Reads an opened backup's data, trying this phone's own recovery code
     * if the user didn't type one (most backups are restored on the phone
     * that made them, or after the code was carried over).
     *
     * @param typedCode the code the user typed, or null to try the saved one.
     * @throws RestoreException with [RestoreProblem.WrongRecoveryCode] when a
     *   code is needed from the user.
     */
    suspend fun decode(backup: OpenedBackup, typedCode: String?): BackupData =
        withContext(Dispatchers.Default) {
            if (!backup.isEncrypted) return@withContext backup.decode(null)
            // A cloud backup opens with the signed-in account's backup key (SRS R11.7).
            if (backup.needsAccountKey) return@withContext backup.decode(null, CloudBackupRepository.accountBackupKey(appContext))
            val code = typedCode ?: withContext(Dispatchers.IO) { codeStore.read() }
            val data = backup.decode(code)
            // The typed code worked: use it from now on, so the user only has
            // one code to keep, and backups made here open with it too.
            // Best effort: the restore still goes ahead if it can't be saved.
            if (typedCode != null) withContext(Dispatchers.IO) { runCatching { codeStore.save(typedCode) } }
            data
        }

    /**
     * Replaces everything in the app with [data] (SRS R10.2).
     *
     * If anything in the data is broken, nothing is changed.
     * Reminders update by themselves: RockgelApplication watches the events.
     *
     * @param restoreProfile also restore the names and wedding date. Off during
     *   onboarding, which shows the restored details for the user to confirm.
     * @throws RestoreException with [RestoreProblem.Damaged] if the data doesn't fit together.
     */
    suspend fun restore(data: BackupData, restoreProfile: Boolean) = withContext(Dispatchers.IO) {
        val contents = try {
            DatabaseContents(
                categories = data.categories.map { it.toCategory() },
                events = data.events.map { it.toEvent() },
                vendors = data.vendors.map { it.toVendor() },
                checklists = data.checklists.map { it.toChecklist() },
                checklistItems = data.checklistItems.map { it.toItem() },
                checklistDates = data.checklistDates.map { it.toChecklistDate() },
                eventVendorLinks = data.eventVendorLinks.map { it.toCrossRef() },
                eventChecklistLinks = data.eventChecklistLinks.map { it.toCrossRef() },
                vendorChecklistLinks = data.vendorChecklistLinks.map { it.toCrossRef() }
            )
        } catch (e: DateTimeParseException) {
            throw RestoreException(RestoreProblem.Damaged, e)
        }

        try {
            database.backupDao().replaceAll(contents)
        } catch (e: SQLException) {
            // e.g. a link to a checklist that isn't in the backup, or two rows with one ID.
            throw RestoreException(RestoreProblem.Damaged, e)
        }

        ThemeMode.entries.firstOrNull { it.name == data.settings.theme }
            ?.let { preferences.setThemeMode(it) }
        // Replaced like everything else: a backup from before wedding
        // colours (SRS S6) leaves none.
        preferences.replaceWeddingColours(
            colours = data.settings.weddingColours.mapNotNull { saved ->
                WeddingColour.parseHex(saved.color)?.let { WeddingColour(it, saved.name.take(WeddingColour.MAX_NAME_LENGTH)) }
            },
            accent = data.settings.accentColour?.let(WeddingColour::parseHex)
        )
        if (restoreProfile) preferences.updateProfile(data.profile.toProfile())
    }

    /** The profile saved in a backup, or null if its wedding date can't be read. */
    fun profileOf(data: BackupData): UserProfile? =
        runCatching { data.profile.toProfile() }.getOrNull()

    /** Everything in the app, ready to write. */
    private suspend fun collectData(): BackupData {
        val contents = database.backupDao().readAll()
        return BackupData(
            profile = preferences.profile.first().toBackup(),
            settings = BackupSettings(
                theme = preferences.themeMode.first().name,
                weddingColours = preferences.weddingColours.first().map { BackupWeddingColour(it.hex, it.name) },
                accentColour = preferences.accentColour.first()?.let(WeddingColour::toHex)
            ),
            categories = contents.categories.map { it.toBackup() },
            events = contents.events.map { it.toBackup() },
            vendors = contents.vendors.map { it.toBackup() },
            checklists = contents.checklists.map { it.toBackup() },
            checklistItems = contents.checklistItems.map { it.toBackup() },
            checklistDates = contents.checklistDates.map { it.toBackup() },
            eventVendorLinks = contents.eventVendorLinks.map { it.toBackup() },
            eventChecklistLinks = contents.eventChecklistLinks.map { it.toBackup() },
            vendorChecklistLinks = contents.vendorChecklistLinks.map { it.toBackup() }
        )
    }

    private fun appVersion(): String = runCatching {
        appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName
    }.getOrNull() ?: "unknown"

    companion object {
        @Volatile
        private var INSTANCE: BackupRepository? = null

        /** Returns the app-wide repository, creating it on first use. */
        fun getInstance(context: Context): BackupRepository =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: BackupRepository(context).also { INSTANCE = it }
            }
    }
}
