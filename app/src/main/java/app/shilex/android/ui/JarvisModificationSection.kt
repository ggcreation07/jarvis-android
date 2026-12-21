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
import androidx.compose.material.icons.filled.Check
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

/** Settings → Jarvis modifications folder: Category, assistant name, voice, animation & bottom Save. */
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

/** Inline content: 1) Category, 2) Assistant name, 3) Voice, 4) Floating & chat animation, 5) Save button. */
@Composable
internal fun JarvisModificationContent(assistant: AssistantViewModel) {
    val savedCategory by assistant.assistantCategory.collectAsStateWithLifecycle()
    val savedName by assistant.assistantName.collectAsStateWithLifecycle()
    val savedVoice by assistant.assistantVoice.collectAsStateWithLifecycle()
    val savedAvatarStyle by assistant.avatarStyle.collectAsStateWithLifecycle()
    val savedCharacterId by assistant.avatarCharacterId.collectAsStateWithLifecycle()
    val keyboard = LocalSoftwareKeyboardController.current

    var draftCategory by remember(savedCategory) { mutableStateOf(savedCategory) }
    var draftName by remember(savedName) { mutableStateOf(savedName) }
    var draftVoice by remember(savedVoice) { mutableStateOf(savedVoice) }
    var draftAvatarStyle by remember(savedAvatarStyle) { mutableStateOf(savedAvatarStyle) }
    var draftFemaleCharId by remember(savedCategory, savedCharacterId) {
        mutableStateOf(
            if (savedCategory == AssistantCategory.Female) savedCharacterId
            else assistant.avatarCharacterIdFor(AssistantCategory.Female),
        )
    }
    var draftMaleCharId by remember(savedCategory, savedCharacterId) {
        mutableStateOf(
            if (savedCategory == AssistantCategory.Male) savedCharacterId
            else assistant.avatarCharacterIdFor(AssistantCategory.Male),
        )
    }
    var justSaved by remember { mutableStateOf(false) }

    val draftCharacterId = if (draftCategory == AssistantCategory.Female) draftFemaleCharId else draftMaleCharId
    val voices = remember(draftCategory) { AssistantCatalog.voicesFor(draftCategory) }

    val hasPendingChanges = draftCategory != savedCategory ||
        AssistantCatalog.normalizeName(draftName, draftCategory) != savedName ||
        !draftVoice.equals(savedVoice, ignoreCase = true) ||
        draftAvatarStyle != savedAvatarStyle ||
        draftCharacterId != savedCharacterId

    val selectCategory: (AssistantCategory) -> Unit = { target ->
        if (target != draftCategory) {
            val trimmed = draftName.trim()
            val isUsingDefaultName = trimmed.isEmpty() ||
                trimmed.equals(AssistantCategory.Male.defaultName, ignoreCase = true) ||
                trimmed.equals(AssistantCategory.Female.defaultName, ignoreCase = true)
            draftCategory = target
            draftName = if (isUsingDefaultName) target.defaultName else trimmed
            draftVoice = target.defaultVoice
            justSaved = false
        }
    }

    val saveAll = {
        val cleaned = AssistantCatalog.normalizeName(draftName, draftCategory)
        val validVoice = AssistantCatalog.validVoiceFor(draftCategory, draftVoice)
        val selectedChar = if (draftCategory == AssistantCategory.Female) draftFemaleCharId else draftMaleCharId
        draftName = cleaned
        draftVoice = validVoice
        assistant.saveJarvisModifications(
            category = draftCategory,
            name = cleaned,
            voice = validVoice,
            avatarStyle = draftAvatarStyle,
            characterId = selectedChar,
        )
        keyboard?.hide()
        justSaved = true
    }

    Column(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // 1. Category
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Category", style = MaterialTheme.typography.titleMedium)
            Text(
                "Choose Male or Female. Voice, character options, and persona match automatically.",
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
            )
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AssistantCategory.entries.forEach { category ->
                    val selected = category == draftCategory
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

        // 2. Assistant Name
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Assistant name (${draftCategory.label})", style = MaterialTheme.typography.titleMedium)
                if (!draftName.trim().equals(draftCategory.defaultName, ignoreCase = true)) {
                    TextButton(
                        modifier = Modifier.heightIn(min = 48.dp).testTag("reset_assistant_name_button"),
                        onClick = {
                            draftName = draftCategory.defaultName
                            justSaved = false
                        },
                    ) { Text("Use ${draftCategory.defaultName}") }
                }
            }
            Text(
                "Set any name for your ${draftCategory.label.lowercase()} assistant across chat and replies.",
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
                placeholder = { Text(draftCategory.defaultName) },
                leadingIcon = { Icon(Icons.Filled.Person, contentDescription = null) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Words,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { keyboard?.hide() }),
                modifier = Modifier.fillMaxWidth().testTag("assistant_name_input"),
            )
        }

        // 3. Voice Setting
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Voice (${draftCategory.label})", style = MaterialTheme.typography.titleMedium)
            Text(
                "Pick a ${draftCategory.label.lowercase()} voice for replies.",
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
            )
            voices.chunked(2).forEach { rowVoices ->
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    rowVoices.forEach { option ->
                        val selected = option.id.equals(draftVoice, ignoreCase = true)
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
                                    draftVoice = option.id
                                    justSaved = false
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

        // 4. Floating & Chat Animation
        AvatarStylePicker(
            selectedStyle = draftAvatarStyle,
            category = draftCategory,
            selectedCharacterId = draftCharacterId,
            onSelect = { style ->
                draftAvatarStyle = style
                justSaved = false
            },
            onSelectCharacter = { charId ->
                if (draftCategory == AssistantCategory.Female) draftFemaleCharId = charId
                else draftMaleCharId = charId
                justSaved = false
            },
        )

        // 5. Unified Save Button below all Jarvis modification settings
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = draftName.trim().isNotEmpty(),
                onClick = saveAll,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 50.dp)
                    .testTag("save_jarvis_modifications_button"),
            ) {
                Icon(Icons.Filled.Check, contentDescription = null)
                Spacer(Modifier.padding(horizontal = 4.dp))
                Text(
                    if (hasPendingChanges) "Save" else if (justSaved) "Saved" else "Save",
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            if (justSaved && !hasPendingChanges) {
                Text(
                    "Saved · ${draftCategory.label} · $savedName · ${AssistantCatalog.describeVoice(savedVoice)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = Accent,
                )
            }
        }
    }
}
