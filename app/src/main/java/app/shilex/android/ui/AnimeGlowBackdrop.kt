package app.shilex.android.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import app.shilex.android.assistant.Phase
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Lightweight 60 fps animated colorful gradient & glow backdrop (GIF-like smooth looping motion)
 * keyed to the active anime character's palette. Uses zero heavy GIF assets so RAM stays low.
 *
 * - Set [transparentOverlay] = `true` on floating windows (`FloatingOrb`, `AssistActivity` dock)
 *   so only a soft luminous character aura renders and underlying apps remain fully clear.
 */
@Composable
fun AnimeGlowBackdrop(
    primaryGlow: Color,
    secondaryGlow: Color,
    accentGlow: Color,
    gradientTop: Color,
    gradientMid: Color,
    gradientBottom: Color,
    phase: Phase,
    modifier: Modifier = Modifier,
    transparentOverlay: Boolean = false,
    showFloorShadow: Boolean = false,
    floorShadowScale: Float = 1f,
    floorShadowAlpha: Float = 1f,
) {
    val transition = rememberInfiniteTransition(label = "anime_glow_backdrop")
    val drift by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 12_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "glow_drift",
    )
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4_200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "glow_pulse",
    )

    val phaseEnergy = when (phase) {
        Phase.Speaking -> 1.0f
        Phase.Listening -> 0.85f
        Phase.Connecting -> 0.72f
        Phase.Off -> 0.56f
    }

    // Playful iridescent companion tones blended smoothly into the character's base palette.
    val jadeOrMint = lerp(primaryGlow, Color(0xFF42F5B3), 0.35f)
    val coralOrPink = lerp(secondaryGlow, Color(0xFFFF79C6), 0.38f)
    val cyanOrViolet = lerp(accentGlow, Color(0xFF7B8CFF), 0.42f)

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val minDim = minOf(w, h)
        val maxDim = maxOf(w, h)
        val breathe = 0.5f + 0.5f * sin(pulse)

        if (!transparentOverlay) {
            val topShift = lerp(gradientTop, cyanOrViolet.copy(alpha = 1f), 0.14f + 0.08f * sin(drift))
            val midShift = lerp(gradientMid, jadeOrMint.copy(alpha = 1f), 0.12f + 0.07f * cos(drift * 0.9f))
            val botShift = lerp(gradientBottom, coralOrPink.copy(alpha = 1f), 0.14f + 0.08f * sin(drift + 1.4f))
            drawRect(
                brush = Brush.verticalGradient(
                    colorStops = arrayOf(
                        0.0f to topShift,
                        0.48f to midShift,
                        1.0f to botShift,
                    ),
                ),
            )
        }

        // Drifting luminous gradient orbs (GIF-like colorful living motion)
        val poolA = Offset(
            x = w * (0.28f + 0.18f * sin(drift)),
            y = h * (0.26f + 0.10f * cos(drift * 0.8f)),
        )
        val poolB = Offset(
            x = w * (0.74f + 0.15f * cos(drift * 0.9f + 0.8f)),
            y = h * (0.64f + 0.10f * sin(drift * 1.1f)),
        )
        val poolC = Offset(
            x = w * (0.52f + 0.12f * sin(drift * 1.3f + 2.2f)),
            y = h * (0.44f + 0.08f * cos(drift * 0.7f)),
        )
        val rA = maxDim * (if (transparentOverlay) 0.52f else 0.58f) * (0.94f + 0.10f * breathe)
        val rB = maxDim * (if (transparentOverlay) 0.46f else 0.52f)
        val alphaScale = if (transparentOverlay) 0.24f * phaseEnergy else 0.34f * phaseEnergy
        val blend = if (transparentOverlay) BlendMode.SrcOver else BlendMode.Screen

        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0.0f to jadeOrMint.copy(alpha = alphaScale * 1.05f),
                    0.50f to primaryGlow.copy(alpha = alphaScale * 0.35f),
                    1.0f to Color.Transparent,
                ),
                center = poolA,
                radius = rA,
            ),
            radius = rA,
            center = poolA,
            blendMode = blend,
        )
        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0.0f to coralOrPink.copy(alpha = alphaScale * 0.92f),
                    0.52f to secondaryGlow.copy(alpha = alphaScale * 0.28f),
                    1.0f to Color.Transparent,
                ),
                center = poolB,
                radius = rB,
            ),
            radius = rB,
            center = poolB,
            blendMode = blend,
        )
        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0.0f to cyanOrViolet.copy(alpha = alphaScale * (0.55f + 0.22f * breathe)),
                    0.55f to accentGlow.copy(alpha = alphaScale * 0.18f),
                    1.0f to Color.Transparent,
                ),
                center = poolC,
                radius = minDim * (0.58f + 0.06f * breathe),
            ),
            radius = minDim * (0.58f + 0.06f * breathe),
            center = poolC,
            blendMode = blend,
        )

        // Soft glowing aura ring framing Mina behind the character
        val ringCenter = Offset(w * 0.5f, h * if (transparentOverlay) 0.48f else 0.44f)
        val ringRadius = minDim * (0.34f + 0.025f * breathe)
        drawCircle(
            brush = Brush.sweepGradient(
                colors = listOf(jadeOrMint, cyanOrViolet, coralOrPink, jadeOrMint),
                center = ringCenter,
            ),
            radius = ringRadius,
            center = ringCenter,
            alpha = (if (transparentOverlay) 0.14f else 0.20f) * phaseEnergy,
            style = Stroke(width = (minDim * 0.012f).coerceIn(1.5f, 4.5f)),
        )

        // Floating bokeh / sparkle motes gently rising & twinkling
        val moteCount = if (transparentOverlay) 7 else 14
        for (i in 0 until moteCount) {
            val seed = i * 1.91f
            val cycle = ((drift / (2f * PI.toFloat())) + i * 0.137f) % 1f
            val xNorm = (0.12f + ((i * 0.29f + 0.11f) % 0.76f)) + 0.05f * sin(drift * 1.2f + seed)
            val yNorm = 0.92f - cycle * 0.84f
            val twinkle = (0.35f + 0.65f * sin(pulse * 1.5f + seed)).coerceIn(0f, 1f)
            val radius = (minDim * (0.008f + (i % 3) * 0.005f)).coerceIn(2f, 8.5f)
            val moteColor = when (i % 3) {
                0 -> jadeOrMint
                1 -> coralOrPink
                else -> cyanOrViolet
            }
            val pos = Offset(w * xNorm, h * yNorm)
            drawCircle(
                color = moteColor.copy(alpha = twinkle * (if (transparentOverlay) 0.34f else 0.48f) * phaseEnergy),
                radius = radius * 1.9f,
                center = pos,
                blendMode = blend,
            )
            drawCircle(
                color = Color.White.copy(alpha = twinkle * (if (transparentOverlay) 0.48f else 0.72f) * phaseEnergy),
                radius = radius * 0.55f,
                center = pos,
            )
        }

        if (showFloorShadow) {
            val floorCenter = Offset(w * 0.5f, h * 0.83f)
            drawOval(
                brush = Brush.radialGradient(
                    colorStops = arrayOf(
                        0.0f to Color.Black.copy(alpha = 0.36f * floorShadowAlpha),
                        0.50f to jadeOrMint.copy(alpha = 0.20f * floorShadowAlpha),
                        1.0f to Color.Transparent,
                    ),
                    center = floorCenter,
                    radius = w * 0.38f * floorShadowScale,
                ),
                topLeft = Offset(floorCenter.x - w * 0.36f, floorCenter.y - 34f),
                size = androidx.compose.ui.geometry.Size(w * 0.72f, 68f),
            )
        }
    }
}
