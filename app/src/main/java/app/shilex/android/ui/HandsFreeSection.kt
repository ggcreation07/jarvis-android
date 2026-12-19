package app.shilex.android.ui

import android.content.Intent
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import app.shilex.android.Branding
import app.shilex.android.assistant.AssistantViewModel

/** Settings → Voice control: practice and voice navigation info. */
@Composable
fun HandsFreeSection(assistant: AssistantViewModel, wakeOn: Boolean) {
    val context = LocalContext.current
    FolderSection(
        title = "Voice control",
        summary = "Practice & voice navigation",
        testTag = "folder_voice_control",
    ) {
        InfoRow("Practice", "Try show numbers, tap, back and cancel on real buttons before using another app.") {
            TextButton(onClick = { context.startActivity(Intent(context, PracticeActivity::class.java)) }) { Text("Practise") }
        }
        InfoRow(
            "Voice navigation",
            "Say commands like \"open YouTube\", \"show numbers\", \"tap\", \"scroll down\", \"go back\", or \"go home\" while using apps with Accessibility enabled.",
        )
    }
}
