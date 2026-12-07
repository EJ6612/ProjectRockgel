package dev.ej6612.projectrockgel.ui.screens

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.BarcodeEncoder
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import dev.ej6612.projectrockgel.backup.BackupCrypto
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
 * Pairing: one phone shows a QR code, the other scans it (or types the code
 * under it). The code is the secret that encrypts every sync; it never goes
 * over the network.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SyncScreen(viewModel: SyncViewModel, onBack: () -> Unit) {
    val pairing by viewModel.pairing.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    var confirmUnpair by rememberSaveable { mutableStateOf(false) }
    var typingCode by rememberSaveable { mutableStateOf(false) }

    // What to do once the local network permission is answered (Android 17+).
    var afterPermission by remember { mutableStateOf<(() -> Unit)?>(null) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        viewModel.permissionChanged()
        afterPermission?.invoke()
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

    // The QR scanner. It asks for the camera itself.
    val scanLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        result.contents?.let(viewModel::pairWith)
    }

    LaunchedEffect(viewModel.message) {
        viewModel.message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.messageShown()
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
            val current = pairing
            when {
                current == null -> NotPaired(
                    onShowCode = { withPermission(viewModel::showPairingCode) },
                    onScan = {
                        withPermission {
                            scanLauncher.launch(
                                ScanOptions()
                                    .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                    .setPrompt("Scan the code on your partner's phone")
                                    .setBeepEnabled(false)
                                    .setOrientationLocked(false)
                            )
                        }
                    },
                    onType = { withPermission { typingCode = true } }
                )

                current.partnerDeviceId == null -> WaitingForPartner(
                    pairing = current,
                    status = status,
                    onCancel = viewModel::unpair
                )

                else -> Paired(
                    pairing = current,
                    status = status,
                    onSyncNow = viewModel::syncNow,
                    onUnpair = { confirmUnpair = true }
                )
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
                        "encrypted with your pairing code. They never go to a server. Both " +
                        "phones need to be on the same Wi-Fi network with the app open. " +
                        "If you both change the same thing, the most recent change is kept.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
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

    if (typingCode) {
        TypeCodeDialog(
            onSubmit = { code ->
                typingCode = false
                viewModel.pairWith(code)
            },
            onDismiss = { typingCode = false }
        )
    }
}

@Composable
private fun NotPaired(onShowCode: () -> Unit, onScan: () -> Unit, onType: () -> Unit) {
    Text(
        "Pair with your partner's phone to plan together. Everything you both add, " +
                "change or tick off is shared between your phones.",
        style = MaterialTheme.typography.bodyMedium
    )
    Text(
        "On one phone, tap Show pairing code. On the other, tap Scan partner's code.",
        style = MaterialTheme.typography.bodyMedium
    )
    Button(onClick = onShowCode, modifier = Modifier.fillMaxWidth()) {
        Text("Show pairing code")
    }
    OutlinedButton(onClick = onScan, modifier = Modifier.fillMaxWidth()) {
        Text("Scan partner's code")
    }
    TextButton(onClick = onType, modifier = Modifier.fillMaxWidth()) {
        Text("Type a code instead")
    }
}

/** The QR code (and the same code as text), until the partner's phone connects. */
@Composable
private fun WaitingForPartner(pairing: SyncPairing, status: SyncStatus, onCancel: () -> Unit) {
    val payload = SyncViewModel.qrPayload(pairing)
    val qr: Bitmap? = remember(payload) {
        runCatching { BarcodeEncoder().encodeBitmap(payload, BarcodeFormat.QR_CODE, 600, 600) }.getOrNull()
    }

    // The phone that scanned the code just waits.
    if (!pairing.madeHere) {
        Text(
            if (status.phase == SyncPhase.Failed) status.problem.orEmpty()
            else "Connecting to your partner's phone… Make sure it is on the same Wi-Fi with " +
                    "this screen open.",
            style = MaterialTheme.typography.bodyMedium
        )
        TextButton(onClick = onCancel) { Text("Cancel") }
        return
    }

    Text(
        "Scan this code with your partner's phone (Profile, Partner sync, Scan partner's code).",
        style = MaterialTheme.typography.bodyMedium
    )
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (qr != null) {
            // Always dark on white, so scanners can read it in dark mode too.
            Box(
                Modifier
                    .background(Color.White, RoundedCornerShape(12.dp))
                    .padding(12.dp)
            ) {
                Image(
                    bitmap = qr.asImageBitmap(),
                    contentDescription = "Pairing QR code",
                    modifier = Modifier.size(240.dp)
                )
            }
        }
        Text(
            text = BackupCrypto.formatRecoveryCode(pairing.pairingCode),
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(top = 12.dp)
        )
    }
    Text(
        if (status.phase == SyncPhase.Failed) status.problem.orEmpty()
        else "Waiting for your partner's phone…",
        style = MaterialTheme.typography.bodyMedium,
        color = if (status.phase == SyncPhase.Failed) MaterialTheme.colorScheme.error
        else MaterialTheme.colorScheme.onSurfaceVariant
    )
    Text(
        "Keep this code private: anyone with it can sync with your plans.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    TextButton(onClick = onCancel) { Text("Cancel") }
}

@Composable
private fun Paired(pairing: SyncPairing, status: SyncStatus, onSyncNow: () -> Unit, onUnpair: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Paired with", style = MaterialTheme.typography.labelLarge)
            Text(pairing.partnerName ?: "Your partner's phone", style = MaterialTheme.typography.titleLarge)
            Text(statusText(status, pairing.lastSyncAt), style = MaterialTheme.typography.bodyMedium,
                color = if (status.phase == SyncPhase.Failed) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    Button(
        onClick = onSyncNow,
        enabled = status.phase != SyncPhase.Syncing && status.phase != SyncPhase.NeedsPermission,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(if (status.phase == SyncPhase.Syncing) "Syncing…" else "Sync now")
    }
    TextButton(onClick = onUnpair) { Text("Stop syncing") }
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
        SyncPhase.NeedsPermission -> last
        SyncPhase.Off -> last
    }
}

/** Typing the code shown under the partner's QR code. */
@Composable
private fun TypeCodeDialog(onSubmit: (String) -> Unit, onDismiss: () -> Unit) {
    var typed by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Enter pairing code") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Type the code shown under the QR code on your partner's phone.")
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it },
                    singleLine = true,
                    placeholder = { Text("XXXX-XXXX-XXXX-XXXX-XXXX-XXXX") },
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Characters,
                        autoCorrectEnabled = false
                    )
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSubmit(typed) },
                enabled = BackupCrypto.isValidRecoveryCode(typed)
            ) { Text("Pair") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
