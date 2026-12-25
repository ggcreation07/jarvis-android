package app.shilex.android.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.shilex.android.Branding
import app.shilex.android.assistant.VoiceSession
import app.shilex.android.control.ControlService
import app.shilex.android.local.LocalTurn

private enum class ControlState { Running, Stuck, Off }

/**
 * Asks the user to switch on phone control (Accessibility), with the prominent disclosure
 * Google requires, detection of Android's stuck "Not working" state, and Vivo/Funtouch OS
 * recovery steps.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ControlCard(modifier: Modifier = Modifier, showWhenOn: Boolean = false) {
    val context = LocalContext.current
    var status by remember { mutableStateOf(controlState(context)) }
    var inPhoneCall by remember { mutableStateOf(isPhoneCallActive(context)) }
    LifecycleResumeEffect(Unit) {
        status = controlState(context)
        inPhoneCall = isPhoneCallActive(context)
        onPauseOrDispose { }
    }
    if (status == ControlState.Running) {
        if (showWhenOn) {
            InfoRow("Accessibility", "On & connected. Send, call, delete and pay still wait for your Allow.") {
                TextButton(
                    modifier = Modifier.testTag("accessibility_open_button"),
                    onClick = { openSafely(context, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                ) { Text("Open") }
            }
        }
        return
    }

    if (status == ControlState.Stuck) {
        Column(
            modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                .padding(12.dp),
        ) {
            Text("Accessibility is stuck (Not working)", color = Warning, fontSize = 15.sp)
            Text(
                "The switch is ON, but Android/Vivo stopped ${Branding.ASSISTANT_NAME}'s accessibility service. " +
                    "To reset it: tap App info → Force stop → Battery → Unrestricted → then open Accessibility and turn it back ON.",
                color = Muted,
                fontSize = 13.sp,
                modifier = Modifier.padding(vertical = 6.dp),
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Button(
                    modifier = Modifier.testTag("accessibility_fix_app_info_button"),
                    onClick = {
                        openSafely(
                            context,
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                        )
                    },
                ) { Text("App info") }
                OutlinedButton(
                    modifier = Modifier.testTag("accessibility_fix_battery_button"),
                    onClick = { openBatterySettings(context) },
                ) { Text("Battery") }
                TextButton(
                    modifier = Modifier.testTag("accessibility_fix_open_button"),
                    onClick = { openSafely(context, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                ) { Text("Accessibility") }
            }
        }
        return
    }

    Column(
        modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
            .padding(12.dp),
    ) {
        Text("Accessibility is off", color = Accent, fontSize = 15.sp)
        Text(
            if (app.shilex.android.BuildConfig.AI_SCREEN_CONTROL) {
                "Turn it on so ${Branding.ASSISTANT_NAME} can read your screen and tap, type and scroll " +
                    "when you ask, e.g. play a song or reply in WhatsApp. Send, call, delete and pay " +
                    "always wait for you to tap Allow. Banking, UPI, password and Settings apps are never read."
            } else {
                // Play build: the prominent disclosure for the Accessibility service, exactly what it does.
                "${Branding.ASSISTANT_NAME} uses Android's Accessibility service so you can use your phone by voice: " +
                    "go back, go home, scroll, and tap a control by saying its number. To place the numbers it reads " +
                    "which buttons are on screen, on this phone only; that is never stored or sent anywhere, and Gemini " +
                    "never sees or operates your screen. It also presses Play after you ask for a song or video. Send, " +
                    "call, delete and book always wait for a person to tap Allow; payments, passwords and banking apps " +
                    "are never touched. Tap Turn on to agree and open Accessibility settings."
            },
            color = Muted,
            fontSize = 13.sp,
            modifier = Modifier.padding(vertical = 6.dp),
        )
        if (inPhoneCall) {
            val msg = if (isCellularCallActive(context)) {
                "A phone call is active right now. End the call first — Android blocks turning on Accessibility during calls."
            } else {
                "Another app is holding call/VoIP audio right now. Close it or tap Turn on (it pauses ${Branding.ASSISTANT_NAME}'s mic & overlay automatically)."
            }
            Text(
                msg,
                color = Warning,
                fontSize = 12.sp,
                modifier = Modifier.padding(bottom = 6.dp),
            )
        }
        Row {
            Button(
                modifier = Modifier.testTag("accessibility_turn_on_button"),
                onClick = { openSafely(context, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
            ) { Text("Turn on") }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                // Sideloaded apps: Android greys the switch out until "Allow restricted settings".
                TextButton(
                    modifier = Modifier.testTag("accessibility_restricted_button"),
                    onClick = {
                        openSafely(
                            context,
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                        )
                    },
                ) { Text("Switch greyed out?", color = Muted) }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Text(
                "If the switch is grey: App info → ⋮ (top right) → Allow restricted settings, then try again.\n" +
                    "If Android says \"Can't complete action during call\": stop ${Branding.ASSISTANT_NAME}'s mic or end any call first (Turn on pauses the mic automatically).\n\n" +
                    "VIVO / FUNTOUCH OS KEEP-ON STEPS:\n" +
                    "1. Open Recent Apps, tap ${Branding.ASSISTANT_NAME}'s icon/menu and select Lock.\n" +
                    "2. iManager → App Manager → Autostart → Turn ON for ${Branding.ASSISTANT_NAME}.\n" +
                    "3. Settings → Apps → ${Branding.ASSISTANT_NAME} → Battery → Unrestricted.",
                color = Muted,
                fontSize = 12.sp,
            )
        }
    }
}

/** Releases JARVIS's mic & overlays cleanly before opening Settings so Android never blocks the toggle. */
private fun openSafely(context: Context, intent: Intent) {
    val appCtx = context.applicationContext
    app.shilex.android.permissions.PermissionManager.releaseForSystemSettings(appCtx)
    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
        { runCatching { appCtx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } },
        300L,
    )
}

private fun openBatterySettings(context: Context) {
    val batteryIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    runCatching { context.startActivity(batteryIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        .onFailure { openSafely(context, fallback) }
}

private fun isCellularCallActive(context: Context): Boolean = runCatching {
    val mode = context.getSystemService(AudioManager::class.java)?.mode
    mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_RINGTONE
}.getOrDefault(false)

private fun isPhoneCallActive(context: Context): Boolean = runCatching {
    val mode = context.getSystemService(AudioManager::class.java)?.mode
    mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION || mode == AudioManager.MODE_RINGTONE
}.getOrDefault(false)

internal fun isAccessibilityControlRunning(context: Context): Boolean =
    controlState(context) == ControlState.Running

private fun controlState(context: Context): ControlState {
    if (ControlService.instance != null) return ControlState.Running
    val wanted = ComponentName(context, ControlService::class.java).flattenToString()
    val bound = runCatching {
        context.getSystemService(AccessibilityManager::class.java)
            ?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            ?.any {
                it.resolveInfo?.serviceInfo?.let { info ->
                    info.packageName == context.packageName && info.name == ControlService::class.java.name
                } == true
            } == true
    }.getOrDefault(false)
    if (bound) return ControlState.Running
    val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
    return if (enabled.split(':').any { it.equals(wanted, ignoreCase = true) }) {
        ControlState.Stuck
    } else {
        ControlState.Off
    }
}
