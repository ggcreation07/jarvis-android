package app.shilex.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.shilex.android.assistant.AssistantViewModel
import app.shilex.android.data.AssistantCatalog
import app.shilex.android.data.AssistantCategory

/** Settings → Jarvis modifications folder: Male/Female category, assistant name, voice & behaviour. */
@Composable
fun JarvisModificationSection(assistant: AssistantViewModel) {
    val savedCategory by assistant.assistantCategory.collectAsStateWithLifecycle()
    val savedName by assistant.assistantName.collectAsStateWithLifecycle()
    val savedVoice by assistant.assistantVoice.collectAsStateWithLifecycle()
    FolderSection(
        title = "Jarvis modifications",
        summary = "${savedCategory.label} · $savedName · $savedVoice",
        initiallyExpanded = false,
        testTag = "folder_jarvis_modifications",
    ) {
        JarvisModificationContent(assistant)
    }
}

/** Inline content for Jarvis modifications (category, name, voice, active behaviour). */
@Composable
internal fun JarvisModificationContent(assistant: AssistantViewModel) {
    val savedCategory by assistant.assistantCategory.collectAsStateWithLifecycle()
    val savedName by assistant.assistantName.collectAsStateWithLifecycle()
    val savedVoice by assistant.assistantVoice.collectAsStateWithLifecycle()
    val keyboard = LocalSoftwareKeyboardController.current

    var draftName by remember(savedName) { mutableStateOf(savedName) }
    var justSaved by remember { mutableStateOf(false) }

    val voices = remember(savedCategory) { AssistantCatalog.voicesFor(savedCategory) }

    val selectCategory: (AssistantCategory) -> Unit = { target ->
        if (target != savedCategory) {
            val trimmed = draftName.trim()
            val isUsingDefaultName = trimmed.isEmpty() ||
                trimmed.equals(AssistantCategory.Male.defaultName, ignoreCase = true) ||
                trimmed.equals(AssistantCategory.Female.defaultName, ignoreCase = true)
            val nextName = if (isUsingDefaultName) target.defaultName else trimmed
            val nextVoice = target.defaultVoice
            draftName = nextName
            justSaved = true
            assistant.saveAssistantProfile(target, nextName, nextVoice)
        }
    }

    val saveName = {
        val cleaned = AssistantCatalog.normalizeName(draftName, savedCategory)
        draftName = cleaned
        assistant.saveAssistantProfile(savedCategory, cleaned, savedVoice)
        keyboard?.hide()
        justSaved = true
    }

    Column(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Category", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Choose Male or Female. Voice, speaking style, and assistant behaviour adjust automatically.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                )
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    AssistantCategory.entries.forEach { category ->
                        val selected = category == savedCategory
                        val shape = RoundedCornerShape(12.dp)
                        Column(
                            Modifier
                                .weight(1f)
                                .heightIn(min = 58.dp)
                                .clip(shape)
                                .background(
                                    color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                                    shape = shape,
                                )
                                .border(
                                    width = if (selected) 1.5.dp else 1.dp,
                                    color = if (selected) Accent else MaterialTheme.colorScheme.outlineVariant,
                                    shape = shape,
                                )
                                .testTag("category_${category.id}_button")
                                .clickable { selectCategory(category) }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                category.label,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                "${category.defaultName} · ${category.defaultVoice}",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f) else Muted,
                            )
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Assistant name (${savedCategory.label})", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Set any name for your ${savedCategory.label.lowercase()} assistant. Used across the app and conversations.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                )
                OutlinedTextField(
                    value = draftName,
                    onValueChange = {
                        if (it.length <= AssistantCatalog.MAX_NAME_LENGTH) {
                            draftName = it
                            justSaved = false
                        }
                    },
                    label = { Text("Assistant name") },
                    placeholder = { Text(savedCategory.defaultName) },
                    leadingIcon = { Icon(Icons.Filled.Person, contentDescription = null) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Words,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { saveName() }),
                    modifier = Modifier.fillMaxWidth().testTag("assistant_name_input"),
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        enabled = draftName.trim().isNotEmpty(),
                        onClick = saveName,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("save_assistant_name_button"),
                    ) { Text("Save name") }
                    if (!savedName.equals(savedCategory.defaultName, ignoreCase = true)) {
                        TextButton(
                            modifier = Modifier.heightIn(min = 48.dp).testTag("reset_assistant_name_button"),
                            onClick = {
                                draftName = savedCategory.defaultName
                                assistant.saveAssistantProfile(savedCategory, savedCategory.defaultName, savedVoice)
                                keyboard?.hide()
                                justSaved = true
                            },
                        ) { Text("Use ${savedCategory.defaultName}") }
                    }
                    Spacer(Modifier.weight(1f))
                    if (justSaved) {
                        Text("Saved", style = MaterialTheme.typography.labelMedium, color = Accent)
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Voice (${savedCategory.label})", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Pick a ${savedCategory.label.lowercase()} voice for replies. Changes take effect immediately.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                )
                voices.chunked(2).forEach { rowVoices ->
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        rowVoices.forEach { option ->
                            val selected = option.id.equals(savedVoice, ignoreCase = true)
                            val shape = RoundedCornerShape(12.dp)
                            Column(
                                Modifier
                                    .weight(1f)
                                    .heightIn(min = 52.dp)
                                    .clip(shape)
                                    .background(
                                        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                                        shape = shape,
                                    )
                                    .border(
                                        width = if (selected) 1.5.dp else 1.dp,
                                        color = if (selected) Accent else MaterialTheme.colorScheme.outlineVariant,
                                        shape = shape,
                                    )
                                    .testTag("voice_option_${option.id.lowercase()}")
                                    .clickable {
                                        val cleanName = AssistantCatalog.normalizeName(draftName, savedCategory)
                                        draftName = cleanName
                                        justSaved = true
                                        assistant.saveAssistantProfile(savedCategory, cleanName, option.id)
                                    }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Text(
                                    option.label,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    option.style,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f) else Muted,
                                )
                            }
                        }
                    }
                }
            }

            val avatarStyle by assistant.avatarStyle.collectAsStateWithLifecycle()
            val avatarCharacterId by assistant.avatarCharacterId.collectAsStateWithLifecycle()
            AvatarStylePicker(
                selectedStyle = avatarStyle,
                category = savedCategory,
                selectedCharacterId = avatarCharacterId,
                onSelect = assistant::setAvatarStyle,
                onSelectCharacter = assistant::setAvatarCharacter,
            )

            InfoRow(
                "Active behaviour",
                "${savedCategory.behaviourSummary}. $savedName replies in ${savedCategory.label.lowercase()} persona " +
                    "using ${AssistantCatalog.describeVoice(savedVoice)} voice.",
            )
        }
}
