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
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/** Pure math helper driving natural anime mouth lip-sync & cutout frame mapping. */
internal object AnimeMouthSync {
    /**
     * Returns target mouth-open amount in `[0f, 1f]`.
     * Combines real-time audio [level] (Gemini Live) with a gentle natural syllable cadence so
     * local TTS replies (where live amplitude may be 0) still animate smoothly as if talking.
     */
    fun targetOpen(phase: Phase, level: Float, clockSeconds: Float): Float {
        if (phase != Phase.Speaking) return 0f
        val safeLevel = level.coerceIn(0f, 1f)
        val wavePrimary = (sin(clockSeconds * 16.5f) * 0.5f + 0.5f)
        val waveAccent = (sin(clockSeconds * 9.3f + 1.1f) * 0.5f + 0.5f)
        val breathPause = if (sin(clockSeconds * 2.1f) < -0.78f) 0.15f else 1f
        val cadence = ((0.62f * wavePrimary) + (0.38f * waveAccent)) * breathPause
        val driven = if (safeLevel > 0.06f) {
            (0.25f * cadence + 0.95f * safeLevel) * (0.45f + 0.55f * wavePrimary)
        } else {
            cadence * 0.95f
        }
        return driven.coerceIn(0f, 1f)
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

    /** Closed/idle + open/talking drawable pair for a gender category. */
    fun framesFor(category: AssistantCategory): Pair<Int, Int> = when (category) {
        AssistantCategory.Female ->
            R.drawable.img_cyber_f_idle_1797774185172 to R.drawable.img_cyber_f_talk_1797774210226
        AssistantCategory.Male ->
            R.drawable.img_cyber_m_idle_1797774187287 to R.drawable.img_cyber_m_talk_1797774209971
    }

    /** Blinking (closed-eyes) drawable resource for a gender category. */
    fun blinkFrameFor(category: AssistantCategory): Int = when (category) {
        AssistantCategory.Female -> R.drawable.img_cyber_f_blink_1797774209301
        AssistantCategory.Male -> R.drawable.img_cyber_m_blink_1797774210195
    }
}

/**
 * Pure transparent floating anime character with NO background box or circle:
 * - Soft contour-hugging side glow matched to gender & active emotion
 * - Breeze-swayed hair wave (strong flowing wave for Female, crisp subtle tuft motion for Male)
 * - Real eye-blinking & live voice-synced mouth lip-sync
 * - Expressive gender-specific neck tilt / head nod & emotion FX (Funny, Happy, Sad, Crying, Wow, Thinking)
 */
@Composable
fun AnimeTalkingAvatar(
    category: AssistantCategory,
    phase: Phase,
    modifier: Modifier = Modifier,
    characterId: String? = null,
    level: Float = 0f,
    latestReply: String = "",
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

    val emotion = emotionOverride ?: remember(latestReply, phase) {
        AnimeEmotionDetector.detect(latestReply, phase)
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

    // Always-alive 60/120fps motion clock: hair breeze, eye blink, neck tilt, breathing & mood FX.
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

            voice += (targetV - voice) * (1f - exp(-12f * dt))
            val mouthBlend = if (targetMouth > mouthOpen) 1f - exp(-26f * dt) else 1f - exp(-18f * dt)
            mouthOpen += (targetMouth - mouthOpen) * mouthBlend
            blink += (targetBlink - blink) * (1f - exp(-28f * dt))
        }
    }

    val loaded = assets
    val pose = AnimeMotionEngine.pose(phase, category, emotion, clock, voice, mouthOpen)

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
        val secondaryColor = glowPalette.secondary
        val leftGlowFilter = remember(primaryColor) { ColorFilter.tint(primaryColor) }
        val rightGlowFilter = remember(secondaryColor) { ColorFilter.tint(secondaryColor) }
        val coreGlowFilter = remember(primaryColor) { ColorFilter.tint(primaryColor.copy(alpha = 0.92f)) }

        Canvas(Modifier.fillMaxSize()) {
            val sidePad = size.width * 0.04f
            val drawW = size.width - sidePad * 2f
            val drawH = size.height * 0.96f
            val topY = (size.height - drawH) * 0.65f
            val pivot = Offset(size.width / 2f, topY + drawH * 0.74f)
            val breathePulse = (sin(clock * 2.1f) * 0.5f + 0.5f)
            val glowAlpha = (0.48f + 0.16f * breathePulse + 0.22f * voice + 0.12f * mouthOpen).coerceIn(0f, 0.90f)

            // 1. Soft swirling back aura + dreamy bottom mist wrapping right below the chest.
            drawBottomMistAndBackRibbon(
                primary = primaryColor,
                secondary = secondaryColor,
                clock = clock,
                voice = voice,
                topY = topY,
                drawH = drawH,
            )

            // Silhouette halo hugging hair, shoulders, and upper chest.
            val glowSize = IntSize((drawW * 1.06f).roundToInt().coerceAtLeast(1), (drawH * 1.03f).roundToInt().coerceAtLeast(1))
            val glowCenterLeft = sidePad - drawW * 0.03f
            val glowTop = topY - drawH * 0.015f

            translate(left = pose.shiftX * density, top = pose.shiftY * density) {
                rotate(degrees = pose.tiltDegrees, pivot = pivot) {
                    // Tight luminous rim + fanned left/right glow halo.
                    drawImage(
                        image = loaded.glowMask,
                        dstOffset = IntOffset((glowCenterLeft - drawW * 0.045f).roundToInt(), glowTop.roundToInt()),
                        dstSize = glowSize,
                        alpha = glowAlpha * 0.72f,
                        colorFilter = leftGlowFilter,
                    )
                    drawImage(
                        image = loaded.glowMask,
                        dstOffset = IntOffset((glowCenterLeft + drawW * 0.045f).roundToInt(), glowTop.roundToInt()),
                        dstSize = glowSize,
                        alpha = glowAlpha * 0.65f,
                        colorFilter = rightGlowFilter,
                    )
                    drawImage(
                        image = loaded.glowMask,
                        dstOffset = IntOffset(glowCenterLeft.roundToInt(), glowTop.roundToInt()),
                        dstSize = glowSize,
                        alpha = glowAlpha * 0.88f,
                        colorFilter = coreGlowFilter,
                    )

                    // 2. Grounded breathing anchored right below the chest so the character never looks floating.
                    val scaleOffsetX = drawW * (pose.scale - 1f) * 0.5f
                    val scaleOffsetY = drawH * (pose.scale - 1f) * 0.74f
                    val baseLeft = sidePad - scaleOffsetX
                    val baseTop = topY - scaleOffsetY
                    val scaledW = drawW * pose.scale
                    val scaledH = drawH * pose.scale

                    drawGroundedCharacterSprite(
                        image = loaded.idle,
                        left = baseLeft,
                        top = baseTop,
                        width = scaledW,
                        height = scaledH,
                        clock = clock,
                        spec = spec,
                        emotion = emotion,
                        voice = voice,
                        alpha = 1f,
                    )

                    // Crisp unshifted center face overlay for blinking eyes & lip-synced mouth.
                    if (blink > 0.04f && mouthOpen < 0.72f) {
                        drawFaceOverlay(
                            image = loaded.blink,
                            left = baseLeft,
                            top = baseTop,
                            width = scaledW,
                            height = scaledH,
                            rect = spec.faceOverlay,
                            alpha = blink.coerceIn(0f, 1f),
                        )
                    }

                    if (mouthOpen > 0.02f) {
                        drawFaceOverlay(
                            image = loaded.talk,
                            left = baseLeft,
                            top = baseTop,
                            width = scaledW,
                            height = scaledH,
                            rect = spec.faceOverlay,
                            alpha = mouthOpen.coerceIn(0f, 1f),
                        )
                    }

                    // 3. Delicate crying tear drops sliding smoothly under the character's exact eyes.
                    if (emotion == AnimeEmotion.Crying) {
                        drawAnimeTears(
                            left = baseLeft,
                            top = baseTop,
                            width = scaledW,
                            height = scaledH,
                            clock = clock,
                            spec = spec,
                        )
                    }
                }
            }

            // 4. Translucent swirling cyan/lavender energy ribbon wrapping the lower waist in front.
            drawFrontEnergySwirl(
                primary = primaryColor,
                secondary = secondaryColor,
                clock = clock,
                voice = voice,
                topY = topY,
                drawH = drawH,
            )

            // 5. Transparent emotion-matched side accent sparkles & drifting cyan light motes.
            drawEmotionSideFx(
                emotion = emotion,
                primary = primaryColor,
                secondary = secondaryColor,
                clock = clock,
                voice = voice,
                phase = phase,
            )
        }
    }
}

/** Draws the soft luminous mist pool under the waist + back arc of the glowing cyan energy ribbon. */
private fun DrawScope.drawBottomMistAndBackRibbon(
    primary: Color,
    secondary: Color,
    clock: Float,
    voice: Float,
    topY: Float,
    drawH: Float,
) {
    val cx = size.width / 2f
    val mistY = topY + drawH * 0.67f
    val mistRadius = size.width * 0.45f
    val pulse = 0.86f + 0.14f * sin(clock * 2.0f) + 0.14f * voice

    // Soft glowing bottom haze melting the chest fade seamlessly into air.
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                primary.copy(alpha = (0.30f * pulse).coerceAtMost(0.46f)),
                secondary.copy(alpha = (0.14f * pulse).coerceAtMost(0.24f)),
                Color.Transparent,
            ),
            center = Offset(cx, mistY),
            radius = mistRadius,
        ),
        radius = mistRadius,
        center = Offset(cx, mistY),
    )

    // Back arc curving softly behind the character just below the chest.
    val sway = sin(clock * 1.4f) * size.height * 0.011f
    val backPath = Path().apply {
        moveTo(size.width * 0.10f, topY + drawH * 0.63f + sway)
        cubicTo(
            size.width * 0.30f, topY + drawH * 0.53f - sway,
            size.width * 0.72f, topY + drawH * 0.53f + sway,
            size.width * 0.90f, topY + drawH * 0.61f - sway,
        )
    }
    drawPath(
        path = backPath,
        color = primary.copy(alpha = (0.16f + 0.10f * voice).coerceAtMost(0.32f)),
        style = Stroke(width = 10f * density, cap = StrokeCap.Round),
    )
}

/** Draws silky glowing energy ribbons swirling gently right below the chest + floating light motes. */
private fun DrawScope.drawFrontEnergySwirl(
    primary: Color,
    secondary: Color,
    clock: Float,
    voice: Float,
    topY: Float,
    drawH: Float,
) {
    val sway = sin(clock * 1.55f) * size.height * 0.012f
    val shimmer = 0.76f + 0.24f * (sin(clock * 2.7f) * 0.5f + 0.5f)
    val energyAlpha = (shimmer * (0.48f + 0.24f * voice)).coerceIn(0f, 0.85f)

    val outerRibbon = Path().apply {
        moveTo(size.width * 0.11f, topY + drawH * 0.62f + sway)
        cubicTo(
            size.width * 0.24f, topY + drawH * 0.77f + sway * 0.5f,
            size.width * 0.74f, topY + drawH * 0.76f - sway * 0.6f,
            size.width * 0.89f, topY + drawH * 0.60f - sway,
        )
    }
    // Wide misty outer ribbon glow.
    drawPath(
        path = outerRibbon,
        brush = Brush.horizontalGradient(
            colors = listOf(
                Color.Transparent,
                primary.copy(alpha = energyAlpha * 0.42f),
                secondary.copy(alpha = energyAlpha * 0.34f),
                primary.copy(alpha = energyAlpha * 0.46f),
                Color.Transparent,
            ),
        ),
        style = Stroke(width = 13f * density, cap = StrokeCap.Round),
    )
    // Bright thin glowing core highlight.
    drawPath(
        path = outerRibbon,
        brush = Brush.horizontalGradient(
            colors = listOf(
                Color.Transparent,
                Color.White.copy(alpha = energyAlpha * 0.45f),
                primary.copy(alpha = energyAlpha * 0.78f),
                Color.White.copy(alpha = energyAlpha * 0.38f),
                Color.Transparent,
            ),
        ),
        style = Stroke(width = 2.5f * density, cap = StrokeCap.Round),
    )

    // Delicate floating secondary wisp slightly offset.
    val innerRibbon = Path().apply {
        moveTo(size.width * 0.19f, topY + drawH * 0.66f - sway * 0.7f)
        cubicTo(
            size.width * 0.38f, topY + drawH * 0.75f + sway * 0.4f,
            size.width * 0.66f, topY + drawH * 0.74f - sway * 0.4f,
            size.width * 0.84f, topY + drawH * 0.64f + sway * 0.5f,
        )
    }
    drawPath(
        path = innerRibbon,
        brush = Brush.horizontalGradient(
            colors = listOf(
                Color.Transparent,
                primary.copy(alpha = energyAlpha * 0.28f),
                Color.White.copy(alpha = energyAlpha * 0.24f),
                secondary.copy(alpha = energyAlpha * 0.26f),
                Color.Transparent,
            ),
        ),
        style = Stroke(width = 5.5f * density, cap = StrokeCap.Round),
    )

    // Soft floating light motes drifting along the chest mist.
    repeat(6) { i ->
        val p = (clock * 0.28f + i * 0.17f) % 1f
        val mx = size.width * (0.14f + 0.72f * p)
        val waveY = sin(p * PI.toFloat()) * drawH * 0.09f
        val my = topY + drawH * 0.63f + waveY + sin(clock * 2.4f + i * 1.3f) * 5f * density
        val mAlpha = (sin(p * PI.toFloat()) * energyAlpha * 0.9f).coerceIn(0f, 0.92f)
        val r = (1.6f + (i % 3) * 0.9f) * density
        drawCircle(color = primary.copy(alpha = mAlpha * 0.55f), radius = r * 2.1f, center = Offset(mx, my))
        drawCircle(color = Color.White.copy(alpha = mAlpha * 0.9f), radius = r * 0.85f, center = Offset(mx, my))
    }
}

/**
 * Draws each gender cutout with ZERO sleeve/shoulder wobble:
 * - Female: only her long LEFT flowing hair tips ripple in the breeze while face, headset,
 *   hand, raised sleeve, and torso remain 100% solid and sharp.
 * - Male: only his UPPER left/right hair tufts stir gently while face, collar, shoulders,
 *   and jacket stay 100% rock-steady.
 */
private fun DrawScope.drawGroundedCharacterSprite(
    image: ImageBitmap,
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    clock: Float,
    spec: AnimeCharacterSpec,
    emotion: AnimeEmotion,
    voice: Float,
    alpha: Float,
) {
    when (spec.hairLayout) {
        HairLayout.CyberLeftFlow -> {
            // Upper flowing lavender hair behind left shoulder (y: 0.25..0.56, x: 0..0.34).
            drawHairZone(image, left, top, width, height, 0f, 0.34f, 0.25f, 0.56f, clock, spec.category, emotion, voice, alpha)
            // Lower flowing outer hair tips ONLY (y: 0.56..0.80, x: 0..0.20, safely clear of sleeve).
            drawHairZone(image, left, top, width, height, 0f, 0.20f, 0.56f, 0.80f, clock + 0.35f, spec.category, emotion, voice, alpha)
            // Solid crisp upper crown/headset band (y: 0..0.25).
            drawRectRegion(image, left, top, width, height, 0f, 1f, 0f, 0.25f, alpha)
            // Solid crisp center face, neck, hand, torso & right sleeve (y: 0.25..0.56, x: 0.30..1).
            drawRectRegion(image, left, top, width, height, 0.30f, 1f, 0.25f, 0.56f, alpha)
            // Solid crisp jacket, sleeves & chest (y: 0.56..1, x: 0.17..1).
            drawRectRegion(image, left, top, width, height, 0.17f, 1f, 0.56f, 1f, alpha)
            // Lower far-left corner below hair tips (y: 0.80..1, x: 0..0.17).
            drawRectRegion(image, left, top, width, height, 0f, 0.17f, 0.80f, 1f, alpha)
        }
        HairLayout.SymmetricLongHair -> {
            // Symmetrical flowing side hair wings (y: 0.22..0.60, safely above cardigan/hoodie/capelet shoulders).
            drawHairZone(image, left, top, width, height, 0f, 0.31f, 0.22f, 0.60f, clock, spec.category, emotion, voice, alpha)
            drawHairZone(image, left, top, width, height, 0.69f, 1f, 0.22f, 0.60f, clock + 0.6f, spec.category, emotion, voice, alpha)
            // Solid crisp crown (y: 0..0.22).
            drawRectRegion(image, left, top, width, height, 0f, 1f, 0f, 0.22f, alpha)
            // Solid crisp center face & neck (y: 0.22..0.60, x: 0.27..0.73).
            drawRectRegion(image, left, top, width, height, 0.27f, 0.73f, 0.22f, 0.60f, alpha)
            // Solid crisp shoulders & upper chest (y: 0.60..1).
            drawRectRegion(image, left, top, width, height, 0f, 1f, 0.60f, 1f, alpha)
        }
        HairLayout.UpperHairTufts -> {
            // Male: upper windswept left & right hair tufts only (y: 0..0.40).
            drawHairZone(image, left, top, width, height, 0f, 0.34f, 0f, 0.40f, clock, spec.category, emotion, voice, alpha)
            drawHairZone(image, left, top, width, height, 0.66f, 1f, 0f, 0.40f, clock + 0.6f, spec.category, emotion, voice, alpha)
            // Steady crisp head center & headset (y: 0..0.40, x: 0.29..0.71).
            drawRectRegion(image, left, top, width, height, 0.29f, 0.71f, 0f, 0.40f, alpha)
            // Steady crisp lower face, collar, shoulders, and full outfit (y: 0.40..1).
            drawRectRegion(image, left, top, width, height, 0f, 1f, 0.40f, 1f, alpha)
        }
    }
}

/** Slices a single hair zone horizontally so strands flutter naturally without wobbling clothing. */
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

/** Draws a crisp unshifted rectangular region of the sprite. */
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

/** Draws blink/talk overlays strictly over the steady center face so nothing outside ever shifts. */
private fun DrawScope.drawFaceOverlay(
    image: ImageBitmap,
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    rect: FaceOverlayRect,
    alpha: Float,
) {
    drawRectRegion(image, left, top, width, height, rect.left, rect.right, rect.top, rect.bottom, alpha)
}

/** Draws subtle glistening anime teardrops sliding down from both lower eye corners. */
private fun DrawScope.drawAnimeTears(
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    clock: Float,
    spec: AnimeCharacterSpec,
) {
    val eyeY = top + height * spec.eyeY
    val leftEyeX = left + width * spec.leftEyeX
    val rightEyeX = left + width * spec.rightEyeX

    listOf(leftEyeX to 0f, rightEyeX to 0.42f).forEach { (ex, offset) ->
        val p = (clock * 0.9f + offset) % 1f
        val dropY = eyeY + p * height * 0.14f
        val dropAlpha = if (p < 0.15f) p / 0.15f else (1f - (p - 0.15f) / 0.85f)
        val r = width * 0.015f
        val tearPath = Path().apply {
            moveTo(ex, dropY - r * 1.8f)
            quadraticTo(ex + r * 1.2f, dropY, ex, dropY + r * 1.2f)
            quadraticTo(ex - r * 1.2f, dropY, ex, dropY - r * 1.8f)
            close()
        }
        drawPath(
            path = tearPath,
            color = Color(0xFF7DD3FC).copy(alpha = (dropAlpha * 0.88f).coerceIn(0f, 1f)),
        )
        drawCircle(
            color = Color.White.copy(alpha = (dropAlpha * 0.85f).coerceIn(0f, 1f)),
            radius = r * 0.35f,
            center = Offset(ex - r * 0.25f, dropY - r * 0.2f),
        )
    }
}

/** Transparent floating side particles reflecting emotion without putting any backdrop behind the character. */
private fun DrawScope.drawEmotionSideFx(
    emotion: AnimeEmotion,
    primary: Color,
    secondary: Color,
    clock: Float,
    voice: Float,
    phase: Phase,
) {
    val cx = size.width / 2f
    val sideR = size.minDimension * 0.42f
    when (emotion) {
        AnimeEmotion.Funny -> {
            // Playful bouncing laugh sparkles on left/right sides.
            repeat(6) { i ->
                val side = if (i % 2 == 0) -1f else 1f
                val t = (clock * 1.8f + i * 0.65f) % 1f
                val sx = cx + side * sideR * (0.82f + 0.18f * (i / 2))
                val sy = size.height * (0.28f + 0.18f * (i % 3)) - t * 18f * density
                val alpha = (1f - t) * 0.9f
                drawFourPointStar(
                    center = Offset(sx, sy),
                    radius = (4.5f + (i % 2) * 2.5f) * density,
                    color = (if (i % 2 == 0) secondary else primary).copy(alpha = alpha),
                )
            }
        }
        AnimeEmotion.Happy -> {
            repeat(5) { i ->
                val side = if (i % 2 == 0) -1f else 1f
                val sx = cx + side * sideR * (0.78f + 0.18f * sin(clock + i))
                val sy = size.height * (0.22f + 0.14f * i) + sin(clock * 2.3f + i) * 6f * density
                val twinkle = 0.4f + 0.6f * (sin(clock * 3.8f + i * 1.5f) * 0.5f + 0.5f)
                drawFourPointStar(
                    center = Offset(sx, sy),
                    radius = 4.2f * density,
                    color = (if (i % 2 == 0) Color.White else primary).copy(alpha = twinkle * 0.85f),
                )
            }
        }
        AnimeEmotion.Sad, AnimeEmotion.Crying -> {
            // Faint vertical blue shimmer streaks on outer edges.
            repeat(6) { i ->
                val side = if (i % 2 == 0) -1f else 1f
                val p = (clock * 0.95f + i * 0.37f) % 1f
                val rx = cx + side * sideR * (0.78f + 0.15f * (i % 3))
                val ry = size.height * (0.12f + p * 0.72f)
                drawLine(
                    color = primary.copy(alpha = (1f - p) * 0.55f),
                    start = Offset(rx, ry),
                    end = Offset(rx, ry + 11f * density),
                    strokeWidth = 1.6f * density,
                    cap = StrokeCap.Round,
                )
            }
        }
        AnimeEmotion.Surprised -> {
            // Crisp radiating exclamation ticks around top-left and top-right.
            listOf(-1f, 1f).forEach { side ->
                val bx = cx + side * sideR * 0.84f
                val by = size.height * 0.24f
                val pulse = 1f + 0.18f * sin(clock * 11f)
                repeat(3) { j ->
                    val ang = (if (side > 0) -45f else -135f) + (j - 1) * 28f
                    val rad = ang * (PI / 180f).toFloat()
                    val r1 = 6f * density * pulse
                    val r2 = 15f * density * pulse
                    drawLine(
                        color = secondary.copy(alpha = 0.85f),
                        start = Offset(bx + cos(rad) * r1, by + sin(rad) * r1),
                        end = Offset(bx + cos(rad) * r2, by + sin(rad) * r2),
                        strokeWidth = 2.2f * density,
                        cap = StrokeCap.Round,
                    )
                }
            }
        }
        AnimeEmotion.Thinking -> {
            // Soft floating thought dots rising gently from top-right.
            repeat(3) { i ->
                val bob = sin(clock * 2.8f + i * 0.9f) * 3.5f * density
                drawCircle(
                    color = primary.copy(alpha = 0.48f + 0.18f * i),
                    radius = (2.6f + i * 1.4f) * density,
                    center = Offset(cx + sideR * (0.70f + i * 0.12f), size.height * (0.28f - i * 0.06f) + bob),
                )
            }
        }
        AnimeEmotion.Neutral -> {
            // Subtle drifting side sparkles so even standby glows delicately without clutter.
            val activeBoost = if (phase == Phase.Speaking) 1.3f else 0.85f
            repeat(4) { i ->
                val side = if (i % 2 == 0) -1f else 1f
                val ang = clock * 0.5f + i * 1.6f
                val sx = cx + side * sideR * (0.82f + 0.12f * sin(ang))
                val sy = size.height * (0.26f + 0.18f * i) + cos(ang) * 5f * density
                val tw = (0.3f + 0.7f * (sin(clock * 2.8f + i * 1.9f) * 0.5f + 0.5f)) * activeBoost
                drawCircle(
                    color = (if (i % 2 == 0) Color.White else primary).copy(alpha = (0.55f * tw + 0.2f * voice).coerceAtMost(0.9f)),
                    radius = (1.8f + (i % 2) * 0.9f) * density,
                    center = Offset(sx, sy),
                )
            }
        }
    }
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
