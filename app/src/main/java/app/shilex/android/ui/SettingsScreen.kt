package app.shilex.android.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import app.shilex.android.assistant.LatencyTracker
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.shilex.android.Branding
import app.shilex.android.R
import app.shilex.android.assistant.AssistantViewModel
import app.shilex.android.assistant.Languages
import app.shilex.android.audio.MicRecorder
import app.shilex.android.data.Settings
import app.shilex.android.memory.MemoryStore
import app.shilex.android.notify.NotificationWatch
import app.shilex.android.orb.FloatingOrb
import app.shilex.android.permissions.PermissionManager
import app.shilex.android.store.Store

/** Modern Material Design 3 Settings screen with 3 tinted folder-style collapsible cards matching system Light/Dark mode. */
@Composable
fun SettingsScreen(assistant: AssistantViewModel) {
    val colors = SettingsPalette.current()
    MaterialTheme(
        colorScheme = colors.materialScheme,
        typography = MaterialTheme.typography,
        shapes = MaterialTheme.shapes,
    ) {
        SettingsScreenContent(assistant, colors)
    }
}

@Composable
private fun SettingsScreenContent(assistant: AssistantViewModel, colors: SettingsColors) {
    val context = LocalContext.current
    val settings = remember { Settings(context) }
    val state by assistant.state.collectAsStateWithLifecycle()
    val assistantCategory by assistant.assistantCategory.collectAsStateWithLifecycle()
    val assistantName by assistant.assistantName.collectAsStateWithLifecycle()
    val assistantVoice by assistant.assistantVoice.collectAsStateWithLifecycle()
    val avatarStyle by assistant.avatarStyle.collectAsStateWithLifecycle()
    val companionRoamEnabled by assistant.companionRoamEnabled.collectAsStateWithLifecycle()
    val userName by assistant.userName.collectAsStateWithLifecycle()
    val isDeveloperVerified by assistant.isDeveloperVerified.collectAsStateWithLifecycle()
    val busyCallMode by assistant.busyCallMode.collectAsStateWithLifecycle()
    val busyAutoAnswer by assistant.busyAutoAnswer.collectAsStateWithLifecycle()

    var selectedLang by remember { mutableStateOf(assistant.replyLanguage) }
    var talkOn by remember { mutableStateOf(assistant.talkOver) }
    var waveOn by remember { mutableStateOf(assistant.waveToStop) }
    var noiseCancelOn by remember { mutableStateOf(assistant.noiseCancellation) }
    var localOn by remember { mutableStateOf(assistant.localCommands) }
    var networkOn by remember { mutableStateOf(assistant.networkSpeech) }
    var engine by remember { mutableStateOf(assistant.speechEngine) }
    var learnOn by remember { mutableStateOf(assistant.learning) }
    var learned by remember { mutableStateOf(assistant.learnedSummary()) }
    var lockScreenUse by remember { mutableStateOf(settings.lockScreenUse) }
    var briefingOn by remember { mutableStateOf(settings.briefingOn) }
    var briefingAppsCount by remember { mutableStateOf(settings.briefingApps.size) }

    var batteryExempt by remember { mutableStateOf(assistant.batteryExempt) }
    var autoRevokeExempt by remember { mutableStateOf(PermissionManager.isAutoRevokeExempt(context)) }
    var overlayOn by remember { mutableStateOf(FloatingOrb.allowed(context)) }
    var notifyOn by remember { mutableStateOf(NotificationWatch.allowed(context)) }
    var writeSettingsGranted by remember { mutableStateOf(AndroidSettings.System.canWrite(context)) }
    var dndAccessGranted by remember {
        mutableStateOf(context.getSystemService(android.app.NotificationManager::class.java)?.isNotificationPolicyAccessGranted == true)
    }
    var accessibilityRunning by remember { mutableStateOf(isAccessibilityControlRunning(context)) }
    var isDefaultAssistant by remember { mutableStateOf(PermissionManager.isDefaultAssistant(context)) }
    var geminiSearchOn by remember { mutableStateOf(settings.geminiGoogleSearch) }
    var geminiAffectiveOn by remember { mutableStateOf(settings.geminiAffectiveDialog) }
    var geminiProactiveOn by remember { mutableStateOf(settings.geminiProactiveAudio) }
    var geminiCodeExecOn by remember { mutableStateOf(settings.geminiCodeExecution) }
    var geminiThinkingLevel by remember { mutableStateOf(settings.geminiThinkingLevel) }
    val personalityMode by assistant.personalityMode.collectAsStateWithLifecycle()

    val callAlertPermissions = remember {
        arrayOf(
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.ANSWER_PHONE_CALLS,
            Manifest.permission.READ_CONTACTS,
        )
    }
    val hasCallAlerts = {
        callAlertPermissions.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
    }
    var callAlertsGranted by remember { mutableStateOf(hasCallAlerts()) }
    var missingRuntimePerms by remember {
        mutableStateOf(
            OnboardingPermissions.missingPermissions(
                OnboardingPermissions.grantedPermissions(context),
            ),
        )
    }

    val memory = remember { MemoryStore(context) }
    var notes by remember { mutableStateOf(memory.notes().size) }
    var calls by remember { mutableStateOf(memory.busyCalls().size) }
    var chats by remember { mutableStateOf(memory.chatHighlights().size) }

    val refreshLiveStates = {
        batteryExempt = assistant.batteryExempt
        autoRevokeExempt = PermissionManager.isAutoRevokeExempt(context)
        engine = assistant.speechEngine
        overlayOn = FloatingOrb.allowed(context)
        notifyOn = NotificationWatch.allowed(context)
        writeSettingsGranted = AndroidSettings.System.canWrite(context)
        dndAccessGranted = context.getSystemService(android.app.NotificationManager::class.java)?.isNotificationPolicyAccessGranted == true
        accessibilityRunning = isAccessibilityControlRunning(context)
        callAlertsGranted = hasCallAlerts()
        missingRuntimePerms = OnboardingPermissions.missingPermissions(
            OnboardingPermissions.grantedPermissions(context),
        )
        isDefaultAssistant = PermissionManager.isDefaultAssistant(context)
        geminiSearchOn = settings.geminiGoogleSearch
        geminiAffectiveOn = settings.geminiAffectiveDialog
        geminiProactiveOn = settings.geminiProactiveAudio
        geminiCodeExecOn = settings.geminiCodeExecution
        geminiThinkingLevel = settings.geminiThinkingLevel
        selectedLang = assistant.replyLanguage
        talkOn = assistant.talkOver
        waveOn = assistant.waveToStop
        noiseCancelOn = assistant.noiseCancellation
        localOn = assistant.localCommands
        networkOn = assistant.networkSpeech
        learnOn = assistant.learning
        learned = assistant.learnedSummary()
        briefingOn = settings.briefingOn
        briefingAppsCount = settings.briefingApps.size
        lockScreenUse = settings.lockScreenUse
        notes = memory.notes().size
        calls = memory.busyCalls().size
        chats = memory.chatHighlights().size
    }

    DisposableEffect(settings) {
        val listener = settings.watch { refreshLiveStates() }
        onDispose { settings.unwatch(listener) }
    }

    LifecycleResumeEffect(Unit) {
        refreshLiveStates()
        onPauseOrDispose { }
    }

    val askCallAlerts = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        (context as? android.app.Activity)?.let {
            app.shilex.android.permissions.PermissionManager.recordPromptResult(it, results, abandoned = results.isEmpty())
        }
        refreshLiveStates()
    }
    val askMissingRuntime = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        (context as? android.app.Activity)?.let {
            app.shilex.android.permissions.PermissionManager.recordPromptResult(it, results, abandoned = results.isEmpty())
        }
        refreshLiveStates()
    }
    val openAction = { action: String ->
        runCatching { context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { PermissionManager.openAppInfo(context) }
    }
    var defaultRoleLaunchAtMs by remember { mutableStateOf(0L) }
    val askDefaultAssistant = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val nowDefault = PermissionManager.isDefaultAssistant(context)
        val elapsed = if (defaultRoleLaunchAtMs > 0L) android.os.SystemClock.elapsedRealtime() - defaultRoleLaunchAtMs else Long.MAX_VALUE
        defaultRoleLaunchAtMs = 0L
        isDefaultAssistant = nowDefault
        if (PermissionManager.shouldFallbackAfterRoleResult(nowDefault, result.resultCode, elapsed)) {
            PermissionManager.openDefaultAssistantFallback(context, showGuidanceToast = true)
        }
    }
    val launchDefaultAssistantPicker = {
        val intent = PermissionManager.createDefaultAssistantIntent(context)
        val requested = if (intent != null) {
            defaultRoleLaunchAtMs = android.os.SystemClock.elapsedRealtime()
            runCatching { askDefaultAssistant.launch(intent) }.isSuccess
        } else {
            false
        }
        if (!requested) {
            defaultRoleLaunchAtMs = 0L
            PermissionManager.openDefaultAssistantFallback(context, showGuidanceToast = true)
        }
    }
    val micHardware = remember {
        runCatching { MicRecorder.inspectHardware(context) }
            .getOrElse { MicRecorder.MicHardware(1, hasDualMic = false, hardwareNoiseSuppressor = false) }
    }

    val folderController = remember { FolderBackController() }

    CompositionLocalProvider(LocalFolderBackController provides folderController) {
        BackHandler(enabled = folderController.hasOpen) {
            folderController.collapseLatest()
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.background)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 680.dp)
                    .padding(horizontal = 16.dp)
                    .padding(top = 18.dp, bottom = 112.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = "Settings",
                    fontSize = 32.sp,
                    lineHeight = 38.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.titleText,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
                )

                // Folder Group 1: AI & Persona
                SettingsFolderCard(
                    title = "AI & Persona",
                    cardColor = colors.purpleCardBg,
                    borderColor = colors.purpleCardBorder,
                    badgeColor = colors.purpleBadgeBg,
                    accentColor = colors.purpleAccent,
                    dividerColor = colors.purpleDivider,
                    overlayIcon = SparkleIcon,
                    testTag = "folder_group_ai_persona",
                    initiallyExpanded = true,
                ) { dividerColor, accentColor ->
                    SettingsExpandableRow(
                        title = "Jarvis modifications",
                        subtitle = SettingsSummaryFormatter.jarvisModifications(
                            categoryLabel = assistantCategory.label,
                            voice = assistantVoice,
                            assistantName = assistantName,
                            defaultName = assistantCategory.defaultName,
                        ),
                        testTag = "folder_jarvis_modifications",
                        accentColor = accentColor,
                        dividerColor = dividerColor,
                        showTopDivider = false,
                    ) {
                        JarvisModificationContent(assistant)
                    }

                    SettingsExpandableRow(
                        title = "Your profile",
                        subtitle = SettingsSummaryFormatter.userProfile(userName),
                        testTag = "folder_profile",
                        accentColor = accentColor,
                        dividerColor = dividerColor,
                        showTopDivider = true,
                    ) {
                        UserNameContent(assistant, assistantName)
                    }

                    SettingsExpandableRow(
                        title = "Developer access",
                        subtitle = SettingsSummaryFormatter.developerAccess(isDeveloperVerified),
                        testTag = "folder_developer_access",
                        accentColor = accentColor,
                        dividerColor = dividerColor,
                        showTopDivider = true,
                    ) {
                        DeveloperAccessContent(assistant, assistantName, isDeveloperVerified)
                    }

                    SettingsExpandableRow(
                        title = "Gemini & Conversation",
                        subtitle = SettingsSummaryFormatter.geminiConversation(
                            hasKey = state.hasKey,
                            languageLabel = Languages.label(selectedLang).substringBefore(" ("),
                            talkOver = talkOn,
                            waveToStop = waveOn,
                        ),
                        testTag = "folder_gemini",
                        accentColor = accentColor,
                        dividerColor = dividerColor,
                        showTopDivider = true,
                    ) {
                        GeminiAndConversationContent(
                            assistant = assistant,
                            assistantName = assistantName,
                            hasKey = state.hasKey,
                            selectedLang = selectedLang,
                            onLangChange = {
                                selectedLang = it
                                assistant.replyLanguage = it
                            },
                            hasDualMic = micHardware.hasDualMic,
                            micDescription = micHardware.describe(),
                            noiseCancelOn = noiseCancelOn,
                            onNoiseCancelChange = {
                                noiseCancelOn = it
                                assistant.noiseCancellation = it
                            },
                            talkOn = talkOn,
                            onTalkChange = {
                                talkOn = it
                                assistant.talkOver = it
                            },
                            waveOn = waveOn,
                            onWaveChange = {
                                waveOn = it
                                assistant.waveToStop = it
                            },
                            geminiSearchOn = geminiSearchOn,
                            onGeminiSearchChange = {
                                geminiSearchOn = it
                                settings.geminiGoogleSearch = it
                            },
                            geminiAffectiveOn = geminiAffectiveOn,
                            onGeminiAffectiveChange = {
                                geminiAffectiveOn = it
                                settings.geminiAffectiveDialog = it
                            },
                            geminiProactiveOn = geminiProactiveOn,
                            onGeminiProactiveChange = {
                                geminiProactiveOn = it
                                settings.geminiProactiveAudio = it
                            },
                            geminiCodeExecOn = geminiCodeExecOn,
                            onGeminiCodeExecChange = {
                                geminiCodeExecOn = it
                                settings.geminiCodeExecution = it
                            },
                            geminiThinkingLevel = geminiThinkingLevel,
                            onGeminiThinkingChange = {
                                geminiThinkingLevel = it
                                settings.geminiThinkingLevel = it
                            },
                            personalityMode = personalityMode,
                            onPersonalityChange = { assistant.setPersonalityMode(it) },
                            groundingTitles = state.groundingTitles,
                            lastTotalTokens = state.lastTotalTokens,
                        )
                    }
                }

                // Folder Group 2: Calls & Alerts
                SettingsFolderCard(
                    title = "Calls & Alerts",
                    cardColor = colors.blueCardBg,
                    borderColor = colors.blueCardBorder,
                    badgeColor = colors.blueBadgeBg,
                    accentColor = colors.blueAccent,
                    dividerColor = colors.blueDivider,
                    overlayIcon = Icons.Filled.Call,
                    testTag = "folder_group_calls_alerts",
                    initiallyExpanded = true,
                ) { dividerColor, accentColor ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                    ) {
                        Box(Modifier.testTag("auto_answer_saved_toggle")) {
                            SwitchRow(
                                "Auto-answer saved numbers",
                                "Automatically pick up incoming calls from saved contacts (~2.5s). Unknown numbers are always skipped.",
                                busyAutoAnswer,
                            ) {
                                assistant.setBusyAutoAnswer(it)
                            }
                        }
                        if (busyAutoAnswer && !callAlertsGranted) {
                            TextButton(
                                onClick = { askCallAlerts.launch(callAlertPermissions) },
                                modifier = Modifier.testTag("auto_answer_permissions_button"),
                            ) {
                                Text("Allow Contacts & Phone permissions", color = accentColor)
                            }
                        }
                    }

                    SettingsExpandableRow(
                        title = "Busy call assistant",
                        subtitle = SettingsSummaryFormatter.busyCallAssistant(busyCallMode, busyAutoAnswer),
                        testTag = "folder_busy_call",
                        accentColor = accentColor,
                        dividerColor = dividerColor,
                        showTopDivider = true,
                    ) {
                        BusyCallContent(assistant, assistantName)
                    }

                    SettingsExpandableRow(
                        title = "Notifications & Alerts",
                        subtitle = SettingsSummaryFormatter.notificationsAndAlerts(
                            listenerAllowed = notifyOn,
                            briefingOn = briefingOn,
                            callAlertsGranted = callAlertsGranted,
                            missingRuntimeCount = missingRuntimePerms.size,
                        ),
                        testTag = "folder_notifications",
                        accentColor = accentColor,
                        dividerColor = dividerColor,
                        showTopDivider = true,
                    ) {
                        NotificationsAndAlertsContent(
                            context = context,
                            assistantName = assistantName,
                            notifyOn = notifyOn,
                            callAlertsGranted = callAlertsGranted,
                            missingRuntimeCount = missingRuntimePerms.size,
                            onOpenListener = { openAction(AndroidSettings.ACTION_NOTIFICATION_LISTENER_SETTINGS) },
                            onRequestCallAlerts = {
                                if (callAlertsGranted) openAppInfo(context) else askCallAlerts.launch(callAlertPermissions)
                            },
                            onRequestMissingRuntime = {
                                if (missingRuntimePerms.isEmpty()) openAppInfo(context)
                                else askMissingRuntime.launch(missingRuntimePerms.toTypedArray())
                            },
                            onBriefingChanged = { enabled, count ->
                                briefingOn = enabled
                                briefingAppsCount = count
                            },
                        )
                    }
                }

                // Folder Group 3: System & Voice Controls
                SettingsFolderCard(
                    title = "System & Voice Controls",
                    cardColor = colors.tealCardBg,
                    borderColor = colors.tealCardBorder,
                    badgeColor = colors.tealBadgeBg,
                    accentColor = colors.tealAccent,
                    dividerColor = colors.tealDivider,
                    overlayIcon = SlidersIcon,
                    testTag = "folder_group_system_controls",
                    initiallyExpanded = true,
                ) { dividerColor, accentColor ->
                    SettingsExpandableRow(
                        title = "Voice control & Gestures",
                        subtitle = SettingsSummaryFormatter.voiceControl(
                            accessibilityRunning = accessibilityRunning,
                            isDefaultAssistant = isDefaultAssistant,
                            batteryExempt = batteryExempt,
                        ),
                        testTag = "folder_voice_control",
                        accentColor = accentColor,
                        dividerColor = dividerColor,
                        showTopDivider = false,
                    ) {
                        VoiceControlContent(
                            context = context,
                            assistantName = assistantName,
                            isDefaultAssistant = isDefaultAssistant,
                            writeSettingsGranted = writeSettingsGranted,
                            dndAccessGranted = dndAccessGranted,
                            batteryExempt = batteryExempt,
                            autoRevokeExempt = autoRevokeExempt,
                            onSetDefaultAssistant = launchDefaultAssistantPicker,
                            onOpenWriteSettings = {
                                runCatching {
                                    context.startActivity(
                                        Intent(
                                            AndroidSettings.ACTION_MANAGE_WRITE_SETTINGS,
                                            Uri.parse("package:${context.packageName}"),
                                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                    )
                                }.onFailure { PermissionManager.openAppInfo(context) }
                            },
                            onOpenDndAccess = {
                                runCatching {
                                    context.startActivity(
                                        Intent(AndroidSettings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                    )
                                }.onFailure { PermissionManager.openAppInfo(context) }
                            },
                            onOpenBattery = { PermissionManager.openBatteryOptimizationSettings(context) },
                            onOpenAutoRevoke = { PermissionManager.openAutoRevokeSettings(context) },
                        )
                    }

                    SettingsExpandableRow(
                        title = "Lock screen mode",
                        subtitle = SettingsSummaryFormatter.lockScreen(lockScreenUse),
                        testTag = "folder_lock_screen",
                        accentColor = accentColor,
                        dividerColor = dividerColor,
                        showTopDivider = true,
                    ) {
                        LockScreenContent(assistantName = assistantName) { lockScreenUse = it }
                    }

                    SettingsExpandableRow(
                        title = "Home button animation",
                        subtitle = SettingsSummaryFormatter.homeAnimation(
                            overlayAllowed = overlayOn,
                            isDefaultAssistant = isDefaultAssistant,
                            isAnimeAvatar = avatarStyle == app.shilex.android.data.AvatarStyle.Anime,
                            categoryLabel = assistantCategory.label,
                        ),
                        testTag = "folder_home_animation",
                        accentColor = accentColor,
                        dividerColor = dividerColor,
                        showTopDivider = true,
                    ) {
                        HomeAnimationContent(
                            context = context,
                            assistantName = assistantName,
                            overlayOn = overlayOn,
                            roamOn = companionRoamEnabled,
                            isAnimeAvatar = avatarStyle == app.shilex.android.data.AvatarStyle.Anime,
                            onToggleRoam = { enabled ->
                                if (enabled && !overlayOn) {
                                    runCatching {
                                        context.startActivity(
                                            Intent(
                                                AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                                Uri.parse("package:${context.packageName}"),
                                            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                        )
                                    }
                                    android.widget.Toast.makeText(
                                        context,
                                        "Allow Display over other apps first, then turn Roam ON.",
                                        android.widget.Toast.LENGTH_SHORT,
                                    ).show()
                                } else {
                                    assistant.setCompanionRoamEnabled(enabled)
                                }
                            },
                        )
                    }
                }

                // Subtle footer folder keeping Local commands, Personalization, Privacy, Ads/Stats, About & Support.
                SettingsFolderCard(
                    title = "Privacy, Data & About",
                    subtitle = SettingsSummaryFormatter.moreSettings(notes, calls, chats, localOn),
                    cardColor = colors.neutralCardBg,
                    borderColor = colors.neutralCardBorder,
                    badgeColor = colors.neutralBadgeBg,
                    accentColor = colors.neutralAccent,
                    dividerColor = colors.neutralDivider,
                    overlayIcon = ShieldIcon,
                    testTag = "folder_group_more",
                    initiallyExpanded = false,
                ) { dividerColor, accentColor ->
                    SettingsExpandableRow(
                        title = "Local commands",
                        subtitle = if (localOn) "On · ${engine ?: "local"}" else "Off",
                        testTag = "folder_local_commands",
                        accentColor = accentColor,
                        dividerColor = dividerColor,
                        showTopDivider = false,
                    ) {
                        SwitchRow(
                            "Handle simple commands on the phone",
                            "Volume, music, flashlight, apps, time, timers and alarms run here, without Gemini.",
                            localOn,
                        ) {
                            localOn = it
                            assistant.localCommands = it
                        }
                        SwitchRow(
                            "Use the phone's speech service",
                            "Better Hinglish, but sends what you say after the wake word to that service (usually Google) and needs internet. Off: speech stays on this phone.",
                            networkOn,
                            enabled = localOn,
                        ) {
                            networkOn = it
                            assistant.networkSpeech = it
                            engine = assistant.speechEngine
                        }
                        InfoRow("Speech heard by", engineText(engine))
                    }

                    SettingsExpandableRow(
                        title = "Personalization & Routines",
                        subtitle = if (learnOn) "Learning active" else "Learning paused",
                        testTag = "folder_personalization",
                        accentColor = accentColor,
                        dividerColor = dividerColor,
                        showTopDivider = true,
                    ) {
                        RoutinesRows()
                        SwitchRow(
                            "Learn from how I use $assistantName",
                            "Kept only on this phone: which commands you use and when, and your own phrases once Gemini has understood them. Never contacts.",
                            learnOn,
                        ) {
                            learnOn = it
                            assistant.learning = it
                        }
                        InfoRow("What it knows", learned) {
                            TextButton(onClick = {
                                assistant.forgetLearned()
                                learned = assistant.learnedSummary()
                            }) { Text("Forget") }
                        }
                    }

                    SettingsExpandableRow(
                        title = "Privacy & Memory",
                        subtitle = "$notes note(s) · $calls call(s) · $chats chat highlight(s)",
                        testTag = "folder_privacy",
                        accentColor = accentColor,
                        dividerColor = dividerColor,
                        showTopDivider = true,
                    ) {
                        val totalMemories = notes + calls + chats
                        InfoRow(
                            "What leaves the phone",
                            "The wake word, local commands and voice navigation stay on this phone. Gemini gets only requests the phone can't handle: " +
                                "then your voice (or typed words), and the screen only when you ask about it, go to Google's Gemini API with your own key. " +
                                "Diagnostic logs keep timings and states, never your words.",
                        )
                        InfoRow("Standby", "Between requests only the wake word runs; Gemini is disconnected.")
                        InfoRow(
                            "What $assistantName remembers",
                            "$notes note(s), $calls busy call summary(s), and $chats important chat highlight(s) kept on this phone only (never passwords, PINs, or OTPs).",
                        ) {
                            if (totalMemories > 0) {
                                TextButton(
                                    onClick = {
                                        memory.clearAllMemories()
                                        notes = 0
                                        calls = 0
                                        chats = 0
                                    },
                                ) { Text("Forget all") }
                            }
                        }
                    }

                    SettingsExpandableRow(
                        title = "Voice Latency Benchmark",
                        subtitle = "Real-device timings, P50/P90/P95 & breakdowns",
                        testTag = "folder_voice_latency",
                        accentColor = accentColor,
                        dividerColor = dividerColor,
                        showTopDivider = true,
                    ) {
                        VoiceLatencyBenchmarkContent()
                    }
                    if (Store.ADS) {
                        SettingsExpandableRow(
                            title = "Ads & Pass",
                            subtitle = "Ad preferences & ad-free pass",
                            testTag = "folder_ads",
                            accentColor = accentColor,
                            dividerColor = dividerColor,
                            showTopDivider = true,
                        ) {
                            AdsContent(assistantName)
                        }
                    }

                    var usageConsent by remember { mutableStateOf(assistant.analyticsConsent) }
                    SettingsExpandableRow(
                        title = "Usage statistics",
                        subtitle = if (usageConsent == true) "Sharing anonymous counts" else "Off",
                        testTag = "folder_usage_statistics",
                        accentColor = accentColor,
                        dividerColor = dividerColor,
                        showTopDivider = true,
                    ) {
                        UsageStatisticsContent(assistant) { usageConsent = it }
                    }

                    SettingsExpandableRow(
                        title = "About",
                        subtitle = "$assistantName · ${Branding.SOCIAL_NAME} · v${versionName(context)}",
                        testTag = "folder_about",
                        accentColor = accentColor,
                        dividerColor = dividerColor,
                        showTopDivider = true,
                    ) {
                        AboutContent(context, assistantName)
                    }

                    if (Support.UPI_ID.isNotBlank() && !Store.ADS) {
                        SettingsExpandableRow(
                            title = "Support $assistantName",
                            subtitle = "Optional UPI contribution",
                            testTag = "folder_support",
                            accentColor = accentColor,
                            dividerColor = dividerColor,
                            showTopDivider = true,
                        ) {
                            SupportContent(assistantName)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GeminiAndConversationContent(
    assistant: AssistantViewModel,
    assistantName: String,
    hasKey: Boolean,
    selectedLang: String,
    onLangChange: (String) -> Unit,
    hasDualMic: Boolean,
    micDescription: String,
    noiseCancelOn: Boolean,
    onNoiseCancelChange: (Boolean) -> Unit,
    talkOn: Boolean,
    onTalkChange: (Boolean) -> Unit,
    waveOn: Boolean,
    onWaveChange: (Boolean) -> Unit,
    geminiSearchOn: Boolean,
    onGeminiSearchChange: (Boolean) -> Unit,
    geminiAffectiveOn: Boolean,
    onGeminiAffectiveChange: (Boolean) -> Unit,
    geminiProactiveOn: Boolean,
    onGeminiProactiveChange: (Boolean) -> Unit,
    geminiCodeExecOn: Boolean,
    onGeminiCodeExecChange: (Boolean) -> Unit,
    geminiThinkingLevel: app.shilex.android.data.ThinkingLevel,
    onGeminiThinkingChange: (app.shilex.android.data.ThinkingLevel) -> Unit,
    personalityMode: app.shilex.android.data.PersonalityMode,
    onPersonalityChange: (app.shilex.android.data.PersonalityMode) -> Unit,
    groundingTitles: List<String>,
    lastTotalTokens: Int,
) {
    if (hasKey) {
        InfoRow(
            "API key",
            "Your own key, encrypted with Android Keystore on this phone. Used only for requests the phone can't handle. Gemini usage counts against your key's limits.",
        ) {
            TextButton(onClick = {
                assistant.forgetKey()
                assistant.addingKey = true
            }) { Text("Replace") }
        }
    } else {
        InfoRow(
            "API key",
            "Not added. Hands-free, voice navigation and phone commands work without it; questions and messages need your own Gemini key.",
        ) {
            TextButton(onClick = { assistant.addingKey = true }) { Text("Add") }
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    LanguageRow(selectedLang, onLangChange)
    SwitchRow(
        if (hasDualMic) "Dual-mic noise cancellation" else "Noise cancellation",
        micDescription,
        noiseCancelOn,
        onChange = onNoiseCancelChange,
    )
    SwitchRow(
        "Voice interruption (Talk over)",
        "Speak anytime while $assistantName replies to interrupt it immediately — works with headphones and on loudspeaker via echo cancellation. Tap the orb or send a typed message to interrupt too.",
        talkOn,
        onChange = onTalkChange,
    )
    SwitchRow(
        "Wave to interrupt",
        "Wave a hand over the top of the phone while $assistantName speaks to cut it off. With headphones you can also just talk over it.",
        waveOn,
        onChange = onWaveChange,
    )
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Text(
        text = "Gemini Live API Features",
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp),
    )
    SwitchRow(
        "Live Google Search grounding",
        "Answer real-time news, scores, prices, and facts directly in voice without opening a browser.",
        geminiSearchOn,
        onChange = onGeminiSearchChange,
    )
    SwitchRow(
        "Affective voice tone",
        "Adapts voice emotion and warmth to match how you speak (auto-falls back on older models).",
        geminiAffectiveOn,
        onChange = onGeminiAffectiveChange,
    )
    SwitchRow(
        "Proactive listening",
        "Reply intelligently only when directly addressed, staying quiet on background chatter.",
        geminiProactiveOn,
        onChange = onGeminiProactiveChange,
    )
    SwitchRow(
        "Backend code execution",
        "Lets Gemini run Python calculations on Google's server for exact math and data answers.",
        geminiCodeExecOn,
        onChange = onGeminiCodeExecChange,
    )
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(
            text = "Thinking depth (applies next voice session)",
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = "Fast keeps instant replies; higher levels improve complex reasoning.",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            app.shilex.android.data.ThinkingLevel.entries.forEach { level ->
                androidx.compose.material3.FilterChip(
                    selected = geminiThinkingLevel == level,
                    onClick = { onGeminiThinkingChange(level) },
                    label = { Text(level.label) },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("gemini_thinking_${level.id}"),
                )
            }
        }
    }
    Column(modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 6.dp)) {
        Text(
            text = "Personality & attitude",
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = personalityMode.summary,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            app.shilex.android.data.PersonalityMode.entries.forEach { mode ->
                androidx.compose.material3.FilterChip(
                    selected = personalityMode == mode,
                    onClick = { onPersonalityChange(mode) },
                    label = { Text(mode.label) },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("personality_mode_${mode.id}"),
                )
            }
        }
    }
    if (groundingTitles.isNotEmpty() || lastTotalTokens > 0) {
        val statusParts = buildList {
            if (lastTotalTokens > 0) add("Last turn: $lastTotalTokens tokens")
            if (groundingTitles.isNotEmpty()) add("Web sources: ${groundingTitles.joinToString(", ")}")
        }
        Text(
            text = statusParts.joinToString(" · "),
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 6.dp),
        )
    }
}

@Composable
private fun NotificationsAndAlertsContent(
    context: Context,
    assistantName: String,
    notifyOn: Boolean,
    callAlertsGranted: Boolean,
    missingRuntimeCount: Int,
    onOpenListener: () -> Unit,
    onRequestCallAlerts: () -> Unit,
    onRequestMissingRuntime: () -> Unit,
    onBriefingChanged: (Boolean, Int) -> Unit,
) {
    InfoRow(
        "What did I miss?",
        (if (notifyOn) "On. " else "Off. ") +
            "Ask \"what did I miss?\" and hear messages from people first. Notifications stay in memory on this " +
            "phone; Gemini gets a short summary only when you ask, with codes hidden.",
    ) {
        TextButton(onClick = onOpenListener) { Text(if (notifyOn) "Change" else "Turn on") }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    BriefingContent(assistantName = assistantName, onBriefingChanged = onBriefingChanged)
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    InfoRow(
        "Incoming call & contact alerts",
        if (callAlertsGranted) {
            "Allowed. $assistantName announces caller names and can answer or reject calls."
        } else {
            "Allow Phone, Call Log, and Contacts so $assistantName announces caller names and can answer or reject calls."
        },
    ) {
        TextButton(
            modifier = Modifier.testTag("calls_permission_button"),
            onClick = onRequestCallAlerts,
        ) { Text(if (callAlertsGranted) "Open" else "Allow") }
    }
    InfoRow(
        "Calendar, Media, SMS, Location & Alerts",
        if (missingRuntimeCount == 0) {
            "Allowed. Core system runtime permissions (including Media access) are granted."
        } else {
            "Grant remaining system permissions ($missingRuntimeCount) via system popup without opening App info."
        },
    ) {
        TextButton(
            modifier = Modifier.testTag("runtime_permissions_button"),
            onClick = onRequestMissingRuntime,
        ) { Text(if (missingRuntimeCount == 0) "Open" else "Allow") }
    }
    if (missingRuntimeCount > 0) {
        InfoRow(
            "App Info",
            "If a permission was permanently denied, enable it directly in Android App Info.",
        ) {
            TextButton(
                modifier = Modifier.testTag("settings_app_info_button"),
                onClick = { openAppInfo(context) },
            ) { Text("App info") }
        }
    }
}

@Composable
private fun VoiceControlContent(
    context: Context,
    assistantName: String,
    isDefaultAssistant: Boolean,
    writeSettingsGranted: Boolean,
    dndAccessGranted: Boolean,
    batteryExempt: Boolean,
    autoRevokeExempt: Boolean,
    onSetDefaultAssistant: () -> Unit,
    onOpenWriteSettings: () -> Unit,
    onOpenDndAccess: () -> Unit,
    onOpenBattery: () -> Unit,
    onOpenAutoRevoke: () -> Unit,
) {
    ControlCard(Modifier.padding(vertical = 4.dp), showWhenOn = true)
    InfoRow("Practice", "Try show numbers, tap, back and cancel on real buttons before using another app.") {
        TextButton(onClick = { context.startActivity(Intent(context, PracticeActivity::class.java)) }) {
            Text("Practise")
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    InfoRow(
        "Default assistant",
        if (isDefaultAssistant) {
            if (!batteryExempt || !autoRevokeExempt) {
                "Active — turn Battery Unrestricted & Unused-pause OFF so phone doesn't reset back to Google Assistant."
            } else {
                "Active — long-press Home or press your earbuds button to talk."
            }
        } else {
            "Set $assistantName as your digital assistant to trigger from Home or earbuds."
        },
    ) {
        TextButton(
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("default_assistant_button"),
            onClick = onSetDefaultAssistant,
        ) { Text(if (isDefaultAssistant) "Change" else "Set default") }
    }
    InfoRow(
        "Screen brightness, rotate & timeout",
        if (writeSettingsGranted) {
            "Allowed. $assistantName can directly set brightness, auto-rotate, and screen timeout."
        } else {
            "Allow Modify system settings so $assistantName can directly control brightness, auto-rotate, and screen timeout."
        },
    ) {
        TextButton(
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("brightness_permission_button"),
            onClick = onOpenWriteSettings,
        ) { Text(if (writeSettingsGranted) "Change" else "Allow") }
    }
    InfoRow(
        "Do Not Disturb & Silent control",
        if (dndAccessGranted) {
            "Allowed. $assistantName can switch Silent mode and Do Not Disturb on/off automatically."
        } else {
            "Allow Do Not Disturb access so $assistantName can turn Silent mode, Priority, and DND on or off by voice."
        },
    ) {
        TextButton(
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("dnd_permission_button"),
            onClick = onOpenDndAccess,
        ) { Text(if (dndAccessGranted) "Change" else "Allow") }
    }
    InfoRow(
        "Background running",
        if (batteryExempt) {
            "Allowed. The phone won't stop background listening."
        } else {
            "The phone may stop background tasks to save battery. Allow $assistantName under Battery → Unrestricted."
        },
    ) {
        TextButton(
            modifier = Modifier.testTag("battery_optimization_button"),
            onClick = onOpenBattery,
        ) { Text(if (batteryExempt) "Change" else "Open") }
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        InfoRow(
            "Pause app activity if unused",
            if (autoRevokeExempt) {
                "Turned off. Android won't auto-revoke Accessibility when $assistantName sits idle."
            } else {
                "Still ON — Android can automatically turn off Accessibility even with Battery Unrestricted. Open and turn OFF \"Pause app activity if unused\"."
            },
        ) {
            TextButton(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("auto_revoke_permission_button"),
                onClick = onOpenAutoRevoke,
            ) { Text(if (autoRevokeExempt) "Review" else "Turn off") }
        }
    }
    val hasAutoStart = remember(context) { PermissionManager.hasAutoStartSettings(context) }
    if (hasAutoStart) {
        InfoRow(
            "Autostart & background lock",
            "On Xiaomi/Oppo/Realme/Vivo/Samsung phones, allow $assistantName to run in background so default assistant & settings stay ON.",
        ) {
            TextButton(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("oem_autostart_button"),
                onClick = { PermissionManager.openAutoStartSettings(context) },
            ) { Text("Open") }
        }
    }
}

@Composable
private fun HomeAnimationContent(
    context: Context,
    assistantName: String,
    overlayOn: Boolean,
    roamOn: Boolean,
    isAnimeAvatar: Boolean,
    onToggleRoam: (Boolean) -> Unit,
) {
    InfoRow(
        "Show animation on Home button",
        (if (overlayOn) "Allowed. " else "Off. ") +
            "Shows $assistantName's floating animation when triggered from Home.",
    ) {
        TextButton(onClick = {
            runCatching {
                context.startActivity(
                    Intent(
                        AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}"),
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }) { Text(if (overlayOn) "Change" else "Allow") }
    }
    if (isAnimeAvatar) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text("Roam over apps", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Keeps $assistantName playfully walking, sitting on edges & peeking from screen borders over other apps with auto-size.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                )
            }
            androidx.compose.material3.Switch(
                checked = roamOn && overlayOn,
                onCheckedChange = onToggleRoam,
                modifier = Modifier.testTag("settings_roam_over_apps_switch"),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AboutContent(context: Context, assistantName: String) {
    val openUrl = { url: String ->
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            painter = painterResource(R.drawable.ic_jarvis_emblem),
            contentDescription = "$assistantName icon",
            modifier = Modifier.size(52.dp).clip(RoundedCornerShape(14.dp)),
        )
        Spacer(Modifier.width(12.dp))
        var aboutTapCount by remember { mutableIntStateOf(0) }
        Column(
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(10.dp))
                .clickable(
                    interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                    indication = null,
                ) {
                    aboutTapCount++
                    if (aboutTapCount in 5..6) {
                        val remaining = 7 - aboutTapCount
                        android.widget.Toast.makeText(
                            context,
                            "$remaining more tap(s) for Developer Avatar Test Lab",
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                    } else if (aboutTapCount >= 7) {
                        aboutTapCount = 0
                        app.shilex.android.ui.vrm.VrmDeveloperNavigator.open()
                    }
                }
                .padding(vertical = 4.dp)
                .testTag("about_version_dev_trigger"),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            val code = remember { app.shilex.android.update.AppUpdater.currentVersionCode(context) }
            Text(
                "$assistantName v${versionName(context)} (build $code)",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                Branding.BRAND_EDITION,
                style = MaterialTheme.typography.labelMedium,
                color = Accent,
            )
            Text(
                Branding.BRAND_TAGLINE,
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
            )
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    AppUpdatesSection(context, assistantName)
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    InfoRow("About $assistantName", Branding.ABOUT_JARVIS)
    InfoRow("${Branding.SOCIAL_NAME} · ${Branding.DEVELOPER_NAME}", Branding.DEVELOPER_VIDEO_BIO)
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        TextButton(
            modifier = Modifier.heightIn(min = 48.dp).testTag("about_instagram_primary"),
            onClick = {
                app.shilex.android.tools.DeveloperSocialProfiles.openIntent(context, "instagram")?.let {
                    runCatching { context.startActivity(it) }
                }
            },
        ) { Text("@${Branding.DEVELOPER_HANDLE}") }
        TextButton(
            modifier = Modifier.heightIn(min = 48.dp).testTag("about_instagram_secondary"),
            onClick = {
                app.shilex.android.tools.DeveloperSocialProfiles.openIntent(
                    context,
                    "instagram",
                    handleOverride = Branding.INSTAGRAM_SECOND_HANDLE,
                )?.let { runCatching { context.startActivity(it) } }
            },
        ) { Text("@${Branding.INSTAGRAM_SECOND_HANDLE}") }
        TextButton(
            modifier = Modifier.heightIn(min = 48.dp).testTag("about_facebook_link"),
            onClick = {
                app.shilex.android.tools.DeveloperSocialProfiles.openIntent(context, "facebook")?.let {
                    runCatching { context.startActivity(it) }
                }
            },
        ) { Text("Facebook") }
    }
}

@Composable
private fun AppUpdatesSection(context: Context, assistantName: String) {
    val updateState by app.shilex.android.update.UpdateCoordinator.state.collectAsStateWithLifecycle()

    val statusText = remember(updateState) {
        when (updateState.phase) {
            app.shilex.android.update.UpdatePhase.Idle -> {
                val keyTag = app.shilex.android.update.AppUpdater.installedCertShortLabel(context)
                    ?.let { " · key $it" }.orEmpty()
                "Installed: v${app.shilex.android.update.AppUpdater.currentVersionName(context)} " +
                    "(build ${app.shilex.android.update.AppUpdater.currentVersionCode(context)}$keyTag). Tap Check for newer APKs."
            }
            app.shilex.android.update.UpdatePhase.Available -> {
                val rel = updateState.release
                val buildLabel = if (rel != null && rel.versionCode > 0) "build ${rel.versionCode}" else "latest"
                val notesSuffix = if (!rel?.releaseNotes.isNullOrBlank()) " · ${rel!!.releaseNotes}" else ""
                "Update available: v${rel?.versionName.orEmpty()} ($buildLabel)$notesSuffix"
            }
            else -> updateState.message
        }
    }

    InfoRow("Check for updates", statusText) {
        val actionLabel = updateState.actionLabel
        when {
            updateState.canCancelDownload -> {
                TextButton(
                    modifier = Modifier.heightIn(min = 48.dp).testTag("cancel_update_download_button"),
                    onClick = { app.shilex.android.update.UpdateCoordinator.cancelDownload(context) },
                ) { Text("Cancel", color = MaterialTheme.colorScheme.error) }
            }
            updateState.certMismatch -> {
                TextButton(
                    modifier = Modifier.heightIn(min = 48.dp).testTag("open_release_update_button"),
                    onClick = {
                        val url = updateState.release?.apkUrl
                        if (!url.isNullOrBlank()) {
                            app.shilex.android.update.AppUpdater.openReleasePage(context, url)
                        } else {
                            app.shilex.android.update.AppUpdater.openAppInfoSettings(context)
                        }
                    },
                ) { Text("Get APK") }
            }
            actionLabel != null -> {
                TextButton(
                    modifier = Modifier.heightIn(min = 48.dp).testTag("install_update_button"),
                    onClick = { app.shilex.android.update.UpdateCoordinator.triggerPrimaryAction(context) },
                ) { Text(if (actionLabel == "Allow & Install") "Allow" else actionLabel) }
            }
            else -> {
                TextButton(
                    enabled = !updateState.isBusy,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("check_updates_button"),
                    onClick = {
                        app.shilex.android.update.UpdateCoordinator.recheck(
                            context = context,
                            showPopup = false,
                        )
                    },
                ) { Text(if (updateState.isBusy) "..." else "Check") }
            }
        }
    }

    if (updateState.canCancelDownload) {
        LinearProgressIndicator(
            progress = { (updateState.progressPct / 100f).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp).testTag("settings_update_progress"),
        )
    }
}

@Composable
private fun UserNameContent(assistant: AssistantViewModel, assistantName: String) {
    val savedName by assistant.userName.collectAsStateWithLifecycle()
    val keyboard = LocalSoftwareKeyboardController.current
    var editing by remember { mutableStateOf(savedName.isEmpty()) }
    var draft by remember(savedName) { mutableStateOf(savedName) }
    var justSaved by remember { mutableStateOf(false) }

    val save = {
        val cleaned = draft.trim()
        if (cleaned.isNotEmpty()) {
            assistant.saveUserName(cleaned)
            keyboard?.hide()
            editing = false
            justSaved = true
        }
    }

    if (!editing && savedName.isNotEmpty()) {
        InfoRow(
            "Your name",
            if (justSaved) {
                "Saved! $assistantName will recognize and call you $savedName."
            } else {
                "$savedName — $assistantName recognizes and addresses you by this name."
            },
        ) {
            TextButton(
                modifier = Modifier.testTag("edit_user_name_button"),
                onClick = {
                    draft = savedName
                    justSaved = false
                    editing = true
                },
            ) { Text("Change") }
        }
    } else {
        BackHandler(enabled = savedName.isNotEmpty()) {
            draft = savedName
            editing = false
            justSaved = false
        }
        Column(
            Modifier.fillMaxWidth().padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Your name", style = MaterialTheme.typography.titleMedium)
            Text(
                "Set your name so $assistantName recognizes you and calls you by it. You can change it anytime.",
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
            )
            OutlinedTextField(
                value = draft,
                onValueChange = {
                    if (it.length <= 60) {
                        draft = it
                        justSaved = false
                    }
                },
                label = { Text("Your name") },
                placeholder = { Text("Enter your name") },
                leadingIcon = { Icon(Icons.Filled.Person, contentDescription = null) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Words,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { save() }),
                modifier = Modifier.fillMaxWidth().testTag("user_name_input"),
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    enabled = draft.trim().isNotEmpty(),
                    onClick = save,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("save_user_name_button"),
                ) { Text("Save") }
                if (savedName.isNotEmpty()) {
                    TextButton(
                        modifier = Modifier.testTag("cancel_user_name_button"),
                        onClick = {
                            draft = savedName
                            editing = false
                            justSaved = false
                        },
                    ) { Text("Cancel") }
                    TextButton(
                        modifier = Modifier.testTag("clear_user_name_button"),
                        onClick = {
                            assistant.saveUserName("")
                            draft = ""
                            editing = true
                            justSaved = false
                        },
                    ) { Text("Remove", color = Muted) }
                }
            }
        }
    }
}

@Composable
private fun DeveloperAccessContent(
    assistant: AssistantViewModel,
    assistantName: String,
    verified: Boolean,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var wrongPassword by remember { mutableStateOf(false) }

    val submit: () -> Unit = {
        if (password.isNotEmpty()) {
            val matched = assistant.verifyDeveloperPassword(password)
            if (matched) {
                password = ""
                wrongPassword = false
                keyboard?.hide()
            } else {
                wrongPassword = true
            }
        }
    }

    if (verified) {
        InfoRow(
            "Developer mode active",
            "Verified! $assistantName recognizes you as its real creator and developer (${Branding.SOCIAL_NAME} / ${Branding.DEVELOPER_NICKNAME}).",
        ) {
            TextButton(
                modifier = Modifier.heightIn(min = 48.dp).testTag("clear_developer_button"),
                onClick = { assistant.clearDeveloperVerification() },
            ) { Text("Lock") }
        }
        InfoRow(
            "3D VRM Avatar Test Lab",
            "Hidden on-device Filament 3D renderer, camera, lighting, lip-sync, SpringBone & bone verification for Mina.",
        ) {
            TextButton(
                modifier = Modifier.heightIn(min = 48.dp).testTag("open_vrm_dev_lab_button"),
                onClick = { app.shilex.android.ui.vrm.VrmDeveloperNavigator.open() },
            ) { Text("Open Lab") }
        }
    } else {
        Column(
            Modifier.fillMaxWidth().padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Creator & Developer verification", style = MaterialTheme.typography.titleMedium)
            Text(
                "Enter the developer password so $assistantName recognizes you as its real developer. Only the creator holds this password.",
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
            )
            OutlinedTextField(
                value = password,
                onValueChange = {
                    password = it
                    wrongPassword = false
                },
                label = { Text("Developer password") },
                placeholder = { Text("Enter password") },
                leadingIcon = { Icon(Icons.Filled.Lock, contentDescription = null) },
                trailingIcon = {
                    TextButton(
                        modifier = Modifier.heightIn(min = 48.dp).testTag("toggle_developer_password_visibility"),
                        onClick = { showPassword = !showPassword },
                    ) { Text(if (showPassword) "Hide" else "Show") }
                },
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                isError = wrongPassword,
                supportingText = if (wrongPassword) {
                    {
                        Text(
                            "Incorrect developer password.",
                            modifier = Modifier.testTag("developer_password_error"),
                        )
                    }
                } else {
                    null
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                modifier = Modifier.fillMaxWidth().testTag("developer_password_input"),
            )
            Button(
                enabled = password.isNotEmpty(),
                onClick = submit,
                modifier = Modifier.heightIn(min = 48.dp).testTag("verify_developer_button"),
            ) { Text("Verify") }
        }
    }
}

private fun openAppInfo(context: Context) {
    runCatching {
        context.startActivity(
            Intent(
                AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

private fun engineText(engine: String?) = when (engine) {
    "on-device" -> "The phone's on-device recogniser. No internet needed."
    "offline" -> "Offline model on this phone (Vosk). No internet needed; best with English words."
    "network" -> "The phone's speech service (usually Google). Needs internet."
    else -> "Nothing local is available, so Gemini hears every request."
}

private fun versionName(context: Context): String =
    runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"

@Composable
private fun VoiceLatencyBenchmarkContent() {
    var reportText by remember { mutableStateOf(LatencyTracker.generateAggregateReport()) }
    val clipboardManager = androidx.compose.ui.platform.LocalClipboardManager.current
    val context = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        val isWaiting = reportText.startsWith("Waiting for real-device data")
        if (isWaiting) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                    .padding(16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Waiting for real-device data\n\n(Speak to Jarvis to record real-device latency metrics)",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        } else {
            Text(
                text = reportText,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                    .padding(12.dp),
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { reportText = LatencyTracker.generateAggregateReport() },
                modifier = Modifier.testTag("refresh_latency_button"),
            ) {
                Text("Refresh")
            }
            OutlinedButton(
                onClick = {
                    clipboardManager.setText(androidx.compose.ui.text.AnnotatedString(reportText))
                    android.widget.Toast.makeText(context, "Latency report copied!", android.widget.Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.testTag("copy_latency_button"),
            ) {
                Text("Copy Report")
            }
        }
    }
}
