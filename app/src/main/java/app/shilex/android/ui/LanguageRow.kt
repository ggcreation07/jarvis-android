package app.shilex.android.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.shilex.android.assistant.Languages

/** Settings row: the language JARVIS replies in (applies from the next conversation). */
@Composable
fun LanguageRow(current: String, onChange: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var value by remember { mutableStateOf(current) }
    InfoRow(
        "Reply language",
        "Auto matches your spoken language. Pick Deshi Marathi (Gavthi) for village-style Marathi with auto-switch to Hindi/English. Applies to the next conversation.",
    ) {
        Box {
            TextButton(onClick = { open = true }) { Text(Languages.label(value).substringBefore(" (")) }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.heightIn(max = 420.dp)) {
                Languages.choices.forEach { choice ->
                    DropdownMenuItem(
                        text = { Text(Languages.label(choice)) },
                        onClick = {
                            value = choice
                            onChange(choice)
                            open = false
                        },
                    )
                }
            }
        }
    }
}
