package app.shilex.android.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Cinematic HD anime rendering helpers applied uniformly across all 12 catalog characters
 * (compact dock, floating overlay, picker previews, and full-screen stage):
 * - Subtle filmic color-grade (richer contrast, luminous vibrance, gentle highlight sheen)
 * - Diagonal volumetric god-rays & backlit hair/shoulder rim glow
 * - Multi-depth drifting bokeh orbs & 4-point star sparkles
 * - Dual luminous iris catchlights, happy crescent closed-eye arcs, and soft feathered blush streaks
 */
internal object AnimeHdAtmosphere {
    /** Crisp filmic HD color-grade matrix: deepens shadows gently, lifts vibrance & luminous clarity. */
    fun createHdColorFilter(
        contrast: Float = 1.07f,
        saturation: Float = 1.13f,
        brightness: Float = 3.5f,
    ): ColorFilter {
        val sat = ColorMatrix().apply { setToSaturation(saturation) }
        val offset = brightness - 128f * (contrast - 1f)
        val tone = ColorMatrix(
            floatArrayOf(
                contrast, 0f, 0f, 0f, offset,
                0f, contrast, 0f, 0f, offset,
                0f, 0f, contrast, 0f, offset,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
        tone.timesAssign(sat)
        return ColorFilter.colorMatrix(tone)
    }

    /** Android Paint [android.graphics.ColorMatrixColorFilter] equivalent for `nativeCanvas.drawBitmapMesh`. */
    fun createHdAndroidColorFilter(
        contrast: Float = 1.07f,
        saturation: Float = 1.13f,
        brightness: Float = 3.5f,
    ): android.graphics.ColorMatrixColorFilter {
        val sat = android.graphics.ColorMatrix().apply { setSaturation(saturation) }
        val offset = brightness - 128f * (contrast - 1f)
        val tone = android.graphics.ColorMatrix(
            floatArrayOf(
                contrast, 0f, 0f, 0f, offset,
                0f, contrast, 0f, 0f, offset,
                0f, 0f, contrast, 0f, offset,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
        tone.postConcat(sat)
        return android.graphics.ColorMatrixColorFilter(tone)
    }

    /** Sweeping diagonal volumetric god-rays from upper sky corner, matched to each character's world. */
    fun DrawScope.drawVolumetricGodRays(
        theme: BackdropTheme,
        primary: Color,
        secondary: Color,
        clock: Float,
        parallaxX: Float = 0f,
        intensity: Float = 1f,
    ) {
        val w = size.width
        val h = size.height
        val rayColor = when (theme) {
            BackdropTheme.Sakura -> Color(0xFFFFE4EC)
            BackdropTheme.Warm -> Color(0xFFFFE0A6)
            BackdropTheme.Fantasy -> Color(0xFFE0ECFF)
            BackdropTheme.Cyber -> lerp(primary, Color.White, 0.35f)
            BackdropTheme.Street -> lerp(secondary, Color(0xFFFFE8C8), 0.45f)
        }
        val warmRay = when (theme) {
            BackdropTheme.Fantasy -> Color(0xFFFFD8B5)
            BackdropTheme.Cyber -> secondary
            else -> lerp(primary, Color(0xFFFFF1D6), 0.45f)
        }

        val shift = parallaxX * w * 0.18f
        val rays = listOf(
            Triple(0.76f, 0.24f, 0.16f),
            Triple(0.92f, 0.16f, 0.12f),
            Triple(0.60f, 0.13f, 0.09f),
        )
        rays.forEachIndexed { idx, (originXFrac, spread, baseAlpha) ->
            val pulse = 0.72f + 0.28f * sin(clock * (0.45f + idx * 0.13f) + idx * 1.9f)
            val ox = w * originXFrac + shift + sin(clock * 0.22f + idx) * w * 0.03f
            val oy = -h * 0.06f
            val endX = ox - w * (0.58f + idx * 0.08f)
            val endY = h * 0.88f
            val halfTop = w * spread * 0.26f
            val halfBot = w * spread * 0.92f
            val path = Path().apply {
                moveTo(ox - halfTop, oy)
                lineTo(ox + halfTop, oy)
                lineTo(endX + halfBot, endY)
                lineTo(endX - halfBot, endY)
                close()
            }
            val color = if (idx == 1) warmRay else rayColor
            drawPath(
                path = path,
                brush = Brush.linearGradient(
                    colorStops = arrayOf(
                        0.0f to color.copy(alpha = (baseAlpha * 1.25f * pulse * intensity).coerceAtMost(0.28f)),
                        0.45f to color.copy(alpha = (baseAlpha * 0.65f * pulse * intensity).coerceAtMost(0.16f)),
                        1.0f to Color.Transparent,
                    ),
                    start = Offset(ox, oy),
                    end = Offset(endX, endY),
                ),
                blendMode = BlendMode.Screen,
            )
        }
    }

    /** Soft luminous backlit aura kissing hair crown and shoulders so characters pop with cinematic depth. */
    fun DrawScope.drawCharacterRimLight(
        center: Offset,
        radius: Float,
        primary: Color,
        secondary: Color,
        clock: Float,
        voice: Float,
        strength: Float = 1f,
    ) {
        val breathe = 0.86f + 0.14f * sin(clock * 1.35f)
        val alpha = ((0.22f + 0.12f * voice) * breathe * strength).coerceIn(0f, 0.36f)
        // Outer luminous atmospheric bloom
        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0.0f to Color.White.copy(alpha = (alpha * 0.55f).coerceAtMost(0.18f)),
                    0.34f to primary.copy(alpha = alpha * 0.68f),
                    0.68f to secondary.copy(alpha = alpha * 0.30f),
                    1.0f to Color.Transparent,
                ),
                center = center,
                radius = radius,
            ),
            radius = radius,
            center = center,
            blendMode = BlendMode.Screen,
        )
        // Upper-right rim accent mirroring the diagonal god-rays
        val rimOffset = Offset(center.x + radius * 0.24f, center.y - radius * 0.28f)
        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0.0f to Color(0xFFFFF4E0).copy(alpha = (alpha * 0.48f).coerceAtMost(0.16f)),
                    0.55f to primary.copy(alpha = (alpha * 0.18f).coerceAtMost(0.08f)),
                    1.0f to Color.Transparent,
                ),
                center = rimOffset,
                radius = radius * 0.62f,
            ),
            radius = radius * 0.62f,
            center = rimOffset,
            blendMode = BlendMode.Screen,
        )
    }

    /** Multi-depth drifting glowing bokeh orbs, falling petals & 4-point star sparkles. */
    fun DrawScope.drawDepthBokehLayer(
        theme: BackdropTheme,
        primary: Color,
        secondary: Color,
        clock: Float,
        foreground: Boolean,
    ) {
        val w = size.width
        val h = size.height
        val count = if (foreground) 10 else 18
        for (i in 0 until count) {
            val seed = (i + if (foreground) 31 else 1) * 1.618034f
            val depth = if (foreground) (0.78f + (i % 3) * 0.12f) else (0.35f + (i % 4) * 0.14f)
            val speed = (if (foreground) 0.052f else 0.028f) * (0.8f + (i % 3) * 0.25f)
            val p = (clock * speed + seed * 0.29f) % 1f

            when (theme) {
                BackdropTheme.Sakura -> {
                    val x = (((seed * 0.43f) % 1f) * w + sin(clock * (0.9f + depth * 0.5f) + seed * 4f) * (24f + 22f * depth) + w) % w
                    val y = p * h
                    val alpha = (if (foreground) 0.46f else 0.34f) * sin(p * PI).toFloat().coerceIn(0f, 1f)
                    if (i % 3 == 0) {
                        // Soft glowing bokeh orb mixed with petals
                        val r = (8f + (i % 3) * 5f) * depth * density * 0.55f
                        drawBokehOrb(Offset(x, y), r, Color(0xFFFFD6E8), alpha * 0.7f)
                    } else {
                        val pw = (9f + (i % 3) * 3f) * depth * density * 0.65f
                        drawOval(
                            color = lerp(Color(0xFFFFB5D6), Color.White, 0.25f).copy(alpha = alpha),
                            topLeft = Offset(x, y),
                            size = Size(pw, pw * 0.58f),
                        )
                    }
                }
                else -> {
                    val x = (((seed * 0.53f) % 1f) * w + cos(clock * (0.55f + depth * 0.35f) + seed * 2.7f) * (16f + 16f * depth) + w) % w
                    val y = (1f - p) * h
                    val fade = sin(p * PI).toFloat().coerceIn(0f, 1f)
                    val twinkle = 0.45f + 0.55f * (sin(clock * (1.8f + (i % 3) * 0.65f) + seed * 5f) * 0.5f + 0.5f)
                    val baseColor = when {
                        i % 3 == 0 -> Color(0xFFFFF2D6)
                        i % 2 == 0 -> primary
                        else -> secondary
                    }
                    val alpha = (if (foreground) 0.48f else 0.36f) * fade * twinkle
                    if (i % 4 == 0) {
                        // Crisp 4-point twinkling star sparkle like the reference video
                        drawSparkleStar(
                            center = Offset(x, y),
                            radius = (4.2f + (i % 3) * 1.8f) * depth * density * 0.6f,
                            color = lerp(baseColor, Color.White, 0.6f).copy(alpha = (alpha * 1.35f).coerceAtMost(0.85f)),
                        )
                    } else {
                        // Soft radial bokeh orb with bright inner ring
                        val r = (7f + (i % 4) * 5.2f) * depth * density * 0.6f
                        drawBokehOrb(Offset(x, y), r, baseColor, alpha)
                    }
                }
            }
        }
    }

    private fun DrawScope.drawBokehOrb(center: Offset, radius: Float, color: Color, alpha: Float) {
        if (alpha <= 0.01f || radius <= 0.5f) return
        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0.0f to Color.White.copy(alpha = (alpha * 0.78f).coerceAtMost(0.75f)),
                    0.35f to color.copy(alpha = alpha * 0.62f),
                    0.75f to color.copy(alpha = alpha * 0.24f),
                    1.0f to Color.Transparent,
                ),
                center = center,
                radius = radius,
            ),
            radius = radius,
            center = center,
            blendMode = BlendMode.Screen,
        )
    }

    fun DrawScope.drawSparkleStar(center: Offset, radius: Float, color: Color) {
        if (radius <= 0.5f || color.alpha <= 0.01f) return
        val inner = radius * 0.24f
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
        drawPath(path, color = color, blendMode = BlendMode.Screen)
        drawCircle(
            color = Color.White.copy(alpha = (color.alpha * 0.85f).coerceAtMost(1f)),
            radius = radius * 0.22f,
            center = center,
            blendMode = BlendMode.Screen,
        )
    }

    /** Dual luminous anime iris catchlights (crisp upper specular + delicate lower crescent glint). */
    fun DrawScope.drawLuminousIrisCatchlights(
        leftEyeX: Float,
        rightEyeX: Float,
        eyeY: Float,
        eyeSpan: Float,
        heightRef: Float,
        gazeX: Float,
        gazeY: Float,
        blink: Float,
        clock: Float,
        accentTint: Color,
    ) {
        if (blink >= 0.36f) return
        val vis = (1f - blink / 0.36f).coerceIn(0f, 1f)
        val shimmer = 0.82f + 0.18f * sin(clock * 2.6f)
        val shiftX = gazeX * eyeSpan * 0.042f
        val shiftY = gazeY * heightRef * 0.008f
        val mainR = max(1.1f * density, eyeSpan * 0.036f)
        val subR = mainR * 0.58f
        val lowGlowR = eyeSpan * 0.095f

        listOf(leftEyeX, rightEyeX).forEach { ex ->
            val cx = ex + shiftX
            val cy = eyeY + shiftY
            // Soft lower-iris luminous crescent glow
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        lerp(accentTint, Color.White, 0.55f).copy(alpha = 0.24f * vis * shimmer),
                        Color.Transparent,
                    ),
                    center = Offset(cx, cy + eyeSpan * 0.055f),
                    radius = lowGlowR,
                ),
                radius = lowGlowR,
                center = Offset(cx, cy + eyeSpan * 0.055f),
                blendMode = BlendMode.Screen,
            )
            // Primary upper-left crisp specular glint
            drawCircle(
                color = Color.White.copy(alpha = 0.42f * vis * shimmer),
                radius = mainR,
                center = Offset(cx - eyeSpan * 0.038f, cy - eyeSpan * 0.042f),
            )
            // Secondary tiny lower-right jewel sparkle
            drawCircle(
                color = Color.White.copy(alpha = 0.30f * vis),
                radius = subR,
                center = Offset(cx + eyeSpan * 0.048f, cy + eyeSpan * 0.038f),
            )
        }
    }

    /** Expressive cute happy closed-eye arcs (`^ ^`) blended seamlessly over skin tone during joyful blinks. */
    fun DrawScope.drawHappyClosedEyeArcs(
        leftEyeX: Float,
        rightEyeX: Float,
        eyeY: Float,
        eyeSpan: Float,
        skinColor: Color,
        alpha: Float,
        strokeWidth: Float,
    ) {
        val a = alpha.coerceIn(0f, 1f)
        if (a <= 0.04f) return
        val smooth = a * a * (3f - 2f * a)
        val lidW = eyeSpan * 0.46f
        val lidH = eyeSpan * 0.30f
        val lashColor = Color(0xFF281D24)
        listOf(leftEyeX, rightEyeX).forEach { ex ->
            drawOval(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        skinColor.copy(alpha = smooth * 0.96f),
                        skinColor.copy(alpha = smooth * 0.92f),
                        skinColor.copy(alpha = 0f),
                    ),
                    startY = eyeY - lidH * 0.62f,
                    endY = eyeY + lidH * 0.66f,
                ),
                topLeft = Offset(ex - lidW * 0.5f, eyeY - lidH * 0.58f),
                size = Size(lidW, lidH * 1.24f),
            )
            val arc = Path().apply {
                moveTo(ex - lidW * 0.40f, eyeY + lidH * 0.08f)
                quadraticTo(ex, eyeY - lidH * 0.34f, ex + lidW * 0.40f, eyeY + lidH * 0.08f)
            }
            drawPath(
                path = arc,
                color = lashColor.copy(alpha = smooth * 0.92f),
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
            )
        }
    }

    /** Soft rosy cheek blush with delicate warm anime sheen streaks. */
    fun DrawScope.drawSoftAnimeBlush(
        leftEyeX: Float,
        rightEyeX: Float,
        blushY: Float,
        eyeSpan: Float,
        blushAlpha: Float,
    ) {
        if (blushAlpha <= 0.01f) return
        val blushColor = Color(0xFFFF7AA8)
        val r = eyeSpan * 0.36f
        listOf(leftEyeX - eyeSpan * 0.08f, rightEyeX + eyeSpan * 0.08f).forEach { bx ->
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        blushColor.copy(alpha = (blushAlpha * 0.85f).coerceAtMost(0.30f)),
                        blushColor.copy(alpha = (blushAlpha * 0.32f).coerceAtMost(0.12f)),
                        Color.Transparent,
                    ),
                    center = Offset(bx, blushY),
                    radius = r,
                ),
                radius = r,
                center = Offset(bx, blushY),
            )
            // Tiny delicate glossy highlight strokes when blush is strong (Happy/Funny)
            if (blushAlpha >= 0.16f) {
                val streakAlpha = ((blushAlpha - 0.14f) * 1.4f).coerceIn(0f, 0.22f)
                val sw = max(0.8f, eyeSpan * 0.014f)
                val len = eyeSpan * 0.055f
                listOf(-1f, 0f, 1f).forEach { k ->
                    val sx = bx + k * eyeSpan * 0.055f
                    drawLine(
                        color = Color(0xFFFFC7DD).copy(alpha = streakAlpha),
                        start = Offset(sx - len * 0.35f, blushY + len * 0.5f),
                        end = Offset(sx + len * 0.35f, blushY - len * 0.5f),
                        strokeWidth = sw,
                        cap = StrokeCap.Round,
                    )
                }
            }
        }
    }
}
