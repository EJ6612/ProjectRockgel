// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel

import android.annotation.SuppressLint
import android.Manifest
import android.app.Application
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import dev.ej6612.projectrockgel.data.WeddingColourRepository
import dev.ej6612.projectrockgel.data.local.AppDatabase
import dev.ej6612.projectrockgel.data.preferences.UserPreferencesRepository
import dev.ej6612.projectrockgel.notifications.ReminderNotifications
import dev.ej6612.projectrockgel.sync.SyncManager
import dev.ej6612.projectrockgel.ui.components.LocalCanEdit
import dev.ej6612.projectrockgel.ui.screens.AboutScreen
import dev.ej6612.projectrockgel.ui.screens.AccountScreen
import dev.ej6612.projectrockgel.ui.screens.BackupScreen
import dev.ej6612.projectrockgel.ui.screens.CalendarScreen
import dev.ej6612.projectrockgel.ui.screens.ChecklistDetailScreen
import dev.ej6612.projectrockgel.ui.screens.ChecklistEditorScreen
import dev.ej6612.projectrockgel.ui.screens.ChecklistsScreen
import dev.ej6612.projectrockgel.ui.screens.DiagnosticsScreen
import dev.ej6612.projectrockgel.ui.screens.EventDetailScreen
import dev.ej6612.projectrockgel.ui.screens.EventEditorScreen
import dev.ej6612.projectrockgel.ui.screens.OnboardingScreen
import dev.ej6612.projectrockgel.ui.screens.OpenSourceLibrariesScreen
import dev.ej6612.projectrockgel.ui.screens.PendingApprovalsDialog
import dev.ej6612.projectrockgel.ui.screens.ProfileEditScreen
import dev.ej6612.projectrockgel.ui.screens.ProfileScreen
import dev.ej6612.projectrockgel.ui.screens.SharingScreen
import dev.ej6612.projectrockgel.ui.screens.SyncScreen
import dev.ej6612.projectrockgel.ui.screens.VendorDetailScreen
import dev.ej6612.projectrockgel.ui.screens.VendorEditorScreen
import dev.ej6612.projectrockgel.ui.screens.VendorsScreen
import dev.ej6612.projectrockgel.ui.theme.ProjectRockgelTheme
import dev.ej6612.projectrockgel.ui.theme.ThemeMode
import dev.ej6612.projectrockgel.viewmodel.BackupViewModel
import dev.ej6612.projectrockgel.viewmodel.BackupViewModelFactory
import dev.ej6612.projectrockgel.viewmodel.CalendarViewModel
import dev.ej6612.projectrockgel.viewmodel.CalendarViewModelFactory
import dev.ej6612.projectrockgel.viewmodel.ChecklistEditorViewModel
import dev.ej6612.projectrockgel.viewmodel.ChecklistEditorViewModelFactory
import dev.ej6612.projectrockgel.viewmodel.ChecklistsViewModel
import dev.ej6612.projectrockgel.viewmodel.ChecklistsViewModelFactory
import dev.ej6612.projectrockgel.viewmodel.EventEditorViewModel
import dev.ej6612.projectrockgel.viewmodel.EventEditorViewModelFactory
import dev.ej6612.projectrockgel.viewmodel.ProfileEditViewModel
import dev.ej6612.projectrockgel.viewmodel.ProfileEditViewModelFactory
import dev.ej6612.projectrockgel.viewmodel.ProfileViewModel
import dev.ej6612.projectrockgel.viewmodel.ProfileViewModelFactory
import dev.ej6612.projectrockgel.sync.group.Role
import dev.ej6612.projectrockgel.sync.sharing.AccountManager
import dev.ej6612.projectrockgel.sync.sharing.GroupSyncManager
import dev.ej6612.projectrockgel.viewmodel.AccountViewModel
import dev.ej6612.projectrockgel.viewmodel.AccountViewModelFactory
import dev.ej6612.projectrockgel.viewmodel.SharingViewModel
import dev.ej6612.projectrockgel.viewmodel.SharingViewModelFactory
import dev.ej6612.projectrockgel.viewmodel.SyncViewModel
import dev.ej6612.projectrockgel.viewmodel.SyncViewModelFactory
import dev.ej6612.projectrockgel.viewmodel.VendorEditorViewModel
import dev.ej6612.projectrockgel.viewmodel.VendorEditorViewModelFactory
import dev.ej6612.projectrockgel.viewmodel.VendorsViewModel
import dev.ej6612.projectrockgel.viewmodel.VendorsViewModelFactory
import kotlinx.coroutines.flow.combine
import java.time.LocalDate
import java.time.LocalTime

// Destinations
private const val ROUTE_VENDORS = "vendors"
private const val ROUTE_CALENDAR = "calendar"
private const val ROUTE_CHECKLISTS = "checklists"
private const val ROUTE_PROFILE = "profile"

// The four bottom bar tabs' main screens.
private val TAB_ROUTES = setOf(ROUTE_CALENDAR, ROUTE_VENDORS, ROUTE_CHECKLISTS, ROUTE_PROFILE)

// Vendor sub-screens.
private const val ARG_VENDOR_ID = "vendorId"
private const val ROUTE_VENDOR_NEW = "vendors/new"
private const val ROUTE_VENDOR_DETAIL = "vendors/detail/{$ARG_VENDOR_ID}"
private const val ROUTE_VENDOR_EDIT = "vendors/edit/{$ARG_VENDOR_ID}"

private fun vendorDetailRoute(vendorId: String) = "vendors/detail/$vendorId"
private fun vendorEditRoute(vendorId: String) = "vendors/edit/$vendorId"

// Profile sub-screens.
private const val ROUTE_PROFILE_EDIT = "profile/edit"
private const val ROUTE_PROFILE_LIBRARIES = "profile/libraries"
private const val ROUTE_PROFILE_ABOUT = "profile/about"
private const val ROUTE_PROFILE_DIAGNOSTICS = "profile/diagnostics"
private const val ROUTE_PROFILE_BACKUP = "profile/backup"
private const val ROUTE_PROFILE_SYNC = "profile/sync"
private const val ROUTE_PROFILE_SHARING = "profile/sharing"
private const val ROUTE_PROFILE_ACCOUNT = "profile/account"

// Calendar sub-screens. "date" and "time" are optional: the day a new event
// starts on, as an ISO date such as 2027-04-17, and its start time, such as
// 13:30.
private const val ARG_EVENT_ID = "eventId"
private const val ARG_EVENT_DATE = "date"
private const val ARG_EVENT_TIME = "time"
private const val ROUTE_EVENT_NEW =
    "calendar/event/new?$ARG_EVENT_DATE={$ARG_EVENT_DATE}&$ARG_EVENT_TIME={$ARG_EVENT_TIME}"
private const val ROUTE_EVENT_DETAIL = "calendar/event/detail/{$ARG_EVENT_ID}"
private const val ROUTE_EVENT_EDIT = "calendar/event/edit/{$ARG_EVENT_ID}"

private fun newEventRoute(date: LocalDate, time: LocalTime?) =
    "calendar/event/new?$ARG_EVENT_DATE=$date" + (time?.let { "&$ARG_EVENT_TIME=$it" } ?: "")

private fun eventDetailRoute(eventId: String) = "calendar/event/detail/$eventId"
private fun editEventRoute(eventId: String) = "calendar/event/edit/$eventId"

// Checklist sub-screens.
private const val ARG_CHECKLIST_ID = "checklistId"
private const val ROUTE_CHECKLIST_NEW = "checklists/new"
private const val ROUTE_CHECKLIST_DETAIL = "checklists/detail/{$ARG_CHECKLIST_ID}"
private const val ROUTE_CHECKLIST_EDIT = "checklists/edit/{$ARG_CHECKLIST_ID}"

private fun checklistDetailRoute(checklistId: String) = "checklists/detail/$checklistId"
private fun checklistEditRoute(checklistId: String) = "checklists/edit/$checklistId"

// Full-screen forms hide the bottom bar so the user finishes (or cancels)
// before switching tabs.
private val ROUTES_WITHOUT_BOTTOM_BAR = setOf(
    ROUTE_VENDOR_NEW,
    ROUTE_VENDOR_EDIT,
    ROUTE_PROFILE_EDIT,
    ROUTE_PROFILE_DIAGNOSTICS,
    ROUTE_EVENT_NEW,
    ROUTE_EVENT_EDIT,
    ROUTE_CHECKLIST_NEW,
    ROUTE_CHECKLIST_EDIT
)

// The navigation bar scrims enableEdgeToEdge() uses by default, for phones
// that use 3-button navigation.
private val LIGHT_NAVIGATION_BAR_SCRIM = android.graphics.Color.argb(0xe6, 0xFF, 0xFF, 0xFF)
private val DARK_NAVIGATION_BAR_SCRIM = android.graphics.Color.argb(0x80, 0x1b, 0x1b, 0x1b)

class MainActivity : ComponentActivity() {

    // The page to open, from a tapped reminder notification. Cleared once
    // it has been opened.
    private var pageToOpen by mutableStateOf<PageToOpen?>(null)

    // The system's "Allow notifications?" pop-up (SRS R2.3, R9.1). Whatever the
    // user answers, the app carries on; reminders need it to show.
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Only on a fresh start: after a rotation the page is already open.
        // Opening the app from Recents re-sends the original Intent, so that
        // is skipped too.
        val launchedFromRecents =
            (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        if (savedInstanceState == null && !launchedFromRecents) {
            pageToOpen = PageToOpen.from(intent) ?: PageToOpen.fromInviteLink(this, intent)
        }

        // Every start, onboarding or not, asks for notification access while
        // it isn't given, on Android 13+ where apps must ask. Not again after
        // a rotation. Android itself stops showing the pop-up once the user
        // has said no twice; Settings can still turn it on.
        if (savedInstanceState == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ReminderNotifications.needsPermission(this)
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        val preferencesRepository = UserPreferencesRepository.getInstance(applicationContext)

        // The saved theme (SRS R2.5d) and accent colour (SRS S6.2), read
        // together so the app never draws in the wrong colours first.
        // Changing either on the Profile tab saves it, and this Flow then
        // re-themes the whole app.
        val weddingColours = WeddingColourRepository.create(applicationContext)
        val appearanceFlow = combine(preferencesRepository.themeMode, weddingColours.accent) { mode, accent ->
            mode to accent?.color
        }

        // The couple's profile, used to decide whether onboarding is needed.
        val profileFlow = preferencesRepository.profile

        // The wedding team this phone is in, if any: a viewer can only look.
        val groupFlow = GroupSyncManager.getInstance(applicationContext).group
        // A coordinator or viewer only gives their own name (SRS R11.2c).
        val nameOnlyFlow = GroupSyncManager.getInstance(applicationContext).nameOnly

        setContent {
            // null until the saved theme has been read. Drawing nothing for
            // that split second avoids a flash of the wrong theme at launch.
            val appearance by appearanceFlow.collectAsStateWithLifecycle(initialValue = null)
            // null until the saved profile has been read, for the same reason.
            val profile by profileFlow.collectAsStateWithLifecycle(initialValue = null)

            appearance?.let { (savedThemeMode, accentColour) ->
                val darkTheme = when (savedThemeMode) {
                    ThemeMode.Light -> false
                    ThemeMode.Dark -> true
                    ThemeMode.System -> isSystemInDarkTheme()
                }

                // Match the status and navigation bar icons to the app's theme,
                // not the phone's. Without this, choosing Dark on a phone set
                // to light mode leaves dark icons on a dark background.
                DisposableEffect(darkTheme) {
                    enableEdgeToEdge(
                        statusBarStyle = SystemBarStyle.auto(
                            android.graphics.Color.TRANSPARENT,
                            android.graphics.Color.TRANSPARENT
                        ) { darkTheme },
                        navigationBarStyle = SystemBarStyle.auto(
                            LIGHT_NAVIGATION_BAR_SCRIM,
                            DARK_NAVIGATION_BAR_SCRIM
                        ) { darkTheme }
                    )
                    onDispose {}
                }

                ProjectRockgelTheme(themeMode = savedThemeMode, accent = accentColour) {
                    // Onboarding (SRS R2.1) shows on first launch and stays until
                    // the required details are saved; then the full app takes
                    // over (SRS R2.4, test T-R2). Checking the saved profile,
                    // rather than a separate "onboarded" flag, means existing
                    // users who already set their profile skip it.
                    val nameOnly by nameOnlyFlow.collectAsStateWithLifecycle()
                    when (profile?.isCompleteFor(nameOnly)) {
                        null -> Unit // Still loading: draw nothing.
                        false -> {
                            val onboardingViewModel: ProfileEditViewModel = viewModel(
                                key = "onboarding",
                                factory = ProfileEditViewModelFactory(
                                    preferencesRepository,
                                    nameOnly = nameOnlyFlow
                                )
                            )
                            val restoreViewModel: BackupViewModel = viewModel(
                                key = "onboarding_restore",
                                // The profile is saved when onboarding finishes.
                                factory = BackupViewModelFactory(application, restoreProfile = false)
                            )
                            // "I have an invite": joining a wedding team (SRS R11.2c).
                            val joinViewModel: SharingViewModel = viewModel(
                                key = "onboarding_join",
                                factory = SharingViewModelFactory(application)
                            )
                            // Signing in, for a partner's or coordinator's invite (SRS R12).
                            val accountViewModel: AccountViewModel = viewModel(
                                key = "onboarding_account",
                                factory = AccountViewModelFactory(application)
                            )
                            OnboardingScreen(
                                viewModel = onboardingViewModel,
                                restoreViewModel = restoreViewModel,
                                joinViewModel = joinViewModel,
                                accountViewModel = accountViewModel
                            )
                        }
                        true -> {
                            val group by groupFlow.collectAsStateWithLifecycle()
                            CompositionLocalProvider(
                                LocalCanEdit provides (group?.role?.canEdit ?: true)
                            ) {
                                AppContent(
                                    pageToOpen = pageToOpen,
                                    onPageOpened = { pageToOpen = null }
                                )
                                // A sign-in waiting for this account's yes (SRS R12.5).
                                val approvalsViewModel: AccountViewModel = viewModel(
                                    key = "approvals",
                                    factory = AccountViewModelFactory(application)
                                )
                                PendingApprovalsDialog(approvalsViewModel)
                            }
                        }
                    }
                }
            }
        }
    }

    // Partner sync starts only while the app is on screen. A sync already
    // running carries on in the background (see SyncManager.onSyncScreenShown).
    override fun onStart() {
        super.onStart()
        SyncManager.getInstance(this).onAppVisible()
        GroupSyncManager.getInstance(this).onAppVisible()
    }

    override fun onStop() {
        super.onStop()
        SyncManager.getInstance(this).onAppHidden()
    }

    // A reminder was tapped while the app was already open (the activity is
    // "singleTop" in the manifest, so it is reused rather than opened again).
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        (PageToOpen.from(intent) ?: PageToOpen.fromInviteLink(this, intent))?.let { pageToOpen = it }
    }

    companion object {
        // Intent extras naming a page to open (see ReminderNotifications):
        // the ID of an event or a checklist.
        const val EXTRA_OPEN_EVENT_ID = "dev.ej6612.projectrockgel.extra.OPEN_EVENT_ID"
        const val EXTRA_OPEN_CHECKLIST_ID = "dev.ej6612.projectrockgel.extra.OPEN_CHECKLIST_ID"
        // From a Wi-Fi sync notification (see SyncNotifications): open the Sync page.
        const val EXTRA_OPEN_SYNC = "dev.ej6612.projectrockgel.extra.OPEN_SYNC"
    }
}

/** A page a tapped notification (a reminder, or partner sync) asks to open. */
sealed interface PageToOpen {
    data class EventPage(val eventId: String) : PageToOpen
    data class ChecklistPage(val checklistId: String) : PageToOpen
    data object SyncPage : PageToOpen
    /** An invite link (rockgel://join/...) opened from a message or the server's invite page. */
    data object SharingPage : PageToOpen

    companion object {
        /** The page [intent] asks for, or null if none. */
        fun from(intent: Intent): PageToOpen? {
            intent.getStringExtra(MainActivity.EXTRA_OPEN_EVENT_ID)?.let { return EventPage(it) }
            intent.getStringExtra(MainActivity.EXTRA_OPEN_CHECKLIST_ID)?.let { return ChecklistPage(it) }
            if (intent.getBooleanExtra(MainActivity.EXTRA_OPEN_SYNC, false)) return SyncPage
            return null
        }

        /**
         * Handles an invite link [intent] opened: hands it to the Sharing
         * screen and returns that page; null if [intent] has none.
         */
        fun fromInviteLink(context: android.content.Context, intent: Intent): PageToOpen? {
            val data = intent.data ?: return null
            if (intent.action != Intent.ACTION_VIEW || data.scheme != "rockgel" || data.host != "join") return null
            GroupSyncManager.getInstance(context).openIncomingLink(data.toString())
            return SharingPage
        }
    }
}

/**
 * The whole app: the bottom navigation strip and every screen.
 *
 * @param pageToOpen a page to open, from a tapped reminder notification;
 *   null for none.
 * @param onPageOpened called once that page has been opened.
 */
@Composable
fun AppContent(pageToOpen: PageToOpen?, onPageOpened: () -> Unit) {
    // Navigation state.
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination

    // The highlighted tab is the tab whose main screen was opened most recently
    // in the back stack. Linked items open on top of the current tab, so e.g.
    // opening a vendor from a checklist's page keeps Checklists highlighted,
    // and Back returns to the checklist.
    // Navigation has no public way to watch the whole back stack; currentBackStack
    // is restricted to its own library group, but stable since Navigation 2.6.
    @SuppressLint("RestrictedApi")
    val backStack by navController.currentBackStack.collectAsState()
    val currentTab = backStack.lastOrNull { it.destination.route in TAB_ROUTES }
        ?.destination?.route

    // Get the app's one Room database instance.
    val context = LocalContext.current
    val database = remember(context.applicationContext) {
        AppDatabase.getInstance(context.applicationContext)
    }

    // These ViewModels need factories because they require DAOs.
    val checklistsViewModel: ChecklistsViewModel = viewModel(
        factory = remember(database) {
            ChecklistsViewModelFactory(database.checklistDao())
        }
    )

    val vendorsViewModel: VendorsViewModel = viewModel(
        factory = remember(database) {
            VendorsViewModelFactory(database.vendorDao())
        }
    )

    // Profile and settings live in DataStore rather than Room.
    val preferencesRepository = remember(context.applicationContext) {
        UserPreferencesRepository.getInstance(context.applicationContext)
    }

    val calendarViewModel: CalendarViewModel = viewModel(
        factory = remember(database, preferencesRepository) {
            CalendarViewModelFactory(
                eventDao = database.eventDao(),
                categoryDao = database.categoryDao(),
                checklistDao = database.checklistDao(),
                preferencesRepository = preferencesRepository
            )
        }
    )

    val profileViewModel: ProfileViewModel = viewModel(
        factory = remember(preferencesRepository) {
            ProfileViewModelFactory(preferencesRepository)
        }
    )

    // Open the page from a tapped notification: switch to its tab (Schedule
    // for an event, Checklists for a checklist, Profile for partner sync),
    // then open the page on top, so
    // Back returns to that tab. Effects run after the screen is drawn, so
    // the NavHost below is ready.
    LaunchedEffect(pageToOpen) {
        val (tabRoute, pageRoute) = when (val page = pageToOpen ?: return@LaunchedEffect) {
            is PageToOpen.EventPage -> ROUTE_CALENDAR to eventDetailRoute(page.eventId)
            is PageToOpen.ChecklistPage ->
                ROUTE_CHECKLISTS to checklistDetailRoute(page.checklistId)
            PageToOpen.SyncPage -> ROUTE_PROFILE to ROUTE_PROFILE_SYNC
            PageToOpen.SharingPage -> ROUTE_PROFILE to ROUTE_PROFILE_SHARING
        }
        navController.navigate(tabRoute) {
            popUpTo(navController.graph.startDestinationId) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
        // The Sync page may already be open: don't open it twice.
        navController.navigate(pageRoute) {
            launchSingleTop = pageToOpen is PageToOpen.SyncPage || pageToOpen is PageToOpen.SharingPage
        }
        onPageOpened()
    }

    Scaffold(
        bottomBar = {
            @OptIn(ExperimentalLayoutApi::class)
            val showBottomBar = !WindowInsets.isImeVisible &&
                    currentDestination?.route !in ROUTES_WITHOUT_BOTTOM_BAR

            if (showBottomBar) {
                // SRS R1.1: navigation bar of 4 items at the bottom (Schedule,
                // Vendors, Checklists, Profile). Each opens its part of the app.
                NavigationBar {
                    val items = listOf(
                        Triple(
                            ROUTE_CALENDAR,
                            "Schedule",
                            Icons.Outlined.CalendarToday to Icons.Filled.CalendarToday
                        ),
                        Triple(
                            ROUTE_VENDORS,
                            "Vendors",
                            Icons.Outlined.Store to Icons.Filled.Store
                        ),
                        Triple(
                            ROUTE_CHECKLISTS,
                            "Checklists",
                            Icons.Outlined.CheckCircle to Icons.Filled.CheckCircle
                        ),
                        Triple(
                            ROUTE_PROFILE,
                            "Profile",
                            Icons.Outlined.Person to Icons.Filled.Person
                        )
                    )

                    items.forEach { (itemRoute, label, icons) ->
                        // A tab stays selected on every screen opened from it.
                        val isSelected = itemRoute == currentTab

                        val (unselectedIcon, selectedIcon) = icons

                        NavigationBarItem(
                            icon = {
                                Icon(
                                    imageVector = if (isSelected) {
                                        selectedIcon
                                    } else {
                                        unselectedIcon
                                    },
                                    // Decorative: TalkBack reads the label (SRS R15.3).
                                    contentDescription = null
                                )
                            },
                            label = { Text(label) },
                            selected = isSelected,
                            onClick = {
                                if (isSelected) {
                                    // Tapping the current tab again returns to
                                    // that tab's main screen (e.g. from a vendor's
                                    // page back to the vendor list).
                                    navController.popBackStack(itemRoute, inclusive = false)
                                } else {
                                    navController.navigate(itemRoute) {
                                        popUpTo(navController.graph.startDestinationId) {
                                            saveState = true
                                        }

                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                }
                            }
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = ROUTE_CALENDAR,
            modifier = Modifier
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
        ) {
            composable(ROUTE_CALENDAR) {
                CalendarScreen(
                    viewModel = calendarViewModel,
                    onAddEvent = { day, time -> navController.navigate(newEventRoute(day, time)) },
                    onOpenEvent = { eventId -> navController.navigate(eventDetailRoute(eventId)) },
                    onOpenChecklist = { checklistId ->
                        navController.navigate(checklistDetailRoute(checklistId))
                    },
                    onSetWeddingDate = { navController.navigate(ROUTE_PROFILE_EDIT) }
                )
            }

            // Dedicated "add event" screen. viewModel() here is scoped to this
            // back stack entry, so every visit starts with a fresh form.
            composable(
                route = ROUTE_EVENT_NEW,
                arguments = listOf(
                    navArgument(ARG_EVENT_DATE) {
                        type = NavType.StringType
                        nullable = true
                        defaultValue = null
                    },
                    navArgument(ARG_EVENT_TIME) {
                        type = NavType.StringType
                        nullable = true
                        defaultValue = null
                    }
                )
            ) { backStackEntry ->
                // Skip a malformed date or time rather than crash; the editor
                // then uses today, or its usual start time.
                val initialDate = backStackEntry.arguments?.getString(ARG_EVENT_DATE)
                    ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                val initialTime = backStackEntry.arguments?.getString(ARG_EVENT_TIME)
                    ?.let { runCatching { LocalTime.parse(it) }.getOrNull() }

                val editorViewModel: EventEditorViewModel = viewModel(
                    factory = EventEditorViewModelFactory(
                        eventDao = database.eventDao(),
                        categoryDao = database.categoryDao(),
                        vendorDao = database.vendorDao(),
                        checklistDao = database.checklistDao(),
                        eventId = null,
                        initialDate = initialDate,
                        initialTime = initialTime
                    )
                )

                EventEditorScreen(
                    viewModel = editorViewModel,
                    onClose = { navController.popBackStack() },
                    // Not reachable when adding, but required by the screen.
                    onDeleted = { navController.popBackStack() }
                )
            }

            // An event's page, opened by tapping an event block or a linked event.
            composable(
                route = ROUTE_EVENT_DETAIL,
                arguments = listOf(navArgument(ARG_EVENT_ID) { type = NavType.StringType })
            ) { backStackEntry ->
                val eventId = backStackEntry.arguments?.getString(ARG_EVENT_ID).orEmpty()

                EventDetailScreen(
                    viewModel = calendarViewModel,
                    eventId = eventId,
                    onBack = { navController.popBackStack() },
                    onEdit = { navController.navigate(editEventRoute(eventId)) },
                    onOpenVendor = { vendorId -> navController.navigate(vendorDetailRoute(vendorId)) },
                    onOpenChecklist = { checklistId ->
                        navController.navigate(checklistDetailRoute(checklistId))
                    }
                )
            }

            // Dedicated "edit event" screen, opened from the event's page.
            composable(
                route = ROUTE_EVENT_EDIT,
                arguments = listOf(navArgument(ARG_EVENT_ID) { type = NavType.StringType })
            ) { backStackEntry ->
                val eventId = backStackEntry.arguments?.getString(ARG_EVENT_ID).orEmpty()

                val editorViewModel: EventEditorViewModel = viewModel(
                    factory = EventEditorViewModelFactory(
                        eventDao = database.eventDao(),
                        categoryDao = database.categoryDao(),
                        vendorDao = database.vendorDao(),
                        checklistDao = database.checklistDao(),
                        eventId = eventId,
                        initialDate = null
                    )
                )

                EventEditorScreen(
                    viewModel = editorViewModel,
                    // After saving (or discarding), return to the event's page.
                    onClose = { navController.popBackStack() },
                    // The event's page is gone after a delete, so leave it too.
                    onDeleted = {
                        navController.popBackStack(ROUTE_EVENT_DETAIL, inclusive = true)
                    }
                )
            }

            composable(ROUTE_VENDORS) {
                VendorsScreen(
                    viewModel = vendorsViewModel,
                    onAddVendor = { navController.navigate(ROUTE_VENDOR_NEW) },
                    onOpenVendor = { vendorId ->
                        navController.navigate(vendorDetailRoute(vendorId))
                    }
                )
            }

            // Full vendor page.
            composable(
                route = ROUTE_VENDOR_DETAIL,
                arguments = listOf(navArgument(ARG_VENDOR_ID) { type = NavType.StringType })
            ) { backStackEntry ->
                val vendorId = backStackEntry.arguments?.getString(ARG_VENDOR_ID).orEmpty()

                VendorDetailScreen(
                    viewModel = vendorsViewModel,
                    vendorId = vendorId,
                    onBack = { navController.popBackStack() },
                    onEdit = { navController.navigate(vendorEditRoute(vendorId)) },
                    onOpenEvent = { eventId -> navController.navigate(eventDetailRoute(eventId)) },
                    onOpenChecklist = { checklistId ->
                        navController.navigate(checklistDetailRoute(checklistId))
                    }
                )
            }

            // Dedicated "add vendor" screen. viewModel() here is scoped to this
            // back stack entry, so every visit starts with an empty form.
            composable(ROUTE_VENDOR_NEW) {
                val editorViewModel: VendorEditorViewModel = viewModel(
                    factory = VendorEditorViewModelFactory(
                        vendorDao = database.vendorDao(),
                        checklistDao = database.checklistDao(),
                        eventDao = database.eventDao(),
                        vendorId = null
                    )
                )

                VendorEditorScreen(
                    viewModel = editorViewModel,
                    // After saving (or discarding), return to the vendor list.
                    onClose = { navController.popBackStack() },
                    // Not reachable when adding, but required by the screen.
                    onDeleted = { navController.popBackStack() }
                )
            }

            // Dedicated "edit vendor" screen, opened from the vendor's page.
            composable(
                route = ROUTE_VENDOR_EDIT,
                arguments = listOf(navArgument(ARG_VENDOR_ID) { type = NavType.StringType })
            ) { backStackEntry ->
                val vendorId = backStackEntry.arguments?.getString(ARG_VENDOR_ID).orEmpty()

                val editorViewModel: VendorEditorViewModel = viewModel(
                    factory = VendorEditorViewModelFactory(
                        vendorDao = database.vendorDao(),
                        checklistDao = database.checklistDao(),
                        eventDao = database.eventDao(),
                        vendorId = vendorId
                    )
                )

                VendorEditorScreen(
                    viewModel = editorViewModel,
                    // After saving (or discarding), return to the vendor's page.
                    onClose = { navController.popBackStack() },
                    // The vendor's page is gone after a delete, so leave it too.
                    // (It may have been opened from another tab's page, so
                    // don't assume the vendor list is underneath.)
                    onDeleted = {
                        navController.popBackStack(ROUTE_VENDOR_DETAIL, inclusive = true)
                    }
                )
            }

            composable(ROUTE_CHECKLISTS) {
                ChecklistsScreen(
                    viewModel = checklistsViewModel,
                    onAddChecklist = { navController.navigate(ROUTE_CHECKLIST_NEW) },
                    onOpenChecklist = { checklistId ->
                        navController.navigate(checklistDetailRoute(checklistId))
                    }
                )
            }

            // A checklist's page: items, dates, and links.
            composable(
                route = ROUTE_CHECKLIST_DETAIL,
                arguments = listOf(navArgument(ARG_CHECKLIST_ID) { type = NavType.StringType })
            ) { backStackEntry ->
                val checklistId = backStackEntry.arguments?.getString(ARG_CHECKLIST_ID).orEmpty()

                ChecklistDetailScreen(
                    viewModel = checklistsViewModel,
                    checklistId = checklistId,
                    onBack = { navController.popBackStack() },
                    onEdit = { navController.navigate(checklistEditRoute(checklistId)) },
                    onOpenEvent = { eventId -> navController.navigate(eventDetailRoute(eventId)) },
                    onOpenVendor = { vendorId -> navController.navigate(vendorDetailRoute(vendorId)) }
                )
            }

            // Dedicated "add checklist" screen.
            composable(ROUTE_CHECKLIST_NEW) {
                val editorViewModel: ChecklistEditorViewModel = viewModel(
                    factory = ChecklistEditorViewModelFactory(
                        checklistDao = database.checklistDao(),
                        eventDao = database.eventDao(),
                        vendorDao = database.vendorDao(),
                        checklistId = null
                    )
                )

                ChecklistEditorScreen(
                    viewModel = editorViewModel,
                    // A new checklist has no items yet, so open its page
                    // (replacing this screen) where items can be added.
                    onSaved = { checklistId ->
                        navController.navigate(checklistDetailRoute(checklistId)) {
                            popUpTo(ROUTE_CHECKLIST_NEW) { inclusive = true }
                        }
                    },
                    onClose = { navController.popBackStack() },
                    // Not reachable when adding, but required by the screen.
                    onDeleted = { navController.popBackStack() }
                )
            }

            // Dedicated "edit checklist" screen, opened from the checklist's page.
            composable(
                route = ROUTE_CHECKLIST_EDIT,
                arguments = listOf(navArgument(ARG_CHECKLIST_ID) { type = NavType.StringType })
            ) { backStackEntry ->
                val checklistId = backStackEntry.arguments?.getString(ARG_CHECKLIST_ID).orEmpty()

                val editorViewModel: ChecklistEditorViewModel = viewModel(
                    factory = ChecklistEditorViewModelFactory(
                        checklistDao = database.checklistDao(),
                        eventDao = database.eventDao(),
                        vendorDao = database.vendorDao(),
                        checklistId = checklistId
                    )
                )

                ChecklistEditorScreen(
                    viewModel = editorViewModel,
                    // Back to the checklist's page.
                    onSaved = { navController.popBackStack() },
                    onClose = { navController.popBackStack() },
                    // The checklist's page is gone, so leave it too.
                    onDeleted = {
                        navController.popBackStack(ROUTE_CHECKLIST_DETAIL, inclusive = true)
                    }
                )
            }

            composable(ROUTE_PROFILE) {
                // A coordinator or viewer sees the couple's names from the team.
                val group by GroupSyncManager.getInstance(context.applicationContext)
                    .group.collectAsStateWithLifecycle()
                val teamCouple = group?.takeIf { it.role != Role.Partner }?.roster
                    ?.filter { it.role == Role.Partner }
                    ?.joinToString(" & ") { it.name }
                val account by AccountManager.getInstance(context.applicationContext)
                    .account.collectAsStateWithLifecycle()
                ProfileScreen(
                    viewModel = profileViewModel,
                    teamCouple = teamCouple,
                    accountName = account?.username,
                    onOpenAccount = { navController.navigate(ROUTE_PROFILE_ACCOUNT) },
                    onEditProfile = { navController.navigate(ROUTE_PROFILE_EDIT) },
                    onOpenSharing = { navController.navigate(ROUTE_PROFILE_SHARING) },
                    onOpenSync = { navController.navigate(ROUTE_PROFILE_SYNC) },
                    onOpenDiagnostics = { navController.navigate(ROUTE_PROFILE_DIAGNOSTICS) },
                    onOpenAbout = { navController.navigate(ROUTE_PROFILE_ABOUT) }
                )
            }

            // Dedicated "edit profile" screen. viewModel() here is scoped to
            // this back stack entry, so the form reloads on every visit.
            composable(ROUTE_PROFILE_EDIT) {
                val editViewModel: ProfileEditViewModel = viewModel(
                    factory = ProfileEditViewModelFactory(
                        preferencesRepository,
                        // While paired, the partner's name comes from their phone.
                        pairing = SyncManager.getInstance(context.applicationContext).pairing,
                        nameOnly = GroupSyncManager.getInstance(context.applicationContext).nameOnly
                    )
                )

                ProfileEditScreen(
                    viewModel = editViewModel,
                    onClose = { navController.popBackStack() }
                )
            }

            // Backup & restore (SRS R10).
            composable(ROUTE_PROFILE_BACKUP) {
                val backupViewModel: BackupViewModel = viewModel(
                    factory = BackupViewModelFactory(context.applicationContext as Application)
                )
                BackupScreen(
                    viewModel = backupViewModel,
                    onBack = { navController.popBackStack() }
                )
            }

            // Sync: online with the wedding team, or over Wi-Fi with the
            // partner's phone, and the way to Backup & restore.
            composable(ROUTE_PROFILE_SYNC) {
                val syncViewModel: SyncViewModel = viewModel(
                    factory = SyncViewModelFactory(context.applicationContext as Application)
                )
                val sharingViewModel: SharingViewModel = viewModel(
                    factory = SharingViewModelFactory(context.applicationContext as Application)
                )
                SyncScreen(
                    viewModel = syncViewModel,
                    sharingViewModel = sharingViewModel,
                    onOpenBackup = { navController.navigate(ROUTE_PROFILE_BACKUP) },
                    onOpenSharing = { navController.navigate(ROUTE_PROFILE_SHARING) },
                    onBack = { navController.popBackStack() }
                )
            }

            // Sharing with the wedding team through the server (SRS R11).
            composable(ROUTE_PROFILE_SHARING) {
                val sharingViewModel: SharingViewModel = viewModel(
                    factory = SharingViewModelFactory(context.applicationContext as Application)
                )
                SharingScreen(
                    viewModel = sharingViewModel,
                    onOpenAccount = { navController.navigate(ROUTE_PROFILE_ACCOUNT) },
                    onBack = { navController.popBackStack() }
                )
            }

            // The account for syncing as a partner or coordinator (SRS R12).
            composable(ROUTE_PROFILE_ACCOUNT) {
                val accountViewModel: AccountViewModel = viewModel(
                    factory = AccountViewModelFactory(context.applicationContext as Application)
                )
                AccountScreen(
                    viewModel = accountViewModel,
                    onOpenBackup = { navController.navigate(ROUTE_PROFILE_BACKUP) },
                    onBack = { navController.popBackStack() }
                )
            }

            // Troubleshooting email (SRS R14.7).
            composable(ROUTE_PROFILE_DIAGNOSTICS) {
                DiagnosticsScreen(
                    onBack = { navController.popBackStack() }
                )
            }

            // About (SRS R2.6).
            composable(ROUTE_PROFILE_ABOUT) {
                AboutScreen(
                    onOpenLibraries = { navController.navigate(ROUTE_PROFILE_LIBRARIES) },
                    onBack = { navController.popBackStack() }
                )
            }

            // List of open-source libraries (SRS R2.6e).
            composable(ROUTE_PROFILE_LIBRARIES) {
                OpenSourceLibrariesScreen(
                    onBack = { navController.popBackStack() }
                )
            }
        }
    }
}
