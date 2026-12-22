// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role as SemanticsRole
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ej6612.projectrockgel.sync.group.EndReason
import dev.ej6612.projectrockgel.sync.group.GroupClient
import dev.ej6612.projectrockgel.sync.group.GroupState
import dev.ej6612.projectrockgel.sync.group.InviteLink
import dev.ej6612.projectrockgel.sync.group.MyInvite
import dev.ej6612.projectrockgel.sync.group.PendingJoin
import dev.ej6612.projectrockgel.sync.group.Role
import dev.ej6612.projectrockgel.sync.group.serverHost
import dev.ej6612.projectrockgel.sync.sharing.SharingStatus
import dev.ej6612.projectrockgel.viewmodel.SharingViewModel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Sharing the plan with the wedding team through the Rockgel server (SRS
 * R11): start a team or join one with an invite link, invite people, and
 * approve them after comparing a 6-digit code.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SharingScreen(viewModel: SharingViewModel, onOpenAccount: () -> Unit, onBack: () -> Unit) {
    val account by viewModel.account.collectAsStateWithLifecycle()
    val group by viewModel.group.collectAsStateWithLifecycle()
    val pendingJoin by viewModel.pendingJoin.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val incomingLink by viewModel.incomingLink.collectAsStateWithLifecycle()
    val yourName by viewModel.yourName.collectAsStateWithLifecycle()

    // While open, the screen checks for join requests and answers.
    LifecycleStartEffect(viewModel) {
        viewModel.screenShown(true)
        onStopOrDispose { viewModel.screenShown(false) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Wedding team") },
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
            if (status.busy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            status.problem?.let { problem ->
                ProblemCard(problem, onDismiss = viewModel::dismissProblem)
            }
            status.notice?.let { notice ->
                Card(modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
                    Row(
                        modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(notice, modifier = Modifier.weight(1f))
                        TextButton(onClick = viewModel::dismissProblem) { Text("OK") }
                    }
                }
            }

            val current = group
            val pending = pendingJoin
            when {
                current != null -> InGroup(current, status, viewModel)
                pending != null -> WaitingToJoin(pending, onCancel = viewModel::cancelJoin)
                else -> NotInGroup(
                    busy = status.busy,
                    incomingLink = incomingLink,
                    yourName = yourName,
                    accountName = account?.username,
                    accountServer = account?.server,
                    needsAccount = viewModel::needsAccountFor,
                    signInFor = viewModel::signInFor,
                    onOpenAccount = onOpenAccount,
                    onCreate = viewModel::createGroup,
                    onJoin = { link, name -> viewModel.join(link, name) }
                )
            }
        }
    }
}

@Composable
private fun ProblemCard(problem: String, onDismiss: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite }
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                problem,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onDismiss) { Text("OK") }
        }
    }
}

// ---- Not in a team ----

@Composable
private fun NotInGroup(
    busy: Boolean,
    incomingLink: String?,
    yourName: String,
    accountName: String?,
    accountServer: String?,
    needsAccount: (String) -> Boolean,
    signInFor: (String) -> Unit,
    onOpenAccount: () -> Unit,
    onCreate: () -> Unit,
    onJoin: (link: String, name: String) -> Unit
) {
    var showConsent by rememberSaveable { mutableStateOf(false) }
    var link by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }

    // The name box starts with this phone's own name, once it has loaded.
    LaunchedEffect(yourName) {
        if (name.isEmpty()) name = yourName
    }

    // A link opened from a message or the invite page fills the box.
    LaunchedEffect(incomingLink) {
        incomingLink?.let { link = it }
    }

    Text(
        "Share your wedding plan with your partner and your wedding team. " +
                "Everyone's changes reach everyone else's phone.",
        style = MaterialTheme.typography.bodyLarge
    )

    SectionTitle("Join a wedding team")
    Text("Paste the invite link someone sent you, or open the link on this phone.")
    OutlinedTextField(
        value = link,
        onValueChange = { link = it },
        label = { Text("Invite link") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    OutlinedTextField(
        value = name,
        onValueChange = { name = it },
        label = { Text("Your name") },
        supportingText = { Text("Shown to the person who invited you and to your team.") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    JoinConsent(link)
    // A partner or coordinator joins with their account (R12.1a).
    if (accountName == null && joinServerHost(link) != null && needsAccount(link)) {
        Text(
            "You're invited as ${InviteLink.parse(link)?.let { roleName(it.role) } ?: "a member"}. " +
                    "Sign in or create an account first, so the plan syncs to all your devices."
        )
        Button(
            onClick = {
                signInFor(link)
                onOpenAccount()
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Sign in or create an account") }
    } else {
        Button(
            onClick = { onJoin(link, name) },
            enabled = !busy && joinServerHost(link) != null,
            modifier = Modifier.fillMaxWidth()
        ) { Text("Agree and ask to join") }
    }

    HorizontalDivider()

    SectionTitle("Start a wedding team")
    Text("For the couple: start a team, then invite your partner, coordinator and viewers.")
    if (accountName == null) {
        Text("Starting a team needs an account, so the plan syncs to all your devices.")
        OutlinedButton(onClick = onOpenAccount, modifier = Modifier.fillMaxWidth()) {
            Text("Sign in or create an account")
        }
    } else {
        Text(
            "You'll start it as $accountName, on ${accountServer?.let(::serverHost) ?: "your server"}.",
            style = MaterialTheme.typography.bodyMedium
        )
        OutlinedButton(
            onClick = { showConsent = true },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth()
        ) { Text("Start a team") }
    }

    if (showConsent && accountServer != null) {
        StartTeamDialog(
            server = accountServer,
            onConfirm = {
                showConsent = false
                onCreate()
            },
            onDismiss = { showConsent = false }
        )
    }
}

/**
 * Choosing the sync method, which can't be changed later (R11.1e), and
 * agreeing to use the server, named (R14.5, R11.11c).
 */
@Composable
private fun StartTeamDialog(server: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    var method by rememberSaveable { mutableStateOf(0) }
    val host = serverHost(server)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Start a wedding team") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("How should the team's phones sync? This can't be changed later.")
                Column(Modifier.selectableGroup()) {
                    MethodOption(
                        selected = method == 0,
                        title = "Online, through a server",
                        detail = "Syncs wherever you are. Wi-Fi sync can be added as a backup later.",
                        enabled = true,
                        onSelect = { method = 0 }
                    )
                    MethodOption(
                        selected = method == 1,
                        title = "Wi-Fi only",
                        detail = "Only when phones are on the same Wi-Fi. Coming in a later update.",
                        enabled = false,
                        onSelect = { method = 1 }
                    )
                }
                Text(
                    "Your plan will be sent through $host. It is encrypted on this phone first: " +
                            "the server only passes on and briefly keeps data it can't read. " +
                            "It does see when your team's phones connect.",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = method == 0) { Text("Agree and start") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun MethodOption(
    selected: Boolean,
    title: String,
    detail: String,
    enabled: Boolean,
    onSelect: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, enabled = enabled, role = SemanticsRole.RadioButton, onClick = onSelect)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.Top
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Column(Modifier.padding(start = 8.dp)) {
            Text(title, fontWeight = FontWeight.Medium)
            Text(detail, style = MaterialTheme.typography.bodySmall)
        }
    }
}

// ---- Joining ----

@Composable
private fun WaitingToJoin(pending: PendingJoin, onCancel: () -> Unit) {
    SectionTitle("Waiting for approval")
    Text("The person who invited you needs to approve you. Check that their phone shows this code:")
    CodeText(pending.code)
    Text(
        "If the codes don't match, don't let them approve: tap Cancel and ask for a new invite.",
        style = MaterialTheme.typography.bodyMedium
    )
    OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
}

// ---- In a team ----

@Composable
private fun InGroup(group: GroupState, status: SharingStatus, viewModel: SharingViewModel) {
    val account by viewModel.account.collectAsStateWithLifecycle()
    var showInvite by rememberSaveable { mutableStateOf(false) }
    var confirmLeave by rememberSaveable { mutableStateOf(false) }
    // The member id of the person to remove, while asking to confirm.
    var confirmRemove by rememberSaveable { mutableStateOf<String?>(null) }

    // This phone was removed, or its team was deleted: it no longer syncs.
    if (group.removed) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (group.endReason == EndReason.SignedOut) "This phone was signed out"
                    else "You're no longer in this wedding team",
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    when (group.endReason) {
                        EndReason.SignedOut ->
                            "Your account was signed out on this phone, from another device or the web portal, " +
                                    "so it no longer syncs. Sign in again to carry on."
                        EndReason.Gone ->
                            "A partner removed you from the team, or the team was deleted from the server, " +
                                    "so this phone no longer syncs."
                        else -> "A partner removed you from the team, so this phone no longer syncs."
                    } + " The plan as it was stays on this phone."
                )
                Button(onClick = viewModel::leaveGroup, enabled = !status.busy) { Text("OK") }
            }
        }
        return
    }

    // Signed in on this phone, and the team's plan hasn't come from another phone yet.
    if (group.roster.isEmpty() && group.accountId != null) {
        var askStartAgain by rememberSaveable { mutableStateOf(false) }
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Waiting for your wedding plan", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Your plan comes from your team's cloud on the server, once a phone that has it has " +
                            "synced: your partner's, or another phone you're signed in on. It arrives once " +
                            "Rockgel is open on one of them."
                )
                Button(onClick = viewModel::syncNow, enabled = !status.busy) { Text("Check now") }
                TextButton(onClick = { askStartAgain = true }, enabled = !status.busy) {
                    Text("No phone has the plan?")
                }
            }
        }
        if (askStartAgain) {
            StartAgainDialog(
                role = group.role,
                loadOthers = viewModel::othersInWaitingTeam,
                onConfirm = {
                    askStartAgain = false
                    viewModel.startTeamAgain()
                },
                onDismiss = { askStartAgain = false }
            )
        }
        return
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("You're the ${roleName(group.role).lowercase()}", style = MaterialTheme.typography.titleMedium)
            group.group.server?.let { server ->
                Text("Syncs through ${serverHost(server)}")
            }
            account?.takeIf { group.accountId != null }?.let { account ->
                Text("Signed in as ${account.username}", style = MaterialTheme.typography.bodyMedium)
            }
            if (!group.role.canEdit) {
                Text(
                    "As a viewer, you can see the plan but not change it.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            // Syncing is on the Sync screen (Profile, Sync).
        }
    }

    SectionTitle("People")
    group.roster.sortedBy { it.role.ordinal }.forEach { member ->
        val isMe = member.id == group.myId
        val hasLeft = member.id in group.left
        ListItem(
            headlineContent = { Text(if (isMe) "${member.name} (you)" else member.name) },
            supportingContent = {
                Text(if (hasLeft) "${roleName(member.role)} · left the team" else roleName(member.role))
            },
            leadingContent = { Icon(Icons.Filled.Person, contentDescription = null) },
            // R11.6f: a partner removes anyone else, e.g. a lost phone, or a viewer who left.
            trailingContent = if (group.role == Role.Partner && !isMe && member.role != Role.Vendor) {
                {
                    TextButton(onClick = { confirmRemove = member.id }, enabled = !status.busy) {
                        Text("Remove")
                    }
                }
            } else {
                null
            }
        )
    }

    if (group.role == Role.Partner) {
        SectionTitle("Invites")
        val now = System.currentTimeMillis()
        group.myInvites.filter { it.expiresAt > now || it.member != null }.forEach { invite ->
            InviteCard(
                invite = invite,
                progress = status.invites[invite.id],
                busy = status.busy,
                link = { viewModel.inviteLink(invite.id) },
                onApprove = { viewModel.approve(invite.id) },
                onDecline = { viewModel.decline(invite.id) },
                onCancel = { viewModel.cancelInvite(invite.id) }
            )
        }
        OutlinedButton(
            onClick = { showInvite = true },
            enabled = !status.busy,
            modifier = Modifier.fillMaxWidth()
        ) { Text("Invite someone") }
    }

    HorizontalDivider()
    TextButton(onClick = { confirmLeave = true }, enabled = !status.busy) { Text("Leave the team") }

    if (showInvite) {
        InviteRoleDialog(
            onPick = { role ->
                showInvite = false
                viewModel.createInvite(role)
            },
            onDismiss = { showInvite = false }
        )
    }
    if (confirmLeave) {
        val otherPartners = group.roster.count { it.role == Role.Partner && it.id != group.myId }
        val consequence = when {
            group.roster.size <= 1 -> "You're the only one in the team, so the team ends."
            !group.role.canEdit -> "A partner will then remove you from the team's list."
            group.role == Role.Partner && otherPartners == 0 ->
                "You're the only partner: after you leave, nobody can invite or remove people."
            else -> "The others are told, and a partner's phone removes you from the team."
        }
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text("Leave the team?") },
            text = {
                Text("This phone stops syncing with the team. The plan as it is stays on this phone. $consequence")
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmLeave = false
                    viewModel.leaveGroup()
                }) { Text("Leave") }
            },
            dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text("Cancel") } }
        )
    }
    confirmRemove?.let { memberId ->
        val name = group.member(memberId)?.name ?: "them"
        AlertDialog(
            onDismissRequest = { confirmRemove = null },
            title = { Text("Remove $name?") },
            text = {
                Text(
                    "Their phone stops syncing and can't see any later changes. What it already " +
                            "has stays on it. Everyone else's phone moves to a new key, which can " +
                            "take a few moments."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = null
                    viewModel.removeMember(memberId)
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun InviteCard(
    invite: MyInvite,
    progress: GroupClient.InviteProgress?,
    busy: Boolean,
    link: () -> String?,
    onApprove: () -> Unit,
    onDecline: () -> Unit,
    onCancel: () -> Unit
) {
    val context = LocalContext.current
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Invite: ${roleName(invite.role)}", style = MaterialTheme.typography.titleSmall)
            when {
                invite.member != null || progress == GroupClient.InviteProgress.Approved ->
                    Text("Approved. Finishing at the next sync…")

                progress is GroupClient.InviteProgress.Requested -> {
                    Text("${progress.name} asks to join as ${roleName(invite.role).lowercase()}.")
                    Text("Approve only if their phone shows this code:")
                    CodeText(progress.code)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onApprove, enabled = !busy) { Text("Codes match: approve") }
                        OutlinedButton(onClick = onDecline, enabled = !busy) { Text("Decline") }
                    }
                }

                else -> {
                    Text(
                        "Send this link to the person you're inviting. It works once and expires " +
                                formatTime(invite.expiresAt) + ".",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { link()?.let { shareLink(context, it) } }) { Text("Share") }
                        OutlinedButton(onClick = { link()?.let { copyLink(context, it) } }) { Text("Copy") }
                        TextButton(onClick = onCancel, enabled = !busy) { Text("Cancel invite") }
                    }
                }
            }
        }
    }
}

@Composable
private fun InviteRoleDialog(onPick: (Role) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Invite as") },
        text = {
            Column {
                listOf(
                    Role.Partner to "Your partner: plans with you.",
                    Role.Coordinator to "Edits the plan with you, e.g. on the day.",
                    Role.Viewer to "Family or friends: can see the plan, not change it."
                ).forEach { (role, detail) ->
                    ListItem(
                        headlineContent = { Text(roleName(role)) },
                        supportingContent = { Text(detail) },
                        modifier = Modifier.clickable(role = SemanticsRole.Button) { onPick(role) }
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

// ---- Pieces ----

/**
 * Asks before giving up on a team whose plan no phone has (R12.4b). The plan
 * only ever lived on the team's phones, so it can't be brought back: a
 * partner gets a new team on this phone and invites the others again; a
 * coordinator asks the couple for a new invite. Names the team's other
 * accounts, whose phones might still have the plan.
 *
 * @param loadOthers the other accounts' usernames, or null if the server can't be reached.
 */
@Composable
internal fun StartAgainDialog(
    role: Role,
    loadOthers: suspend () -> List<String>?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    var loaded by remember { mutableStateOf(false) }
    var others by remember { mutableStateOf<List<String>?>(null) }
    LaunchedEffect(Unit) {
        others = loadOthers()
        loaded = true
    }
    val partner = role == Role.Partner
    val found = others
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (partner) "Start the team again?" else "Leave this team?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    !loaded -> Text("Checking who else is in your team…")
                    found == null -> Text("Couldn't reach the server. Check your connection and try again.")
                    found.isEmpty() -> Text(
                        "Nobody else is in this team, so its plan was only on your old phone, and can't be " +
                                "brought back."
                    )
                    else -> Text(
                        "Also in this team: ${found.joinToString(", ")}. If one of their phones still has the " +
                                "plan, open Rockgel on it instead, and the plan arrives here."
                    )
                }
                if (loaded && found != null) {
                    Text(
                        if (partner) {
                            "Starting again gives you a new team on this phone, with the plan as it is on this " +
                                    "phone: restore a backup file first if you have one. " +
                                    (if (found.isEmpty()) "The old one is deleted from the server."
                                    else "Invite the others to it. Anyone who still has the old team can remove you from it.")
                        } else {
                            "This phone leaves the team. Ask the couple for a new invite."
                        },
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = loaded && found != null) {
                Text(if (partner) "Start again" else "Leave")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 4.dp))
}

/**
 * What joining with [link] means, shown before connecting: which server the
 * team syncs through (R14.5, R11.11c), or why the link can't be used.
 */
@Composable
internal fun JoinConsent(link: String) {
    if (link.isBlank()) return
    val parsed = remember(link) { InviteLink.parse(link) }
    val host = joinServerHost(link)
    val (text, isProblem) = when {
        parsed == null -> "That isn't a Rockgel invite link. Copy the whole link and try again." to true
        host == null -> "Joining a Wi-Fi-only team comes in a later update of Rockgel." to true
        else -> ("This team syncs through $host. Your plan is encrypted on this phone first: the " +
                "server only passes on and briefly keeps data it can't read. It does see when your " +
                "team's phones connect.") to false
    }
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (isProblem) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/** The server an invite link joins through, e.g. "rockgel.ej6612.dev"; null if it isn't a server invite. */
internal fun joinServerHost(link: String): String? {
    val server = InviteLink.parse(link)?.server ?: return null
    return serverHost(server)
}

/** A 6-digit code, shown "123 456" and read out digit by digit. */
@Composable
internal fun CodeText(code: String) {
    Text(
        text = code.chunked(3).joinToString(" "),
        style = MaterialTheme.typography.displaySmall,
        fontFamily = FontFamily.Monospace,
        modifier = Modifier
            .fillMaxWidth()
            .semantics { contentDescription = code.toList().joinToString(" ") }
    )
}

private fun roleName(role: Role): String = when (role) {
    Role.Partner -> "Partner"
    Role.Coordinator -> "Day-of Coordinator"
    Role.Viewer -> "Viewer"
    Role.Vendor -> "Vendor"
}

private fun formatTime(millis: Long): String =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))

private fun shareLink(context: Context, link: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, "Join our wedding plan on Rockgel: $link")
    }
    context.startActivity(Intent.createChooser(send, "Share invite link"))
}

private fun copyLink(context: Context, link: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    clipboard.setPrimaryClip(ClipData.newPlainText("Rockgel invite link", link))
    // Android 13 and later show their own confirmation.
    if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) {
        Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
    }
}
