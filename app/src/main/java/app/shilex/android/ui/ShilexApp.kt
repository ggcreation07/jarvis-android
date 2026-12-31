package app.shilex.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.shilex.android.assistant.AssistantViewModel
import app.shilex.android.assistant.UiState
import app.shilex.android.local.ActivityLog
import app.shilex.android.local.LocalPhase
import app.shilex.android.notify.BusyCallState
import app.shilex.android.task.Task
import app.shilex.android.tools.JarvisSettingsNavigator
import app.shilex.android.update.UpdateCoordinator

/** Pure tab-history stack so Back returns one step at a time back to Home before leaving the app. */
internal object AppBackStack {
    const val ROOT_TAB = 0

    fun current(stack: List<Int>): Int = stack.lastOrNull() ?: ROOT_TAB

    fun canGoBack(stack: List<Int>): Boolean = stack.size > 1 || current(stack) != ROOT_TAB

    fun push(stack: List<Int>, targetTab: Int): List<Int> {
        val base = if (stack.isEmpty()) listOf(ROOT_TAB) else stack
        if (targetTab == base.last()) return base
        if (targetTab == ROOT_TAB) return listOf(ROOT_TAB)
        val deduped = base.filter { it != targetTab }.ifEmpty { listOf(ROOT_TAB) }
        return deduped + targetTab
    }

    fun pop(stack: List<Int>): List<Int> =
        if (stack.size > 1) stack.dropLast(1) else listOf(ROOT_TAB)

    fun encode(stack: List<Int>): String =
        (if (stack.isEmpty()) listOf(ROOT_TAB) else stack).joinToString(",")

    fun decode(raw: String, maxTabIndex: Int): List<Int> {
        val parsed = raw.split(',').mapNotNull { it.trim().toIntOrNull() }.filter { it in 0..maxTabIndex }
        return when {
            parsed.isEmpty() -> listOf(ROOT_TAB)
            parsed.first() != ROOT_TAB -> listOf(ROOT_TAB) + parsed.filter { it != ROOT_TAB }
            else -> parsed
        }
    }
}

private enum class Tab(val label: String, val icon: ImageVector) {
    Home("Home", Icons.Filled.Home),
    Automations("Automations", Icons.Filled.Star),
    Activity("Activity", Icons.AutoMirrored.Filled.List),
    Settings("Settings", Icons.Filled.Settings),
}

@Composable
fun ShilexApp(assistant: AssistantViewModel) {
    val state by assistant.state.collectAsStateWithLifecycle()
    val localPhase by assistant.localPhase.collectAsStateWithLifecycle()
    val activity by assistant.activity.collectAsStateWithLifecycle()
    val wakeWord by assistant.wakeWord.collectAsStateWithLifecycle()
    val level by assistant.level.collectAsStateWithLifecycle()
    val task by assistant.task.collectAsStateWithLifecycle()
    val userName by assistant.userName.collectAsStateWithLifecycle()
    val assistantName by assistant.assistantName.collectAsStateWithLifecycle()
    val assistantCategory by assistant.assistantCategory.collectAsStateWithLifecycle()
    val avatarStyle by assistant.avatarStyle.collectAsStateWithLifecycle()
    val avatarCharacterId by assistant.avatarCharacterId.collectAsStateWithLifecycle()
    val busyCallState by assistant.busyCallState.collectAsStateWithLifecycle()
    var onboarded by rememberSaveable { mutableStateOf(assistant.onboarded) }
    var tabStackRaw by rememberSaveable { mutableStateOf(AppBackStack.encode(listOf(AppBackStack.ROOT_TAB))) }
    val tabStack = AppBackStack.decode(tabStackRaw, Tab.entries.lastIndex)
    val tab = AppBackStack.current(tabStack)
    val openSettingsSeq by JarvisSettingsNavigator.openRequests.collectAsStateWithLifecycle()
    var lastHandledSettingsSeq by remember { mutableStateOf(openSettingsSeq) }
    LaunchedEffect(openSettingsSeq) {
        if (openSettingsSeq != lastHandledSettingsSeq) {
            lastHandledSettingsSeq = openSettingsSeq
            onboarded = true
            tabStackRaw = AppBackStack.encode(AppBackStack.push(tabStack, Tab.Settings.ordinal))
        }
    }

    ShilexTheme {
        Surface(color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
            Content(
                assistant = assistant,
                state = state,
                localPhase = localPhase,
                level = level,
                task = task,
                activity = activity,
                wakeWord = wakeWord,
                userName = userName,
                assistantName = assistantName,
                assistantCategory = assistantCategory,
                avatarStyle = avatarStyle,
                avatarCharacterId = avatarCharacterId,
                busyCallState = busyCallState,
                onboarded = onboarded,
                onOnboarded = { onboarded = true },
                tab = tab,
                canGoBack = AppBackStack.canGoBack(tabStack),
                setTab = { target ->
                    tabStackRaw = AppBackStack.encode(AppBackStack.push(tabStack, target))
                },
                onBackTab = {
                    tabStackRaw = AppBackStack.encode(AppBackStack.pop(tabStack))
                },
            )
        }
    }
}

@Composable
private fun Content(
    assistant: AssistantViewModel,
    state: UiState,
    localPhase: LocalPhase,
    level: Float,
    task: Task?,
    activity: List<ActivityLog.Entry>,
    wakeWord: Boolean,
    userName: String,
    assistantName: String,
    assistantCategory: app.shilex.android.data.AssistantCategory,
    avatarStyle: app.shilex.android.data.AvatarStyle,
    avatarCharacterId: String,
    busyCallState: BusyCallState,
    onboarded: Boolean,
    onOnboarded: () -> Unit,
    tab: Int,
    canGoBack: Boolean,
    setTab: (Int) -> Unit,
    onBackTab: () -> Unit,
) {
    // No Gemini key is fine: voice navigation and local commands work without one.
    if (!onboarded || (assistant.addingKey && !state.hasKey)) {
        Box(Modifier.fillMaxSize().safeDrawingPadding()) {
            Onboarding(assistant, state.hasKey) {
                assistant.onboarded = true
                assistant.addingKey = false
                onOnboarded()
            }
        }
        return
    }
    val context = LocalContext.current
    val updateState by UpdateCoordinator.state.collectAsStateWithLifecycle()
    val bugBountyOpen by app.shilex.android.bugbounty.BugBountyNavigator.dashboardOpen.collectAsStateWithLifecycle()
    val bedOpen by app.shilex.android.bed.BedNavigator.dashboardOpen.collectAsStateWithLifecycle()
    val vrmDevOpen by app.shilex.android.ui.vrm.VrmDeveloperNavigator.open.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        UpdateCoordinator.autoCheckOnOpen(context)
    }
    LifecycleResumeEffect(Unit) {
        UpdateCoordinator.onResume(context)
        UpdateCoordinator.checkOnForegroundIfDue(context)
        onPauseOrDispose { }
    }
    BackHandler(enabled = canGoBack && !updateState.popupVisible, onBack = onBackTab)
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val isSettingsTab = Tab.entries[tab] == Tab.Settings
    val settingsColors = SettingsPalette.current()
    val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(view, systemDark) {
        val window = (view.context as? android.app.Activity)?.window
        val controller = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, view) }
        if (controller != null) {
            controller.isAppearanceLightStatusBars = !systemDark
            controller.isAppearanceLightNavigationBars = !systemDark
        }
        onDispose { }
    }
    Box(Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = if (isSettingsTab) settingsColors.background else MaterialTheme.colorScheme.background,
        bottomBar = {
            if (!imeVisible) {
                androidx.compose.foundation.layout.Column {
                    if (isSettingsTab) {
                        androidx.compose.material3.HorizontalDivider(
                            color = settingsColors.navBarBorder,
                            thickness = 1.dp,
                        )
                    }
                    NavigationBar(
                        containerColor = if (isSettingsTab) settingsColors.navBarSurface else MaterialTheme.colorScheme.surfaceContainer,
                        tonalElevation = 0.dp,
                    ) {
                        Tab.entries.forEach {
                            val selected = tab == it.ordinal
                            NavigationBarItem(
                                selected = selected,
                                onClick = { setTab(it.ordinal) },
                                icon = { Icon(it.icon, contentDescription = null) },
                                label = { Text(it.label) },
                                colors = if (isSettingsTab) {
                                    NavigationBarItemDefaults.colors(
                                        selectedIconColor = settingsColors.navActiveContent,
                                        selectedTextColor = settingsColors.titleText,
                                        unselectedIconColor = settingsColors.mutedText,
                                        unselectedTextColor = settingsColors.mutedText,
                                        indicatorColor = settingsColors.navActivePill,
                                    )
                                } else {
                                    NavigationBarItemDefaults.colors(
                                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                    )
                                },
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        Box(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding(),
        ) {
            when (Tab.entries[tab]) {
                Tab.Home -> HomeScreen(
                    state = state,
                    localPhase = localPhase,
                    level = level,
                    task = task,
                    activity = activity,
                    wakeOn = assistant.wakeWordAvailable && wakeWord,
                    onStart = assistant::start,
                    onStop = assistant::stop,
                    onInterrupt = assistant::interrupt,
                    onClearChat = assistant::clearChat,
                    onMicDenied = assistant::micUnavailable,
                    onPermissionAnswered = assistant::permissionAnswered,
                    onQuick = assistant::quick,
                    onSeeActivity = { setTab(Tab.Activity.ordinal) },
                    favourites = remember(activity.size) { assistant.favourites() },
                    userName = userName,
                    assistantName = assistantName,
                    assistantCategory = assistantCategory,
                    avatarStyle = avatarStyle,
                    avatarCharacterId = avatarCharacterId,
                    busyCallState = busyCallState,
                    onTakeOverCall = assistant::takeOverBusyCall,
                    onEndBusyCall = assistant::endBusyCall,
                    onDismissBusySummary = assistant::dismissBusyCallSummary,
                    updateState = updateState,
                    onUpdateArrowClick = { UpdateCoordinator.openAndCheck(context) },
                )
                Tab.Automations -> AutomationsScreen()
                Tab.Activity -> ActivityScreen(
                    activity,
                    assistant::clearActivity,
                    quiet = state.phase == app.shilex.android.assistant.Phase.Off && localPhase == LocalPhase.Idle && task == null,
                )
                Tab.Settings -> SettingsScreen(assistant)
            }
        }
        }
        HomeUpdatePopup(
            updateState = updateState,
            assistantName = assistantName,
            onUpdateClick = { UpdateCoordinator.triggerPrimaryAction(context) },
            onRetryCheck = { UpdateCoordinator.recheck(context, showPopup = true) },
            onCancelDownload = { UpdateCoordinator.cancelDownload(context) },
            onOpenAppInfo = { app.shilex.android.update.AppUpdater.openAppInfoSettings(context) },
            onOpenRelease = {
                val url = updateState.release?.apkUrl
                if (!url.isNullOrBlank()) {
                    app.shilex.android.update.AppUpdater.openReleasePage(context, url)
                } else {
                    UpdateCoordinator.recheck(context, showPopup = true)
                }
            },
            onDismiss = { UpdateCoordinator.dismissPopup() },
        )
        if (bugBountyOpen) {
            BugBountyScreen(onBack = { app.shilex.android.bugbounty.BugBountyNavigator.closeDashboard() })
        }
        if (bedOpen) {
            BedLessonPlannerScreen(onBack = { app.shilex.android.bed.BedNavigator.closeDashboard() })
        }
        if (vrmDevOpen) {
            app.shilex.android.ui.vrm.VrmDeveloperTestScreen(
                onBack = { app.shilex.android.ui.vrm.VrmDeveloperNavigator.close() },
            )
        }
    }
}
