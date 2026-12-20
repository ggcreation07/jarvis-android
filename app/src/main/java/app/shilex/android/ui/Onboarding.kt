package app.shilex.android.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.shilex.android.Branding
import app.shilex.android.assistant.AssistantViewModel
import app.shilex.android.assistant.Phase
import app.shilex.android.notify.NotificationWatch

private enum class Step { Welcome, Key, LocalCloud, Mic, Notify, Permissions, Control, Done }

/** Runtime permission groups requested natively via Android system popups during onboarding. */
internal object OnboardingPermissions {
    data class Group(
        val id: String,
        val title: String,
        val detail: String,
        val permissions: List<String>,
    )

    fun groups(sdkInt: Int = Build.VERSION.SDK_INT): List<Group> = buildList {
        add(
            Group(
                id = "contacts",
                title = "Contacts",
                detail = "Find saved names for calls, WhatsApp, and saved-contact auto-answer",
                permissions = listOf(Manifest.permission.READ_CONTACTS),
            ),
        )
        add(
            Group(
                id = "phone_calls",
                title = "Phone & Call logs",
                detail = "See caller names/numbers and answer or end calls",
                permissions = listOf(
                    Manifest.permission.READ_PHONE_STATE,
                    Manifest.permission.READ_CALL_LOG,
                    Manifest.permission.ANSWER_PHONE_CALLS,
                    Manifest.permission.CALL_PHONE,
                ),
            ),
        )
        add(
            Group(
                id = "calendar",
                title = "Calendar",
                detail = "Read today's events and schedule when you ask",
                permissions = listOf(Manifest.permission.READ_CALENDAR),
            ),
        )
        add(
            Group(
                id = "audio",
                title = "Music & audio",
                detail = "Access audio files on this device when requested",
                permissions = listOf(
                    if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
                        Manifest.permission.READ_MEDIA_AUDIO
                    } else {
                        Manifest.permission.READ_EXTERNAL_STORAGE
                    },
                ),
            ),
        )
        if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            add(
                Group(
                    id = "notifications",
                    title = "Notifications",
                    detail = "Show reminders, wake-word status, and active task controls",
                    permissions = listOf(Manifest.permission.POST_NOTIFICATIONS),
                ),
            )
        }
    }

    fun allPermissions(sdkInt: Int = Build.VERSION.SDK_INT): List<String> =
        groups(sdkInt).flatMap { it.permissions }.distinct()

    fun missingPermissions(
        grantedSet: Set<String>,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): List<String> = allPermissions(sdkInt).filterNot { it in grantedSet }

    fun grantedPermissions(context: Context, sdkInt: Int = Build.VERSION.SDK_INT): Set<String> =
        allPermissions(sdkInt).filter {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }.toSet()
}

/**
 * First run: welcome, Gemini key (optional), what runs where, microphone, notification listener,
 * native system runtime permissions (Contacts, Phone & Call logs, Calendar, Music & audio,
 * Notifications), and optional Accessibility control.
 */
@Composable
fun Onboarding(assistant: AssistantViewModel, hasKey: Boolean, onFinished: () -> Unit) {
    // Coming back for a new key only: skip the introduction.
    var index by rememberSaveable { mutableIntStateOf(if (assistant.onboarded) Step.Key.ordinal else 0) }
    val step = Step.entries[index]
    val next: () -> Unit = { if (index < Step.entries.lastIndex) index++ else onFinished() }

    BackHandler(enabled = assistant.addingKey || (!assistant.onboarded && index > 0)) {
        if (assistant.addingKey) {
            assistant.addingKey = false
        } else if (index > 0) {
            index--
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
        Progress(index, Modifier.padding(top = 20.dp, bottom = 8.dp))
        AnimatedContent(step, label = "step", modifier = Modifier.weight(1f)) { shown ->
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 24.dp)) {
                when (shown) {
                    Step.Welcome -> Page(Branding.ASSISTANT_NAME, "A voice assistant for your phone. Talk in your own language.") {
                        Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) {
                            Orb(Phase.Listening, Modifier.size(180.dp))
                        }
                        Primary("Get started", next, tag = "onboarding_get_started")
                    }
                    Step.Key -> Page("Your Gemini key", "${Branding.ASSISTANT_NAME} uses Google Gemini, with your own key, for anything the phone can't do by itself.") {
                        if (hasKey) {
                            Text("Your key is saved and checked.", color = Accent, style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(16.dp))
                            Primary("Continue", next, tag = "onboarding_key_continue")
                        } else {
                            KeyForm(onSave = { key -> assistant.saveKey(key).also { if (it == null) next() } })
                            TextButton(
                                onClick = {
                                    if (assistant.addingKey) {
                                        assistant.addingKey = false
                                    } else {
                                        next()
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("onboarding_key_skip"),
                            ) {
                                Text("Continue without a key (phone commands and hands-free only)")
                            }
                        }
                    }
                    Step.LocalCloud -> Page("What runs where", "Simple commands never leave the phone. The rest goes to Gemini.") {
                        Section(null) {
                            InfoRow("On this phone", "Volume, music, flashlight, opening apps, time, battery, timers and alarms. No internet, no Gemini.") {
                                Pill("Local", Accent)
                            }
                            InfoRow("With Gemini", "Questions, calls and messages, songs by name, your screen. Needs internet and uses your key.") {
                                Pill("Gemini", Warning)
                            }
                        }
                        Spacer(Modifier.height(24.dp))
                        Primary("Continue", next, tag = "onboarding_local_continue")
                    }
                    Step.Mic -> MicStep(next)
                    Step.Notify -> NotifyStep(next)
                    Step.Permissions -> PermissionsStep(next)
                    Step.Control -> ControlStep(next)
                    Step.Done -> Page("You're set", "Tap the mic or use the Home button. Settings has everything you chose here.") {
                        Spacer(Modifier.height(16.dp))
                        Primary("Start", onFinished, tag = "onboarding_finish_start")
                    }
                }
            }
        }
    }
}

@Composable
private fun MicStep(next: () -> Unit) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(micAllowed(context)) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = it || micAllowed(context)
    }
    LifecycleResumeEffect(Unit) {
        allowed = micAllowed(context)
        onPauseOrDispose { }
    }
    Page("Microphone", "Needed to hear you. Audio for the wake word and local commands stays on the phone; Gemini hears you only during a conversation with it.") {
        if (allowed) {
            Text("Microphone allowed.", color = Accent, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(16.dp))
            Primary("Continue", next, tag = "onboarding_mic_continue")
        } else {
            Primary("Allow microphone", { ask.launch(Manifest.permission.RECORD_AUDIO) }, tag = "onboarding_mic_allow")
            TextButton(
                onClick = next,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("onboarding_mic_skip"),
            ) { Text("Not now") }
        }
    }
}

@Composable
private fun NotifyStep(next: () -> Unit) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(NotificationWatch.allowed(context)) }
    LifecycleResumeEffect(Unit) {
        allowed = NotificationWatch.allowed(context)
        onPauseOrDispose { }
    }
    Page("Notifications (\"What did I miss?\")", "Allows ${Branding.ASSISTANT_NAME} to read incoming messages and notify you when you ask. Stored in memory on this phone only.") {
        if (allowed) {
            Text("Notification access allowed.", color = Accent, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(16.dp))
            Primary("Continue", next, tag = "onboarding_notify_continue")
        } else {
            Primary(
                "Turn on notifications",
                {
                    context.startActivity(
                        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                },
                tag = "onboarding_notify_turn_on",
            )
            TextButton(
                onClick = next,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("onboarding_notify_skip"),
            ) { Text("Not now") }
        }
    }
}

@Composable
private fun PermissionsStep(next: () -> Unit) {
    val context = LocalContext.current
    val groups = remember { OnboardingPermissions.groups() }
    var grantedSet by remember { mutableStateOf(OnboardingPermissions.grantedPermissions(context)) }
    var askedOnce by rememberSaveable { mutableStateOf(false) }

    val askAll = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        askedOnce = true
        grantedSet = OnboardingPermissions.grantedPermissions(context)
    }
    LifecycleResumeEffect(Unit) {
        grantedSet = OnboardingPermissions.grantedPermissions(context)
        onPauseOrDispose { }
    }

    val missing = OnboardingPermissions.missingPermissions(grantedSet)
    Page(
        "Phone & App Permissions",
        "Android will ask you directly with system popups for Contacts, Phone & Call logs, Calendar, Music & audio, and Notifications so you don't need to open App info.",
    ) {
        Section(null) {
            groups.forEach { group ->
                val groupGranted = group.permissions.all { it in grantedSet }
                InfoRow(group.title, group.detail) {
                    Pill(
                        text = if (groupGranted) "Allowed" else "Needed",
                        color = if (groupGranted) Accent else Warning,
                        dot = false,
                    )
                }
            }
        }
        Spacer(Modifier.height(20.dp))
        if (missing.isEmpty()) {
            Text("All permissions allowed.", color = Accent, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(12.dp))
            Primary("Continue", next, tag = "onboarding_permissions_continue")
        } else {
            Primary(
                if (askedOnce) "Allow remaining permissions" else "Allow permissions",
                { askAll.launch(missing.toTypedArray()) },
                tag = "onboarding_permissions_allow",
            )
            if (askedOnce) {
                TextButton(
                    onClick = {
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("onboarding_permissions_app_info"),
                ) { Text("Blocked by Android? Open App info") }
            }
            TextButton(
                onClick = next,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("onboarding_permissions_skip"),
            ) { Text("Skip for now") }
        }
    }
}

@Composable
private fun ControlStep(next: () -> Unit) {
    val context = LocalContext.current
    var controlRunning by remember { mutableStateOf(isAccessibilityControlRunning(context)) }
    LifecycleResumeEffect(Unit) {
        controlRunning = isAccessibilityControlRunning(context)
        onPauseOrDispose { }
    }
    Page(
        "Accessibility (optional)",
        "Lets ${Branding.ASSISTANT_NAME} read the screen and tap for you, e.g. press Play or fill in a message. You can turn it on later in Settings.",
    ) {
        ControlCard(showWhenOn = true)
        Spacer(Modifier.height(20.dp))
        if (controlRunning) {
            Text("Accessibility enabled.", color = Accent, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(12.dp))
            Primary("Continue", next, tag = "onboarding_accessibility_continue")
        } else {
            TextButton(
                onClick = next,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("onboarding_accessibility_skip"),
            ) { Text("Skip for now") }
        }
    }
}

private fun micAllowed(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

@Composable
private fun Page(title: String, detail: String, content: @Composable ColumnScope.() -> Unit) {
    Text(title, style = MaterialTheme.typography.displaySmall)
    Text(detail, style = MaterialTheme.typography.bodyLarge, color = Muted, modifier = Modifier.padding(top = 8.dp, bottom = 24.dp))
    Column(content = content)
}

@Composable
private fun Primary(label: String, onClick: () -> Unit, tag: String? = null) {
    Button(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .then(if (tag != null) Modifier.testTag(tag) else Modifier),
    ) { Text(label) }
}

@Composable
private fun Progress(index: Int, modifier: Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Step.entries.forEach {
            Box(
                Modifier
                    .weight(1f)
                    .height(4.dp)
                    .background(if (it.ordinal <= index) Accent else MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(2.dp)),
            )
        }
    }
}
