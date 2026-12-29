package app.shilex.android.ui

import android.content.Context
import android.os.Build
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
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.shilex.android.Branding
import app.shilex.android.assistant.AssistantViewModel
import app.shilex.android.assistant.Phase
import app.shilex.android.permissions.PermissionManager

/**
 * Onboarding only includes special permissions that have NO Android Allow/Deny pop-up
 * (Notification Listener, Accessibility Service, Overlay, Default Assistant, Battery Unrestricted).
 * Normal runtime permissions are requested straight from MainActivity on launch.
 */
private enum class Step { Welcome, Key, LocalCloud, Notify, Control, Overlay, DefaultAssistant, Battery, Done }

/** Thin compatibility wrapper delegating to [PermissionManager]. */
internal object OnboardingPermissions {
    fun allPermissions(
        sdkInt: Int = Build.VERSION.SDK_INT,
        includeSms: Boolean = PermissionManager.smsAllowedInBuild(),
        includeMedia: Boolean = PermissionManager.mediaAllowedInBuild(),
    ): List<String> = PermissionManager.runtimePermissions(sdkInt, includeSms, includeMedia)

    fun missingPermissions(
        grantedSet: Set<String>,
        sdkInt: Int = Build.VERSION.SDK_INT,
        includeSms: Boolean = PermissionManager.smsAllowedInBuild(),
        includeMedia: Boolean = PermissionManager.mediaAllowedInBuild(),
    ): List<String> = PermissionManager.missingRuntimePermissions(grantedSet, sdkInt, includeSms, includeMedia)

    fun grantedPermissions(context: Context): Set<String> =
        PermissionManager.grantedRuntimePermissions(context)
}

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
                    Step.Notify -> NotifyStep(next)
                    Step.Control -> ControlStep(next)
                    Step.Overlay -> OverlayStep(next)
                    Step.DefaultAssistant -> DefaultAssistantStep(next)
                    Step.Battery -> BatteryStep(next)
                    Step.Done -> Page("You're set", "Tap the mic, long-press Home, or press your earbuds button to talk.") {
                        Spacer(Modifier.height(16.dp))
                        Primary("Start", onFinished, tag = "onboarding_finish_start")
                    }
                }
            }
        }
    }
}

@Composable
private fun NotifyStep(next: () -> Unit) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(PermissionManager.isNotificationListenerEnabled(context)) }
    LifecycleResumeEffect(Unit) {
        allowed = PermissionManager.isNotificationListenerEnabled(context)
        onPauseOrDispose { }
    }
    Page(
        "Notification Listener",
        "Android doesn't show a pop-up for this. Turn on ${Branding.ASSISTANT_NAME} in Settings so it can read incoming messages and notifications when you ask.",
    ) {
        if (allowed) {
            Text("Notification access enabled.", color = Accent, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(16.dp))
            Primary("Continue", next, tag = "onboarding_notify_continue")
        } else {
            Primary(
                "Open Notification settings",
                { PermissionManager.openNotificationListenerSettings(context) },
                tag = "onboarding_notify_turn_on",
            )
            TextButton(
                onClick = next,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("onboarding_notify_skip"),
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
        "Accessibility Service (optional)",
        "Lets ${Branding.ASSISTANT_NAME} view the screen, slide, long-press, and tap apps for you. Opens Android Accessibility Settings.",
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

@Composable
private fun OverlayStep(next: () -> Unit) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(PermissionManager.isOverlayEnabled(context)) }
    LifecycleResumeEffect(Unit) {
        allowed = PermissionManager.isOverlayEnabled(context)
        onPauseOrDispose { }
    }
    Page(
        "Display over other apps (optional)",
        "Shows the floating ${Branding.ASSISTANT_NAME} orb and controls over other apps. Opens Android overlay settings.",
    ) {
        if (allowed) {
            Text("Overlay permission enabled.", color = Accent, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(16.dp))
            Primary("Continue", next, tag = "onboarding_overlay_continue")
        } else {
            Primary(
                "Open Overlay settings",
                { PermissionManager.openOverlaySettings(context) },
                tag = "onboarding_overlay_open",
            )
            TextButton(
                onClick = next,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("onboarding_overlay_skip"),
            ) { Text("Skip for now") }
        }
    }
}

@Composable
private fun DefaultAssistantStep(next: () -> Unit) {
    val context = LocalContext.current
    var isDefault by remember { mutableStateOf(PermissionManager.isDefaultAssistant(context)) }
    var roleLaunchAtMs by remember { mutableStateOf(0L) }
    val askDefault = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val nowDefault = PermissionManager.isDefaultAssistant(context)
        val elapsed = if (roleLaunchAtMs > 0L) android.os.SystemClock.elapsedRealtime() - roleLaunchAtMs else Long.MAX_VALUE
        roleLaunchAtMs = 0L
        isDefault = nowDefault
        if (PermissionManager.shouldFallbackAfterRoleResult(nowDefault, result.resultCode, elapsed)) {
            PermissionManager.openDefaultAssistantFallback(context, showGuidanceToast = true)
        }
    }
    LifecycleResumeEffect(Unit) {
        isDefault = PermissionManager.isDefaultAssistant(context)
        onPauseOrDispose { }
    }
    Page(
        "Default assistant (optional)",
        "Set ${Branding.ASSISTANT_NAME} as your digital assistant so long-pressing Home or pressing your earbuds button activates it directly.",
    ) {
        if (isDefault) {
            Text("Default assistant enabled.", color = Accent, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(16.dp))
            Primary("Continue", next, tag = "onboarding_default_assistant_continue")
        } else {
            Primary(
                "Set as default",
                {
                    val intent = PermissionManager.createDefaultAssistantIntent(context)
                    val requested = if (intent != null) {
                        roleLaunchAtMs = android.os.SystemClock.elapsedRealtime()
                        runCatching { askDefault.launch(intent) }.isSuccess
                    } else {
                        false
                    }
                    if (!requested) {
                        roleLaunchAtMs = 0L
                        PermissionManager.openDefaultAssistantFallback(context, showGuidanceToast = true)
                    }
                },
                tag = "onboarding_default_assistant_set",
            )
            TextButton(
                onClick = next,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("onboarding_default_assistant_skip"),
            ) { Text("Skip for now") }
        }
    }
}

@Composable
private fun BatteryStep(next: () -> Unit) {
    val context = LocalContext.current
    var unrestricted by remember { mutableStateOf(PermissionManager.isBatteryUnrestricted(context)) }
    LifecycleResumeEffect(Unit) {
        unrestricted = PermissionManager.isBatteryUnrestricted(context)
        onPauseOrDispose { }
    }
    Page(
        "Battery Unrestricted (optional)",
        "Prevents Android from stopping ${Branding.ASSISTANT_NAME} reminders, incoming call alerts, and voice sessions in the background.",
    ) {
        if (unrestricted) {
            Text("Unrestricted battery already enabled.", color = Accent, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(16.dp))
            Primary("Continue", next, tag = "onboarding_battery_continue")
        } else {
            Primary(
                "Open Battery settings",
                { PermissionManager.openBatteryOptimizationSettings(context) },
                tag = "onboarding_battery_open",
            )
            TextButton(
                onClick = next,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("onboarding_battery_skip"),
            ) { Text("Skip for now") }
        }
    }
}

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
