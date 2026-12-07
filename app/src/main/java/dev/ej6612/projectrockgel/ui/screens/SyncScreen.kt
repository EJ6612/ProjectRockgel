package dev.ej6612.projectrockgel.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.semantics.contentDescription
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
                            onSyncNow = viewModel::syncNow,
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
    onSyncNow: () -> Unit,
    onPairAgain: () -> Unit,
    onUnpair: () -> Unit
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Paired with", style = MaterialTheme.typography.labelLarge)
            Text(pairing.partnerName.ifBlank { "Your partner's phone" }, style = MaterialTheme.typography.titleLarge)
            Text(
                statusText(status, pairing.lastSyncAt),
                style = MaterialTheme.typography.bodyMedium,
                color = if (status.phase == SyncPhase.Failed) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
    Button(
        onClick = onSyncNow,
        enabled = status.phase != SyncPhase.Syncing && status.phase != SyncPhase.NeedsPermission,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(if (status.phase == SyncPhase.Syncing) "Syncing…" else "Sync now")
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // e.g. after the partner reinstalled the app or got a new phone.
        TextButton(onClick = onPairAgain) { Text("Pair again") }
        TextButton(onClick = onUnpair) { Text("Stop syncing") }
    }
}

private fun statusText(status: SyncStatus, lastSyncAt: Long): String {
    val last = if (lastSyncAt > 0) {
        "Last synced " + DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withZone(ZoneId.systemDefault())
            .format(Instant.ofEpochMilli(lastSyncAt)) + "."
    } else {
        "Not synced yet."
    }
    return when (status.phase) {
        SyncPhase.Syncing -> "Syncing…"
        SyncPhase.Connected -> "Up to date. $last"
        SyncPhase.Searching -> "Looking for your partner's phone on this Wi-Fi. $last"
        SyncPhase.Failed -> "${status.problem.orEmpty()} $last"
        SyncPhase.NeedsPermission, SyncPhase.Off -> last
    }
}
