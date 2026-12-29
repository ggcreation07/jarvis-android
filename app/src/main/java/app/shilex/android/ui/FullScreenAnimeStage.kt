package app.shilex.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.graphics.graphicsLayer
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
    val lifecycleOwner = LocalLifecycleOwner.current

    val choreographer = remember { DynamicStageChoreographer() }
    var camState by remember { mutableStateOf(StageCameraState()) }
    var particleClock by remember { mutableFloatStateOf(0f) }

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
                particleClock = (particleClock + dt) % 10_000f
                camState = choreographer.step(
                    dtSeconds = dt,
                    phase = latestPhase,
                    signal = latestSignal,
                    emotion = latestEmotion,
                    fallbackLevel = latestLevel,
                    fullBodyRequested = latestFullBodyRequested,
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
            .background(
                Brush.verticalGradient(
                    colors = visualTheme.backdropStops,
                ),
            )
            .testTag("fullscreen_anime_stage"),
    ) {
        // 1. Unique per-character animated studio gradient backdrop (no nature/photo background).
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val driftX = kotlin.math.sin(particleClock * 0.28f) * w * 0.06f
            val driftY = kotlin.math.cos(particleClock * 0.22f) * h * 0.04f

            // Primary diagonal gradient wash giving every character its own atmospheric world.
            drawRect(
                brush = Brush.linearGradient(
                    colorStops = arrayOf(
                        0.0f to visualTheme.gradientTop,
                        0.48f to visualTheme.gradientMid,
                        1.0f to visualTheme.gradientBottom,
                    ),
                    start = Offset(0f, 0f),
                    end = Offset(w, h),
                ),
            )

            // Soft upper corner glow pool tinted by the character's top aura color.
            drawCircle(
                brush = Brush.radialGradient(
                    colorStops = arrayOf(
                        0.0f to visualTheme.glowTop.copy(alpha = 0.26f),
                        0.55f to visualTheme.accentAura.copy(alpha = 0.10f),
                        1.0f to Color.Transparent,
                    ),
                    center = Offset(w * 0.78f + driftX, h * 0.20f + driftY),
                    radius = maxOf(w, h) * 0.56f,
                ),
                radius = maxOf(w, h) * 0.56f,
                center = Offset(w * 0.78f + driftX, h * 0.20f + driftY),
            )

            // Soft lower opposite glow pool for balanced dual-tone grading depth.
            drawCircle(
                brush = Brush.radialGradient(
                    colorStops = arrayOf(
                        0.0f to visualTheme.glowBottom.copy(alpha = 0.24f),
                        0.55f to visualTheme.gradientMid.copy(alpha = 0.08f),
                        1.0f to Color.Transparent,
                    ),
                    center = Offset(w * 0.22f - driftX * 0.8f, h * 0.76f - driftY * 0.7f),
                    radius = maxOf(w, h) * 0.54f,
                ),
                radius = maxOf(w, h) * 0.54f,
                center = Offset(w * 0.22f - driftX * 0.8f, h * 0.76f - driftY * 0.7f),
            )

            // Subtle luminous floor gradient reflection grounding the full-body anime silhouette.
            drawOval(
                brush = Brush.radialGradient(
                    colors = listOf(
                        visualTheme.glowBottom.copy(alpha = 0.22f),
                        visualTheme.glowTop.copy(alpha = 0.06f),
                        Color.Transparent,
                    ),
                    center = Offset(w * 0.5f, h * 0.79f),
                    radius = w * 0.44f,
                ),
                topLeft = Offset(w * 0.06f, h * 0.74f),
                size = Size(w * 0.88f, h * 0.10f),
            )

            with(AnimeHdAtmosphere) {
                drawVolumetricGodRays(
                    theme = spec.backdropTheme,
                    primary = visualTheme.glowTop,
                    secondary = visualTheme.glowBottom,
                    clock = particleClock,
                    parallaxX = camState.bgParallaxXNorm,
                    intensity = 0.65f,
                )
                drawDepthBokehLayer(
                    theme = spec.backdropTheme,
                    primary = visualTheme.glowTop,
                    secondary = visualTheme.glowBottom,
                    clock = particleClock,
                    foreground = false,
                )
            }
        }

        // Subtle dark top/bottom scrims for crisp readability of controls without dimming the character.
        Box(
            Modifier
                .fillMaxWidth()
                .height(140.dp)
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Black.copy(alpha = 0.36f), Color.Transparent),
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
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.54f)),
                    ),
                ),
        )

        // 2. Full-body character viewport: ALWAYS full head-to-toe anime (zero zoom in / zoom out!).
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
            val shadowBaseBottom = (2.dp + footGapBottom).coerceAtLeast(0.dp)

            // Ground contact oval shadow resting squarely beneath both shoes at all times.
            Canvas(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = shadowBaseBottom)
                    .size(width = fullWidth * 0.72f, height = 24.dp)
                    .graphicsLayer {
                        translationX = fullWidth.toPx() * camState.panXNorm
                    },
            ) {
                val sw = size.width * camState.shadowScale
                val sh = size.height * camState.shadowScale
                drawOval(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color.Black.copy(alpha = 0.50f * camState.shadowAlpha),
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

            // Full head-to-toe anime character at constant 1.0x scale with silhouette-hugging graded glow aura.
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 14.dp)
                    .width(fullWidth)
                    .height(fullHeight)
                    .graphicsLayer {
                        scaleX = 1.0f
                        scaleY = 1.0f
                        translationX = size.width * camState.panXNorm
                        translationY = size.height * camState.characterBobYNorm
                        rotationZ = 0f
                        transformOrigin = TransformOrigin(0.5f, spec.fullBodyRig.footBottomY)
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

        // Subtle foreground bokeh sparkles drifting softly in front of the character for depth.
        Canvas(Modifier.fillMaxSize()) {
            with(AnimeHdAtmosphere) {
                drawDepthBokehLayer(
                    theme = spec.backdropTheme,
                    primary = visualTheme.glowTop,
                    secondary = visualTheme.glowBottom,
                    clock = particleClock + 1.7f,
                    foreground = true,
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
