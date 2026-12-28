package app.shilex.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface as M3Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.shilex.android.Branding
import app.shilex.android.R
import app.shilex.android.assistant.Phase
import app.shilex.android.audio.SpeechExpressionBus
import app.shilex.android.data.AssistantCategory
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Full-screen immersive anime companion stage launched from the Home-button Assist overlay.
 *
 * - Renders a 100% opaque character-matched scenic anime background with atmospheric particles
 *   and synchronized 3D camera dolly parallax.
 * - Default framing shows the character from the stomach/waist up when calm/listening.
 * - All movements and cinematic camera zoom-out happen dynamically from live voice chat energy,
 *   pitch, cadence, pauses, and interruptions — zero hardcoded commands or preset buttons.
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
    ) {
        AnimeEmotionDetector.detect(
            latestReply = latestAssistantReply,
            phase = phase,
            latestUserMessage = latestUserMessage,
            signal = liveSignal,
        )
    }
    val latestPhase by rememberUpdatedState(phase)
    val latestSignal by rememberUpdatedState(liveSignal)
    val latestEmotion by rememberUpdatedState(liveEmotion)
    val latestLevel by rememberUpdatedState(level)

    val choreographer = remember { DynamicStageChoreographer() }
    var camState by remember { mutableStateOf(StageCameraState()) }
    var particleClock by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(Unit) {
        var lastNs = 0L
        while (true) {
            val frameNs = withFrameNanos { it }
            if (lastNs == 0L) {
                lastNs = frameNs
                continue
            }
            val dt = ((frameNs - lastNs) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
            lastNs = frameNs
            particleClock = (particleClock + dt) % 10_000f
            camState = choreographer.step(
                dtSeconds = dt,
                phase = latestPhase,
                signal = latestSignal,
                emotion = latestEmotion,
                fallbackLevel = latestLevel,
            )
        }
    }

    val backdropTint = remember(spec.backdropTheme) {
        when (spec.backdropTheme) {
            BackdropTheme.Cyber -> Color(0xFF0A1024)
            BackdropTheme.Sakura -> Color(0xFFFDEEF3)
            BackdropTheme.Fantasy -> Color(0xFF0F1030)
            BackdropTheme.Street -> Color(0xFF1F2333)
            BackdropTheme.Warm -> Color(0xFF2B1F19)
        }
    }
    val livePhaseLabel = when (phase) {
        Phase.Listening -> "Listening"
        Phase.Speaking -> "Speaking"
        Phase.Connecting -> "Thinking"
        Phase.Off -> "Ready"
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(backdropTint)
            .testTag("fullscreen_anime_stage"),
    ) {
        // 1. Opaque character-matched scenic anime background with live voice-synced camera dolly parallax.
        Image(
            painter = painterResource(spec.backgroundRes),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = camState.bgScale
                    scaleY = camState.bgScale
                    translationX = size.width * camState.bgParallaxXNorm
                },
        )

        // Subtle atmospheric mood particles matching each character's world.
        Canvas(Modifier.fillMaxSize()) {
            drawThemeParticles(
                theme = spec.backdropTheme,
                primary = spec.glowPrimary,
                secondary = spec.glowSecondary,
                clock = particleClock,
            )
        }

        // Subtle dark top/bottom scrims for crisp readability of controls without dimming the character.
        Box(
            Modifier
                .fillMaxWidth()
                .height(140.dp)
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Black.copy(alpha = 0.42f), Color.Transparent),
                    ),
                ),
        )
        Box(
            Modifier
                .fillMaxWidth()
                .height(220.dp)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.62f)),
                    ),
                ),
        )

        // 2. Character viewport: default stomach/waist-up close-up, smoothly zooming out head-to-toe with grounded shadow.
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(top = 56.dp, bottom = 144.dp)
                .clipToBounds()
                .clickable(remember { MutableInteractionSource() }, indication = null) {
                    onAvatarTap()
                },
            contentAlignment = Alignment.BottomCenter,
        ) {
            val fullHeight = minOf(maxHeight * 0.96f, maxWidth * 1.72f)
            val fullWidth = fullHeight / AnimeFullBodyRig.FULL_BODY_HEIGHT_RATIO
            val footGapBottom = fullHeight * (1f - spec.fullBodyRig.footBottomY)
            // Character box sits at bottom=14.dp -> shoe soles rest at 14.dp + footGapBottom.
            // A 24.dp tall oval shadow centered there starts at (14 - 12).dp + footGapBottom.
            val shadowBaseBottom = (2.dp + footGapBottom).coerceAtLeast(0.dp)

            // Ground contact oval shadow resting squarely beneath both shoes (softens/shrinks slightly only on Hop).
            if (camState.shadowAlpha > 0.02f) {
                Canvas(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = shadowBaseBottom)
                        .size(width = fullWidth * 0.72f, height = 24.dp)
                        .graphicsLayer {
                            translationX = fullWidth.toPx() * camState.panXNorm * 1.45f
                        },
                ) {
                    val sw = size.width * camState.shadowScale
                    val sh = size.height * camState.shadowScale
                    drawOval(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = 0.48f * camState.shadowAlpha),
                                Color.Black.copy(alpha = 0.18f * camState.shadowAlpha),
                                Color.Transparent,
                            ),
                            center = Offset(size.width * 0.5f, size.height * 0.5f),
                            radius = sw * 0.54f,
                        ),
                        topLeft = Offset((size.width - sw) * 0.5f, (size.height - sh) * 0.5f),
                        size = Size(sw, sh),
                    )
                }
            }

            // Seamless full-body character: waist-up at rest, smoothly locked foot-to-floor when zoomed out.
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 14.dp)
                    .width(fullWidth)
                    .height(fullHeight)
                    .graphicsLayer {
                        val zoomFrac = ((camState.zoom - StageCameraState.MAX_ZOOM_OUT) /
                            (StageCameraState.DEFAULT_CLOSE_UP_ZOOM - StageCameraState.MAX_ZOOM_OUT))
                            .coerceIn(0f, 1f)
                        val originY = spec.fullBodyRig.footBottomY * (1f - zoomFrac) + 0.08f * zoomFrac
                        scaleX = camState.zoom
                        scaleY = camState.zoom
                        translationX = size.width * camState.panXNorm * 1.45f
                        translationY = size.height * camState.characterBobYNorm
                        rotationZ = 0f
                        transformOrigin = TransformOrigin(0.5f, originY)
                    },
                contentAlignment = Alignment.Center,
            ) {
                AnimeTalkingAvatar(
                    category = category,
                    characterId = characterId,
                    phase = phase,
                    level = level,
                    latestReply = latestAssistantReply,
                    latestUserMessage = latestUserMessage,
                    preserveBottom = true,
                    showFullBody = true,
                    showAmbientMist = false,
                    showStatusAccents = true,
                    stageWalkPhase = camState.actionPhase,
                    stageActionIntensity = camState.actionIntensity,
                    stageMotionStyle = camState.motionStyle,
                    stageJumpArcNorm = camState.jumpArcNorm,
                    contentDescription = "${spec.name}: $statusText",
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        // 3. Top header bar: character badge & Exit Full Screen button.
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
                color = Color.Black.copy(alpha = 0.44f),
                modifier = Modifier.border(1.dp, Color.White.copy(alpha = 0.20f), RoundedCornerShape(999.dp)),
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
                        text = "${spec.name} · $livePhaseLabel",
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

        // 4. Bottom live caption card & compact input bar (no preset command chips).
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .widthIn(max = 560.dp)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.54f), RoundedCornerShape(22.dp))
                    .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(22.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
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
                        color = if (hasProblem && !active) Warning else Color.White.copy(alpha = 0.85f),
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

            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.54f), RoundedCornerShape(22.dp))
                    .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(22.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TypeField(Modifier.weight(1f))
            }
            Spacer(Modifier.height(2.dp))
        }
    }
}

/** Lightweight atmospheric particle overlay matched to each character's world theme. */
private fun DrawScope.drawThemeParticles(
    theme: BackdropTheme,
    primary: Color,
    secondary: Color,
    clock: Float,
) {
    val count = if (theme == BackdropTheme.Sakura) 14 else 12
    for (i in 0 until count) {
        val seed = i * 1.618034f
        when (theme) {
            BackdropTheme.Sakura -> {
                val p = ((clock * (0.045f + (i % 3) * 0.014f) + seed * 0.27f) % 1f)
                val x = ((seed * 0.37f) % 1f) * size.width + sin(clock * 1.2f + seed * 4f) * 32f
                val y = p * size.height
                drawOval(
                    color = Color(0xFFFFC1DC).copy(alpha = 0.62f * (1f - p * 0.4f)),
                    topLeft = Offset(x, y),
                    size = Size(12f, 7f),
                )
            }
            BackdropTheme.Cyber -> {
                val p = ((clock * 0.06f + seed * 0.33f) % 1f)
                val x = ((seed * 0.53f) % 1f) * size.width + sin(clock * 0.9f + seed) * 18f
                val y = (1f - p) * size.height
                val twinkle = (0.35f + 0.65f * (sin(clock * 2.4f + seed * 3f) * 0.5f + 0.5f))
                drawCircle(
                    color = (if (i % 2 == 0) primary else secondary).copy(alpha = 0.40f * twinkle * (1f - p)),
                    radius = 4f + (i % 3) * 2.2f,
                    center = Offset(x, y),
                )
            }
            BackdropTheme.Fantasy -> {
                val x = ((seed * 0.41f) % 1f) * size.width
                val y = ((seed * 0.29f) % 0.62f) * size.height
                val twinkle = (sin(clock * (1.8f + (i % 3) * 0.5f) + seed * 5f) * 0.5f + 0.5f)
                drawCircle(
                    color = Color.White.copy(alpha = 0.55f * twinkle),
                    radius = 2.6f + twinkle * 2.4f,
                    center = Offset(x, y),
                )
            }
            BackdropTheme.Street, BackdropTheme.Warm -> {
                val p = ((clock * 0.032f + seed * 0.43f) % 1f)
                val x = ((seed * 0.47f) % 1f) * size.width + cos(clock * 0.8f + seed * 2f) * 20f
                val y = (1f - p) * size.height
                val glow = sin(p * PI).toFloat()
                drawCircle(
                    color = (if (theme == BackdropTheme.Warm) Color(0xFFFFD89B) else primary)
                        .copy(alpha = 0.30f * glow),
                    radius = 3.5f + (i % 3) * 1.8f,
                    center = Offset(x, y),
                )
            }
        }
    }
}
