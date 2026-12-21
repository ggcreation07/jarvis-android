package app.shilex.android.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import app.shilex.android.R
import app.shilex.android.assistant.Phase
import app.shilex.android.data.AssistantCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/** Pure math helper driving realistic syllable-accurate anime lip-sync & shape modulation. */
internal object AnimeMouthSync {
    data class MouthFrame(
        val open: Float,
        val jawDropNorm: Float,
        val widthMod: Float,
    )

    /**
     * Returns target mouth-open amount in `[0f, 1f]`.
     * Combines real-time audio [level] (Gemini Live) with a multi-harmonic phonetic syllable cadence
     * including natural consonant closures so speech matches realistic mouth openings rather than
     * staying half-open continuously.
     */
    fun targetOpen(phase: Phase, level: Float, clockSeconds: Float): Float {
        if (phase != Phase.Speaking) return 0f
        val safeLevel = level.coerceIn(0f, 1f)
        val syllable = (sin(clockSeconds * 15.8f) * 0.5f + 0.5f)
        val secondary = (sin(clockSeconds * 8.9f + 1.2f) * 0.5f + 0.5f)
        // Brief consonant/word-boundary closures make talking look genuinely spoken.
        val phraseGate = sin(clockSeconds * 2.4f + 0.4f)
        val breathPause = if (phraseGate < -0.74f) 0.05f else 1f
        val consonantDip = if (sin(clockSeconds * 21.5f) < -0.82f) 0.14f else 1f
        val cadence = ((0.64f * syllable) + (0.36f * secondary)) * breathPause * consonantDip
        val driven = if (safeLevel > 0.05f) {
            val boosted = (safeLevel * 1.35f).coerceIn(0f, 1f)
            (0.18f * cadence + 0.92f * boosted) * (0.30f + 0.70f * syllable) * consonantDip
        } else {
            cadence * 0.98f
        }
        return driven.coerceIn(0f, 1f)
    }

    /** Multi-viseme mouth geometry helper producing natural 'aa'/'oh'/'ee' lip modulation while talking. */
    fun mouthFrame(phase: Phase, mouthOpen: Float, clockSeconds: Float): MouthFrame {
        if (phase != Phase.Speaking || mouthOpen <= 0.04f) {
            return MouthFrame(open = 0f, jawDropNorm = 0f, widthMod = 1f)
        }
        val visemeCycle = sin(clockSeconds * 7.4f + 0.6f) // -1 (rounded 'oo') .. +1 (wider 'aa'/'ee')
        val widthMod = (1f + visemeCycle * 0.08f * mouthOpen).coerceIn(0.88f, 1.12f)
        val jawDropNorm = (mouthOpen * (0.85f + 0.30f * (sin(clockSeconds * 11.2f) * 0.5f + 0.5f))).coerceIn(0f, 1.2f)
        return MouthFrame(open = mouthOpen, jawDropNorm = jawDropNorm, widthMod = widthMod)
    }

    /** Backwards-compatible motion helper used by unit tests. */
    data class AvatarMotion(
        val shiftX: Float,
        val shiftY: Float,
        val scale: Float,
        val tiltDegrees: Float,
    )

    fun idleAndTalkMotion(
        phase: Phase,
        clockSeconds: Float,
        voice: Float,
        mouthOpen: Float,
        energy: Float,
    ): AvatarMotion {
        val p = AnimeMotionEngine.pose(
            phase = phase,
            category = AssistantCategory.Female,
            emotion = AnimeEmotion.Neutral,
            clockSeconds = clockSeconds,
            voice = voice,
            mouthOpen = mouthOpen,
        )
        return AvatarMotion(p.shiftX, p.shiftY, p.scale, p.tiltDegrees)
    }

    /** Closed/idle + open/talking drawable pair for default gender categories. */
    fun framesFor(category: AssistantCategory): Pair<Int, Int> = when (category) {
        AssistantCategory.Female ->
            R.drawable.img_cyber_f_idle_1797774185172 to R.drawable.img_cyber_f_talk_1797774210226
        AssistantCategory.Male ->
            R.drawable.img_cyber_m_idle_1797774187287 to R.drawable.img_cyber_m_talk_1797774209971
    }

    /** Blinking (closed-eyes) drawable resource for default gender categories. */
    fun blinkFrameFor(category: AssistantCategory): Int = when (category) {
        AssistantCategory.Female -> R.drawable.img_cyber_f_blink_1797774209301
        AssistantCategory.Male -> R.drawable.img_cyber_m_blink_1797774210195
    }
}

/**
 * Transparent floating anime assistant avatar with realistic split-rig articulation:
 * - Anchored shoulders & outfit (never rocks the whole body together as a single rigid block)
 * - Independent neck-pivoted head & hair movement + flowing side hair wisps
 * - Very lightweight soft rim aura (zero heavy rings or cluttered neon glow)
 * - Automatic chat-driven facial expressions (Funny, Happy, Sad, Crying, Wow, Thinking, Attentive Listening)
 * - Multi-viseme artifact-free lip-sync & expressive eyebrows/blush/tears
 */
@Composable
fun AnimeTalkingAvatar(
    category: AssistantCategory,
    phase: Phase,
    modifier: Modifier = Modifier,
    characterId: String? = null,
    level: Float = 0f,
    latestReply: String = "",
    latestUserMessage: String = "",
    emotionOverride: AnimeEmotion? = null,
    contentDescription: String? = null,
) {
    val context = LocalContext.current
    val spec = remember(category, characterId) {
        AnimeCharacterCatalog.resolve(category, characterId)
    }

    var assets by remember(spec.id) { mutableStateOf<AnimeCutoutAssets?>(null) }
    LaunchedEffect(spec.id) {
        assets = withContext(Dispatchers.Default) {
            AnimeCutoutProcessor.getOrProcess(
                context = context.applicationContext,
                key = spec.idleRes,
                idleRes = spec.idleRes,
                talkRes = spec.talkRes,
                blinkRes = spec.blinkRes,
            )
        }
    }

    val emotion = emotionOverride ?: remember(latestReply, latestUserMessage, phase) {
        AnimeEmotionDetector.detect(
            latestReply = latestReply,
            phase = phase,
            latestUserMessage = latestUserMessage,
        )
    }
    val glowPalette = remember(category, emotion, spec.id) {
        AnimeMotionEngine.glowColors(
            category = category,
            emotion = emotion,
            neutralPrimary = spec.glowPrimary,
            neutralSecondary = spec.glowSecondary,
        )
    }

    val latestPhase by rememberUpdatedState(phase)
    val latestLevel by rememberUpdatedState(level)
    val latestEmotion by rememberUpdatedState(emotion)
    val latestCategory by rememberUpdatedState(category)

    var clock by remember { mutableFloatStateOf(0f) }
    var voice by remember { mutableFloatStateOf(0f) }
    var mouthOpen by remember { mutableFloatStateOf(0f) }
    var blink by remember { mutableFloatStateOf(0f) }

    // Smooth 60/120fps articulation clock for hair sway, blinking, listening nods, and lip-sync.
    LaunchedEffect(Unit) {
        var lastNs = 0L
        while (true) {
            val frameNs = withFrameNanos { it }
            if (lastNs == 0L) {
                lastNs = frameNs
                continue
            }
            val dt = ((frameNs - lastNs) / 1_000_000_000f).coerceIn(0f, 0.05f)
            lastNs = frameNs
            clock = (clock + dt) % 10_000f

            val curPhase = latestPhase
            val curEmotion = latestEmotion
            val curCat = latestCategory
            val targetV = latestLevel.coerceIn(0f, 1f)
            val targetMouth = AnimeMouthSync.targetOpen(curPhase, targetV, clock)
            val targetBlink = AnimeMotionEngine.blinkAmount(clock, curCat, curEmotion, targetMouth)

            voice += (targetV - voice) * (1f - exp(-13f * dt))
            // Snappier open/close curves eliminate ghosted double-mouth mid-transitions.
            val mouthBlend = if (targetMouth > mouthOpen) 1f - exp(-30f * dt) else 1f - exp(-22f * dt)
            mouthOpen += (targetMouth - mouthOpen) * mouthBlend
            blink += (targetBlink - blink) * (1f - exp(-28f * dt))
        }
    }

    val loaded = assets
    val pose = AnimeMotionEngine.pose(phase, category, emotion, clock, voice, mouthOpen)
    val mouthFrame = AnimeMouthSync.mouthFrame(phase, mouthOpen, clock)

    val semanticsMod = if (contentDescription != null) {
        modifier.semantics { this.contentDescription = contentDescription }
    } else {
        modifier
    }

    Box(
        modifier = semanticsMod.aspectRatio(1f),
        contentAlignment = Alignment.Center,
    ) {
        if (loaded == null) return@Box

        val primaryColor = glowPalette.primary
        val rimGlowFilter = remember(primaryColor) { ColorFilter.tint(primaryColor) }

        Canvas(Modifier.fillMaxSize()) {
            val sidePad = size.width * 0.04f
            val drawW = size.width - sidePad * 2f
            val drawH = size.height * 0.96f
            val topY = (size.height - drawH) * 0.65f

            // Very lightweight ambient rim & soft lower chest mist (subtle, never heavy!).
            val rimAlpha = when (phase) {
                Phase.Listening -> (0.20f + 0.14f * voice).coerceIn(0f, 0.34f)
                Phase.Speaking -> (0.18f + 0.12f * voice).coerceIn(0f, 0.32f)
                Phase.Connecting -> 0.22f
                Phase.Off -> 0.14f
            }
            drawLightweightMist(
                primary = primaryColor,
                secondary = glowPalette.secondary,
                topY = topY,
                drawH = drawH,
                alpha = rimAlpha,
            )

            // Subtle single lightweight contour rim glow behind character.
            val glowSize = IntSize((drawW * 1.03f).roundToInt().coerceAtLeast(1), (drawH * 1.01f).roundToInt().coerceAtLeast(1))
            val glowLeft = sidePad - drawW * 0.015f
            val glowTop = topY - drawH * 0.005f
            drawImage(
                image = loaded.glowMask,
                dstOffset = IntOffset(glowLeft.roundToInt(), (glowTop + pose.torsoShiftY * density).roundToInt()),
                dstSize = glowSize,
                alpha = rimAlpha,
                colorFilter = rimGlowFilter,
            )

            // 1. Anchored torso & shoulders (ONLY tiny chest breathing, ZERO rotation or horizontal sway!).
            val bodyScale = pose.torsoBreathScale
            val bodyLeft = sidePad - drawW * (bodyScale - 1f) * 0.5f
            val bodyTop = topY - drawH * (bodyScale - 1f) * 0.85f + pose.torsoShiftY * density
            val bodyW = drawW * bodyScale
            val bodyH = drawH * bodyScale

            // Draw swaying long back hair tips behind shoulders for long-hair females.
            drawTorsoAndBackHair(
                image = loaded.idle,
                left = bodyLeft,
                top = bodyTop,
                width = bodyW,
                height = bodyH,
                clock = clock,
                spec = spec,
                emotion = emotion,
                voice = voice,
            )

            // 2. Independent neck-pivoted head + face + bangs/hair tufts + facial expressions + lip-sync.
            val neckPivot = Offset(
                x = bodyLeft + bodyW * spec.neckPivotX,
                y = bodyTop + bodyH * spec.neckJointY,
            )
            translate(left = pose.headShiftX * density, top = pose.headNodY * density) {
                rotate(degrees = pose.headTiltDegrees, pivot = neckPivot) {
                    drawHeadRegion(
                        image = loaded.idle,
                        left = bodyLeft,
                        top = bodyTop,
                        width = bodyW,
                        height = bodyH,
                        clock = clock,
                        spec = spec,
                        emotion = emotion,
                        voice = voice,
                    )

                    // Smooth crisp blinking eyes strictly within eyesOverlay box.
                    if (blink > 0.04f && mouthOpen < 0.72f) {
                        drawTightRegion(
                            image = loaded.blink,
                            left = bodyLeft,
                            top = bodyTop,
                            width = bodyW,
                            height = bodyH,
                            leftFrac = spec.eyesOverlay.left,
                            rightFrac = spec.eyesOverlay.right,
                            topFrac = spec.eyesOverlay.top,
                            bottomFrac = spec.eyesOverlay.bottom,
                            alpha = blink.coerceIn(0f, 1f),
                        )
                    }

                    // Crisp multi-viseme lip-synced mouth strictly within mouthOverlay (zero eye/cheek blur!).
                    if (mouthFrame.open > 0.03f) {
                        drawCrispLipSyncMouth(
                            talkImage = loaded.talk,
                            left = bodyLeft,
                            top = bodyTop,
                            width = bodyW,
                            height = bodyH,
                            rect = spec.mouthOverlay,
                            frame = mouthFrame,
                        )
                    }

                    // Realistic expressive brows, warm blush, happy squint & crying tears on head layer!
                    drawRealisticExpressionOverlay(
                        left = bodyLeft,
                        top = bodyTop,
                        width = bodyW,
                        height = bodyH,
                        spec = spec,
                        pose = pose,
                        emotion = emotion,
                        blink = blink,
                        clock = clock,
                    )
                }
            }

            // 3. Re-anchor front collar seam cleanly on top of neck bottom for high-collar characters (Zero neck seam!).
            if (spec.hairLayout == HairLayout.UpperHairTufts || spec.id == "f_star") {
                drawRectRegion(
                    image = loaded.idle,
                    left = bodyLeft,
                    top = bodyTop,
                    width = bodyW,
                    height = bodyH,
                    xStartFrac = 0.25f,
                    xEndFrac = 0.75f,
                    yStartFrac = (spec.neckJointY + 0.008f).coerceAtMost(0.95f),
                    yEndFrac = (spec.neckJointY + 0.14f).coerceAtMost(0.99f),
                    alpha = 1f,
                )
            }

            // 4. Minimal emotion/listening indicators (clean ear pulse when listening, delicate tears/sparks for moods).
            drawLightweightStatusAccents(
                phase = phase,
                emotion = emotion,
                primary = primaryColor,
                secondary = glowPalette.secondary,
                clock = clock,
                voice = voice,
            )
        }
    }
}

/** Very subtle airy haze under the fading chest edge (replaces heavy neon energy rings). */
private fun DrawScope.drawLightweightMist(
    primary: Color,
    secondary: Color,
    topY: Float,
    drawH: Float,
    alpha: Float,
) {
    val cx = size.width / 2f
    val mistY = topY + drawH * 0.70f
    val mistRadius = size.width * 0.36f
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                primary.copy(alpha = (alpha * 0.45f).coerceAtMost(0.18f)),
                secondary.copy(alpha = (alpha * 0.20f).coerceAtMost(0.08f)),
                Color.Transparent,
            ),
            center = Offset(cx, mistY),
            radius = mistRadius,
        ),
        radius = mistRadius,
        center = Offset(cx, mistY),
    )
}

/**
 * Draws the completely steady lower torso, shoulders, and chest from [spec.neckJointY] downward,
 * plus subtle swaying on long outer hair tips where hair extends beside the shoulders.
 */
private fun DrawScope.drawTorsoAndBackHair(
    image: ImageBitmap,
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    clock: Float,
    spec: AnimeCharacterSpec,
    emotion: AnimeEmotion,
    voice: Float,
) {
    val neckY = spec.neckJointY
    when (spec.hairLayout) {
        HairLayout.CyberLeftFlow -> {
            // Left lower flowing hair wing only (x: 0..0.21, y: neckY..0.82) — sleeve stays completely steady.
            drawHairZone(image, left, top, width, height, 0f, 0.21f, neckY, 0.82f, clock + 0.3f, spec.category, emotion, voice, 1f)
            drawRectRegion(image, left, top, width, height, 0.17f, 1f, neckY, 1f, 1f)
            drawRectRegion(image, left, top, width, height, 0f, 0.17f, 0.82f, 1f, 1f)
        }
        HairLayout.SymmetricLongHair -> {
            drawHairZone(image, left, top, width, height, 0f, 0.24f, neckY, 0.72f, clock + 0.2f, spec.category, emotion, voice, 1f)
            drawHairZone(image, left, top, width, height, 0.76f, 1f, neckY, 0.72f, clock + 0.7f, spec.category, emotion, voice, 1f)
            drawRectRegion(image, left, top, width, height, 0.20f, 0.80f, neckY, 1f, 1f)
            drawRectRegion(image, left, top, width, height, 0f, 0.22f, 0.72f, 1f, 1f)
            drawRectRegion(image, left, top, width, height, 0.78f, 1f, 0.72f, 1f, 1f)
        }
        HairLayout.UpperHairTufts -> {
            drawRectRegion(image, left, top, width, height, 0f, 1f, neckY, 1f, 1f)
        }
    }
}

/**
 * Draws the head, bangs, face, and upper hair above [spec.neckJointY] (with a slight collar overlap)
 * inside the independent head-tilt/nod transform so ONLY the head moves while shoulders stay anchored.
 */
private fun DrawScope.drawHeadRegion(
    image: ImageBitmap,
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    clock: Float,
    spec: AnimeCharacterSpec,
    emotion: AnimeEmotion,
    voice: Float,
) {
    val headBottom = (spec.neckJointY + 0.025f).coerceAtMost(0.75f)
    when (spec.hairLayout) {
        HairLayout.CyberLeftFlow -> {
            drawHairZone(image, left, top, width, height, 0f, 0.34f, 0.24f, headBottom, clock, spec.category, emotion, voice, 1f)
            drawRectRegion(image, left, top, width, height, 0f, 1f, 0f, 0.24f, 1f)
            drawRectRegion(image, left, top, width, height, 0.30f, 1f, 0.24f, headBottom, 1f)
        }
        HairLayout.SymmetricLongHair -> {
            drawHairZone(image, left, top, width, height, 0f, 0.30f, 0.22f, headBottom, clock, spec.category, emotion, voice, 1f)
            drawHairZone(image, left, top, width, height, 0.70f, 1f, 0.22f, headBottom, clock + 0.55f, spec.category, emotion, voice, 1f)
            drawRectRegion(image, left, top, width, height, 0f, 1f, 0f, 0.22f, 1f)
            drawRectRegion(image, left, top, width, height, 0.26f, 0.74f, 0.22f, headBottom, 1f)
        }
        HairLayout.UpperHairTufts -> {
            drawHairZone(image, left, top, width, height, 0f, 0.33f, 0f, 0.38f, clock, spec.category, emotion, voice, 1f)
            drawHairZone(image, left, top, width, height, 0.67f, 1f, 0f, 0.38f, clock + 0.6f, spec.category, emotion, voice, 1f)
            drawRectRegion(image, left, top, width, height, 0.28f, 0.72f, 0f, 0.38f, 1f)
            drawRectRegion(image, left, top, width, height, 0f, 1f, 0.38f, headBottom, 1f)
        }
    }
}

/**
 * Renders the open/talking mouth sprite tightly cropped around the lips with crisp viseme width
 * & jaw stretch + snap-threshold alpha so closed lips never ghost behind open speech.
 */
private fun DrawScope.drawCrispLipSyncMouth(
    talkImage: ImageBitmap,
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    rect: MouthOverlayRect,
    frame: AnimeMouthSync.MouthFrame,
) {
    // Boost transition curve so mid-syllables show crisp open lips cleanly instead of a 50% double-line.
    val crispAlpha = (frame.open * 1.45f).coerceIn(0f, 1f)
    val sx = (talkImage.width * rect.left).roundToInt().coerceIn(0, talkImage.width - 1)
    val sxEnd = (talkImage.width * rect.right).roundToInt().coerceIn(sx + 1, talkImage.width)
    val sy = (talkImage.height * rect.top).roundToInt().coerceIn(0, talkImage.height - 1)
    val syEnd = (talkImage.height * rect.bottom).roundToInt().coerceIn(sy + 1, talkImage.height)

    val boxW = width * (rect.right - rect.left)
    val boxH = height * (rect.bottom - rect.top)
    val centerX = left + width * ((rect.left + rect.right) * 0.5f)
    val topAnchoredY = top + height * rect.top

    // Modulate horizontal lip width ('oo' vs 'aa') and subtle vertical jaw stretch without moving nose/chin.
    val scaledW = boxW * frame.widthMod
    val scaledH = boxH * (0.94f + 0.14f * frame.jawDropNorm)
    val dx = (centerX - scaledW * 0.5f).roundToInt()
    val dy = topAnchoredY.roundToInt()

    drawImage(
        image = talkImage,
        srcOffset = IntOffset(sx, sy),
        srcSize = IntSize((sxEnd - sx).coerceAtLeast(1), (syEnd - sy).coerceAtLeast(1)),
        dstOffset = IntOffset(dx, dy),
        dstSize = IntSize(scaledW.roundToInt().coerceAtLeast(1), scaledH.roundToInt().coerceAtLeast(1)),
        alpha = crispAlpha,
    )
}

/**
 * Adds subtle, lifelike anime facial expression overlays calibrated to each character's eye & mouth positions:
 * - Animated eyebrows lifting (Happy/Funny/Surprised/Listening) or angling worriedly (Sad/Crying)
 * - Soft warm cheek blush ovals when happy, laughing, or warmly listening
 * - Gentle joyful eye-corner smile curves during Funny/Happy
 * - Glistening falling teardrops when Crying
 */
private fun DrawScope.drawRealisticExpressionOverlay(
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    spec: AnimeCharacterSpec,
    pose: AnimeMotionEngine.Pose,
    emotion: AnimeEmotion,
    blink: Float,
    clock: Float,
) {
    val eyeY = top + height * spec.eyeY
    val leftEyeX = left + width * spec.leftEyeX
    val rightEyeX = left + width * spec.rightEyeX
    val eyeSpan = abs(rightEyeX - leftEyeX).coerceAtLeast(width * 0.10f)

    // 1. Soft warm cheek blush ovals (gives genuine anime warmth during Happy, Funny, Listening).
    if (pose.blushAlpha > 0.01f) {
        val blushY = eyeY + height * 0.055f
        val blushColor = Color(0xFFFF7AA8)
        listOf(leftEyeX - eyeSpan * 0.10f, rightEyeX + eyeSpan * 0.10f).forEach { bx ->
            val radius = eyeSpan * 0.42f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(blushColor.copy(alpha = pose.blushAlpha), Color.Transparent),
                    center = Offset(bx, blushY),
                    radius = radius,
                ),
                radius = radius,
                center = Offset(bx, blushY),
            )
        }
    }

    // 2. Subtle expressive eyebrow tilt/lift accent when non-Neutral (Sad/Crying furrow, Surprised arch, Funny bounce).
    if (abs(pose.browLift) > 0.18f && blink < 0.7f) {
        val browY = eyeY - height * 0.052f - pose.browLift * height * 0.012f
        val innerDrop = if (pose.browLift < 0f) abs(pose.browLift) * height * 0.014f else 0f
        val outerDrop = if (pose.browLift > 0.4f) -pose.browLift * height * 0.008f else 0f
        val browWidth = eyeSpan * 0.46f
        val browColor = Color(0xFF1F2430).copy(alpha = (abs(pose.browLift) * 0.55f).coerceIn(0f, 0.58f))
        val strokeW = (width * 0.011f).coerceAtLeast(1.4f * density)

        // Left eyebrow
        val leftPath = Path().apply {
            moveTo(leftEyeX - browWidth * 0.55f, browY + outerDrop + innerDrop * 0.5f)
            quadraticTo(leftEyeX, browY - height * 0.010f, leftEyeX + browWidth * 0.5f, browY - innerDrop)
        }
        drawPath(leftPath, color = browColor, style = Stroke(width = strokeW, cap = StrokeCap.Round))

        // Right eyebrow
        val rightPath = Path().apply {
            moveTo(rightEyeX - browWidth * 0.5f, browY - innerDrop)
            quadraticTo(rightEyeX, browY - height * 0.010f, rightEyeX + browWidth * 0.55f, browY + outerDrop + innerDrop * 0.5f)
        }
        drawPath(rightPath, color = browColor, style = Stroke(width = strokeW, cap = StrokeCap.Round))
    }

    // 3. Cheerful squint highlight under eyes when laughing (Funny).
    if (emotion == AnimeEmotion.Funny && blink < 0.5f) {
        val squintColor = Color(0xFF2B2230).copy(alpha = 0.32f)
        val w = eyeSpan * 0.36f
        val sy = eyeY + height * 0.025f
        val strokeW = (width * 0.010f).coerceAtLeast(1.2f * density)
        listOf(leftEyeX, rightEyeX).forEach { ex ->
            val p = Path().apply {
                moveTo(ex - w, sy)
                quadraticTo(ex, sy - height * 0.012f, ex + w, sy)
            }
            drawPath(p, color = squintColor, style = Stroke(width = strokeW, cap = StrokeCap.Round))
        }
    }

    // 4. Delicate glistening teardrops when Crying.
    if (emotion == AnimeEmotion.Crying) {
        drawAnimeTears(leftEyeX, rightEyeX, eyeY, width, height, clock)
    }
}

/** Draws subtle glistening teardrops sliding cleanly down from lower eye corners. */
private fun DrawScope.drawAnimeTears(
    leftEyeX: Float,
    rightEyeX: Float,
    eyeY: Float,
    width: Float,
    height: Float,
    clock: Float,
) {
    listOf(leftEyeX to 0f, rightEyeX to 0.42f).forEach { (ex, offset) ->
        val p = (clock * 0.9f + offset) % 1f
        val dropY = eyeY + height * 0.018f + p * height * 0.11f
        val dropAlpha = if (p < 0.15f) p / 0.15f else (1f - (p - 0.15f) / 0.85f)
        val r = width * 0.014f
        val tearPath = Path().apply {
            moveTo(ex, dropY - r * 1.7f)
            quadraticTo(ex + r * 1.15f, dropY, ex, dropY + r * 1.15f)
            quadraticTo(ex - r * 1.15f, dropY, ex, dropY - r * 1.7f)
            close()
        }
        drawPath(
            path = tearPath,
            color = Color(0xFF7DD3FC).copy(alpha = (dropAlpha * 0.88f).coerceIn(0f, 1f)),
        )
        drawCircle(
            color = Color.White.copy(alpha = (dropAlpha * 0.85f).coerceIn(0f, 1f)),
            radius = r * 0.32f,
            center = Offset(ex - r * 0.22f, dropY - r * 0.18f),
        )
    }
}

/** Very lightweight status accents: subtle listening wave bars near ear when listening, minimal mood cues otherwise. */
private fun DrawScope.drawLightweightStatusAccents(
    phase: Phase,
    emotion: AnimeEmotion,
    primary: Color,
    secondary: Color,
    clock: Float,
    voice: Float,
) {
    val cx = size.width / 2f
    val sideR = size.minDimension * 0.42f
    if (phase == Phase.Listening) {
        // Minimal 3-bar acoustic listening cue on outer side reacting smoothly to user voice.
        val bx = cx + sideR * 0.90f
        val by = size.height * 0.36f
        val barAlpha = (0.35f + 0.45f * voice).coerceIn(0.25f, 0.82f)
        repeat(3) { i ->
            val wave = 0.35f + 0.65f * (sin(clock * 8.2f + i * 1.3f) * 0.5f + 0.5f) * (0.35f + 0.65f * voice)
            val barH = (5f + wave * 12f) * density
            val x = bx + i * 4.5f * density
            drawLine(
                color = primary.copy(alpha = barAlpha),
                start = Offset(x, by - barH * 0.5f),
                end = Offset(x, by + barH * 0.5f),
                strokeWidth = 2.0f * density,
                cap = StrokeCap.Round,
            )
        }
        return
    }

    when (emotion) {
        AnimeEmotion.Funny -> {
            repeat(3) { i ->
                val side = if (i % 2 == 0) -1f else 1f
                val t = (clock * 1.6f + i * 0.45f) % 1f
                val sx = cx + side * sideR * (0.86f + 0.10f * i)
                val sy = size.height * (0.30f + 0.14f * i) - t * 12f * density
                drawFourPointStar(
                    center = Offset(sx, sy),
                    radius = (3.4f + (i % 2) * 1.4f) * density,
                    color = (if (i % 2 == 0) secondary else primary).copy(alpha = (1f - t) * 0.7f),
                )
            }
        }
        AnimeEmotion.Happy -> {
            repeat(2) { i ->
                val side = if (i == 0) -1f else 1f
                val sx = cx + side * sideR * 0.86f
                val sy = size.height * (0.28f + 0.12f * i) + sin(clock * 2.2f + i) * 4f * density
                val twinkle = 0.3f + 0.6f * (sin(clock * 3.4f + i * 1.5f) * 0.5f + 0.5f)
                drawFourPointStar(
                    center = Offset(sx, sy),
                    radius = 3.2f * density,
                    color = primary.copy(alpha = twinkle * 0.68f),
                )
            }
        }
        AnimeEmotion.Sad, AnimeEmotion.Crying -> {
            repeat(3) { i ->
                val side = if (i % 2 == 0) -1f else 1f
                val p = (clock * 0.85f + i * 0.33f) % 1f
                val rx = cx + side * sideR * (0.84f + 0.08f * i)
                val ry = size.height * (0.18f + p * 0.58f)
                drawLine(
                    color = primary.copy(alpha = (1f - p) * 0.42f),
                    start = Offset(rx, ry),
                    end = Offset(rx, ry + 8f * density),
                    strokeWidth = 1.4f * density,
                    cap = StrokeCap.Round,
                )
            }
        }
        AnimeEmotion.Thinking -> {
            repeat(3) { i ->
                val bob = sin(clock * 2.6f + i * 0.9f) * 2.8f * density
                drawCircle(
                    color = primary.copy(alpha = 0.38f + 0.14f * i),
                    radius = (2.2f + i * 1.1f) * density,
                    center = Offset(cx + sideR * (0.76f + i * 0.10f), size.height * (0.30f - i * 0.05f) + bob),
                )
            }
        }
        else -> Unit
    }
}

private fun DrawScope.drawHairZone(
    image: ImageBitmap,
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    xStartFrac: Float,
    xEndFrac: Float,
    yStartFrac: Float,
    yEndFrac: Float,
    clock: Float,
    category: AssistantCategory,
    emotion: AnimeEmotion,
    voice: Float,
    alpha: Float,
) {
    val bands = 10
    val sx = (image.width * xStartFrac).roundToInt().coerceIn(0, image.width - 1)
    val sxEnd = (image.width * xEndFrac).roundToInt().coerceIn(sx + 1, image.width)
    val dxBase = left + width * xStartFrac
    val dw = (width * (xEndFrac - xStartFrac)).roundToInt().coerceAtLeast(1)
    val sizeScale = (width / (220f * density)).coerceIn(0.45f, 1.15f)
    val maxSafeShift = width * 0.025f

    val zoneSrcH = image.height * (yEndFrac - yStartFrac)
    val zoneDstH = height * (yEndFrac - yStartFrac)
    val syBase = image.height * yStartFrac
    val dyBase = top + height * yStartFrac

    for (i in 0 until bands) {
        val localFrac = (i + 0.5f) / bands
        val rowFrac = yStartFrac + localFrac * (yEndFrac - yStartFrac)
        val rawWave = AnimeMotionEngine.hairWaveOffsetDp(rowFrac, clock, category, emotion, voice) * density * sizeScale
        val wavePx = rawWave.coerceIn(-maxSafeShift, maxSafeShift)
        val sy = (syBase + i * (zoneSrcH / bands)).roundToInt().coerceIn(0, image.height - 1)
        val syEnd = (syBase + (i + 1) * (zoneSrcH / bands)).roundToInt().coerceIn(sy + 1, image.height)
        val dy = (dyBase + i * (zoneDstH / bands)).roundToInt()
        val dyEnd = (dyBase + (i + 1) * (zoneDstH / bands)).roundToInt()
        drawImage(
            image = image,
            srcOffset = IntOffset(sx, sy),
            srcSize = IntSize((sxEnd - sx).coerceAtLeast(1), (syEnd - sy).coerceAtLeast(1)),
            dstOffset = IntOffset((dxBase + wavePx).roundToInt(), dy),
            dstSize = IntSize(dw, (dyEnd - dy + 1).coerceAtLeast(1)),
            alpha = alpha,
        )
    }
}

private fun DrawScope.drawRectRegion(
    image: ImageBitmap,
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    xStartFrac: Float,
    xEndFrac: Float,
    yStartFrac: Float,
    yEndFrac: Float,
    alpha: Float,
) {
    val sx = (image.width * xStartFrac).roundToInt().coerceIn(0, image.width - 1)
    val sxEnd = (image.width * xEndFrac).roundToInt().coerceIn(sx + 1, image.width)
    val sy = (image.height * yStartFrac).roundToInt().coerceIn(0, image.height - 1)
    val syEnd = (image.height * yEndFrac).roundToInt().coerceIn(sy + 1, image.height)
    val dx = (left + width * xStartFrac).roundToInt()
    val dxEnd = (left + width * xEndFrac).roundToInt()
    val dy = (top + height * yStartFrac).roundToInt()
    val dyEnd = (top + height * yEndFrac).roundToInt()
    drawImage(
        image = image,
        srcOffset = IntOffset(sx, sy),
        srcSize = IntSize((sxEnd - sx).coerceAtLeast(1), (syEnd - sy).coerceAtLeast(1)),
        dstOffset = IntOffset(dx, dy),
        dstSize = IntSize((dxEnd - dx).coerceAtLeast(1), (dyEnd - dy).coerceAtLeast(1)),
        alpha = alpha,
    )
}

private fun DrawScope.drawTightRegion(
    image: ImageBitmap,
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    leftFrac: Float,
    rightFrac: Float,
    topFrac: Float,
    bottomFrac: Float,
    alpha: Float,
) {
    drawRectRegion(image, left, top, width, height, leftFrac, rightFrac, topFrac, bottomFrac, alpha)
}

private fun DrawScope.drawFourPointStar(center: Offset, radius: Float, color: Color) {
    val inner = radius * 0.32f
    val path = Path().apply {
        moveTo(center.x, center.y - radius)
        lineTo(center.x + inner, center.y - inner)
        lineTo(center.x + radius, center.y)
        lineTo(center.x + inner, center.y + inner)
        lineTo(center.x, center.y + radius)
        lineTo(center.x - inner, center.y + inner)
        lineTo(center.x - radius, center.y)
        lineTo(center.x - inner, center.y - inner)
        close()
    }
    drawPath(path, color = color)
}
