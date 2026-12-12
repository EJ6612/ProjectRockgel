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
import dev.ej6612.projectrockgel.ui.components.LocalCanEdit
import dev.ej6612.projectrockgel.viewmodel.BackupViewModel
import dev.ej6612.projectrockgel.viewmodel.CloudList
import dev.ej6612.projectrockgel.viewmodel.RestoreState
import java.net.URI
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Backup & restore (SRS R10), opened from the Sync screen.
 *
 * Signed in to an account, cloud backup comes first, then the backups made
 * on this phone. Signed out, cloud backup isn't shown: it needs an account
 * (SRS R11.7a).
 *
 * - Back up now: saves a .zip wherever the user picks (SRS R10.1).
 * - Encryption with a recovery code, on by default (SRS R10.5).
 * - Automatic backups to a folder the user picks, daily or weekly (SRS R10.6).
 * - Restore: replaces everything with a backup's contents (SRS R10.2, test T-R10),
 *   with a clear message for files that can't be used (SRS R10.4).
 * - Cloud backup to the account's server (SRS R11.7): off until the user
 *   turns it on, encrypted with the account's backup key, and restored by
 *   choosing one of the account's backups. Shown first, when signed in.
 * - How to share a backup with someone else (SRS R10.7).
 *
 * Files only go where the user puts them, through Android's own file
 * picker. Only cloud backup, once turned on, sends anything to a server.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupScreen(viewModel: BackupViewModel, onBack: () -> Unit) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val account by viewModel.account.collectAsStateWithLifecycle()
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
    var confirmCloudRestore by rememberSaveable { mutableStateOf(false) }
    var askCloudConsent by rememberSaveable { mutableStateOf(false) }
    var confirmDeleteCloud by rememberSaveable { mutableStateOf(false) }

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

            // ---- Cloud backup (SRS R11.7) ----
            // It needs an account (SRS R11.7a): signed in, it comes first;
            // signed out, it isn't shown.
            val signedIn = account
            if (signedIn != null) {
                PageSectionTitle("Cloud backup")
                Text(
                    "Signing in to your account on a new phone doesn't bring back your plan by itself: your " +
                            "account doesn't hold it. A cloud backup does. It keeps a copy of everything in your " +
                            "account, encrypted on this phone so the server can't read it, ready to restore on " +
                            "any phone you sign in on.",
                    style = MaterialTheme.typography.bodyMedium
                )
                val cloudOn = settings?.cloudBackupOn == true
                ListItem(
                    headlineContent = { Text("Back up to the cloud") },
                    supportingContent = { Text("To ${serverHost(signedIn.server)}, as ${signedIn.username}") },
                    trailingContent = {
                        Switch(
                            checked = cloudOn,
                            enabled = settings != null,
                            onCheckedChange = { on -> if (on) askCloudConsent = true else viewModel.setCloudBackupOn(false) }
                        )
                    }
                )
                if (cloudOn) {
                    FrequencySelector(
                        selected = settings?.cloudBackupFrequency ?: AutoBackupFrequency.Daily,
                        enabled = true,
                        onSelect = viewModel::setCloudBackupFrequency
                    )
                    Button(
                        onClick = viewModel::backUpToCloudNow,
                        enabled = !viewModel.isCloudWorking,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (viewModel.isCloudWorking) "Backing up…" else "Back up to the cloud now")
                    }
                }
                Text(
                    text = cloudBackupStatus(
                        on = cloudOn,
                        frequency = settings?.cloudBackupFrequency ?: AutoBackupFrequency.Daily,
                        lastAt = settings?.lastCloudBackupAt,
                        lastFailed = settings?.lastCloudBackupFailed == true
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (cloudOn && settings?.lastCloudBackupFailed == true) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
                // SRS R11.7c: one of the account's cloud backups.
                if (canEdit) OutlinedButton(
                    onClick = { confirmCloudRestore = true },
                    enabled = viewModel.restoreState == RestoreState.Idle,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Restore from the cloud")
                }
                TextButton(onClick = { confirmDeleteCloud = true }, enabled = !viewModel.isCloudWorking) {
                    Text("Delete all cloud backups")
                }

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

    if (confirmCloudRestore) {
        AlertDialog(
            onDismissRequest = { confirmCloudRestore = false },
            title = { Text("Replace everything?") },
            text = {
                Text(
                    "Everything in the app now will be replaced by the cloud backup you choose. " +
                            "Back up first if you might want it again."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmCloudRestore = false
                    viewModel.loadCloudBackups()
                }) { Text("Choose backup") }
            },
            dismissButton = {
                TextButton(onClick = { confirmCloudRestore = false }) { Text("Cancel") }
            }
        )
    }

    if (viewModel.cloudList != CloudList.Closed) {
        CloudBackupPicker(
            list = viewModel.cloudList,
            onRetry = viewModel::loadCloudBackups,
            onPick = viewModel::restoreFromCloud,
            onDismiss = viewModel::closeCloudList
        )
    }

    if (askCloudConsent) {
        account?.let { signedIn ->
            CloudBackupConsentDialog(
                server = signedIn.server,
                onAgree = {
                    askCloudConsent = false
                    viewModel.setCloudBackupOn(true)
                },
                onDismiss = { askCloudConsent = false }
            )
        }
    }

    if (confirmDeleteCloud) {
        AlertDialog(
            onDismissRequest = { confirmDeleteCloud = false },
            title = { Text("Delete all cloud backups?") },
            text = {
                Text(
                    "Every backup of your account on the server is deleted. A new phone can then only get " +
                            "your plan from another phone in your team, or from a backup file." +
                            if (settings?.cloudBackupOn == true) " Cloud backup stays on and makes a new one next time." else ""
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeleteCloud = false
                    viewModel.deleteAllCloudBackups()
                }) { Text("Delete all", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteCloud = false }) { Text("Cancel") }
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

/** One line on how cloud backups are going. */
private fun cloudBackupStatus(on: Boolean, frequency: AutoBackupFrequency, lastAt: String?, lastFailed: Boolean): String {
    val last = lastAt?.let { runCatching { Instant.parse(it) }.getOrNull() }?.let(::formatInstant)
    if (!on) {
        return "Off. " + (last?.let { "Your last cloud backup was $it. " } ?: "") +
                "The server keeps your account's three newest backups."
    }
    if (lastFailed) return "The last cloud backup failed. It tries again at the next one, or tap Back up to the cloud now."
    val schedule = when (frequency) {
        AutoBackupFrequency.Daily -> "Backs up every day when the phone is online."
        AutoBackupFrequency.Weekly -> "Backs up every week when the phone is online."
        AutoBackupFrequency.Off -> "Backs up only when you tap Back up to the cloud now."
    }
    return (last?.let { "Last cloud backup: $it. " } ?: "No cloud backup yet. ") + schedule +
            " The newest three are kept."
}

private fun formatInstant(time: Instant): String =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withZone(ZoneId.systemDefault())
        .format(time)

private fun serverHost(server: String): String = runCatching { URI(server).host }.getOrNull() ?: server

/**
 * The consent screen for cloud backup (SRS R14.5, R11.7a, R11.7g): names the
 * server, says what it receives, and warns that an account whose password
 * and recovery code are both lost can't be recovered, with its backups.
 */
@Composable
fun CloudBackupConsentDialog(server: String, onAgree: () -> Unit, onDismiss: () -> Unit) {
    val host = serverHost(server)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Turn on cloud backup?") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "Backups of everything in the app go to $host, in your account. Each is encrypted on " +
                            "this phone with a key only your account has, so the server can't read your plan. " +
                            "It does see when you back up, and how big each backup is."
                )
                Text(
                    "To restore one on a new phone, sign in to your account there, then choose " +
                            "\"Restore from the cloud\"."
                )
                Text(
                    "If you lose both your password and your recovery code, nobody can get your account or " +
                            "its backups back, not even the developer.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error
                )
                PolicyLinks(info = null, server = server)
            }
        },
        confirmButton = { TextButton(onClick = onAgree) { Text("Agree and turn on") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/**
 * The account's cloud backups by date, with the device that made each, to
 * choose one to restore (SRS R11.7c). Shared with onboarding.
 */
@Composable
fun CloudBackupPicker(list: CloudList, onRetry: () -> Unit, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose a cloud backup") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                when (list) {
                    CloudList.Closed, CloudList.Loading -> Row(
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
                        Text("Getting your account's backups…")
                    }
                    is CloudList.Failed -> Text(list.message)
                    is CloudList.Loaded -> if (list.backups.isEmpty()) {
                        Text(
                            "Your account has no cloud backups. Turn on cloud backup on the phone that has your " +
                                    "plan, under Profile, Sync, Backup & restore."
                        )
                    } else {
                        CloudBackupRows(list.backups, onPick)
                    }
                }
            }
        },
        confirmButton = {
            if (list is CloudList.Failed) TextButton(onClick = onRetry) { Text("Try again") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/** The account's cloud backups, newest first: when, from which device, and how big. Tap one to pick it. */
@Composable
fun CloudBackupRows(backups: List<CloudApi.BackupInfo>, onPick: (String) -> Unit) {
    backups.forEach { backup ->
        val time = runCatching { Instant.parse(backup.createdAt) }.getOrNull()
        ListItem(
            headlineContent = { Text(time?.let(::formatInstant) ?: backup.createdAt) },
            supportingContent = {
                Text(listOf(backup.device.ifBlank { "Unknown device" }, sizeText(backup.sizeBytes)).joinToString(" · "))
            },
            modifier = Modifier.clickable { onPick(backup.id) }
        )
    }
}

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
