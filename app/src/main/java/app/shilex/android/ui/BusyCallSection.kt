package app.shilex.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.shilex.android.assistant.AssistantViewModel

private val QUICK_BUSY_REASONS = listOf(
    "abhi busy hain",
    "meeting me hain",
    "driving kar rahe hain",
    "class me hain",
)

/** Settings → Busy call assistant folder: speakerphone call answering & message-taking when user is busy. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BusyCallSection(assistant: AssistantViewModel, assistantName: String) {
    val busyMode by assistant.busyCallMode.collectAsStateWithLifecycle()
    val autoAnswer by assistant.busyAutoAnswer.collectAsStateWithLifecycle()
    val savedReason by assistant.busyCallReason.collectAsStateWithLifecycle()
    val keyboard = LocalSoftwareKeyboardController.current

    var draftReason by remember(savedReason) { mutableStateOf(savedReason) }
    var justSaved by remember { mutableStateOf(false) }

    val saveReason = {
        assistant.saveBusyCallReason(draftReason)
        draftReason = assistant.busyCallReason.value
        keyboard?.hide()
        justSaved = true
    }

    val summary = when {
        busyMode && autoAnswer -> "On · Auto-answer"
        busyMode -> "On · Voice command"
        else -> "Off"
    }

    FolderSection(
        title = "Busy call assistant",
        summary = summary,
        testTag = "folder_busy_call",
    ) {
        Column(
            Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SwitchRow(
                "Talk on calls when I'm busy",
                "$assistantName answers calls over speakerphone on your behalf, tells the caller you're busy, and takes a brief message.",
                busyMode,
            ) {
                assistant.setBusyCallMode(it)
            }
            SwitchRow(
                "Auto-answer calls while busy",
                "Automatically picks up incoming calls after ~2.5s and starts talking to the caller without waiting for a voice command.",
                autoAnswer,
                enabled = busyMode,
            ) {
                assistant.setBusyAutoAnswer(it)
            }

            Column(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Reason spoken to caller", style = MaterialTheme.typography.titleMedium)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    QUICK_BUSY_REASONS.forEach { preset ->
                        FilterChip(
                            selected = draftReason.equals(preset, ignoreCase = true),
                            onClick = {
                                draftReason = preset
                                assistant.saveBusyCallReason(preset)
                                justSaved = true
                            },
                            label = { Text(preset) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }
                OutlinedTextField(
                    value = draftReason,
                    onValueChange = {
                        if (it.length <= 100) {
                            draftReason = it
                            justSaved = false
                        }
                    },
                    label = { Text("Busy reason") },
                    placeholder = { Text("abhi busy hain") },
                    leadingIcon = { Icon(Icons.Filled.Call, contentDescription = null) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { saveReason() }),
                    modifier = Modifier.fillMaxWidth().testTag("busy_reason_input"),
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        enabled = draftReason.trim().isNotEmpty(),
                        onClick = saveReason,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("save_busy_reason_button"),
                    ) { Text("Save reason") }
                    Spacer(Modifier.weight(1f))
                    if (justSaved) {
                        Text("Saved", style = MaterialTheme.typography.labelMedium, color = Accent)
                    }
                }
            }

            InfoRow(
                "How it works",
                "Say \"call utha ke baat karo\", \"main busy hoon tum baat kar lo\", or \"answer and talk\". " +
                    "Speakerphone lets $assistantName hear and reply to callers; enable Phone & Microphone permissions for best results.",
            )
        }
    }
}
