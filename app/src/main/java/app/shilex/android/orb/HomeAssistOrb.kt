package app.shilex.android.orb

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import app.shilex.android.assistant.Phase
import app.shilex.android.ui.Accent
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

private val DeepIndigo = Color(0xFF152052)
private val ElectricBlue = Color(0xFF3E7BFF)
private val SoftViolet = Color(0xFF9074FF)
private val NeonMagenta = Color(0xFFFF69B4)
private val BrightCyan = Color(0xFF5CE1FF)

/**
 * Dedicated 1:1 (4:4 square) smooth assistant animation used when JARVIS is activated from
 * the Home button ([FloatingOrb] and [app.shilex.android.AssistActivity]).
 *
 * Uses a continuous frame-clock integrator so transitions between Off, Connecting, Listening,
 * and Speaking never jump or restart abruptly.
 */
@Composable
fun HomeAssistOrb(
    phase: Phase,
    modifier: Modifier = Modifier,
    level: Float = 0f,
) {
    val accent = Accent
    val dark = isSystemInDarkTheme()
    val highlightAlpha = if (dark) 0.36f else 0.52f

    val latestPhase by rememberUpdatedState(phase)
    val latestLevel by rememberUpdatedState(level)

    var angle by remember { mutableFloatStateOf(0f) }
    var energy by remember { mutableFloatStateOf(targetEnergy(phase)) }
    var voice by remember { mutableFloatStateOf(0f) }
    var ripple by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(phase == Phase.Off) {
        var lastNs = 0L
        while (true) {
            val frameNs = withFrameNanos { it }
            if (lastNs == 0L) {
                lastNs = frameNs
                continue
            }
            val dt = ((frameNs - lastNs) / 1_000_000_000f).coerceIn(0f, 0.05f)
            lastNs = frameNs

            val curPhase = latestPhase
            val targetE = targetEnergy(curPhase)
            val targetS = targetSpeed(curPhase)
            val targetV = latestLevel.coerceIn(0f, 1f)

            // Frame-rate independent exponential smoothing for buttery 60/120fps motion.
            val blendSlow = 1f - exp(-4.5f * dt)
            val blendVoice = 1f - exp(-11f * dt)
            energy += (targetE - energy) * blendSlow
            voice += (targetV - voice) * blendVoice

            val effectiveSpeed = targetS * (1f + 0.55f * voice)
            angle = (angle + dt * effectiveSpeed) % (2f * PI.toFloat() * 60f)

            val rippleSpeed = when (curPhase) {
                Phase.Speaking -> 1.15f
                Phase.Listening -> 0.55f + 0.7f * voice
                Phase.Connecting -> 0.85f
                Phase.Off -> 0f
            }
            ripple = if (rippleSpeed > 0f) (ripple + dt * rippleSpeed) % 1f else 0f

            // Stop ticking while completely idle to save battery.
            if (curPhase == Phase.Off && energy < 0.01f && voice < 0.01f) {
                energy = 0f
                voice = 0f
                break
            }
        }
    }

    val coreColors = remember(accent) { listOf(accent, SoftViolet, NeonMagenta, BrightCyan) }
    val blobPath = remember { Path() }

    Canvas(modifier = modifier.aspectRatio(1f)) {
        val c = center
        val maxR = size.minDimension / 2f
        val pulse = if (energy > 0.01f) 1f + 0.028f * sin(angle * 2.1f) * energy else 1f
        val base = maxR * 0.58f * pulse * (1f + 0.075f * voice)
        val wobble = 0.018f + 0.048f * energy + 0.095f * voice

        // 1. Wide ambient glowing aura filling the 4:4 frame smoothly with zero hard edge.
        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0f to accent.copy(alpha = 0.34f + 0.24f * voice + 0.14f * energy),
                    0.52f to SoftViolet.copy(alpha = 0.14f + 0.12f * energy),
                    1f to Color.Transparent,
                ),
                center = c,
                radius = maxR,
            ),
            radius = maxR,
            center = c,
        )

        // 2. Smooth expanding voice ripple rings when active.
        if (energy > 0.08f) {
            repeat(2) { idx ->
                val p = (ripple + idx * 0.5f) % 1f
                val ringR = base * (1.02f + 0.62f * p)
                val ringAlpha = (1f - p) * (0.28f + 0.32f * voice) * energy
                if (ringR < maxR && ringAlpha > 0.01f) {
                    drawCircle(
                        color = (if (idx == 0) accent else SoftViolet).copy(alpha = ringAlpha),
                        radius = ringR,
                        center = c,
                        style = Stroke(width = (1.6f + 1.4f * (1f - p)) * density),
                    )
                }
            }
        }

        // 3. Outer subtle rotating light arcs framing the 4:4 orb.
        if (energy > 0.04f) {
            val outerRing = base * 1.24f
            val outerSweep = if (phase == Phase.Connecting) 165f else 120f
            val outerFrac = outerSweep / 360f
            val arcWidth = (if (phase == Phase.Connecting) 3.4f else 2.2f) * density
            rotate(degrees = (angle * 36f) % 360f, pivot = c) {
                drawArc(
                    brush = Brush.sweepGradient(
                        colorStops = arrayOf(
                            0f to Color.Transparent,
                            outerFrac * 0.5f to BrightCyan.copy(alpha = 0.85f * energy),
                            outerFrac to Color.Transparent,
                            1f to Color.Transparent,
                        ),
                        center = c,
                    ),
                    startAngle = 0f,
                    sweepAngle = outerSweep,
                    useCenter = false,
                    topLeft = Offset(c.x - outerRing, c.y - outerRing),
                    size = Size(outerRing * 2f, outerRing * 2f),
                    style = Stroke(width = arcWidth, cap = StrokeCap.Round),
                )
            }
            val innerRing = base * 1.13f
            val innerSweep = 100f
            val innerFrac = innerSweep / 360f
            rotate(degrees = (180f - angle * 24f) % 360f, pivot = c) {
                drawArc(
                    brush = Brush.sweepGradient(
                        colorStops = arrayOf(
                            0f to Color.Transparent,
                            innerFrac * 0.5f to NeonMagenta.copy(alpha = 0.6f * energy),
                            innerFrac to Color.Transparent,
                            1f to Color.Transparent,
                        ),
                        center = c,
                    ),
                    startAngle = 0f,
                    sweepAngle = innerSweep,
                    useCenter = false,
                    topLeft = Offset(c.x - innerRing, c.y - innerRing),
                    size = Size(innerRing * 2f, innerRing * 2f),
                    style = Stroke(width = 1.6f * density, cap = StrokeCap.Round),
                )
            }
        }

        // 4. Smooth 128-point fluid morphing sphere.
        blobPath.reset()
        for (i in 0..SEGMENTS) {
            val th = i * 2f * PI.toFloat() / SEGMENTS
            val wave =
                0.50f * sin(3f * th + 2.0f * angle) +
                    0.32f * sin(5f * th - 1.5f * angle) +
                    0.18f * sin(2f * th + 3.1f * angle)
            val r = base * (1f + wobble * wave)
            val x = c.x + r * cos(th)
            val y = c.y + r * sin(th)
            if (i == 0) blobPath.moveTo(x, y) else blobPath.lineTo(x, y)
        }
        blobPath.close()

        clipPath(blobPath) {
            drawCircle(
                brush = Brush.radialGradient(listOf(ElectricBlue, DeepIndigo), c, base * 1.18f),
                radius = base * 1.3f,
                center = c,
            )
            coreColors.forEachIndexed { i, color ->
                val dir = if (i % 2 == 0) 1f else -1f
                val orbitAngle = angle * (0.9f + i * 0.25f) * dir + i * 1.57f
                val orbitR = base * (0.36f + 0.14f * sin(angle + i))
                val spot = Offset(c.x + orbitR * cos(orbitAngle), c.y + orbitR * sin(orbitAngle))
                drawCircle(
                    brush = Brush.radialGradient(listOf(color.copy(alpha = 0.92f), Color.Transparent), spot, base * 0.92f),
                    radius = base * 1.25f,
                    center = c,
                )
            }
            // Glossy top-left glass reflection.
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color.White.copy(alpha = highlightAlpha), Color.Transparent),
                    center = Offset(c.x - base * 0.34f, c.y - base * 0.38f),
                    radius = base * 0.88f,
                ),
                radius = base * 1.35f,
                center = c,
            )
        }

        // 5. Crisp luminous rim stroke following the fluid contour.
        drawPath(
            path = blobPath,
            brush = Brush.linearGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.45f + 0.2f * energy),
                    accent.copy(alpha = 0.5f + 0.25f * energy),
                    SoftViolet.copy(alpha = 0.45f + 0.25f * energy),
                ),
                start = Offset(c.x - base, c.y - base),
                end = Offset(c.x + base, c.y + base),
            ),
            style = Stroke(width = 1.6f * density),
        )
    }
}

private fun targetEnergy(phase: Phase): Float = when (phase) {
    Phase.Off -> 0f
    Phase.Connecting -> 0.55f
    Phase.Listening -> 0.72f
    Phase.Speaking -> 1.0f
}

private fun targetSpeed(phase: Phase): Float = when (phase) {
    Phase.Off -> 0f
    Phase.Connecting -> 2.1f
    Phase.Listening -> 1.25f
    Phase.Speaking -> 2.4f
}

private const val SEGMENTS = 128
