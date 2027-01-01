package app.shilex.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.shilex.android.Branding
import app.shilex.android.R
import app.shilex.android.assistant.Phase
import app.shilex.android.audio.SpeechExpressionBus
import androidx.compose.ui.platform.LocalContext
import app.shilex.android.data.AssistantCategory
import app.shilex.android.ui.vrm.VrmAssetRepository
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Full-screen immersive **HD studio anime companion stage**.
 *
 * - Uses the real high-budget futuristic anime illustrations with crisp transparent cutout
 *   and silhouette-hugging dual-tone grading glow over a unique animated studio gradient.
 * - Real painted eyes & mouth animate cleanly via live lip-sync, blinks, breathing, head/hair
 *   sway, and gender-aware dynamic body actions (no robotic 3D primitives, no fake stickers).
 * - Always framed head-to-toe at constant 1.0× zoom with no keyboard chat bar.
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
    onRequestOverlayPermission: (() -> Unit)? = null,
) {
    BackHandler(enabled = true) { onExitFullScreen() }

    val context = LocalContext.current
    val prefs = remember { app.shilex.android.data.Settings(context) }
    var roamEnabled by remember { mutableStateOf(prefs.companionRoamEnabled) }
    androidx.compose.runtime.DisposableEffect(prefs) {
        val listener = prefs.watch { roamEnabled = prefs.companionRoamEnabled }
        onDispose { prefs.unwatch(listener) }
    }
    val spec = remember(category, characterId) {
        AnimeCharacterCatalog.resolve(category, characterId)
    }
    val hasReal3DModel = remember(spec.id) {
        VrmAssetRepository.hasReal3DModel(context.applicationContext, spec.id)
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
    val latestSpec by rememberUpdatedState(spec)
    val lifecycleOwner = LocalLifecycleOwner.current

    val choreographer = remember { DynamicStageChoreographer() }
    var camState by remember { mutableStateOf(StageCameraState()) }

    LaunchedEffect(lifecycleOwner, hasReal3DModel) {
        if (hasReal3DModel) return@LaunchedEffect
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
                    spec = latestSpec,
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

    val infiniteTransition = rememberInfiniteTransition(label = "studio_backdrop")
    val drift by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 16000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "studio_drift",
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .testTag("fullscreen_anime_stage")
            .clickable(remember { MutableInteractionSource() }, indication = null) {
                onAvatarTap()
            },
    ) {
        // 1. Character-matched animated colorful gradient backdrop with aura ring & sparkle motes.
        AnimeGlowBackdrop(
            primaryGlow = spec.glowPrimary,
            secondaryGlow = spec.glowSecondary,
            accentGlow = visualTheme.accentAura,
            gradientTop = visualTheme.gradientTop,
            gradientMid = visualTheme.gradientMid,
            gradientBottom = visualTheme.gradientBottom,
            phase = phase,
            transparentOverlay = false,
            showFloorShadow = true,
            floorShadowScale = camState.shadowScale,
            floorShadowAlpha = camState.shadowAlpha,
            modifier = Modifier.fillMaxSize(),
        )

        // 2. High-budget HD full-body anime cutout + dual-tone silhouette glow + live facial sync.
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(top = 56.dp, bottom = 92.dp),
            contentAlignment = Alignment.BottomCenter,
        ) {
            val ratio = AnimeFullBodyRig.FULL_BODY_HEIGHT_RATIO
            val maxW = maxWidth
            val maxH = maxHeight
            val targetH = if (maxH <= maxW * ratio) maxH else maxW * ratio
            val targetW = targetH / ratio
            val travelPx = (camState.panXNorm * constraints.maxWidth).roundToInt()

            val avatarModifier = if (hasReal3DModel) {
                Modifier.fillMaxSize().padding(horizontal = 8.dp)
            } else {
                Modifier
                    .width(targetW)
                    .height(targetH)
                    .offset { IntOffset(x = travelPx, y = 0) }
            }

            AnimeTalkingAvatar(
                category = category,
                characterId = characterId,
                phase = phase,
                level = level,
                latestReply = latestAssistantReply,
                latestUserMessage = latestUserMessage,
                emotionOverride = liveEmotion,
                speechSignal = liveSignal,
                preserveBottom = true,
                showFullBody = true,
                showAmbientMist = true,
                showStatusAccents = true,
                stageWalkPhase = if (hasReal3DModel) 0f else camState.actionPhase,
                stageActionIntensity = if (hasReal3DModel) 0f else camState.actionIntensity,
                stageMotionStyle = if (hasReal3DModel) StageMotionStyle.Calm else camState.motionStyle,
                stageJumpArcNorm = if (hasReal3DModel) 0f else camState.jumpArcNorm,
                stageBodyTurnYaw = if (hasReal3DModel) 0f else camState.bodyTurnYaw,
                stageBounceEnergy = if (hasReal3DModel) 0f else camState.bounceEnergy,
                stageHandLiftL = if (hasReal3DModel) 0f else camState.handLiftL,
                stageHandLiftR = if (hasReal3DModel) 0f else camState.handLiftR,
                stageArmInwardL = if (hasReal3DModel) 0f else camState.armInwardL,
                stageArmInwardR = if (hasReal3DModel) 0f else camState.armInwardR,
                stageFingerFlutter = if (hasReal3DModel) 0f else camState.fingerFlutter,
                stageBodyLeanX = if (hasReal3DModel) 0f else camState.bodyLeanX,
                stageBodyLeanY = if (hasReal3DModel) 0f else camState.bodyLeanY,
                stageShoulderPopL = if (hasReal3DModel) 0f else camState.shoulderPopL,
                stageShoulderPopR = if (hasReal3DModel) 0f else camState.shoulderPopR,
                contentDescription = "${spec.name}: $statusText",
                modifier = avatarModifier,
            )
        }

        // Subtle dark top/bottom scrims for crisp readability of controls without dimming the artwork.
        Box(
            Modifier
                .fillMaxWidth()
                .height(116.dp)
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
                .height(168.dp)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.54f)),
                    ),
                ),
        )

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
                modifier = Modifier.border(
                    1.dp,
                    visualTheme.glowTop.copy(alpha = 0.34f),
                    RoundedCornerShape(999.dp),
                ),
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
                        text = "${spec.name} · $livePhaseLabel · ${if (hasReal3DModel) "3D VRM" else "2D Fallback"}",
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                M3Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (roamEnabled) spec.glowPrimary.copy(alpha = 0.28f) else Color.Black.copy(alpha = 0.48f),
                    modifier = Modifier
                        .border(
                            1.dp,
                            if (roamEnabled) spec.glowPrimary.copy(alpha = 0.85f) else Color.White.copy(alpha = 0.26f),
                            RoundedCornerShape(999.dp),
                        ),
                ) {
                    androidx.compose.material3.TextButton(
                        onClick = {
                            if (!roamEnabled && !app.shilex.android.orb.FloatingOrb.allowed(context)) {
                                if (onRequestOverlayPermission != null) {
                                    onRequestOverlayPermission()
                                } else {
                                    runCatching {
                                        context.startActivity(
                                            android.content.Intent(
                                                android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                                android.net.Uri.parse("package:${context.packageName}"),
                                            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                                        )
                                    }
                                }
                                android.widget.Toast.makeText(
                                    context,
                                    "Allow Display over other apps to let ${spec.name} roam!",
                                    android.widget.Toast.LENGTH_SHORT,
                                ).show()
                            } else {
                                val next = !roamEnabled
                                prefs.companionRoamEnabled = next
                                roamEnabled = next
                                app.shilex.android.orb.FloatingOrb.sync(context)
                                android.widget.Toast.makeText(
                                    context,
                                    if (next) "Roam ON — exit app to watch ${spec.name} play!" else "Roam OFF",
                                    android.widget.Toast.LENGTH_SHORT,
                                ).show()
                            }
                        },
                        modifier = Modifier
                            .testTag("fullscreen_roam_toggle")
                            .semantics { contentDescription = if (roamEnabled) "Disable roaming over apps" else "Enable roaming over apps" },
                    ) {
                        Text(
                            text = if (roamEnabled) "Roam ON" else "Roam",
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
        }

        // 4. Bottom voice-only caption card + Stop button (no keyboard chat bar).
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
