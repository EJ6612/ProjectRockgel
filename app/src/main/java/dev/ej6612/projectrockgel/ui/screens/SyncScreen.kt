// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.SyncProblem
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ej6612.projectrockgel.sync.PairingState
import dev.ej6612.projectrockgel.sync.PartnerNames
import dev.ej6612.projectrockgel.sync.SyncManager
import dev.ej6612.projectrockgel.sync.SyncPairing
import dev.ej6612.projectrockgel.sync.SyncPhase
import dev.ej6612.projectrockgel.sync.SyncStatus
import dev.ej6612.projectrockgel.data.preferences.AutoBackupFrequency
import dev.ej6612.projectrockgel.sync.group.GroupState
import dev.ej6612.projectrockgel.sync.group.serverHost
import dev.ej6612.projectrockgel.sync.sharing.SharingStatus
import dev.ej6612.projectrockgel.sync.sharing.TeamWifiStatus
import dev.ej6612.projectrockgel.viewmodel.BackupSummary
import dev.ej6612.projectrockgel.viewmodel.SharingViewModel
import dev.ej6612.projectrockgel.viewmodel.SyncViewModel
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * The Sync screen, opened from the Profile tab: syncing the plan, and the
 * way to Backup & restore.
 *
 * The sync button and what it's doing are at the top, whichever way this
 * phone syncs:
 * - In an online wedding team (SRS R11.4), Sync now syncs through the
 *   team's server. Sync over Wi-Fi syncs with the team's phones on the same
 *   Wi-Fi, with no pairing (SRS R13), and Sync now does that by itself
 *   when the server can't be reached, e.g. at a venue with no signal.
 * - Otherwise, the phone syncs only over local Wi-Fi with the partner's
 *   phone: it pairs with it, then syncs when both partners tap Sync now on
 *   the same Wi-Fi.
 *
 * Pairing: both partners tap Pair on the same Wi-Fi. The phones find each
 * other and both show a 6-digit code; if the codes match, the partners
 * confirm on both phones. See PairingCrypto.
 *
 * Below, a card shows at a glance which backups run by themselves, and
 * opens Backup & restore (SRS R10, R11.7).
 *
 * @param sharingViewModel the wedding team, for online sync.
 * @param onOpenBackup opens Backup & restore.
 * @param onOpenSharing opens the Wedding team screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SyncScreen(
    viewModel: SyncViewModel,
    sharingViewModel: SharingViewModel,
    onOpenBackup: () -> Unit,
    onOpenSharing: () -> Unit,
    onBack: () -> Unit
) {
    val pairing by viewModel.pairing.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val pairingState by viewModel.pairingState.collectAsStateWithLifecycle()
    val teamWifi by sharingViewModel.wifiStatus.collectAsStateWithLifecycle()
    val backups by viewModel.backupSummary.collectAsStateWithLifecycle()
    val group by sharingViewModel.group.collectAsStateWithLifecycle()
    val teamStatus by sharingViewModel.status.collectAsStateWithLifecycle()

    var confirmUnpair by rememberSaveable { mutableStateOf(false) }

    // Leaving this screen (or the app) mid-sync moves the Wi-Fi sync to the
    // background, with a notification until it ends. While open, the team
    // is checked about once a minute (SRS R11.4b).
    LifecycleStartEffect(viewModel) {
        viewModel.screenShown(true)
        sharingViewModel.screenShown(true)
        onStopOrDispose {
            viewModel.screenShown(false)
            sharingViewModel.screenShown(false)
        }
    }

    // What to do once the local network permission is answered (Android 17+).
    var afterPermission by remember { mutableStateOf<(() -> Unit)?>(null) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.permissionChanged()
        if (granted) afterPermission?.invoke()
        afterPermission = null
    }
    // Runs [action], asking for the local network permission first if needed.
    val withPermission: (() -> Unit) -> Unit = { action ->
        if (viewModel.hasNetworkPermission()) {
            action()
        } else {
            afterPermission = action
            permissionLauncher.launch(SyncManager.LOCAL_NETWORK_PERMISSION)
        }
    }

    // An online team this phone still syncs with.
    val team = group?.takeIf { it.group.server != null && !it.removed }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Sync") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val wifiSync: @Composable () -> Unit = {
                WifiSync(
                    viewModel = viewModel,
                    pairing = pairing,
                    status = status,
                    pairingState = pairingState,
                    withPermission = withPermission,
                    onUnpair = { confirmUnpair = true }
                )
            }

            if (team != null) {
                OnlineSync(
                    team = team,
                    status = teamStatus,
                    onSyncNow = sharingViewModel::syncNow,
                    onDismissProblem = sharingViewModel::dismissProblem
                )

                // SRS R13: Wi-Fi sync with the team's phones, e.g. where the server can't be reached.
                HorizontalDivider()
                TeamWifi(
                    status = teamWifi,
                    waiting = team.roster.isEmpty(),
                    onSync = { withPermission(sharingViewModel::syncOverWifi) },
                    onStop = sharingViewModel::stopWifiSync,
                    onDismiss = sharingViewModel::dismissWifiResult
                )
                // Paired before the team: the team syncs over Wi-Fi without it now.
                pairing?.let { paired ->
                    ListItem(
                        headlineContent = { Text("Still paired with ${paired.partner.label}") },
                        supportingContent = {
                            Text("Your team syncs over Wi-Fi without pairing, so this pairing isn't needed.")
                        },
                        trailingContent = { TextButton(onClick = { confirmUnpair = true }) { Text("Unpair") } }
                    )
                }
            } else {
                wifiSync()
                if (pairing == null && group == null) {
                    Text(
                        "To sync from anywhere, and with your coordinator or family too, start or join a " +
                                "wedding team.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    OutlinedButton(onClick = onOpenSharing, modifier = Modifier.fillMaxWidth()) {
                        Text("Wedding team")
                    }
                }
            }

            HorizontalDivider()
            BackupCard(backups, onClick = onOpenBackup)
        }
    }

    // A pairing that just finished: say so once.
    (pairingState as? PairingState.Paired)?.let { paired ->
        AlertDialog(
            onDismissRequest = viewModel::pairingResultShown,
            title = { Text("Paired") },
            text = { Text("Paired with ${paired.partner.label}. Tap Sync now on both phones to share your plans.") },
            confirmButton = { TextButton(onClick = viewModel::pairingResultShown) { Text("OK") } }
        )
    }

    if (confirmUnpair) {
        AlertDialog(
            onDismissRequest = { confirmUnpair = false },
            title = { Text("Stop syncing over Wi-Fi?") },
            text = { Text("Both phones keep everything they have now. To sync over Wi-Fi again, pair again.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmUnpair = false
                    viewModel.cancelPairing() // e.g. a Pair again under way
                    viewModel.unpair()
                }) { Text("Stop syncing") }
            },
            dismissButton = {
                TextButton(onClick = { confirmUnpair = false }) { Text("Cancel") }
            }
        )
    }
}

/**
 * Wi-Fi sync with the partner's phone (SRS R13): pairing, then Sync now,
 * with what it's doing.
 */
@Composable
private fun WifiSync(
    viewModel: SyncViewModel,
    pairing: SyncPairing?,
    status: SyncStatus,
    pairingState: PairingState,
    withPermission: (() -> Unit) -> Unit,
    onUnpair: () -> Unit
) {
    when (pairingState) {
        PairingState.Idle, is PairingState.Paired, is PairingState.Failed -> {
            if (pairing == null) {
                NotPaired(
                    problem = (pairingState as? PairingState.Failed)?.message,
                    onPair = { withPermission(viewModel::startPairing) }
                )
            } else {
                // e.g. "Pair again" didn't finish.
                (pairingState as? PairingState.Failed)?.let {
                    Text(it.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                }
                Paired(
                    pairing = pairing,
                    status = status,
                    syncLabel = "Sync now",
                    onSyncNow = {
                        viewModel.pairingResultShown() // clears an old pairing problem
                        withPermission(viewModel::syncNow)
                    },
                    onCancelSync = viewModel::cancelSync,
                    onPairAgain = { withPermission(viewModel::startPairing) },
                    onUnpair = onUnpair
                )
            }
        }

        PairingState.Searching -> Searching(onCancel = viewModel::cancelPairing)

        is PairingState.Compare -> Compare(
            code = pairingState.code,
            partner = pairingState.partner,
            onAnswer = viewModel::answerComparison
        )

        is PairingState.WaitingForPartner -> {
            Text("Now confirm on ${pairingState.partner.phone}.", style = MaterialTheme.typography.titleMedium)
            CircularProgressIndicator()
            TextButton(onClick = viewModel::cancelPairing) { Text("Cancel") }
        }
    }

    if (status.phase == SyncPhase.NeedsPermission) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Allow access to your local network, so this phone can find your " +
                            "partner's on the same Wi-Fi."
                )
                Button(onClick = { withPermission {} }) { Text("Allow") }
            }
        }
    }

    Text(
        "Over Wi-Fi, your plans go straight from one phone to the other, encrypted, with no " +
                "server. To sync, you both tap Sync now while " +
                "on the same Wi-Fi. If you both change the same thing, the most recent change is kept.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/**
 * Wi-Fi sync with the wedding team's phones (SRS R13): no pairing, because
 * every phone in the team has the team's keys. The others tap Sync over
 * Wi-Fi, or Sync now with no signal, at about the same time.
 *
 * @param waiting this phone is still waiting for the plan from the team.
 */
@Composable
private fun TeamWifi(
    status: TeamWifiStatus,
    waiting: Boolean,
    onSync: () -> Unit,
    onStop: () -> Unit,
    onDismiss: () -> Unit
) {
    Text("Over local Wi-Fi", style = MaterialTheme.typography.titleMedium)
    when (status) {
        is TeamWifiStatus.Searching -> {
            if (status.offline) {
                Text(
                    "Couldn't reach the server, so this phone is syncing with your team's phones on this Wi-Fi.",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            SyncActivity(
                message = if (status.synced.isEmpty()) {
                    "Looking for your team's phones on this Wi-Fi…"
                } else {
                    "Synced with ${namesList(status.synced)}. Looking for the others…"
                },
                working = true,
                failed = false,
                progress = null
            )
            TextButton(onClick = onStop) { Text("Stop") }
        }

        is TeamWifiStatus.Done -> {
            val found = status.synced.isNotEmpty()
            val message = when {
                found -> "Synced with ${namesList(status.synced)} over Wi-Fi. " + when (status.applied) {
                    0 -> "You're up to date."
                    1 -> "1 change received."
                    else -> "${status.applied} changes received."
                }
                status.updateNeeded -> "A phone in your team has a newer version of Rockgel. Update Rockgel on both phones."
                status.movedEpoch -> "This phone got your team's new key. Tap Sync over Wi-Fi again to sync."
                status.offline -> "Couldn't reach the server, and no phones from your team were found on this Wi-Fi."
                else -> "No phones from your team were found. Check that they're on the same Wi-Fi and " +
                        "tap Sync over Wi-Fi on them too."
            }
            SyncActivity(
                message = message,
                working = false,
                failed = !found && !status.movedEpoch,
                progress = if (found) 1f else null
            )
            if (found && status.updateNeeded) {
                Text(
                    "A phone in your team has a newer version of Rockgel. Update Rockgel on both phones.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error
                )
            }
            TextButton(onClick = onDismiss) { Text("OK") }
        }

        is TeamWifiStatus.Failed -> {
            SyncActivity(message = status.message, working = false, failed = true, progress = null)
            TextButton(onClick = onDismiss) { Text("OK") }
        }

        TeamWifiStatus.Idle -> Unit
    }
    OutlinedButton(
        onClick = onSync,
        enabled = status !is TeamWifiStatus.Searching && !waiting,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text("Sync over Wi-Fi")
    }
    Text(
        "Your team's phones on the same Wi-Fi sync straight with each other, encrypted, with no server " +
                "and no pairing, e.g. at a venue with no signal. Tap Sync over Wi-Fi on each phone at about " +
                "the same time. When the server can't be reached, Sync now does this by itself.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

// "Sam", "Sam and Alex", "Sam, Alex and Jo".
private fun namesList(names: List<String>): String = when (names.size) {
    0 -> ""
    1 -> names[0]
    else -> names.dropLast(1).joinToString(", ") + " and " + names.last()
}

/**
 * Online sync with the wedding team through its server (SRS R11.4): when
 * it last synced, what it's doing, and Sync now.
 */
@Composable
private fun OnlineSync(
    team: GroupState,
    status: SharingStatus,
    onSyncNow: () -> Unit,
    onDismissProblem: () -> Unit
) {
    val host = team.group.server?.let(::serverHost)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Online, with your wedding team", style = MaterialTheme.typography.labelLarge)
            host?.let { Text("Through $it", style = MaterialTheme.typography.titleLarge) }
            Text(
                when {
                    team.roster.isEmpty() -> "Waiting for your wedding plan from another phone in your team."
                    else -> lastSyncedText(team.lastSyncAt)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    // What it's doing, as for Wi-Fi sync: the arrows turn while it works.
    val working = status.busy
    val failed = !working && status.problem != null
    val message = when {
        working -> "Syncing…"
        failed -> status.problem
        else -> when (val changes = status.lastSyncChanges) {
            null -> null // no sync yet since the app started
            0 -> "Sync complete. You're up to date."
            1 -> "Sync complete. 1 change received."
            else -> "Sync complete. $changes changes received."
        }
    }
    if (message != null) {
        SyncActivity(
            message = message,
            working = working,
            failed = failed,
            // A full bar once it's complete; while working, a moving one.
            progress = if (working || failed) null else 1f
        )
        if (failed) TextButton(onClick = onDismissProblem) { Text("OK") }
    }

    val coolingDown = rememberCooldownAfterSync(working = working, succeeded = status.problem == null)
    Button(onClick = onSyncNow, enabled = !working && !coolingDown, modifier = Modifier.fillMaxWidth()) {
        Text("Sync now")
    }
}

/**
 * The Backup & restore card: which backups run by themselves, whether one
 * is being made now, and how the last went (SRS R10.6, R11.7). Tapping it
 * opens Backup & restore.
 */
@Composable
private fun BackupCard(summary: BackupSummary, onClick: () -> Unit) {
    val nothingOn = !summary.fileOn && summary.teamCloudServer == null
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Backup, contentDescription = null)
                Text(
                    "Backup & restore",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier
                        .padding(start = 12.dp)
                        .weight(1f)
                )
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
            }
            if (nothingOn) {
                Text(
                    "No automatic backups are on. Tap to back up, or to turn them on.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error
                )
            }
            BackupLine(
                icon = Icons.Outlined.Folder,
                title = if (summary.fileOn) {
                    "Automatic backups: ${frequencyWord(summary.fileFrequency)}" +
                            (summary.folderName?.let { ", to $it" } ?: "")
                } else {
                    "Automatic backups to a folder: off"
                },
                detail = if (summary.fileOn) backupState(summary.fileRunning, summary.fileFailed, summary.lastFileAt) else null,
                running = summary.fileRunning,
                failed = summary.fileOn && summary.fileFailed && !summary.fileRunning
            )
            // The team cloud (SRS R11.7): only for a phone in an online team.
            summary.teamCloudServer?.let { server ->
                BackupLine(
                    icon = Icons.Outlined.Cloud,
                    title = "Team cloud: the plan is kept on ${serverHost(server)}, " +
                            "with daily backups",
                    detail = null,
                    running = false,
                    failed = false
                )
            }
        }
    }
}

@Composable
private fun BackupLine(icon: ImageVector, title: String, detail: String?, running: Boolean, failed: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (running) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        } else {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
        }
        Column(Modifier.padding(start = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            detail?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** How long a sync button stays off after a sync that worked. */
private const val SYNC_COOLDOWN_MS = 3_000L

/**
 * True for [SYNC_COOLDOWN_MS] after a sync finishes and works: while
 * [working] goes from true to false with [succeeded] true. It isn't set
 * by a sync that had already finished when the screen opened.
 */
@Composable
private fun rememberCooldownAfterSync(working: Boolean, succeeded: Boolean): Boolean {
    var wasWorking by remember { mutableStateOf(working) }
    var coolingDown by remember { mutableStateOf(false) }
    LaunchedEffect(working, succeeded) {
        val justSucceeded = wasWorking && !working && succeeded
        wasWorking = working
        if (justSucceeded) {
            coolingDown = true
            try {
                delay(SYNC_COOLDOWN_MS)
            } finally {
                coolingDown = false
            }
        }
    }
    return coolingDown
}

private fun frequencyWord(frequency: AutoBackupFrequency): String = when (frequency) {
    AutoBackupFrequency.Daily -> "daily"
    AutoBackupFrequency.Weekly -> "weekly"
    AutoBackupFrequency.Off -> "off"
}

/** "Backing up now…", "The last backup failed", or when the last one was made. */
private fun backupState(running: Boolean, failed: Boolean, lastAt: String?): String = when {
    running -> "Backing up now…"
    failed -> "The last backup failed. It tries again next time."
    else -> lastAt?.let { runCatching { Instant.parse(it) }.getOrNull() }
        ?.let { "Last backup " + formatDateTime(it.toEpochMilli()) }
        ?: "No backup yet"
}

@Composable
private fun NotPaired(problem: String?, onPair: () -> Unit) {
    Text(
        "Pair with your partner's phone to plan together. Everything you both add, " +
                "change or tick off is shared between your phones.",
        style = MaterialTheme.typography.bodyMedium
    )
    Text(
        "Connect both phones to the same Wi-Fi, open this screen on both, and tap Pair on both.",
        style = MaterialTheme.typography.bodyMedium
    )
    if (problem != null) {
        Text(problem, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
    }
    Button(onClick = onPair, modifier = Modifier.fillMaxWidth()) { Text("Pair") }
}

@Composable
private fun Searching(onCancel: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        Text("Looking for your partner's phone…", style = MaterialTheme.typography.titleMedium)
    }
    Text(
        "On your partner's phone, open Profile, Sync, and tap Pair. Both phones " +
                "need to be on the same Wi-Fi.",
        style = MaterialTheme.typography.bodyMedium
    )
    TextButton(onClick = onCancel) { Text("Cancel") }
}

/** The 6-digit code both phones show, and the question. */
@Composable
private fun Compare(code: String, partner: PartnerNames, onAnswer: (Boolean) -> Unit) {
    Text("Found ${partner.phone}", style = MaterialTheme.typography.titleMedium)
    // Which phone it is, e.g. "Pixel 8", in case two are nearby.
    if (partner.name.isNotBlank() && partner.deviceName.isNotBlank()) {
        Text(
            partner.deviceName,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    Text(
        "Check that both phones show this code:",
        style = MaterialTheme.typography.bodyMedium
    )
    // "482 913", read out digit by digit by screen readers.
    val shown = code.chunked(3).joinToString(" ")
    Text(
        text = shown,
        style = MaterialTheme.typography.displayMedium,
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .semantics { contentDescription = code.toList().joinToString(" ") }
    )
    Text(
        "If the codes are different, tap No: another phone may be trying to pair.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { onAnswer(false) }, modifier = Modifier.weight(1f)) { Text("No") }
        Button(onClick = { onAnswer(true) }, modifier = Modifier.weight(1f)) { Text("They match") }
    }
}

@Composable
private fun Paired(
    pairing: SyncPairing,
    status: SyncStatus,
    syncLabel: String,
    onSyncNow: () -> Unit,
    onCancelSync: () -> Unit,
    onPairAgain: () -> Unit,
    onUnpair: () -> Unit
) {
    val partner = pairing.partner
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Paired with", style = MaterialTheme.typography.labelLarge)
            Text(partner.label.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.titleLarge)
            // Their phone, e.g. "Pixel 8", when the title is their name.
            if (partner.name.isNotBlank() && partner.deviceName.isNotBlank()) {
                Text(partner.deviceName, style = MaterialTheme.typography.bodyMedium)
            }
            Text(
                lastSyncedText(pairing.lastSyncAt),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    SyncProgress(status, partner)

    val coolingDown = rememberCooldownAfterSync(
        working = status.phase.inProgress,
        succeeded = status.phase == SyncPhase.Done
    )
    if (status.phase.inProgress) {
        OutlinedButton(onClick = onCancelSync, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
    } else {
        Button(onClick = onSyncNow, enabled = !coolingDown, modifier = Modifier.fillMaxWidth()) { Text(syncLabel) }
    }
    if (status.phase == SyncPhase.Ready) {
        Text(
            "Tap $syncLabel on both phones while you're on the same Wi-Fi.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // e.g. after the partner reinstalled the app or got a new phone.
        TextButton(onClick = onPairAgain) { Text("Pair again") }
        TextButton(onClick = onUnpair) { Text("Stop syncing") }
    }
}

/**
 * The sync as it happens: a sync symbol that spins while it works, what
 * it's doing, and a progress bar through the steps (searching, found,
 * connecting, syncing, complete).
 */
@Composable
private fun SyncProgress(status: SyncStatus, partner: PartnerNames) {
    val phase = status.phase
    val working = phase.inProgress
    if (!working && phase != SyncPhase.Done && phase != SyncPhase.Failed) return

    val message = when (phase) {
        SyncPhase.Searching -> "Searching for ${partner.phone}…"
        SyncPhase.Found -> "Found ${partner.phone}"
        SyncPhase.Connecting -> "Establishing a secure connection…"
        SyncPhase.Syncing -> "Syncing…"
        SyncPhase.Done -> when (val changes = status.changesReceived ?: 0) {
            0 -> "Sync complete. You're up to date."
            1 -> "Sync complete. 1 change from ${partner.label}."
            else -> "Sync complete. $changes changes from ${partner.label}."
        }
        SyncPhase.Failed -> status.problem ?: "Sync didn't finish."
        else -> ""
    }
    val target = when (phase) {
        SyncPhase.Searching -> 0.1f
        SyncPhase.Found -> 0.35f
        SyncPhase.Connecting -> 0.6f
        SyncPhase.Syncing -> 0.85f
        else -> 1f
    }
    SyncActivity(
        message = message,
        working = working,
        failed = phase == SyncPhase.Failed,
        progress = if (working || phase == SyncPhase.Done) target else null
    )
}

/**
 * A sync as it happens, online or over Wi-Fi: a sync symbol that spins
 * while it works, what it's doing, read out as it changes, and a progress
 * bar.
 *
 * @param progress how far it has got, 0 to 1; null for no bar.
 */
@Composable
private fun SyncActivity(message: String, working: Boolean, failed: Boolean, progress: Float?) {
    val shown by animateFloatAsState(targetValue = progress ?: 0f, label = "sync progress")

    // One full turn a second while working.
    val rotation by rememberInfiniteTransition(label = "sync spin").animateFloat(
        initialValue = 0f,
        targetValue = if (working) 360f else 0f,
        animationSpec = infiniteRepeatable(tween(1_000, easing = LinearEasing)),
        label = "sync rotation"
    )

    Card(Modifier.fillMaxWidth()) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = when {
                    working -> Icons.Filled.Sync
                    failed -> Icons.Filled.SyncProblem
                    else -> Icons.Filled.CheckCircle
                },
                contentDescription = null, // the message says it
                tint = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .size(48.dp)
                    .rotate(if (working) -rotation else 0f) // the arrows turn clockwise
            )
            Text(
                message,
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
                color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                // Read out by screen readers as it changes.
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
            when {
                progress != null -> LinearProgressIndicator(progress = { shown }, modifier = Modifier.fillMaxWidth())
                working -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

private fun lastSyncedText(lastSyncAt: Long): String =
    if (lastSyncAt > 0) "Last synced ${formatDateTime(lastSyncAt)}." else "Not synced yet."

/** A time in the user's format, e.g. "Dec 12, 2026, 4:05 PM". */
private fun formatDateTime(epochMillis: Long): String =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withZone(ZoneId.systemDefault())
        .format(Instant.ofEpochMilli(epochMillis))
