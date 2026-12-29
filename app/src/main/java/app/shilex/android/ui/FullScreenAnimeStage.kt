package app.shilex.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface as M3Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.shilex.android.Branding
import app.shilex.android.R
import app.shilex.android.assistant.Phase
import app.shilex.android.audio.SpeechExpressionBus
import app.shilex.android.data.AssistantCategory
import app.shilex.android.ui.avatar3d.Anime3DStageView

/**
 * Full-screen immersive **3D articulated anime companion stage** (front, side, back, 360°!).
 *
 * - True OpenGL ES 3D skeletal hierarchy — zero flat-image stretching during Walk, female Catwalk,
 *   TurnAround, NodYes, ShakeNo, Wave, BendBow, Sit, or HipHop groove!
 * - Smooth drag-to-orbit 360° rotation + quick Front / Back / 360° controls so users can inspect
 *   every side of their anime character seamlessly over a character-matched studio gradient.
 * - Voice-only stage (no keyboard chat bar).
 */
@Composable
fun FullScreenAnimeStage(
    category: AssistantCategory,
    characterId: String?,
    phase: Phase,
    level: Float,
    latestLine: String?,
    latestAssistantReply: String,
    latestUserMessage: String,
    statusText: String,
    hasProblem: Boolean,
    active: Boolean,
    onAvatarTap: () -> Unit,
    onStopAndClose: () -> Unit,
    onExitFullScreen: () -> Unit,
) {
    BackHandler(enabled = true) { onExitFullScreen() }

    val spec = remember(category, characterId) {
        AnimeCharacterCatalog.resolve(category, characterId)
    }

    val liveSignal by SpeechExpressionBus.signal.collectAsStateWithLifecycle()
    val envBucket = (liveSignal.speakingEnvelope * 5f).toInt()
    val rateBucket = (liveSignal.speakingRate * 4f).toInt()
    val liveEmotion = remember(
        latestAssistantReply,
        latestUserMessage,
        phase,
        liveSignal.spokenEmotionHintText,
        liveSignal.userEmotionHintText,
        liveSignal.speakingPaused,
        liveSignal.speakingPitch,
        liveSignal.listeningPitch,
        liveSignal.listeningEnvelope,
        envBucket,
        rateBucket,
    ) {
        AnimeEmotionDetector.detect(
            latestReply = latestAssistantReply,
            phase = phase,
            latestUserMessage = latestUserMessage,
            signal = liveSignal,
        )
    }
    val fullBodyRequested = remember(latestUserMessage, latestAssistantReply, liveEmotion) {
        StageZoomContext.requestsFullBody(
            latestUserMessage = latestUserMessage,
            latestReply = latestAssistantReply,
            emotion = liveEmotion,
        )
    }
    val latestPhase by rememberUpdatedState(phase)
    val latestSignal by rememberUpdatedState(liveSignal)
    val latestEmotion by rememberUpdatedState(liveEmotion)
    val latestLevel by rememberUpdatedState(level)
    val latestFullBodyRequested by rememberUpdatedState(fullBodyRequested)
    val latestUserText by rememberUpdatedState(latestUserMessage)
    val latestReplyText by rememberUpdatedState(latestAssistantReply)
    val latestCategory by rememberUpdatedState(category)
    val lifecycleOwner = LocalLifecycleOwner.current

    val choreographer = remember { DynamicStageChoreographer() }
    var camState by remember { mutableStateOf(StageCameraState()) }
    var targetYawDeg by remember { mutableFloatStateOf(0f) }
    var autoSpinActive by remember { mutableStateOf(false) }

    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var lastNs = 0L
            while (true) {
                val frameNs = withFrameNanos { it }
                if (lastNs == 0L) {
                    lastNs = frameNs
                    continue
                }
                val dt = ((frameNs - lastNs) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                lastNs = frameNs
                camState = choreographer.step(
                    dtSeconds = dt,
                    phase = latestPhase,
                    signal = latestSignal,
                    emotion = latestEmotion,
                    fallbackLevel = latestLevel,
                    fullBodyRequested = latestFullBodyRequested,
                    category = latestCategory,
                    userMessage = latestUserText,
                    reply = latestReplyText,
                )
            }
        }
    }

    val avatarConfig = remember(spec.id) {
        AvatarConfigRegistry.forCharacter(spec)
    }
    val visualTheme = avatarConfig.visualTheme
    val livePhaseLabel = when (phase) {
        Phase.Listening -> "Listening"
        Phase.Speaking -> "Speaking"
        Phase.Connecting -> "Thinking"
        Phase.Off -> "Ready"
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .testTag("fullscreen_anime_stage"),
    ) {
        // 1. Full-screen real-time OpenGL ES 3D anime character + animated studio gradient backdrop.
        Anime3DStageView(
            category = category,
            characterId = characterId,
            phase = phase,
            level = level,
            latestReply = latestAssistantReply,
            latestUserMessage = latestUserMessage,
            motionStyle = camState.motionStyle,
            actionPhase = camState.actionPhase,
            actionIntensity = camState.actionIntensity,
            targetYawDeg = targetYawDeg,
            autoSpinActive = autoSpinActive,
            onYawDrag = { delta ->
                autoSpinActive = false
                targetYawDeg = (targetYawDeg + delta) % 360f
            },
            isPortrait = false,
            contentDescription = "${spec.name} 3D: $statusText",
            modifier = Modifier
                .fillMaxSize()
                .clickable(remember { MutableInteractionSource() }, indication = null) {
                    onAvatarTap()
                },
        )

        // Subtle dark top/bottom scrims for crisp readability of controls without dimming the 3D character.
        Box(
            Modifier
                .fillMaxWidth()
                .height(128.dp)
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Black.copy(alpha = 0.40f), Color.Transparent),
                    ),
                ),
        )
        Box(
            Modifier
                .fillMaxWidth()
                .height(200.dp)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.56f)),
                    ),
                ),
        )

        // 2. Top header bar: character badge & Exit Full Screen button.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .align(Alignment.TopCenter),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            M3Surface(
                shape = RoundedCornerShape(999.dp),
                color = Color.Black.copy(alpha = 0.46f),
                modifier = Modifier.border(1.dp, visualTheme.glowTop.copy(alpha = 0.34f), RoundedCornerShape(999.dp)),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        Modifier
                            .size(8.dp)
                            .background(
                                if (active) spec.glowPrimary else Color.White.copy(alpha = 0.5f),
                                CircleShape,
                            ),
                    )
                    Text(
                        text = "${spec.name} 3D · $livePhaseLabel",
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            FilledIconButton(
                onClick = onExitFullScreen,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("assist_exit_fullscreen_button")
                    .semantics { contentDescription = "Exit full screen" },
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = Color.Black.copy(alpha = 0.48f),
                    contentColor = Color.White,
                ),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_fullscreen_exit),
                    contentDescription = "Exit full screen",
                    modifier = Modifier.size(22.dp),
                )
            }
        }

        // 3. Bottom controls: compact 360° camera angle pills (Front / Spin / Back) + live caption card.
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp)
                .widthIn(max = 560.dp)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AngleChip(
                    label = "Front",
                    selected = !autoSpinActive && kotlin.math.abs(((targetYawDeg + 540f) % 360f) - 180f) < 40f,
                    accent = visualTheme.glowTop,
                    tag = "avatar3d_front_button",
                    onClick = {
                        autoSpinActive = false
                        targetYawDeg = 0f
                    },
                )
                AngleChip(
                    label = if (autoSpinActive) "Stop 360°" else "360° Spin",
                    selected = autoSpinActive,
                    accent = visualTheme.glowTop,
                    tag = "avatar3d_spin_button",
                    onClick = { autoSpinActive = !autoSpinActive },
                )
                AngleChip(
                    label = "Back",
                    selected = !autoSpinActive && kotlin.math.abs((((targetYawDeg % 360f) + 360f) % 360f) - 180f) < 40f,
                    accent = visualTheme.glowBottom,
                    tag = "avatar3d_back_button",
                    onClick = {
                        autoSpinActive = false
                        targetYawDeg = 180f
                    },
                )
            }

            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.54f), RoundedCornerShape(22.dp))
                    .border(1.dp, visualTheme.glowTop.copy(alpha = 0.28f), RoundedCornerShape(22.dp))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = Branding.ASSISTANT_NAME,
                        color = Color.White,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = latestLine ?: statusText,
                        color = if (hasProblem && !active) Warning else Color.White.copy(alpha = 0.88f),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (active) {
                    FilledIconButton(
                        onClick = onStopAndClose,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("fullscreen_stop_button"),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = Color.White.copy(alpha = 0.18f),
                            contentColor = Color.White,
                        ),
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = "Stop")
                    }
                }
            }
            Spacer(Modifier.height(2.dp))
        }
    }
}

@Composable
private fun AngleChip(
    label: String,
    selected: Boolean,
    accent: Color,
    tag: String,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(999.dp)
    Box(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .background(
                if (selected) accent.copy(alpha = 0.28f) else Color.Black.copy(alpha = 0.44f),
                shape,
            )
            .border(
                1.dp,
                if (selected) accent else Color.White.copy(alpha = 0.22f),
                shape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = Color.White,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        )
    }
}
