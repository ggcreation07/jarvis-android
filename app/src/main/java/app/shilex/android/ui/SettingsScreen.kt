package app.shilex.android.ui

import android.Manifest
import android.app.role.RoleManager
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
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
    val avatarCharacterId by assistant.avatarCharacterId.collectAsStateWithLifecycle()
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
    var overlayOn by remember { mutableStateOf(FloatingOrb.allowed(context)) }
    var notifyOn by remember { mutableStateOf(NotificationWatch.allowed(context)) }
    var writeSettingsGranted by remember { mutableStateOf(AndroidSettings.System.canWrite(context)) }
    var accessibilityRunning by remember { mutableStateOf(isAccessibilityControlRunning(context)) }

    val roleManager = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) context.getSystemService(RoleManager::class.java) else null
    }
    var isDefaultAssistant by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                roleManager?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true,
        )
    }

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
        engine = assistant.speechEngine
        overlayOn = FloatingOrb.allowed(context)
        notifyOn = NotificationWatch.allowed(context)
        writeSettingsGranted = AndroidSettings.System.canWrite(context)
        accessibilityRunning = isAccessibilityControlRunning(context)
        callAlertsGranted = hasCallAlerts()
        missingRuntimePerms = OnboardingPermissions.missingPermissions(
            OnboardingPermissions.grantedPermissions(context),
        )
        isDefaultAssistant = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            roleManager?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
        briefingOn = settings.briefingOn
        briefingAppsCount = settings.briefingApps.size
        lockScreenUse = settings.lockScreenUse
        notes = memory.notes().size
        calls = memory.busyCalls().size
        chats = memory.chatHighlights().size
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
    }
    val askDefaultAssistant = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val held = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            roleManager?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
        isDefaultAssistant = held
        if (!held) {
            runCatching { context.startActivity(Intent(AndroidSettings.ACTION_VOICE_INPUT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                .onFailure { openAction(AndroidSettings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS) }
        }
    }
    val launchDefaultAssistantPicker = {
        val requested = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            roleManager?.takeIf { it.isRoleAvailable(RoleManager.ROLE_ASSISTANT) }
                ?.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT)
                ?.let { intent -> runCatching { askDefaultAssistant.launch(intent) }.isSuccess }
                ?: false
        } else {
            false
        }
        if (!requested) {
            runCatching { context.startActivity(Intent(AndroidSettings.ACTION_VOICE_INPUT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                .onFailure { openAction(AndroidSettings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS) }
        }
    }
    val micHardware = remember { MicRecorder.inspectHardware(context) }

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
                    SettingsExpandableRow(
                        title = "Busy call assistant",
                        subtitle = SettingsSummaryFormatter.busyCallAssistant(busyCallMode, busyAutoAnswer),
                        testTag = "folder_busy_call",
                        accentColor = accentColor,
                        dividerColor = dividerColor,
                        showTopDivider = false,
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
                            batteryExempt = batteryExempt,
                            onSetDefaultAssistant = launchDefaultAssistantPicker,
                            onOpenWriteSettings = {
                                runCatching {
                                    context.startActivity(
                                        Intent(
                                            AndroidSettings.ACTION_MANAGE_WRITE_SETTINGS,
                                            Uri.parse("package:${context.packageName}"),
                                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                    )
                                }
                            },
                            onOpenBattery = { openAction(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) },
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
                            assistantCategory = assistantCategory,
                            avatarStyle = avatarStyle,
                            avatarCharacterId = avatarCharacterId,
                            onSelectAvatarStyle = assistant::setAvatarStyle,
                            onSelectAvatarCharacter = assistant::setAvatarCharacter,
                            overlayOn = overlayOn,
                            isDefaultAssistant = isDefaultAssistant,
                            onSetDefaultAssistant = launchDefaultAssistantPicker,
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
    batteryExempt: Boolean,
    onSetDefaultAssistant: () -> Unit,
    onOpenWriteSettings: () -> Unit,
    onOpenBattery: () -> Unit,
) {
    ControlCard(Modifier.padding(vertical = 4.dp), showWhenOn = true)
    InfoRow("Practice", "Try show numbers, tap, back and cancel on real buttons before using another app.") {
        TextButton(onClick = { context.startActivity(Intent(context, PracticeActivity::class.java)) }) {
            Text("Practise")
        }
    }
    InfoRow(
        "Voice navigation",
        "Say commands like \"open YouTube\", \"show numbers\", \"tap\", \"scroll down\", \"go back\", or \"go home\" while using apps with Accessibility enabled.",
    )
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    InfoRow(
        "Default assistant",
        if (isDefaultAssistant) {
            "Active — long-press Home or swipe from a corner to talk."
        } else {
            "Not set. Choose $assistantName as your Digital assistant app to activate from Home."
        },
    ) {
        TextButton(
            modifier = Modifier.testTag("default_assistant_button"),
            onClick = onSetDefaultAssistant,
        ) { Text(if (isDefaultAssistant) "Change" else "Set default") }
    }
    InfoRow(
        "Screen brightness control",
        if (writeSettingsGranted) {
            "Allowed. $assistantName can set screen brightness directly (e.g. \"brightness full karo\" or \"50%\")."
        } else {
            "Allow Modify system settings so $assistantName can change screen brightness directly anytime."
        },
    ) {
        TextButton(
            modifier = Modifier.testTag("brightness_permission_button"),
            onClick = onOpenWriteSettings,
        ) { Text(if (writeSettingsGranted) "Change" else "Allow") }
    }
    InfoRow(
        "Background running",
        if (batteryExempt) {
            "Allowed. The phone won't stop background listening."
        } else {
            "The phone may stop background tasks to save battery. Allow $assistantName under Battery → Unrestricted."
        },
    ) {
        TextButton(onClick = onOpenBattery) { Text("Open") }
    }
}

@Composable
private fun HomeAnimationContent(
    context: Context,
    assistantName: String,
    assistantCategory: app.shilex.android.data.AssistantCategory,
    avatarStyle: app.shilex.android.data.AvatarStyle,
    avatarCharacterId: String,
    onSelectAvatarStyle: (app.shilex.android.data.AvatarStyle) -> Unit,
    onSelectAvatarCharacter: (String) -> Unit,
    overlayOn: Boolean,
    isDefaultAssistant: Boolean,
    onSetDefaultAssistant: () -> Unit,
) {
    AvatarStylePicker(
        selectedStyle = avatarStyle,
        category = assistantCategory,
        selectedCharacterId = avatarCharacterId,
        onSelect = onSelectAvatarStyle,
        onSelectCharacter = onSelectAvatarCharacter,
        modifier = Modifier.padding(vertical = 6.dp),
    )
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    InfoRow(
        "Show animation on Home button",
        (if (overlayOn) "Allowed. " else "Off. ") +
            "Lets $assistantName show the floating animation above the Home button when triggered from Home. " +
            "Press Back anytime to hide the animation while $assistantName keeps working.",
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
    if (!isDefaultAssistant) {
        InfoRow(
            "Activate from Home",
            "Set $assistantName as your default Digital assistant app so long-pressing Home launches the floating animation.",
        ) {
            TextButton(onClick = onSetDefaultAssistant) { Text("Set default") }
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
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
            onClick = { openUrl(Branding.INSTAGRAM_URL) },
        ) { Text("@${Branding.INSTAGRAM_HANDLE}") }
        TextButton(
            modifier = Modifier.heightIn(min = 48.dp).testTag("about_instagram_secondary"),
            onClick = { openUrl(Branding.INSTAGRAM_SECOND_URL) },
        ) { Text("@${Branding.INSTAGRAM_SECOND_HANDLE}") }
        TextButton(
            modifier = Modifier.heightIn(min = 48.dp).testTag("about_facebook_link"),
            onClick = { openUrl(Branding.FACEBOOK_URL) },
        ) { Text("Facebook") }
    }
}

@Composable
private fun AppUpdatesSection(context: Context, assistantName: String) {
    val scope = rememberCoroutineScope()
    var savedSource by remember { mutableStateOf(app.shilex.android.update.AppUpdater.savedSource(context)) }
    var draftSource by remember { mutableStateOf(savedSource) }
    var editingSource by remember { mutableStateOf(false) }

    var checking by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf(false) }
    var progressPct by remember { mutableIntStateOf(0) }
    var availableRelease by remember { mutableStateOf<app.shilex.android.update.AppUpdater.RemoteRelease?>(null) }
    var downloadedApk by remember { mutableStateOf<java.io.File?>(null) }
    var needsInstallPerm by remember { mutableStateOf(false) }
    var statusText by remember {
        mutableStateOf(
            if (savedSource.isBlank()) {
                "Set your GitHub repo (owner/repo) or version.json URL to check for updates."
            } else {
                "Installed: v${app.shilex.android.update.AppUpdater.currentVersionName(context)} (build ${app.shilex.android.update.AppUpdater.currentVersionCode(context)}). Tap Check for newer APKs."
            },
        )
    }

    LifecycleResumeEffect(Unit) {
        val pendingFile = downloadedApk
        if (pendingFile != null && needsInstallPerm && app.shilex.android.update.AppUpdater.canInstallPackages(context)) {
            needsInstallPerm = false
            statusText = "Install permission granted! Tap Install APK to update $assistantName."
        }
        onPauseOrDispose { }
    }

    val runCheck: (String) -> Unit = { source ->
        if (!checking && !downloading) {
            checking = true
            availableRelease = null
            downloadedApk = null
            needsInstallPerm = false
            statusText = "Checking for updates..."
            scope.launch {
                when (val result = app.shilex.android.update.AppUpdater.checkForUpdate(context, source)) {
                    is app.shilex.android.update.AppUpdater.CheckResult.MissingSource -> {
                        editingSource = true
                        statusText = "Enter a GitHub owner/repo or https://.../version.json URL first."
                    }
                    is app.shilex.android.update.AppUpdater.CheckResult.UpToDate -> {
                        statusText = "Up to date (v${result.currentName}, build ${result.currentCode})."
                    }
                    is app.shilex.android.update.AppUpdater.CheckResult.Available -> {
                        availableRelease = result.release
                        val buildLabel = if (result.release.versionCode > 0) "build ${result.release.versionCode}" else "latest"
                        val notesSuffix = if (result.release.notes.isNotBlank()) " · ${result.release.notes}" else ""
                        statusText = "Update available: v${result.release.versionName} ($buildLabel)$notesSuffix"
                    }
                    is app.shilex.android.update.AppUpdater.CheckResult.Error -> {
                        statusText = "Update check failed: ${result.message}"
                    }
                }
                checking = false
            }
        }
    }

    val triggerInstall: (java.io.File) -> Unit = { file ->
        when (val res = app.shilex.android.update.AppUpdater.launchApkInstall(context, file)) {
            is app.shilex.android.update.AppUpdater.InstallResult.Launched -> {
                needsInstallPerm = false
                statusText = "Installer opened. Tap Update to install over the current app."
            }
            is app.shilex.android.update.AppUpdater.InstallResult.NeedsUnknownSourcesPermission -> {
                needsInstallPerm = true
                statusText = "Allow \"Install unknown apps\" for $assistantName, then return and tap Install APK."
                app.shilex.android.update.AppUpdater.openUnknownAppSourcesSettings(context)
            }
            is app.shilex.android.update.AppUpdater.InstallResult.Error -> {
                statusText = res.message
            }
        }
    }

    InfoRow("Check for updates", statusText) {
        when {
            downloadedApk != null -> {
                TextButton(
                    modifier = Modifier.heightIn(min = 48.dp).testTag("install_update_button"),
                    onClick = { downloadedApk?.let(triggerInstall) },
                ) { Text(if (needsInstallPerm) "Allow" else "Install") }
            }
            availableRelease != null && !downloading -> {
                TextButton(
                    modifier = Modifier.heightIn(min = 48.dp).testTag("download_update_button"),
                    onClick = {
                        val rel = availableRelease ?: return@TextButton
                        downloading = true
                        progressPct = 0
                        statusText = "Downloading v${rel.versionName}..."
                        scope.launch {
                            app.shilex.android.update.AppUpdater.downloadApk(context, rel) { pct ->
                                progressPct = pct
                            }.onSuccess { file ->
                                downloadedApk = file
                                downloading = false
                                triggerInstall(file)
                            }.onFailure { err ->
                                downloading = false
                                statusText = "Download failed: ${err.message}"
                            }
                        }
                    },
                ) { Text("Update") }
            }
            else -> {
                TextButton(
                    enabled = !checking && !downloading,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("check_updates_button"),
                    onClick = { runCheck(savedSource) },
                ) { Text(if (checking) "..." else "Check") }
            }
        }
    }

    if (downloading) {
        LinearProgressIndicator(
            progress = { progressPct / 100f },
            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
        )
    }

    if (!editingSource) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (savedSource.isBlank()) "Update source: not set" else "Source: $savedSource",
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                modifier = Modifier.heightIn(min = 48.dp).testTag("edit_update_source_button"),
                onClick = {
                    draftSource = savedSource
                    editingSource = true
                },
            ) { Text(if (savedSource.isBlank()) "Set" else "Edit") }
        }
    } else {
        Column(
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = draftSource,
                onValueChange = { draftSource = it },
                label = { Text("GitHub owner/repo or version.json URL") },
                placeholder = { Text("owner/jarvis or https://.../version.json") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("update_source_input"),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = draftSource.isNotBlank(),
                    onClick = {
                        val cleaned = draftSource.trim()
                        app.shilex.android.update.AppUpdater.saveSource(context, cleaned)
                        savedSource = cleaned
                        editingSource = false
                        runCheck(cleaned)
                    },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("save_update_source_button"),
                ) { Text("Save & Check") }
                TextButton(
                    onClick = { editingSource = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("Cancel") }
            }
        }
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
