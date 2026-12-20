package app.shilex.android.ui

import android.Manifest
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.shilex.android.Branding
import app.shilex.android.R
import app.shilex.android.assistant.AssistantViewModel
import app.shilex.android.assistant.Languages
import app.shilex.android.memory.MemoryStore
import app.shilex.android.notify.NotificationWatch
import app.shilex.android.orb.FloatingOrb

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(assistant: AssistantViewModel) {
    val context = LocalContext.current
    val wakeOn by assistant.wakeWord.collectAsStateWithLifecycle()
    val assistantName by assistant.assistantName.collectAsStateWithLifecycle()
    var localOn by remember { mutableStateOf(assistant.localCommands) }
    var networkOn by remember { mutableStateOf(assistant.networkSpeech) }
    var engine by remember { mutableStateOf(assistant.speechEngine) }
    var batteryExempt by remember { mutableStateOf(assistant.batteryExempt) }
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
    var writeSettingsGranted by remember { mutableStateOf(Settings.System.canWrite(context)) }
    val askCallAlerts = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        callAlertsGranted = hasCallAlerts()
        missingRuntimePerms = OnboardingPermissions.missingPermissions(
            OnboardingPermissions.grantedPermissions(context),
        )
    }
    val askMissingRuntime = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        callAlertsGranted = hasCallAlerts()
        missingRuntimePerms = OnboardingPermissions.missingPermissions(
            OnboardingPermissions.grantedPermissions(context),
        )
    }
    LifecycleResumeEffect(Unit) {
        batteryExempt = assistant.batteryExempt
        engine = assistant.speechEngine
        callAlertsGranted = hasCallAlerts()
        missingRuntimePerms = OnboardingPermissions.missingPermissions(
            OnboardingPermissions.grantedPermissions(context),
        )
        writeSettingsGranted = Settings.System.canWrite(context)
        isDefaultAssistant = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            roleManager?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
        onPauseOrDispose { }
    }
    val open = { action: String -> context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    val askDefaultAssistant = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val held = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            roleManager?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
        isDefaultAssistant = held
        if (!held) {
            runCatching { open(Settings.ACTION_VOICE_INPUT_SETTINGS) }
                .onFailure { runCatching { open(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS) } }
        }
    }

    val folderController = remember { FolderBackController() }

    CompositionLocalProvider(LocalFolderBackController provides folderController) {
        BackHandler(enabled = folderController.hasOpen) {
            folderController.collapseLatest()
        }

        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Settings", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))

            JarvisModificationSection(assistant)

            UserNameSection(assistant, assistantName)

        BusyCallSection(assistant, assistantName)

        val state by assistant.state.collectAsStateWithLifecycle()
        FolderSection(
            title = "Gemini",
            summary = (if (state.hasKey) "Key saved" else "No key") +
                " · " + (if (isDefaultAssistant) "Default assistant" else "Not default"),
            testTag = "folder_gemini",
        ) {
            if (state.hasKey) {
                InfoRow("API key", "Your own key, encrypted with Android Keystore on this phone. Used only for requests the phone can't handle. Gemini usage counts against your key's limits.") {
                    TextButton(onClick = {
                        assistant.forgetKey()
                        assistant.addingKey = true
                    }) { Text("Replace") }
                }
            } else {
                InfoRow("API key", "Not added. Hands-free, voice navigation and phone commands work without it; questions and messages need your own Gemini key.") {
                    TextButton(onClick = { assistant.addingKey = true }) { Text("Add") }
                }
            }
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
                    onClick = {
                        val requested = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            roleManager?.takeIf { it.isRoleAvailable(RoleManager.ROLE_ASSISTANT) }
                                ?.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT)
                                ?.let { intent -> runCatching { askDefaultAssistant.launch(intent) }.isSuccess }
                                ?: false
                        } else {
                            false
                        }
                        if (!requested) {
                            runCatching { open(Settings.ACTION_VOICE_INPUT_SETTINGS) }
                                .onFailure { open(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS) }
                        }
                    },
                ) { Text(if (isDefaultAssistant) "Change" else "Set default") }
            }
        }

        var selectedLang by remember { mutableStateOf(assistant.replyLanguage) }
        var talkOn by remember { mutableStateOf(assistant.talkOver) }
        var waveOn by remember { mutableStateOf(assistant.waveToStop) }
        var noiseCancelOn by remember { mutableStateOf(assistant.noiseCancellation) }
        val micHardware = remember { app.shilex.android.audio.MicRecorder.inspectHardware(context) }
        FolderSection(
            title = "Conversation",
            summary = Languages.label(selectedLang).substringBefore(" (") +
                (if (noiseCancelOn) " · Dual-mic NR" else "") +
                (if (talkOn) " · Talk-over on" else ""),
            testTag = "folder_conversation",
        ) {
            LanguageRow(selectedLang) {
                selectedLang = it
                assistant.replyLanguage = it
            }
            SwitchRow(
                if (micHardware.hasDualMic) "Dual-mic noise cancellation" else "Noise cancellation",
                micHardware.describe(),
                noiseCancelOn,
            ) {
                noiseCancelOn = it
                assistant.noiseCancellation = it
            }
            SwitchRow(
                "Talk over $assistantName",
                "Speak while it answers to cut it off, also on the loudspeaker. An echo canceller on this phone removes its own voice first. Turn off if it cuts itself off.",
                talkOn,
            ) {
                talkOn = it
                assistant.talkOver = it
            }
            SwitchRow(
                "Wave to interrupt",
                "Wave a hand over the top of the phone while $assistantName speaks to cut it off. With headphones you can also just talk over it.",
                waveOn,
            ) {
                waveOn = it
                assistant.waveToStop = it
            }
        }

        LockScreenSection(assistantName)

        var overlayOn by remember { mutableStateOf(FloatingOrb.allowed(context)) }
        LifecycleResumeEffect(Unit) {
            overlayOn = FloatingOrb.allowed(context)
            onPauseOrDispose { }
        }
        FolderSection(
            title = "Home button animation",
            summary = if (overlayOn) "Allowed" else "Permission off",
            testTag = "folder_home_animation",
        ) {
            InfoRow(
                "Show animation on Home button",
                (if (overlayOn) "Allowed. " else "Off. ") +
                    "Lets $assistantName show the 4:4 animation above the Home button when triggered from Home. " +
                    "Press Back anytime to hide the animation while $assistantName keeps working.",
            ) {
                TextButton(onClick = {
                    context.startActivity(
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }) { Text(if (overlayOn) "Change" else "Allow") }
            }
        }

        var notifyOn by remember { mutableStateOf(NotificationWatch.allowed(context)) }
        LifecycleResumeEffect(Unit) {
            notifyOn = NotificationWatch.allowed(context)
            onPauseOrDispose { }
        }
        FolderSection(
            title = "Notifications",
            summary = if (notifyOn) "Allowed" else "Off",
            testTag = "folder_notifications",
        ) {
            InfoRow(
                "What did I miss?",
                (if (notifyOn) "On. " else "Off. ") +
                    "Ask \"what did I miss?\" and hear messages from people first. Notifications stay in memory on this " +
                    "phone; Gemini gets a short summary only when you ask, with codes hidden.",
            ) {
                TextButton(onClick = { open(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS) }) { Text(if (notifyOn) "Change" else "Turn on") }
            }
        }

        HandsFreeSection(assistant, wakeOn)

        FolderSection(
            title = "Local commands",
            summary = if (localOn) "On · ${engine ?: "local"}" else "Off",
            testTag = "folder_local_commands",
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

        BriefingSection(assistantName)

        var learnOn by remember { mutableStateOf(assistant.learning) }
        var learned by remember { mutableStateOf(assistant.learnedSummary()) }
        FolderSection(
            title = "Personalization",
            summary = if (learnOn) "Learning active" else "Learning paused",
            testTag = "folder_personalization",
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

        FolderSection(
            title = "Permissions",
            summary = (if (callAlertsGranted) "Calls allowed" else "Calls needed") +
                " · " + (if (batteryExempt) "Battery unrestricted" else "Battery limited"),
            testTag = "folder_permissions",
        ) {
            ControlCard(Modifier.padding(vertical = 8.dp), showWhenOn = true)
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
                    onClick = {
                        if (callAlertsGranted) {
                            context.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        } else {
                            askCallAlerts.launch(callAlertPermissions)
                        }
                    },
                ) { Text(if (callAlertsGranted) "Open" else "Allow") }
            }
            InfoRow(
                "Calendar, Audio & Notifications",
                if (missingRuntimePerms.isEmpty()) {
                    "Allowed. Calendar, Music & audio, Contacts, Phone/Call logs, and Notifications are granted."
                } else {
                    "Grant remaining system permissions (${missingRuntimePerms.size}) via system popup without opening App info."
                },
            ) {
                TextButton(
                    modifier = Modifier.testTag("runtime_permissions_button"),
                    onClick = {
                        if (missingRuntimePerms.isEmpty()) {
                            context.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        } else {
                            askMissingRuntime.launch(missingRuntimePerms.toTypedArray())
                        }
                    },
                ) { Text(if (missingRuntimePerms.isEmpty()) "Open" else "Allow") }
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
                    onClick = {
                        context.startActivity(
                            Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}"))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    },
                ) { Text(if (writeSettingsGranted) "Change" else "Allow") }
            }
            InfoRow("Background running", if (batteryExempt) "Allowed. The phone won't stop the wake word." else "The phone may stop the wake word to save battery. Allow $assistantName under Battery → Unrestricted.") {
                TextButton(onClick = { open(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) }) { Text("Open") }
            }
        }

        val memory = remember { MemoryStore(context) }
        var notes by remember { mutableStateOf(memory.notes().size) }
        LifecycleResumeEffect(Unit) {
            notes = memory.notes().size
            onPauseOrDispose { }
        }
        FolderSection(
            title = "Privacy",
            summary = "$notes saved note(s) on this phone",
            testTag = "folder_privacy",
        ) {
            InfoRow(
                "What leaves the phone",
                "The wake word, local commands and voice navigation stay on this phone. Gemini gets only requests the phone can't handle: " +
                    "then your voice (or typed words), and the screen only when you ask about it, go to Google's Gemini API with your own key. " +
                    "Nothing is recorded. The diagnostic log keeps timings and states, never your words.",
            )
            InfoRow("Standby", "Between requests only the wake word runs; Gemini is disconnected.")
            InfoRow(
                "What $assistantName remembers",
                "$notes note(s) you asked it to remember, kept on this phone only. Gemini sees one only when you ask about it.",
            ) {
                if (notes > 0) TextButton(onClick = { memory.clearNotes().also { notes = 0 } }) { Text("Forget all") }
            }
        }

        PassSection(assistant, assistantName)

        val openUrl = { url: String ->
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
        FolderSection(
            title = "About",
            summary = "$assistantName · ${Branding.SOCIAL_NAME} · v${versionName(context)}",
            testTag = "folder_about",
        ) {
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
                    Text(
                        "$assistantName v${versionName(context)}",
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
            InfoRow("About $assistantName", Branding.ABOUT_JARVIS)
            InfoRow(
                "${Branding.SOCIAL_NAME} · ${Branding.DEVELOPER_NAME}",
                Branding.DEVELOPER_VIDEO_BIO,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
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
        SupportSection(assistantName)
        Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun UserNameSection(assistant: AssistantViewModel, assistantName: String) {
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

    FolderSection(
        title = "Your profile",
        summary = savedName.ifEmpty { "Set your name" },
        testTag = "folder_profile",
    ) {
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
                Modifier.fillMaxWidth().padding(vertical = 10.dp),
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
}

private fun engineText(engine: String?) = when (engine) {
    "on-device" -> "The phone's on-device recogniser. No internet needed."
    "offline" -> "Offline model on this phone (Vosk). No internet needed; best with English words."
    "network" -> "The phone's speech service (usually Google). Needs internet."
    else -> "Nothing local is available, so Gemini hears every request."
}

private fun versionName(context: android.content.Context): String =
    runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
