package app.shilex.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import app.shilex.android.assistant.Phase
import app.shilex.android.data.AssistantAvatarSize
import app.shilex.android.data.AssistantCategory
import app.shilex.android.data.AvatarStyle
import app.shilex.android.ui.vrm.VrmAssetRepository
import kotlinx.coroutines.delay

/**
 * Picker allowing the user to choose the classic 4:4 Orb or one of the available Female / Male
 * realistic talking anime avatars. Expressions (Funny, Happy, Sad, Crying, Listening) are driven
 * automatically by live chat conversation rather than manual toggles here.
 */
@Composable
internal fun AvatarStylePicker(
    selectedStyle: AvatarStyle,
    category: AssistantCategory,
    selectedCharacterId: String,
    selectedAvatarSize: AssistantAvatarSize = AssistantAvatarSize.Medium,
    onSelect: (AvatarStyle) -> Unit,
    onSelectCharacter: (String) -> Unit,
    onSelectAvatarSize: (AssistantAvatarSize) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var previewTalking by remember { mutableStateOf(false) }
    val previewPhase = if (previewTalking) Phase.Speaking else Phase.Off
    val characters = remember(category) { AnimeCharacterCatalog.forCategory(category) }
    val activeSpec = remember(category, selectedCharacterId) {
        AnimeCharacterCatalog.resolve(category, selectedCharacterId)
    }

    LaunchedEffect(previewTalking) {
        if (previewTalking) {
            delay(5_000L)
            previewTalking = false
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Floating & chat animation", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Pick 4:4 Orb or one of ${characters.size} ${category.label.lowercase()} anime avatars. Expressions adapt automatically to your chat.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                )
            }
            if (selectedStyle == AvatarStyle.Anime) {
                TextButton(
                    modifier = Modifier.heightIn(min = 48.dp).testTag("anime_preview_talk_button"),
                    onClick = { previewTalking = !previewTalking },
                ) {
                    Text(if (previewTalking) "Stop" else "Test talk")
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val orbSelected = selectedStyle == AvatarStyle.Orb
            val cardShape = RoundedCornerShape(14.dp)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 136.dp)
                    .clip(cardShape)
                    .background(
                        if (orbSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                        cardShape,
                    )
                    .border(
                        width = if (orbSelected) 1.5.dp else 1.dp,
                        color = if (orbSelected) Accent else MaterialTheme.colorScheme.outlineVariant,
                        shape = cardShape,
                    )
                    .testTag("avatar_style_orb")
                    .clickable {
                        previewTalking = false
                        onSelect(AvatarStyle.Orb)
                    }
                    .padding(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Orb(
                    phase = if (orbSelected) Phase.Listening else Phase.Off,
                    modifier = Modifier.size(70.dp),
                )
                Spacer(Modifier.size(8.dp))
                Text(
                    "4:4 Orb",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = if (orbSelected) FontWeight.Bold else FontWeight.Medium,
                    color = if (orbSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    "Fluid light sphere",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (orbSelected) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f) else Muted,
                )
            }

            val animeSelected = selectedStyle == AvatarStyle.Anime
            Column(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 136.dp)
                    .clip(cardShape)
                    .background(
                        if (animeSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                        cardShape,
                    )
                    .border(
                        width = if (animeSelected) 1.5.dp else 1.dp,
                        color = if (animeSelected) activeSpec.glowPrimary else MaterialTheme.colorScheme.outlineVariant,
                        shape = cardShape,
                    )
                    .testTag("avatar_style_anime")
                    .clickable {
                        onSelect(AvatarStyle.Anime)
                        previewTalking = true
                    }
                    .padding(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                AnimeTalkingAvatar(
                    category = category,
                    characterId = activeSpec.id,
                    phase = if (animeSelected) previewPhase else Phase.Off,
                    level = if (animeSelected && previewTalking) 0.58f else 0f,
                    speechSignal = app.shilex.android.audio.SpeechSignal(),
                    contentDescription = "${activeSpec.name} anime avatar preview",
                    modifier = Modifier.size(88.dp),
                )
                Spacer(Modifier.size(4.dp))
                Text(
                    activeSpec.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = if (animeSelected) FontWeight.Bold else FontWeight.Medium,
                    color = if (animeSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    if (animeSelected && previewTalking) "Talking…" else "${activeSpec.styleTag} · Auto mood",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (animeSelected) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f) else Muted,
                )
            }
        }

        if (selectedStyle == AvatarStyle.Anime) {
            Text(
                "${category.label} characters (${characters.size})",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(characters, key = { it.id }) { spec ->
                    val chosen = spec.id == activeSpec.id
                    val visualTheme = remember(spec.id) { AvatarConfigRegistry.themeFor(spec) }
                    val isReal3D = remember(spec.id) {
                        VrmAssetRepository.hasReal3DModel(context.applicationContext, spec.id)
                    }
                    val tileShape = RoundedCornerShape(14.dp)
                    Column(
                        modifier = Modifier
                            .width(102.dp)
                            .heightIn(min = 132.dp)
                            .clip(tileShape)
                            .background(
                                brush = androidx.compose.ui.graphics.Brush.verticalGradient(
                                    colors = if (chosen) {
                                        listOf(
                                            visualTheme.glowTop.copy(alpha = 0.24f),
                                            visualTheme.glowBottom.copy(alpha = 0.14f),
                                        )
                                    } else {
                                        listOf(
                                            visualTheme.glowTop.copy(alpha = 0.09f),
                                            MaterialTheme.colorScheme.surface,
                                        )
                                    },
                                ),
                                shape = tileShape,
                            )
                            .border(
                                width = if (chosen) 2.dp else 1.dp,
                                color = if (chosen) visualTheme.glowTop else MaterialTheme.colorScheme.outlineVariant,
                                shape = tileShape,
                            )
                            .testTag("anime_char_${spec.id}")
                            .clickable {
                                onSelect(AvatarStyle.Anime)
                                onSelectCharacter(spec.id)
                                previewTalking = true
                            }
                            .padding(horizontal = 6.dp, vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        AnimeTalkingAvatar(
                            category = category,
                            characterId = spec.id,
                            phase = if (chosen) previewPhase else Phase.Off,
                            level = if (chosen && previewTalking) 0.52f else 0f,
                            speechSignal = app.shilex.android.audio.SpeechSignal(),
                            allow3D = false,
                            contentDescription = "${spec.name}, ${spec.styleTag} style",
                            modifier = Modifier.size(76.dp),
                        )
                        Spacer(Modifier.size(4.dp))
                        Text(
                            spec.name,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (chosen) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            if (isReal3D) "${spec.styleTag} · 3D" else "${spec.styleTag} · 2D",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = if (chosen) spec.glowPrimary else Muted,
                        )
                    }
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    "Display size",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AssistantAvatarSize.entries.forEach { sizeOption ->
                        val chosen = sizeOption == selectedAvatarSize
                        val chipShape = RoundedCornerShape(12.dp)
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .clip(chipShape)
                                .background(
                                    color = if (chosen) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                                    shape = chipShape,
                                )
                                .border(
                                    width = if (chosen) 1.5.dp else 1.dp,
                                    color = if (chosen) Accent else MaterialTheme.colorScheme.outlineVariant,
                                    shape = chipShape,
                                )
                                .testTag("assistant_size_${sizeOption.id}")
                                .clickable { onSelectAvatarSize(sizeOption) }
                                .padding(horizontal = 10.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = sizeOption.label,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (chosen) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}
