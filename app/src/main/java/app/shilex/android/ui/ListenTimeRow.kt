package app.shilex.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.shilex.android.data.Settings
import app.shilex.android.local.ListenWindow

/** Settings → Voice control: how long JARVIS keeps listening for the next command. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ListenTimeRow() {
    val context = LocalContext.current
    val settings = remember(context) { Settings(context) }
    var seconds by remember { mutableIntStateOf(settings.listenSeconds) }
    DisposableEffect(settings) {
        val listener = settings.watch { seconds = settings.listenSeconds }
        onDispose { settings.unwatch(listener) }
    }
    Column(Modifier.padding(vertical = 8.dp)) {
        Text("How long should JARVIS wait for my next command?", style = MaterialTheme.typography.bodyLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ListenWindow.CHOICES.forEach { choice ->
                FilterChip(
                    selected = seconds == choice,
                    onClick = {
                        seconds = choice
                        settings.listenSeconds = choice
                    },
                    label = { Text(if (choice == 0) "Never" else "$choice seconds") },
                )
            }
        }
        Text(
            if (seconds == 0) {
                "After ‘Hey Jarvis,’ the microphone stays active until you tell Jarvis to stop."
            } else {
                "After ‘Hey Jarvis,’ give commands one after another. If you say nothing for $seconds seconds, a short tone " +
                    "plays and JARVIS waits for ‘Hey Jarvis’ again. The time pauses while you speak and while it answers."
            },
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
