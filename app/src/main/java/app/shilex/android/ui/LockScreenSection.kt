package app.shilex.android.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.shilex.android.Branding
import app.shilex.android.data.Settings

/** Settings → Lock screen: whether safe requests and confirmed calls work while the phone is locked. */
@Composable
fun LockScreenSection(assistantName: String = Branding.ASSISTANT_NAME) {
    val context = LocalContext.current
    val settings = remember { Settings(context) }
    var lockScreenUse by remember { mutableStateOf(settings.lockScreenUse) }
    FolderSection(
        title = "Lock screen",
        summary = if (lockScreenUse) "Allowed while locked" else "Unlock required",
        testTag = "folder_lock_screen",
    ) {
        LockScreenContent(assistantName = assistantName) { lockScreenUse = it }
    }
}

/** Inline content for Lock screen mode toggle. */
@Composable
internal fun LockScreenContent(
    assistantName: String = Branding.ASSISTANT_NAME,
    onChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val settings = remember { Settings(context) }
    var lockScreenUse by remember { mutableStateOf(settings.lockScreenUse) }
    SwitchRow(
        "Use $assistantName while locked",
        "Allow time, weather, flashlight, volume, music, alarms, timers and voice-confirmed calls while the phone is locked. " +
            "Personal info and screen actions still wait until you unlock.",
        lockScreenUse,
    ) {
        lockScreenUse = it
        settings.lockScreenUse = it
        onChanged(it)
    }
}
