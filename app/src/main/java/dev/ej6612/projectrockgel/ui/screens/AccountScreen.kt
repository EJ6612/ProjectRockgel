// SPDX-License-Identifier: GPL-3.0-or-later

@file:OptIn(ExperimentalMaterial3Api::class)

package dev.ej6612.projectrockgel.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role as SemanticsRole
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ej6612.projectrockgel.sync.group.AccountCrypto
import dev.ej6612.projectrockgel.sync.group.AccountState
import dev.ej6612.projectrockgel.sync.group.CloudApi
import dev.ej6612.projectrockgel.sync.group.serverHost
import dev.ej6612.projectrockgel.sync.sharing.AccountStatus
import dev.ej6612.projectrockgel.sync.sharing.GroupSyncManager
import dev.ej6612.projectrockgel.viewmodel.AccountViewModel
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * The account screen (SRS R12): signing in or creating an account, and,
 * once signed in, the account's devices, approvals, sign-in history,
 * password, recovery code, signing out and deleting the account.
 */
@Composable
fun AccountScreen(viewModel: AccountViewModel, onOpenBackup: () -> Unit, onBack: () -> Unit) {
    val account by viewModel.account.collectAsStateWithLifecycle()
    val inTeam by viewModel.inTeam.collectAsStateWithLifecycle()
    LaunchedEffect(account?.accountId) {
        // The server's details (its links, and the web portal's address) are
        // needed signed in too, not only for the consent screen.
        viewModel.loadServerInfo()
        if (account != null) viewModel.refresh()
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Account") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // An account holds the team's keys, not the plan: say so while no team cloud keeps it (R11.7).
            if (account != null && !inTeam) PlanNotInAccountCard(onOpenBackup)
            AccountContent(viewModel, compact = false)
        }
    }
}

/**
 * Says that the account doesn't hold the plan, so signing in on a new phone
 * doesn't bring it back unless the account is in a wedding team, whose
 * team cloud keeps it.
 */
@Composable
private fun PlanNotInAccountCard(onOpenBackup: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Your plan isn't in your account", style = MaterialTheme.typography.titleMedium)
            Text(
                "Your account keeps your place in a wedding team, not your plan. Start or join a wedding " +
                        "team: its server keeps the team's plan, encrypted, for any phone you sign in on. " +
                        "Until then, keep a backup file somewhere safe."
            )
            Button(onClick = onOpenBackup) { Text("Backup & restore") }
        }
    }
}

/**
 * The account's steps, also used inside onboarding and the Sharing screen
 * ([compact]): there, a signed-in account shows only its name.
 */
@Composable
fun ColumnScope.AccountContent(viewModel: AccountViewModel, compact: Boolean) {
    val account by viewModel.account.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()

    status.working?.let { working ->
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        Text(working, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
    status.problem?.let { MessageCard(it, isProblem = true, onDismiss = viewModel::dismissProblem) }
    status.notice?.let { MessageCard(it, isProblem = false, onDismiss = viewModel::dismissProblem) }

    val current = account
    when {
        status.recoveryCode != null -> RecoveryCodeCard(status.recoveryCode!!, onSaved = viewModel::recoveryCodeSaved)
        status.waitingCode != null -> WaitingForApproval(status.waitingCode!!, onCancel = viewModel::cancelSignIn)
        current == null -> SignInOrCreate(viewModel, status)
        status.needsNewPassword -> NewPasswordForm(current, busy = status.busy, onSave = viewModel::setNewPassword)
        compact -> Text("Signed in as ${current.username} on ${serverHost(current.server)}.", style = MaterialTheme.typography.bodyLarge)
        else -> AccountDetails(current, status, viewModel)
    }
}

@Composable
private fun MessageCard(text: String, isProblem: Boolean, onDismiss: () -> Unit) {
    Card(
        colors = if (isProblem) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
        else CardDefaults.cardColors(),
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite }
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text,
                color = if (isProblem) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onDismiss) { Text("OK") }
        }
    }
}

// ---- Signing in, creating an account ----

@Composable
private fun SignInOrCreate(viewModel: AccountViewModel, status: AccountStatus) {
    var creating by rememberSaveable { mutableStateOf(false) }
    var username by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var useRecovery by rememberSaveable { mutableStateOf(false) }
    var deviceName by rememberSaveable { mutableStateOf(viewModel.defaultDeviceName) }
    var agreed by rememberSaveable { mutableStateOf(false) }
    var choosingServer by rememberSaveable { mutableStateOf(false) }
    // Signed out, the chosen server is the one used (R11.11a).
    val server by viewModel.chosenServer.collectAsStateWithLifecycle()

    Text(
        "The couple and the Day-of Coordinator sync through an account on ${serverHost(server)}, which they can " +
                "use on several devices. Your password never leaves this phone.",
        style = MaterialTheme.typography.bodyMedium
    )
    ListItem(
        headlineContent = { Text("Server") },
        supportingContent = {
            Text(if (server == GroupSyncManager.DEFAULT_SERVER) "${serverHost(server)}, the Rockgel server" else "${serverHost(server)}, your own server")
        },
        trailingContent = {
            TextButton(onClick = { choosingServer = true }, enabled = !status.busy) { Text("Change") }
        }
    )
    if (choosingServer) {
        ServerDialog(
            current = server,
            onUse = { address ->
                choosingServer = false
                agreed = false
                viewModel.chooseServer(address)
            },
            onUseDefault = {
                choosingServer = false
                agreed = false
                viewModel.useDefaultServer()
            },
            onDismiss = { choosingServer = false }
        )
    }
    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
        SegmentedButton(
            selected = !creating, onClick = { creating = false },
            shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2)
        ) { Text("Sign in") }
        SegmentedButton(
            selected = creating, onClick = { creating = true },
            shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2)
        ) { Text("Create account") }
    }

    OutlinedTextField(
        value = username,
        onValueChange = { username = it.filterNot(Char::isWhitespace).take(30) },
        label = { Text("Username") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Next, autoCorrectEnabled = false),
        supportingText = if (creating) {
            { Text("3 to 30 letters, numbers or _. It can't be changed later.") }
        } else {
            null
        },
        isError = creating && username.isNotEmpty() && !AccountCrypto.isValidUsername(username),
        modifier = Modifier.fillMaxWidth()
    )
    OutlinedTextField(
        value = password,
        onValueChange = { password = it },
        label = { Text(if (!creating && useRecovery) "Recovery code" else "Password") },
        singleLine = true,
        visualTransformation = if (!creating && useRecovery) androidx.compose.ui.text.input.VisualTransformation.None
        else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next, autoCorrectEnabled = false),
        supportingText = passwordHint(creating, username, password)?.let { hint -> { Text(hint) } },
        modifier = Modifier.fillMaxWidth()
    )
    if (creating) {
        OutlinedTextField(
            value = confirm,
            onValueChange = { confirm = it },
            label = { Text("Password again") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
            isError = confirm.isNotEmpty() && confirm != password,
            modifier = Modifier.fillMaxWidth()
        )
    }
    OutlinedTextField(
        value = deviceName,
        onValueChange = { deviceName = it.take(40) },
        label = { Text("This phone's name") },
        supportingText = { Text("Shown in your list of devices.") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )

    if (creating) {
        PolicyLinks(status.serverInfo, server)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(value = agreed, role = SemanticsRole.Checkbox, onValueChange = { agreed = it }),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(checked = agreed, onCheckedChange = null)
            Text(
                "I agree to the privacy policy and terms of use of ${serverHost(server)}.",
                modifier = Modifier.padding(start = 8.dp)
            )
        }
        Button(
            onClick = { viewModel.createAccount(username, password, deviceName) },
            enabled = !status.busy && agreed && AccountCrypto.isValidUsername(username) &&
                    AccountCrypto.passwordProblem(username, password) == null && confirm == password,
            modifier = Modifier.fillMaxWidth()
        ) { Text("Create account") }
    } else {
        Button(
            onClick = { viewModel.signIn(username, password, useRecovery, deviceName) },
            enabled = !status.busy && username.isNotBlank() && password.isNotEmpty() &&
                    (!useRecovery || AccountCrypto.isValidRecoveryCode(password)),
            modifier = Modifier.fillMaxWidth()
        ) { Text("Sign in") }
        TextButton(onClick = {
            useRecovery = !useRecovery
            password = ""
        }) { Text(if (useRecovery) "Use your password instead" else "Forgot your password? Use your recovery code") }
    }
}

private fun passwordHint(creating: Boolean, username: String, password: String): String? {
    if (!creating) return null
    if (password.isEmpty()) return "At least ${AccountCrypto.MIN_PASSWORD_CHARS} characters. A few words make a good password."
    return when (AccountCrypto.passwordProblem(username, password)) {
        AccountCrypto.PasswordProblem.TooShort -> "At least ${AccountCrypto.MIN_PASSWORD_CHARS} characters."
        AccountCrypto.PasswordProblem.TooCommon -> "That password is too easy to guess. Try a few unrelated words."
        null -> null
    }
}

/**
 * Choosing the server: Rockgel's, or the user's own over HTTPS (R11.11a).
 * The address is checked before it's used (R11.11b).
 */
@Composable
private fun ServerDialog(current: String, onUse: (String) -> Unit, onUseDefault: () -> Unit, onDismiss: () -> Unit) {
    val default = GroupSyncManager.DEFAULT_SERVER
    var own by rememberSaveable { mutableStateOf(current != default) }
    var address by rememberSaveable { mutableStateOf(if (current != default) current else "https://") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose a server") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "Your account, your team's sync and your team's cloud are all on one server. If you or someone " +
                            "you trust runs a Rockgel server, you can use it instead of ${serverHost(default)}: Rockgel then " +
                            "doesn't contact ${serverHost(default)} at all.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    "An account stays on the server it was created on, so sign in on the server you created it on. " +
                            "Everyone in a wedding team uses the same server: invites take care of that.",
                    style = MaterialTheme.typography.bodyMedium
                )
                ServerOption(selected = !own, title = "The Rockgel server", detail = serverHost(default)) { own = false }
                ServerOption(selected = own, title = "Your own server", detail = "Its address, starting with https://") { own = true }
                if (own) {
                    OutlinedTextField(
                        value = address,
                        onValueChange = { address = it.trim() },
                        label = { Text("Server address") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done, autoCorrectEnabled = false
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { if (own) onUse(address) else onUseDefault() },
                enabled = !own || address.removePrefix("https://").isNotBlank()
            ) { Text(if (own) "Check and use" else "Use") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun ServerOption(selected: Boolean, title: String, detail: String, onSelect: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = SemanticsRole.RadioButton, onClick = onSelect),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(modifier = Modifier.padding(start = 8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** The server's privacy policy and terms of use, linked when creating an account (R12.2d, R14.5). */
@Composable
internal fun PolicyLinks(info: CloudApi.Info?, server: String) {
    val uriHandler = LocalUriHandler.current
    Text(
        "Creating an account on ${serverHost(server)} means it keeps your username, your devices' names, which teams " +
                "you're in, and for 30 days where you signed in from. It can't read your plan.",
        style = MaterialTheme.typography.bodyMedium
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { uriHandler.openUri(info?.privacyPolicy ?: "$server/privacy") }) { Text("Privacy policy") }
        TextButton(onClick = { uriHandler.openUri(info?.termsOfUse ?: "$server/terms") }) { Text("Terms of use") }
    }
}

@Composable
private fun WaitingForApproval(code: String, onCancel: () -> Unit) {
    Text("Approve on another device", style = MaterialTheme.typography.titleMedium)
    Text(
        "Your account asks for approval of new devices. Open Rockgel on a phone that's signed in, or the web " +
                "portal, and approve this sign-in if it shows this code:"
    )
    CodeText(code)
    Text("No device left? Cancel, then sign in with your recovery code.", style = MaterialTheme.typography.bodyMedium)
    OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
}

@Composable
private fun RecoveryCodeCard(code: String, onSaved: () -> Unit) {
    val context = LocalContext.current
    var written by rememberSaveable { mutableStateOf(false) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Your recovery code", style = MaterialTheme.typography.titleMedium)
            Text(
                "If you forget your password, this code is the only way back into your account. Write it down and " +
                        "keep it somewhere safe. It won't be shown again."
            )
            Text(
                AccountCrypto.formatRecoveryCode(code),
                style = MaterialTheme.typography.titleLarge,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.semantics {
                    contentDescription = AccountCrypto.normalizeRecoveryCode(code).toList().joinToString(" ")
                }
            )
            OutlinedButton(onClick = {
                context.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("Rockgel recovery code", AccountCrypto.formatRecoveryCode(code)))
            }) { Text("Copy") }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .toggleable(value = written, role = SemanticsRole.Checkbox, onValueChange = { written = it }),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(checked = written, onCheckedChange = null)
                Text("I've saved my recovery code", modifier = Modifier.padding(start = 8.dp))
            }
            Button(onClick = onSaved, enabled = written) { Text("Continue") }
        }
    }
}

@Composable
private fun NewPasswordForm(account: AccountState, busy: Boolean, onSave: (String) -> Unit) {
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    Text("Choose a new password", style = MaterialTheme.typography.titleMedium)
    Text("You signed in with your recovery code. Choose a new password for ${account.username}.")
    OutlinedTextField(
        value = password,
        onValueChange = { password = it },
        label = { Text("New password") },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        supportingText = passwordHint(true, account.username, password)?.let { hint -> { Text(hint) } },
        modifier = Modifier.fillMaxWidth()
    )
    OutlinedTextField(
        value = confirm,
        onValueChange = { confirm = it },
        label = { Text("New password again") },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        isError = confirm.isNotEmpty() && confirm != password,
        modifier = Modifier.fillMaxWidth()
    )
    Button(
        onClick = { onSave(password) },
        enabled = !busy && confirm == password && AccountCrypto.passwordProblem(account.username, password) == null,
        modifier = Modifier.fillMaxWidth()
    ) { Text("Save password") }
}

// ---- Signed in ----

/** Which password dialog is open on the account screen. */
private sealed interface AccountDialog {
    data object Rename : AccountDialog
    data class SignOutDevice(val id: String, val name: String) : AccountDialog
    data object ApprovalOff : AccountDialog
    data object ChangePassword : AccountDialog
    data object NewRecoveryCode : AccountDialog
    data object SignOut : AccountDialog
    data object Delete : AccountDialog
}

@Composable
private fun AccountDetails(account: AccountState, status: AccountStatus, viewModel: AccountViewModel) {
    val uriHandler = LocalUriHandler.current
    var dialog by remember { mutableStateOf<AccountDialog?>(null) }
    val info = status.info

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(account.username, style = MaterialTheme.typography.titleMedium)
            Text("On ${serverHost(account.server)}")
            info?.createdAt?.let { day(it) }?.let { Text("Member since $it", style = MaterialTheme.typography.bodySmall) }
        }
    }

    ApprovalRequests(status.approvals, busy = status.busy, onAnswer = viewModel::answerApproval)

    SectionHeading("Approval")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = info?.requireApproval == true,
                enabled = info != null && !status.busy,
                role = SemanticsRole.Switch,
                onValueChange = { on -> if (on) viewModel.setRequireApproval(true, null) else dialog = AccountDialog.ApprovalOff }
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text("Approve new sign-ins")
            Text(
                "A new device, or the web portal, needs a yes from one of your signed-in devices.",
                style = MaterialTheme.typography.bodySmall
            )
        }
        Switch(checked = info?.requireApproval == true, onCheckedChange = null, enabled = info != null)
    }

    SectionHeading("Devices")
    info?.devices?.forEach { device ->
        ListItem(
            headlineContent = { Text(if (device.current) "${device.name} (this phone)" else device.name) },
            supportingContent = {
                Text(listOfNotNull(platformName(device.platform), device.lastUsed.takeIf { it.isNotEmpty() }?.let { "last used ${day(it) ?: it}" })
                    .joinToString(" · "))
            },
            leadingContent = { Icon(Icons.Filled.PhoneAndroid, contentDescription = null) },
            trailingContent = {
                if (device.current) {
                    TextButton(onClick = { dialog = AccountDialog.Rename }, enabled = !status.busy) { Text("Rename") }
                } else {
                    TextButton(onClick = { dialog = AccountDialog.SignOutDevice(device.id, device.name) }, enabled = !status.busy) {
                        Text("Sign out")
                    }
                }
            }
        )
    }

    SectionHeading("Password and recovery code")
    OutlinedButton(onClick = { dialog = AccountDialog.ChangePassword }, enabled = !status.busy, modifier = Modifier.fillMaxWidth()) {
        Text("Change password")
    }
    OutlinedButton(onClick = { dialog = AccountDialog.NewRecoveryCode }, enabled = !status.busy, modifier = Modifier.fillMaxWidth()) {
        Text("Make a new recovery code")
    }

    if (!info?.signIns.isNullOrEmpty()) {
        SectionHeading("Sign-ins in the last 30 days")
        info!!.signIns.take(MAX_SIGN_INS).forEach { signIn ->
            Text("${time(signIn.at) ?: signIn.at} · ${signIn.via} · ${signIn.ip}", style = MaterialTheme.typography.bodySmall)
        }
    }

    // SRS R12.8: the web portal, where the account can be seen and managed
    // from a browser. Its address comes from the server; until that has
    // loaded, every Rockgel server serves it at /account.
    SectionHeading("Web portal")
    Text(
        "See your account, devices, sign-ins and teams in a web browser, such as on a computer, and " +
                "delete the account there. Sign in with your username and password.",
        style = MaterialTheme.typography.bodyMedium
    )
    val portal = status.serverInfo?.portal?.takeIf { it.startsWith(account.server) } ?: "${account.server}/account"
    OutlinedButton(onClick = { uriHandler.openUri(portal) }, modifier = Modifier.fillMaxWidth()) {
        Text("Open the web portal")
    }
    Text(portal.removePrefix("https://"), style = MaterialTheme.typography.bodySmall)

    HorizontalDivider()
    TextButton(onClick = { dialog = AccountDialog.SignOut }, enabled = !status.busy) { Text("Sign out of this phone") }
    TextButton(onClick = { dialog = AccountDialog.Delete }, enabled = !status.busy) {
        Text("Delete account", color = MaterialTheme.colorScheme.error)
    }

    when (val d = dialog) {
        null -> Unit
        AccountDialog.Rename -> TextDialog(
            title = "Rename this phone",
            label = "Name",
            initial = account.deviceName,
            confirm = "Rename",
            onConfirm = { viewModel.renameDevice(it); dialog = null },
            onDismiss = { dialog = null }
        )
        is AccountDialog.SignOutDevice -> PasswordDialog(
            title = "Sign out ${d.name}?",
            text = "It stops syncing at once, and your team moves to a new key. The plan stays on it.",
            confirm = "Sign out",
            onConfirm = { viewModel.signOutDevice(d.id, it); dialog = null },
            onDismiss = { dialog = null }
        )
        AccountDialog.ApprovalOff -> PasswordDialog(
            title = "Stop approving sign-ins?",
            text = "New devices will then sign in with your password alone.",
            confirm = "Turn off",
            onConfirm = { viewModel.setRequireApproval(false, it); dialog = null },
            onDismiss = { dialog = null }
        )
        AccountDialog.ChangePassword -> ChangePasswordDialog(
            account = account,
            onConfirm = { current, new -> viewModel.changePassword(current, new); dialog = null },
            onDismiss = { dialog = null }
        )
        AccountDialog.NewRecoveryCode -> PasswordDialog(
            title = "Make a new recovery code?",
            text = "Your old recovery code stops working.",
            confirm = "Make new code",
            onConfirm = { viewModel.newRecoveryCode(it); dialog = null },
            onDismiss = { dialog = null }
        )
        AccountDialog.SignOut -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Sign out of this phone?") },
            text = {
                Text("This phone stops syncing with your team, and forgets your account's keys. The plan as it is stays on this phone.")
            },
            confirmButton = { TextButton(onClick = { viewModel.signOut(); dialog = null }) { Text("Sign out") } },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text("Cancel") } }
        )
        AccountDialog.Delete -> PasswordDialog(
            title = "Delete your account?",
            text = "Your account, its backups and its place in your wedding team are deleted from the server at once, " +
                    "on every device. This can't be undone. The plan stays on your phones.",
            confirm = "Delete account",
            onConfirm = { viewModel.deleteAccount(it); dialog = null },
            onDismiss = { dialog = null }
        )
    }
}

/** Sign-ins waiting for this account's approval, each with its code (R12.5). */
@Composable
internal fun ApprovalRequests(approvals: List<CloudApi.Approval>, busy: Boolean, onAnswer: (String, Boolean) -> Unit) {
    approvals.forEach { approval ->
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val who = if (approval.kind == "portal") "The web portal" else approval.name.ifBlank { "A new device" }
                Text("$who wants to sign in to your account", style = MaterialTheme.typography.titleSmall)
                Text("From ${approval.ip}. Approve only if it shows this code, and you're the one signing in:")
                CodeText(approval.code)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onAnswer(approval.id, true) }, enabled = !busy) { Text("Codes match: approve") }
                    OutlinedButton(onClick = { onAnswer(approval.id, false) }, enabled = !busy) { Text("Decline") }
                }
            }
        }
    }
}

/**
 * Shown over the app when a sign-in waits for approval: there is no push
 * service, so a signed-in device shows it when its user opens the app (R12.5).
 */
@Composable
fun PendingApprovalsDialog(viewModel: AccountViewModel) {
    val status by viewModel.status.collectAsStateWithLifecycle()
    var dismissed by rememberSaveable { mutableStateOf(listOf<String>()) }
    val approval = status.approvals.firstOrNull { it.id !in dismissed } ?: return
    AlertDialog(
        onDismissRequest = { dismissed = dismissed + approval.id },
        title = { Text("Approve a sign-in?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val who = if (approval.kind == "portal") "The web portal" else approval.name.ifBlank { "A new device" }
                Text("$who wants to sign in to your account, from ${approval.ip}. Approve only if it shows this code:")
                CodeText(approval.code)
            }
        },
        confirmButton = {
            TextButton(onClick = { viewModel.answerApproval(approval.id, true) }, enabled = !status.busy) { Text("Codes match: approve") }
        },
        dismissButton = {
            TextButton(onClick = { viewModel.answerApproval(approval.id, false) }, enabled = !status.busy) { Text("Decline") }
        }
    )
}

@Composable
private fun PasswordDialog(title: String, text: String, confirm: String, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var password by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text)
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Your password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(password) }, enabled = password.isNotEmpty()) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun ChangePasswordDialog(account: AccountState, onConfirm: (String, String) -> Unit, onDismiss: () -> Unit) {
    var current by remember { mutableStateOf("") }
    var new by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Change password") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Your other devices stay signed in.")
                SecretField("Current password", current) { current = it }
                SecretField("New password", new) { new = it }
                SecretField("New password again", again) { again = it }
                passwordHint(true, account.username, new)?.takeIf { new.isNotEmpty() }?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(current, new) },
                enabled = current.isNotEmpty() && new == again && AccountCrypto.passwordProblem(account.username, new) == null
            ) { Text("Change") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun TextDialog(title: String, label: String, initial: String, confirm: String, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var value by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it.take(40) },
                label = { Text(label) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = { TextButton(onClick = { onConfirm(value) }, enabled = value.isNotBlank()) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun SecretField(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun SectionHeading(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 4.dp))
}

private const val MAX_SIGN_INS = 20

private fun platformName(platform: String): String? = when (platform) {
    "android" -> "Android"
    "ios" -> "iPhone or iPad"
    else -> null
}

/** A day, "2027-04-01", or a time's day, in the user's format. */
private fun day(text: String): String? {
    val date = runCatching { LocalDate.parse(text) }.getOrNull()
        ?: runCatching { Instant.parse(text).atZone(ZoneId.systemDefault()).toLocalDate() }.getOrNull()
        ?: return null
    return DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(date)
}

private fun time(text: String): String? = runCatching {
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .format(Instant.parse(text).atZone(ZoneId.systemDefault()))
}.getOrNull()
