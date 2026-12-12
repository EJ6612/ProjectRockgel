// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.backup

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.ej6612.projectrockgel.data.preferences.AutoBackupFrequency
import dev.ej6612.projectrockgel.data.preferences.UserPreferencesRepository
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

/**
 * Automatic backups (SRS R10.6): every day or week, writes a backup into the
 * folder the user chose, and deletes the oldest automatic ones so only the
 * newest [KEEP_COUNT] stay.
 *
 * The folder can belong to any app that offers one through Android's file
 * picker, including cloud storage apps, which then upload the file
 * themselves. This app only ever writes a file.
 *
 * Run by Android's WorkManager, which keeps the schedule across restarts.
 */
class AutoBackupWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val preferences = UserPreferencesRepository.getInstance(applicationContext)
        val settings = preferences.backupPreferences.first()
        val folder = settings.autoBackupFolder?.let(Uri::parse)
        if (folder == null || settings.autoBackupFrequency == AutoBackupFrequency.Off) {
            return Result.success()
        }

        var file: Uri? = null
        return try {
            val now = Instant.now().truncatedTo(ChronoUnit.SECONDS)
            file = createFile(folder, autoBackupFileName(now))
            BackupRepository.getInstance(applicationContext).writeBackup(file)
            file = null // written: keep it
            // Tidying up is best effort: the new backup is already saved.
            runCatching { deleteOldBackups(folder) }
            preferences.recordAutoBackup(succeededAt = now.toString())
            Result.success()
        } catch (e: CancellationException) {
            deleteUnfinished(file)
            throw e // Android stopped the work; it runs again later.
        } catch (e: Exception) {
            deleteUnfinished(file)
            // e.g. the folder was deleted, or access to it was taken away.
            // Shown on the Backup screen; the next scheduled run tries again.
            preferences.recordAutoBackup(succeededAt = null)
            Result.failure()
        }
    }

    /**
     * Deletes a backup file that wasn't finished, so a broken file isn't
     * left in the folder (where it would also count as one of the kept ones).
     */
    private fun deleteUnfinished(file: Uri?) {
        file ?: return
        runCatching { DocumentsContract.deleteDocument(applicationContext.contentResolver, file) }
    }

    /** Makes a new, empty .zip file in the tree [folder]. */
    private fun createFile(folder: Uri, name: String): Uri {
        val folderDocument = DocumentsContract.buildDocumentUriUsingTree(
            folder, DocumentsContract.getTreeDocumentId(folder)
        )
        return DocumentsContract.createDocument(
            applicationContext.contentResolver, folderDocument, ZIP_MIME_TYPE, name
        ) ?: error("Couldn't create $name")
    }

    /**
     * Deletes all but the newest [KEEP_COUNT] automatic backups in [folder].
     * Only files named like ours are touched; the date in the name sorts them.
     */
    private fun deleteOldBackups(folder: Uri) {
        val resolver = applicationContext.contentResolver
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(
            folder, DocumentsContract.getTreeDocumentId(folder)
        )
        val ours = mutableListOf<Pair<String, String>>() // name to document ID
        resolver.query(
            children,
            arrayOf(
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_DOCUMENT_ID
            ),
            null, null, null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(0) ?: continue
                if (AUTO_FILE_NAME.matches(name)) ours += name to cursor.getString(1)
            }
        }

        ours.sortedByDescending { it.first }.drop(KEEP_COUNT).forEach { (_, documentId) ->
            runCatching {
                DocumentsContract.deleteDocument(
                    resolver, DocumentsContract.buildDocumentUriUsingTree(folder, documentId)
                )
            }
        }
    }

    companion object {
        /** The unique name the schedule is kept under. */
        const val WORK_NAME = "auto_backup"
        private const val ZIP_MIME_TYPE = "application/zip"

        /** How many automatic backups to keep in the folder. */
        const val KEEP_COUNT = 5

        private val FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC)
        private val AUTO_FILE_NAME = Regex("""rockgel-auto-backup-\d{8}-\d{6}\.zip""")

        /** e.g. "rockgel-auto-backup-20261206-153000.zip" (UTC, so names sort by time). */
        fun autoBackupFileName(time: Instant): String =
            "rockgel-auto-backup-${FILE_TIME.format(time)}.zip"

        /**
         * Starts, changes or stops the schedule to match [frequency]. Call
         * whenever the setting or the folder changes. Keeps the same schedule
         * if nothing changed.
         */
        fun schedule(context: Context, frequency: AutoBackupFrequency, hasFolder: Boolean) {
            val workManager = WorkManager.getInstance(context)
            val days = when (frequency) {
                AutoBackupFrequency.Daily -> 1L
                AutoBackupFrequency.Weekly -> 7L
                AutoBackupFrequency.Off -> 0L
            }
            if (days == 0L || !hasFolder) {
                workManager.cancelUniqueWork(WORK_NAME)
                return
            }
            val request = PeriodicWorkRequestBuilder<AutoBackupWorker>(days, TimeUnit.DAYS).build()
            workManager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }
}
