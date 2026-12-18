// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.ui.screens

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ej6612.projectrockgel.R
import dev.ej6612.projectrockgel.backup.BackupCrypto
import dev.ej6612.projectrockgel.data.preferences.AutoBackupFrequency
import dev.ej6612.projectrockgel.sync.group.CloudApi
import dev.ej6612.projectrockgel.sync.group.serverHost
import dev.ej6612.projectrockgel.ui.components.LocalCanEdit
import dev.ej6612.projectrockgel.viewmodel.BackupViewModel
import dev.ej6612.projectrockgel.viewmodel.CloudList
import dev.ej6612.projectrockgel.viewmodel.RestoreState
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Backup & restore (SRS R10), opened from the Sync screen.
 *
 * In an online wedding team, the team cloud comes first: the server keeps
 * the team's plan, encrypted with the team's key, and a backup of it each
 * day (SRS R11.7). Then the backups made on this phone.
 *
 * - Back up now: saves a .zip wherever the user picks (SRS R10.1).
 * - Encryption with a recovery code, on by default (SRS R10.5).
 * - Automatic backups to a folder the user picks, daily or weekly (SRS R10.6).
 * - Restore: replaces everything with a backup's contents (SRS R10.2, test T-R10),
 *   with a clear message for files that can't be used (SRS R10.4).
 * - The team cloud's daily backups (SRS R11.7f): a partner can restore one
 *   for the whole team; the others see the list.
 * - How to share a backup with someone else (SRS R10.7).
 *
 * Files only go where the user puts them, through Android's own file
 * picker. Only the team cloud, which comes with an online wedding team,
 * is on a server.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupScreen(viewModel: BackupViewModel, onBack: () -> Unit) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val group by viewModel.group.collectAsStateWithLifecycle()
    val folderName by viewModel.autoBackupFolderName.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    // Android's "save as" picker, for Back up now.
    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri -> uri?.let(viewModel::backUpTo) }

    // Android's folder picker, for automatic backups.
    val folderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri -> uri?.let(viewModel::setAutoBackupFolder) }

    // Android's file picker, for Restore. Any type is allowed, because cloud
    // apps don't always label .zip files the same way; the file is checked
    // when it is read.
    val restoreLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let(viewModel::startRestore) }

    var confirmRestore by rememberSaveable { mutableStateOf(false) }
    // The team cloud backup a partner tapped, until they confirm or cancel.
    var confirmCloudRestore by remember { mutableStateOf<CloudApi.CloudBackup?>(null) }

    // The team cloud's backups, listed again when the team changes.
    val teamServer = group?.takeIf { !it.removed }?.group?.server
    LaunchedEffect(teamServer, group?.epoch) { viewModel.loadCloudBackups() }

    LaunchedEffect(viewModel.message) {
        viewModel.message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.messageShown()
        }
    }

    // The restore is finished; the message says so.
    LaunchedEffect(viewModel.restoreState) {
        if (viewModel.restoreState is RestoreState.Restored) viewModel.restoreHandled()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Backup & restore") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Restoring changes the plan, which a viewer in a wedding team can't (SRS R11.1d).
            val canEdit = LocalCanEdit.current

            // ---- The team cloud (SRS R11.7) ----
            if (teamServer != null) {
                PageSectionTitle("Team cloud")
                Text(
                    "Your wedding team's plan is kept on ${serverHost(teamServer)}, encrypted so only your team " +
                            "can read it. A new phone in the team gets the plan from there. The server also keeps " +
                            "a backup of it from each of the last three days it changed.",
                    style = MaterialTheme.typography.bodyMedium
                )
                TeamCloudBackups(
                    list = viewModel.cloudList,
                    canRestore = canEdit && viewModel.canRestoreCloud(),
                    working = viewModel.isCloudWorking,
                    onRetry = viewModel::loadCloudBackups,
                    onPick = { confirmCloudRestore = it }
                )

                HorizontalDivider(modifier = Modifier.padding(top = 8.dp))
                PageSectionTitle("Local backup")
            }

            // ---- Back up (SRS R10.1) ----
            Text(
                "A backup is a single .zip file with everything in the app: your " +
                        "details, schedule, vendors, and checklists. Keep it somewhere " +
                        "safe, such as your computer or a cloud storage app.",
                style = MaterialTheme.typography.bodyMedium
            )
            Button(
                onClick = { saveLauncher.launch(BackupViewModel.suggestedFileName()) },
                enabled = !viewModel.isBackingUp && settings != null,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (viewModel.isBackingUp) "Backing up…" else "Back up now")
            }

            // ---- Encryption ----
            BackupSectionHeader("Encryption")
            val encrypt = settings?.encrypt ?: true
            ListItem(
                headlineContent = { Text("Encrypt backups") },
                supportingContent = {
                    Text(
                        if (encrypt) "Backups can only be opened with your recovery code."
                        else "Anyone who gets a backup file can read it."
                    )
                },
                trailingContent = {
                    Switch(checked = encrypt, onCheckedChange = viewModel::setEncrypt)
                }
            )
            if (encrypt) {
                RecoveryCodeCard(code = viewModel.recoveryCode)
            }

            // ---- Automatic backups ----
            BackupSectionHeader("Automatic backups")
            ListItem(
                headlineContent = { Text("Backup folder") },
                supportingContent = { Text(folderName ?: "None chosen") },
                leadingContent = { Icon(Icons.Outlined.Folder, contentDescription = null) },
                trailingContent = {
                    TextButton(onClick = { folderLauncher.launch(null) }) {
                        Text(if (settings?.autoBackupFolder == null) "Choose" else "Change")
                    }
                }
            )
            val hasFolder = settings?.autoBackupFolder != null
            FrequencySelector(
                selected = settings?.autoBackupFrequency ?: AutoBackupFrequency.Off,
                enabled = hasFolder,
                onSelect = viewModel::setAutoBackupFrequency
            )
            Text(
                text = autoBackupStatus(settings?.lastAutoBackupAt, settings?.lastAutoBackupFailed == true, hasFolder),
                style = MaterialTheme.typography.bodySmall,
                color = if (settings?.lastAutoBackupFailed == true) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant
            )

            // ---- Restore (SRS R10.2, test T-R10) ----
            BackupSectionHeader("Restore")
            Text(
                if (canEdit) {
                    "Restoring replaces everything in the app with what is in the backup."
                } else {
                    "As a viewer in a wedding team, you get the plan from the team, not from a backup."
                },
                style = MaterialTheme.typography.bodyMedium
            )
            if (canEdit) OutlinedButton(
                onClick = { confirmRestore = true },
                enabled = viewModel.restoreState == RestoreState.Idle,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (viewModel.restoreState == RestoreState.Working) {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        modifier = Modifier.padding(end = 8.dp).size(18.dp)
                    )
                }
                Text("Restore from a backup")
            }

            // ---- Sharing (SRS R10.7) ----
            BackupSectionHeader("Sharing")
            Text(
                "You can send a backup file to someone else who has " +
                        "${stringResource(R.string.app_name)}, such as your partner, in any " +
                        "way you like. They can restore it on their phone to get a copy of " +
                        "your plans. If it is encrypted, give them your recovery code separately.",
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }

    if (confirmRestore) {
        AlertDialog(
            onDismissRequest = { confirmRestore = false },
            title = { Text("Replace everything?") },
            text = {
                Text(
                    "Everything in the app now will be replaced by the backup. " +
                            "Back up first if you might want it again."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmRestore = false
                    restoreLauncher.launch(arrayOf("*/*"))
                }) { Text("Choose backup") }
            },
            dismissButton = {
                TextButton(onClick = { confirmRestore = false }) { Text("Cancel") }
            }
        )
    }

    confirmCloudRestore?.let { backup ->
        AlertDialog(
            onDismissRequest = { confirmCloudRestore = null },
            title = { Text("Restore for the whole team?") },
            text = {
                Text(
                    "The plan goes back to how it was on ${dayText(backup.day)}, on every phone in your " +
                            "wedding team, not just this one. Changes made since then are lost. Back up first " +
                            "if you might want them again."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmCloudRestore = null
                    viewModel.restoreFromCloud(backup)
                }) { Text("Restore for everyone", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmCloudRestore = null }) { Text("Cancel") }
            }
        )
    }

    (viewModel.restoreState as? RestoreState.NeedsCode)?.let { state ->
        RecoveryCodeDialog(
            wrongCode = state.wrongCode,
            onSubmit = viewModel::submitRecoveryCode,
            onDismiss = viewModel::cancelRestore
        )
    }
}

/**
 * Shows this phone's recovery code, hidden until asked for, with a Copy button.
 *
 * @param code null while it is loading.
 */
@Composable
private fun RecoveryCodeCard(code: String?) {
    val context = LocalContext.current
    var shown by rememberSaveable { mutableStateOf(false) }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Recovery code", style = MaterialTheme.typography.titleMedium)
            Text(
                "Write this down and keep it safe. You need it to restore an encrypted " +
                        "backup on another phone, or if this app is reinstalled. " +
                        "Without it, an encrypted backup can't be opened, not even by the developer.",
                style = MaterialTheme.typography.bodyMedium
            )
            if (shown && code != null) {
                Text(
                    text = BackupCrypto.formatRecoveryCode(code),
                    style = MaterialTheme.typography.titleMedium,
                    fontFamily = FontFamily.Monospace
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { shown = !shown }, enabled = code != null) {
                    Text(if (shown) "Hide" else "Show code")
                }
                if (shown && code != null) {
                    TextButton(onClick = { copyRecoveryCode(context, BackupCrypto.formatRecoveryCode(code)) }) {
                        Text("Copy")
                    }
                }
            }
        }
    }
}

/**
 * Copies the code, marked as sensitive so Android 13+ hides it in the
 * "copied" preview and keyboards don't suggest it.
 */
private fun copyRecoveryCode(context: Context, code: String) {
    val clip = ClipData.newPlainText("Recovery code", code)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
    }
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
}

/** Off / Daily / Weekly buttons for automatic backups. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FrequencySelector(
    selected: AutoBackupFrequency,
    enabled: Boolean,
    onSelect: (AutoBackupFrequency) -> Unit
) {
    val options = AutoBackupFrequency.entries
    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
        options.forEachIndexed { index, frequency ->
            SegmentedButton(
                selected = enabled && frequency == selected,
                onClick = { onSelect(frequency) },
                enabled = enabled,
                shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size)
            ) {
                Text(frequency.name)
            }
        }
    }
}

/** One line on how automatic backups are going. */
private fun autoBackupStatus(lastAt: String?, lastFailed: Boolean, hasFolder: Boolean): String {
    if (!hasFolder) {
        return "Choose a folder to back up to automatically. It can be in a cloud " +
                "storage app, which then uploads the backups itself. The newest " +
                "five are kept."
    }
    if (lastFailed) {
        return "The last automatic backup failed. Check the folder still exists, or choose it again."
    }
    val time = lastAt?.let { runCatching { Instant.parse(it) }.getOrNull() }
        ?: return "No automatic backup yet. The newest five are kept."
    val formatted = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withZone(ZoneId.systemDefault())
        .format(time)
    return "Last automatic backup: $formatted. The newest five are kept."
}

/**
 * The team cloud's backups, newest first: the day and size (SRS R11.7f). A
 * partner taps one to restore it for the team; the others see the list.
 */
@Composable
private fun TeamCloudBackups(
    list: CloudList,
    canRestore: Boolean,
    working: Boolean,
    onRetry: () -> Unit,
    onPick: (CloudApi.CloudBackup) -> Unit
) {
    Text("Backups", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    when (list) {
        CloudList.NoTeam -> Unit
        CloudList.Loading -> Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
            Text("Getting the backups…", style = MaterialTheme.typography.bodyMedium)
        }
        is CloudList.Failed -> {
            Text(list.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = onRetry) { Text("Try again") }
        }
        is CloudList.Loaded -> if (list.backups.isEmpty()) {
            Text(
                "No backups yet. The server makes the first at the end of a day the plan changed.",
                style = MaterialTheme.typography.bodyMedium
            )
        } else {
            list.backups.forEach { item ->
                val backup = item.backup
                val tappable = canRestore && item.canOpen && !working
                ListItem(
                    headlineContent = { Text(dayText(backup.day)) },
                    supportingContent = {
                        Text(
                            listOfNotNull(
                                sizeText(backup.sizeBytes),
                                if (canRestore && !item.canOpen) "From before someone left the team: can't be restored" else null
                            ).joinToString(" · ")
                        )
                    },
                    trailingContent = if (tappable) {
                        { Text("Restore", color = MaterialTheme.colorScheme.primary) }
                    } else null,
                    modifier = if (tappable) Modifier.clickable { onPick(backup) } else Modifier
                )
            }
        }
    }
    if (working) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
            Text("Restoring for the whole team…", style = MaterialTheme.typography.bodyMedium)
        }
    }
    Text(
        if (canRestore) {
            "Restoring a backup puts the plan back to that day for everyone in the team."
        } else {
            "Only the couple can restore a backup for the team."
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

// A backup's day ("2026-12-06") as the phone writes dates.
private fun dayText(day: String): String =
    runCatching { LocalDate.parse(day).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)) }.getOrDefault(day)

private fun sizeText(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
    else -> "${(bytes + 1023) / 1024} KB"
}

/**
 * Asks for the recovery code of an encrypted backup that this phone's own
 * code doesn't open. Shared with onboarding.
 *
 * @param wrongCode true after a code that didn't work.
 */
@Composable
fun RecoveryCodeDialog(
    wrongCode: Boolean,
    onSubmit: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var typed by rememberSaveable { mutableStateOf("") }
    val looksValid = BackupCrypto.isValidRecoveryCode(typed)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Enter recovery code") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("This backup is encrypted. Enter the recovery code from the phone that made it.")
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it },
                    singleLine = true,
                    isError = wrongCode,
                    supportingText = if (wrongCode) {
                        { Text("That code doesn't open this backup.") }
                    } else null,
                    placeholder = { Text("XXXX-XXXX-XXXX-XXXX-XXXX-XXXX") },
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Characters,
                        autoCorrectEnabled = false
                    )
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSubmit(typed) }, enabled = looksValid) { Text("Restore") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

/** The heading of one of the page's two parts: cloud backup, and local backup. */
@Composable
private fun PageSectionTitle(text: String) {
    Text(text = text, style = MaterialTheme.typography.titleLarge)
}

/** A small heading between the sections, like the Profile tab's. */
@Composable
private fun BackupSectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 8.dp)
    )
}
