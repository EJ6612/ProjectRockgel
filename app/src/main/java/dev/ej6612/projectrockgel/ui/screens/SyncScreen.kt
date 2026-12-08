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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.SyncProblem
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ej6612.projectrockgel.sync.PairingState
import dev.ej6612.projectrockgel.sync.SyncManager
import dev.ej6612.projectrockgel.sync.SyncPairing
import dev.ej6612.projectrockgel.sync.SyncPhase
import dev.ej6612.projectrockgel.sync.SyncStatus
import dev.ej6612.projectrockgel.viewmodel.SyncViewModel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Partner sync: pairs this phone with the partner's, then keeps both up to
 * date whenever they are on the same Wi-Fi with the app open.
 *
 * Pairing: both partners tap Pair on the same Wi-Fi. The phones find each
 * other and both show a 6-digit code; if the codes match, the partners
 * confirm on both phones. See PairingCrypto.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SyncScreen(viewModel: SyncViewModel, onBack: () -> Unit) {
    val pairing by viewModel.pairing.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val pairingState by viewModel.pairingState.collectAsStateWithLifecycle()
    val autoSync by viewModel.autoSync.collectAsStateWithLifecycle()

    var confirmUnpair by rememberSaveable { mutableStateOf(false) }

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

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Partner sync") },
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
            when (val state = pairingState) {
                PairingState.Idle, is PairingState.Paired, is PairingState.Failed -> {
                    val current = pairing
                    if (current == null) {
                        NotPaired(
                            problem = (state as? PairingState.Failed)?.message,
                            onPair = { withPermission(viewModel::startPairing) }
                        )
                    } else {
                        Paired(
                            pairing = current,
                            status = status,
                            autoSync = autoSync,
                            onSyncNow = { withPermission(viewModel::syncNow) },
                            onCancelSync = viewModel::cancelSync,
                            onAutoSyncChange = { on ->
                                if (on) withPermission { viewModel.setAutoSync(true) } else viewModel.setAutoSync(false)
                            },
                            onPairAgain = { withPermission(viewModel::startPairing) },
                            onUnpair = { confirmUnpair = true }
                        )
                    }
                }

                PairingState.Searching -> Searching(onCancel = viewModel::cancelPairing)

                is PairingState.Compare -> Compare(
                    code = state.code,
                    partnerName = state.partnerName,
                    onAnswer = viewModel::answerComparison
                )

                is PairingState.WaitingForPartner -> {
                    Text("Now confirm on ${state.partnerName}.", style = MaterialTheme.typography.titleMedium)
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
                "Your plans go straight from one phone to the other over your Wi-Fi, " +
                        "encrypted. They never go to a server. Both phones need to be on the " +
                        "same Wi-Fi network with the app open. If you both change the same " +
                        "thing, the most recent change is kept.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    // A pairing that just finished: say so once.
    (pairingState as? PairingState.Paired)?.let { paired ->
        AlertDialog(
            onDismissRequest = viewModel::pairingResultShown,
            title = { Text("Paired") },
            text = { Text("This phone now syncs with ${paired.partnerName}.") },
            confirmButton = { TextButton(onClick = viewModel::pairingResultShown) { Text("OK") } }
        )
    }

    if (confirmUnpair) {
        AlertDialog(
            onDismissRequest = { confirmUnpair = false },
            title = { Text("Stop syncing?") },
            text = { Text("Both phones keep everything they have now. To sync again, pair again.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmUnpair = false
                    viewModel.unpair()
                }) { Text("Stop syncing") }
            },
            dismissButton = {
                TextButton(onClick = { confirmUnpair = false }) { Text("Cancel") }
            }
        )
    }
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
        "On your partner's phone, open Profile, Partner sync, and tap Pair. Both phones " +
                "need to be on the same Wi-Fi.",
        style = MaterialTheme.typography.bodyMedium
    )
    TextButton(onClick = onCancel) { Text("Cancel") }
}

/** The 6-digit code both phones show, and the question. */
@Composable
private fun Compare(code: String, partnerName: String, onAnswer: (Boolean) -> Unit) {
    Text("Found $partnerName", style = MaterialTheme.typography.titleMedium)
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
    autoSync: Boolean,
    onSyncNow: () -> Unit,
    onCancelSync: () -> Unit,
    onAutoSyncChange: (Boolean) -> Unit,
    onPairAgain: () -> Unit,
    onUnpair: () -> Unit
) {
    val partner = pairing.partnerName.ifBlank { "your partner's phone" }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Paired with", style = MaterialTheme.typography.labelLarge)
            Text(pairing.partnerName.ifBlank { "Your partner's phone" }, style = MaterialTheme.typography.titleLarge)
            Text(
                lastSyncedText(pairing.lastSyncAt),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    SyncProgress(status, partner)

    // A sync the user started can be cancelled while it looks for the partner.
    val manualRunning = !status.auto && status.phase.inProgress
    if (manualRunning) {
        OutlinedButton(onClick = onCancelSync, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
    } else {
        Button(
            onClick = onSyncNow,
            // Auto sync is already mid-sync.
            enabled = !(status.auto && status.phase.inProgress && status.phase != SyncPhase.Searching),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Sync now")
        }
    }
    if (!autoSync && status.phase == SyncPhase.Ready) {
        Text(
            "Tap Sync now on both phones while you're on the same Wi-Fi.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    LabeledSwitch(
        label = "Sync automatically",
        description = "While both phones have the app open on the same Wi-Fi, changes sync " +
                "by themselves. Off: tap Sync now on both phones.",
        checked = autoSync,
        onCheckedChange = onAutoSyncChange
    )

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
private fun SyncProgress(status: SyncStatus, partner: String) {
    val phase = status.phase
    // Auto sync waiting for the partner isn't a sync in progress: no spinning or bar.
    val waiting = status.auto && phase == SyncPhase.Searching
    val working = phase.inProgress && !waiting
    if (!working && phase != SyncPhase.Done && phase != SyncPhase.Failed && !waiting) return

    val message = when (phase) {
        SyncPhase.Searching -> if (waiting) "Auto sync is on. Looking for $partner…" else "Searching for $partner…"
        SyncPhase.Found -> "Found $partner"
        SyncPhase.Connecting -> "Establishing a secure connection…"
        SyncPhase.Syncing -> "Syncing…"
        SyncPhase.Done -> when (val changes = status.changesReceived ?: 0) {
            0 -> "Sync complete. You're up to date."
            1 -> "Sync complete. 1 change from $partner."
            else -> "Sync complete. $changes changes from $partner."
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
    val progress by animateFloatAsState(targetValue = target, label = "sync progress")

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
                imageVector = when (phase) {
                    SyncPhase.Done -> Icons.Filled.CheckCircle
                    SyncPhase.Failed -> Icons.Filled.SyncProblem
                    else -> Icons.Filled.Sync
                },
                contentDescription = null, // the message says it
                tint = when (phase) {
                    SyncPhase.Failed -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.primary
                },
                modifier = Modifier
                    .size(48.dp)
                    .rotate(if (working) -rotation else 0f) // the arrows turn clockwise
            )
            Text(
                message,
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
                color = if (phase == SyncPhase.Failed) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurface,
                // Read out by screen readers as it changes.
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
            if (working || phase == SyncPhase.Done) {
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

/** A label and description with a switch on the right. The whole row is tappable. */
@Composable
private fun LabeledSwitch(
    label: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        // onCheckedChange = null because the row handles the tap.
        Switch(checked = checked, onCheckedChange = null)
    }
}

private fun lastSyncedText(lastSyncAt: Long): String =
    if (lastSyncAt > 0) {
        "Last synced " + DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withZone(ZoneId.systemDefault())
            .format(Instant.ofEpochMilli(lastSyncAt)) + "."
    } else {
        "Not synced yet."
    }
