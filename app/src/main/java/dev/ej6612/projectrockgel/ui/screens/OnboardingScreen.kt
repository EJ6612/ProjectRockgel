// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.ui.screens

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ej6612.projectrockgel.R
import dev.ej6612.projectrockgel.sync.group.GroupState
import dev.ej6612.projectrockgel.sync.group.Role
import dev.ej6612.projectrockgel.viewmodel.AccountViewModel
import dev.ej6612.projectrockgel.viewmodel.BackupViewModel
import dev.ej6612.projectrockgel.viewmodel.ProfileEditViewModel
import dev.ej6612.projectrockgel.viewmodel.RestoreState
import dev.ej6612.projectrockgel.viewmodel.SharingViewModel
import kotlinx.coroutines.delay

/**
 * The pages of onboarding. Welcome then Details is the usual order; Invite
 * and Waiting are the way in for someone with an invite link (SRS R11.2c),
 * who goes on to Details once approved. Account signs in, for a partner's or
 * coordinator's invite or to carry on with an account's team on a new phone
 * (SRS R12). Team waits for that team's plan to arrive from its team cloud
 * (SRS R11.7c).
 */
private enum class OnboardingStep { Welcome, Details, Invite, Waiting, Account, Team }

/**
 * The setup form shown the first time the app opens (SRS R2.1).
 *
 * Two pages:
 * 1. Welcome, which also offers to restore a backup (SRS R2.2, R10.2).
 * 2. The couple's details: both names and the wedding date, all required
 *    (SRS R2.1).
 *
 * Notification access (SRS R2.3, R9.1) is asked for by MainActivity whenever the
 * app starts, onboarding or not.
 *
 * Someone with an invite to a wedding team taps "I have an invite" on the
 * Welcome page instead: they paste the link and their name, agree to the
 * team's server, and wait for approval, comparing a code (SRS R11.2c,
 * R11.2d). Once approved they carry on at the details page, which the
 * team's sync fills in. A partner or coordinator signs in to an account, or
 * creates one, before asking (SRS R12.1a).
 *
 * Someone with an account taps "Sign in to your account": their account's
 * team, if any, carries on on this phone (SRS R12.4b), and its plan comes
 * from the team cloud (SRS R11.7c). They wait for it a moment: it brings
 * their names and the wedding date and so ends onboarding; if it lacks any
 * of them, they fill them in on the details page. An account with no team
 * goes on to the details page.
 *
 * Nothing is saved until the last page. Saving a complete profile is what
 * ends onboarding: MainActivity then shows the full app (SRS R2.4, test T-R2).
 *
 * Restoring a backup brings back everything, then fills the form with the
 * backup's details and skips the details page (SRS R2.4: after a restore,
 * the Schedule opens), unless the backup's details are incomplete.
 *
 * @param viewModel holds the form. The same one the Edit profile screen uses.
 * @param restoreViewModel restores a backup, without saving its details:
 *   they go into the form and are saved when onboarding finishes.
 * @param joinViewModel joins a wedding team with an invite link ("I have an invite").
 * @param accountViewModel signs in, or creates an account.
 */
@Composable
fun OnboardingScreen(
    viewModel: ProfileEditViewModel,
    restoreViewModel: BackupViewModel,
    joinViewModel: SharingViewModel,
    accountViewModel: AccountViewModel
) {
    val group by joinViewModel.group.collectAsStateWithLifecycle()
    val pendingJoin by joinViewModel.pendingJoin.collectAsStateWithLifecycle()
    val joinStatus by joinViewModel.status.collectAsStateWithLifecycle()
    val incomingLink by joinViewModel.incomingLink.collectAsStateWithLifecycle()
    val account by accountViewModel.account.collectAsStateWithLifecycle()
    val accountStatus by accountViewModel.status.collectAsStateWithLifecycle()
    // A coordinator or viewer gives only their own name (SRS R11.2c).
    val nameOnly by viewModel.nameOnly.collectAsStateWithLifecycle()

    // Saveable so the current page survives screen rotation. A join waiting
    // for an answer, or one approved before the app closed, carries on.
    var step by rememberSaveable {
        mutableStateOf(
            when {
                joinViewModel.pendingJoin.value != null -> OnboardingStep.Waiting
                joinViewModel.group.value?.waitsForPlan() == true -> OnboardingStep.Team
                joinViewModel.group.value != null -> OnboardingStep.Details
                else -> OnboardingStep.Welcome
            }
        )
    }
    var inviteLink by rememberSaveable { mutableStateOf("") }
    // Where the Account page goes once signed in: back to the invite, or on.
    var signInForInvite by rememberSaveable { mutableStateOf(false) }

    // Signed in (and the recovery code saved, or a new password chosen).
    val accountReady = account != null && accountStatus.recoveryCode == null &&
            accountStatus.waitingCode == null && !accountStatus.needsNewPassword
    LaunchedEffect(step, accountReady) {
        if (step == OnboardingStep.Account && accountReady) {
            // The account's team, if it has one, comes from its keyring, a
            // moment after signing in: wait for its plan rather than ask.
            val signedIn = account
            val hasTeam = signedIn != null && signedIn.keyring.teams.any { it.server == signedIn.server }
            step = when {
                signInForInvite -> OnboardingStep.Invite
                hasTeam || group != null -> OnboardingStep.Team
                // No team, so no team cloud: the plan starts here.
                else -> OnboardingStep.Details
            }
        }
    }

    // An invite link opened from a message or the server's invite page.
    LaunchedEffect(incomingLink) {
        val link = incomingLink ?: return@LaunchedEffect
        if (pendingJoin == null && group == null) {
            inviteLink = link
            step = OnboardingStep.Invite
        }
    }

    // While waiting, the answer is checked every few seconds.
    if (step == OnboardingStep.Waiting || step == OnboardingStep.Team) {
        DisposableEffect(Unit) {
            joinViewModel.screenShown(true)
            onDispose { joinViewModel.screenShown(false) }
        }
    }

    // Missing details are only shown in red after the user tries to continue.
    var showErrors by rememberSaveable { mutableStateOf(false) }

    // Saves the profile, which finishes onboarding.
    val finish: () -> Unit = { viewModel.save(onSaved = {}) }


    // Asked to join: wait for the answer. Approved: the team's sync fills in
    // what it can (the partner's name, the wedding date); the user checks the rest.
    LaunchedEffect(pendingJoin != null, group != null) {
        when {
            group != null -> {
                viewModel.followTeamDetails()
                if (step == OnboardingStep.Invite || step == OnboardingStep.Waiting) {
                    step = OnboardingStep.Details
                } else if (step == OnboardingStep.Account) {
                    step = OnboardingStep.Team
                } else if (step == OnboardingStep.Details && group?.waitsForPlan() == true &&
                    !viewModel.hasUnsavedChanges
                ) {
                    // The account's team reached this phone after the details
                    // page opened, and nothing was typed yet: wait for its plan.
                    step = OnboardingStep.Team
                }
            }
            pendingJoin != null && step == OnboardingStep.Invite -> step = OnboardingStep.Waiting
            // Declined, cancelled or expired: back to the link, with the problem shown.
            pendingJoin == null && step == OnboardingStep.Waiting -> step = OnboardingStep.Invite
        }
    }

    // Waiting for the team's plan: ask for it every so often. Once it's here,
    // a complete profile ends onboarding (MainActivity); details the team
    // doesn't have are asked for. The pause lets the plan's details save.
    val planArrived = group?.roster?.isNotEmpty() == true
    // Whether the team reached this phone: right after signing in, it takes a moment.
    var teamArrived by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(step, planArrived, group == null) {
        if (step != OnboardingStep.Team) return@LaunchedEffect
        // Left the team (a coordinator starting again), or it never came: the details are asked for.
        if (group == null) {
            if (!teamArrived) delay(TEAM_ARRIVAL_MS)
            step = OnboardingStep.Details
            return@LaunchedEffect
        }
        teamArrived = true
        if (planArrived) {
            delay(PLAN_SETTLE_MS)
            if (!viewModel.isFormComplete) step = OnboardingStep.Details
            return@LaunchedEffect
        }
        while (true) {
            delay(PLAN_POLL_MS)
            if (!joinViewModel.status.value.busy) joinViewModel.syncNow()
        }
    }

    // A coordinator or viewer gives only their name, typed when asking to
    // join: they skip the details page (also after a restart that lands there).
    LaunchedEffect(step, nameOnly, viewModel.isLoaded) {
        if (step == OnboardingStep.Details && nameOnly && viewModel.isLoaded && viewModel.isFormComplete) {
            finish()
        }
    }

    // Android's file picker, for restoring a backup. Any type is allowed,
    // because cloud apps don't always label .zip files the same way.
    val restoreLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let(restoreViewModel::startRestore) }

    // Once restored, show the backup's details for the user to check. The
    // backup may be the partner's, whose "your name" is the partner's own:
    // the user can swap the names before carrying on.
    val restoreState = restoreViewModel.restoreState
    LaunchedEffect(restoreState) {
        if (restoreState !is RestoreState.Restored) return@LaunchedEffect
        restoreViewModel.restoreHandled()
        restoreState.profile?.let(viewModel::fillFrom)
        step = OnboardingStep.Details
    }

    // Back goes to the previous page. On the first page, and while waiting
    // for approval (Cancel ends that), it leaves the app as usual.
    BackHandler(
        enabled = step != OnboardingStep.Welcome && step != OnboardingStep.Waiting
    ) {
        step = when (step) {
            OnboardingStep.Account -> if (signInForInvite) OnboardingStep.Invite else OnboardingStep.Welcome
            else -> OnboardingStep.Welcome
        }
    }

    when (step) {
        OnboardingStep.Welcome -> OnboardingPage(
            header = { AppLogo() },
            title = "Welcome to ${stringResource(R.string.app_name)}",
            body = "Plan your wedding in one place: your schedule, vendors, and " +
                    "checklists. Everything stays on your own phones.",
            primaryLabel = "Get started",
            onPrimary = { step = OnboardingStep.Details },
            primaryEnabled = restoreState == RestoreState.Idle,
            // SRS R2.2: restore instead of starting fresh. A team's plan comes back by signing in.
            secondaryLabel = if (restoreState == RestoreState.Working) "Restoring…" else "Restore a backup file",
            onSecondary = {
                if (restoreState == RestoreState.Idle) restoreLauncher.launch(arrayOf("*/*"))
            }
        ) {
            // SRS R11.2c: someone invited to a wedding team joins it straight away.
            OutlinedButton(
                onClick = { step = OnboardingStep.Invite },
                enabled = restoreState == RestoreState.Idle,
                modifier = Modifier.padding(top = 16.dp)
            ) { Text("I have an invite") }
            // SRS R2.2, R12.4b: a partner or coordinator on a new phone.
            TextButton(
                onClick = {
                    signInForInvite = false
                    step = OnboardingStep.Account
                },
                enabled = restoreState == RestoreState.Idle
            ) { Text("Sign in to your account") }
        }

        OnboardingStep.Account -> OnboardingPage(
            title = if (signInForInvite) "Sign in to join" else "Sign in",
            body = if (signInForInvite) {
                "You're invited as a partner or coordinator, who sync with an account. " +
                        "Sign in, or create one."
            } else {
                "Signing in brings your account and your place in your wedding team to this phone, " +
                        "and with it your team's plan, from the team cloud."
            },
            primaryLabel = null,
            onPrimary = {},
            secondaryLabel = "Back",
            onSecondary = {
                accountViewModel.cancelSignIn()
                step = if (signInForInvite) OnboardingStep.Invite else OnboardingStep.Welcome
            }
        ) {
            LaunchedEffect(Unit) { accountViewModel.loadServerInfo() }
            AccountContent(accountViewModel, compact = true)
        }

        OnboardingStep.Invite -> {
            // A partner's or coordinator's invite needs an account first (R12.1a).
            val needsAccount = account == null && joinViewModel.needsAccountFor(inviteLink)
            OnboardingPage(
                title = "Join a wedding team",
                body = "Paste the invite link you were sent. The person who invited you sees your name.",
                primaryLabel = if (needsAccount) "Continue" else "Agree and ask to join",
                primaryEnabled = !joinStatus.busy && viewModel.form.yourName.isNotBlank() &&
                        joinServerHost(inviteLink) != null,
                onPrimary = {
                    if (needsAccount) {
                        signInForInvite = true
                        joinViewModel.signInFor(inviteLink)
                        step = OnboardingStep.Account
                    } else {
                        joinViewModel.join(inviteLink, viewModel.form.yourName)
                    }
                },
                secondaryLabel = "Back",
                onSecondary = { step = OnboardingStep.Welcome }
            ) {
                OutlinedTextField(
                    value = inviteLink,
                    onValueChange = { inviteLink = it },
                    label = { Text("Invite link") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 16.dp)
                )
                OutlinedTextField(
                    value = viewModel.form.yourName,
                    onValueChange = viewModel::updateYourName,
                    label = { Text("Your name") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                    modifier = Modifier.fillMaxWidth()
                )
                JoinConsent(inviteLink)
                account?.let {
                    Text("You'll join as ${it.username}.", style = MaterialTheme.typography.bodyMedium)
                }
                JoinProblem(joinStatus.problem, onDismiss = joinViewModel::dismissProblem)
            }
        }

        OnboardingStep.Waiting -> OnboardingPage(
            title = "Waiting for approval",
            body = "Ask the person who invited you to approve you. Their phone shows a code: " +
                    "check it matches this one. If it doesn't, tap Cancel.",
            primaryLabel = "Check now",
            primaryEnabled = !joinStatus.busy,
            onPrimary = joinViewModel::checkJoin,
            secondaryLabel = "Cancel",
            onSecondary = {
                joinViewModel.cancelJoin()
                step = OnboardingStep.Welcome
            }
        ) {
            pendingJoin?.let { CodeText(it.code) }
            JoinProblem(joinStatus.problem, onDismiss = joinViewModel::dismissProblem)
        }

        OnboardingStep.Team -> OnboardingPage(
            header = { CircularProgressIndicator() },
            title = "Getting your wedding plan",
            body = "Your plan comes from your team's cloud on the server, and arrives in a moment. " +
                    "If your team has none yet, it comes once Rockgel is open on your partner's phone, " +
                    "or another phone you're signed in on.",
            primaryLabel = "Check now",
            primaryEnabled = !joinStatus.busy,
            onPrimary = joinViewModel::syncNow,
            secondaryLabel = "Enter details myself",
            onSecondary = { step = OnboardingStep.Details }
        ) {
            // The old phone was the only one with the plan (R12.4b).
            var askStartAgain by rememberSaveable { mutableStateOf(false) }
            TextButton(
                onClick = { askStartAgain = true },
                enabled = !joinStatus.busy
            ) { Text("No phone has the plan?") }
            if (askStartAgain) {
                StartAgainDialog(
                    role = group?.role ?: Role.Partner,
                    loadOthers = joinViewModel::othersInWaitingTeam,
                    onConfirm = {
                        askStartAgain = false
                        joinViewModel.startTeamAgain()
                    },
                    onDismiss = { askStartAgain = false }
                )
            }
            JoinProblem(joinStatus.problem, onDismiss = joinViewModel::dismissProblem)
        }

        OnboardingStep.Details -> OnboardingPage(
            title = "About your wedding",
            body = "You can change these later on the Profile tab.",
            primaryLabel = "Continue",
            // Wait until any saved details have been loaded into the form.
            primaryEnabled = viewModel.isLoaded && !viewModel.isSaving,
            onPrimary = {
                if (!viewModel.isFormComplete) showErrors = true else finish()
            },
            secondaryLabel = "Back",
            onSecondary = { step = OnboardingStep.Welcome }
        ) {
            // SRS R2.1: the same fields as Edit profile.
            ProfileFormFields(
                form = viewModel.form,
                onYourNameChange = viewModel::updateYourName,
                onPartnerNameChange = viewModel::updatePartnerName,
                onWeddingDateChange = viewModel::setWeddingDate,
                showErrors = showErrors,
                modifier = Modifier.padding(top = 16.dp),
                nameOnly = nameOnly
            )
            // SRS S6.1: the couple can save their wedding colours now, or later
            // on the Profile tab. A coordinator or viewer isn't asked.
            if (!nameOnly) {
                Text(
                    "Wedding colours (optional)",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 24.dp, bottom = 4.dp)
                )
                WeddingColoursSection()
            }
        }
    }

    // An encrypted backup this phone has no code for (on a new phone, always).
    (restoreState as? RestoreState.NeedsCode)?.let { state ->
        RecoveryCodeDialog(
            wrongCode = state.wrongCode,
            onSubmit = restoreViewModel::submitRecoveryCode,
            onDismiss = restoreViewModel::cancelRestore
        )
    }

    // SRS R10.4: say why a file couldn't be restored.
    restoreViewModel.message?.let { message ->
        AlertDialog(
            onDismissRequest = restoreViewModel::messageShown,
            title = { Text("Couldn't restore") },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = restoreViewModel::messageShown) { Text("OK") }
            }
        )
    }
}

/** A joining step's problem, e.g. a declined request, with a button to clear it. */
@Composable
private fun JoinProblem(problem: String?, onDismiss: () -> Unit) {
    if (problem == null) return
    Text(problem, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
    TextButton(onClick = onDismiss) { Text("OK") }
}

/**
 * The layout every onboarding page shares: an optional [header] picture, a title and a
 * short explanation, any extra [content], then the buttons pinned to the
 * bottom of the screen.
 *
 * @param primaryLabel the main button; null for none, when [content] has its own.
 * @param secondaryLabel the text button beside the main button; omit for none.
 */
@Composable
private fun OnboardingPage(
    title: String,
    body: String,
    primaryLabel: String?,
    onPrimary: () -> Unit,
    header: (@Composable () -> Unit)? = null,
    primaryEnabled: Boolean = true,
    secondaryLabel: String? = null,
    onSecondary: () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit = {}
) {
    Scaffold(
        bottomBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    // Keep the buttons above the gesture bar and the keyboard.
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .imePadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (secondaryLabel != null) {
                    TextButton(onClick = onSecondary) {
                        Text(secondaryLabel)
                    }
                }
                Spacer(Modifier.weight(1f))
                if (primaryLabel != null) {
                    Button(onClick = onPrimary, enabled = primaryEnabled) {
                        Text(primaryLabel)
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 32.dp),
            // Pages with a picture are centred; the details form reads top to bottom.
            horizontalAlignment = if (header != null) Alignment.CenterHorizontally else Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (header != null) {
                Box(Modifier.padding(top = 48.dp, bottom = 8.dp)) {
                    header()
                }
            }

            val textAlign = if (header != null) TextAlign.Center else TextAlign.Start
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium,
                textAlign = textAlign
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = textAlign
            )

            content()
        }
    }
}

/**
 * The app logo, drawn the way the home screen shows it: the logo's
 * foreground layer on its background colour, cropped to a circle.
 *
 * The launcher icon itself is an adaptive icon, which Compose can't draw, so
 * its two layers are drawn here instead. Only the middle 72 of the
 * foreground's 108 units is meant to be visible (Android's adaptive-icon safe
 * zone), so the picture is drawn 108/72 = 1.5 times the circle's size and the
 * edges are cropped off.
 */
@Composable
private fun AppLogo() {
    Box(
        modifier = Modifier
            .size(LOGO_SIZE)
            .clip(CircleShape)
            .background(colorResource(R.color.ic_launcher_background)),
        contentAlignment = Alignment.Center
    ) {
        Image(
            painter = painterResource(R.mipmap.ic_launcher_foreground),
            // Decorative: the title below names the app.
            contentDescription = null,
            // requiredSize lets the picture be larger than the circle.
            modifier = Modifier.requiredSize(LOGO_SIZE * 1.5f)
        )
    }
}

private val LOGO_SIZE = 112.dp

/** Ask for the team's plan this often while waiting for it. */
private const val PLAN_POLL_MS = 15_000L

/** Time for a just-arrived plan's names and date to save. */
private const val PLAN_SETTLE_MS = 2_000L

/** How long to wait, after signing in, for the account's team to reach this phone. */
private const val TEAM_ARRIVAL_MS = 15_000L

/** An account's team on a new phone, whose first copy of the plan hasn't arrived. */
private fun GroupState.waitsForPlan(): Boolean = accountId != null && roster.isEmpty() && !removed
