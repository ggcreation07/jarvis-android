package app.shilex.android.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Pure JVM-testable continuous skeletal mesh deformer & organic facial expression renderer for
 * seamless `9:16` full-body anime illustrations (`768 × 1376`).
 *
 * Replaces detached geometric stick legs with ONE intact illustrated character deformed smoothly
 * via `drawBitmapMesh`:
 * - Rigid face/head rotation & nod pivoted cleanly at the neck (`C¹` smoothstep, zero face warping)
 * - Outer hair sway following head inertia & gentle breeze
 * - Ribcage breathing expansion & subtle independent shoulder lift
 * - Human contrapposto hip/spine weight shift & relaxed opposing arm swing
 * - Planted grounded shoes on the stage floor during calm/poise/groove, with gentle knee-flex & heel
 *   lift while pacing/grooving so every movement reads organic and natural (never robotic).
 */
internal object AnimeFullBodyRig {
    /** Exact native `height / width` ratio of the generated `768×1376` full-body illustrations. */
    const val FULL_BODY_HEIGHT_RATIO = 1376f / 768f

    const val MESH_COLS = 16
    const val MESH_ROWS = 30
    const val VERTEX_COUNT = (MESH_COLS + 1) * (MESH_ROWS + 1)
    const val FLOAT_ARRAY_SIZE = VERTEX_COUNT * 2

    /** Rigid head influence weight (`1f` across face/eyes/mouth/crown -> `0f` cleanly across torso). */
    fun headWeight(v: Float, rig: FullBodyRigSpec): Float {
        val rigidEnd = (rig.mouthY + 0.008f).coerceIn(0.14f, 0.24f)
        val blendEnd = (rig.neckY + 0.042f).coerceIn(rigidEnd + 0.032f, 0.30f)
        if (v <= rigidEnd) return 1f
        if (v >= blendEnd) return 0f
        return 1f - smoothstep(((v - rigidEnd) / (blendEnd - rigidEnd)).coerceIn(0f, 1f))
    }

    /** Outer hair follow-through weight (`0f` strictly across face/eyes/mouth/neck). */
    fun hairWeight(u: Float, v: Float, spec: AnimeCharacterSpec): Float {
        val rig = spec.fullBodyRig
        if (u in 0.39f..0.61f && v in (rig.eyeY - 0.035f)..(rig.neckY + 0.01f)) return 0f
        return when (spec.hairLayout) {
            HairLayout.UpperHairTufts -> {
                val endY = (rig.eyeY - 0.022f).coerceIn(0.08f, 0.16f)
                if (v >= endY) return 0f
                smoothstep(((endY - v) / (endY - 0.02f).coerceAtLeast(0.04f)).coerceIn(0f, 1f))
            }
            HairLayout.CyberLeftFlow -> {
                if (u >= 0.42f || v <= 0.05f || v >= 0.42f) return 0f
                val x = smoothstep(((0.42f - u) / 0.24f).coerceIn(0f, 1f))
                val y = smoothstep(((v - 0.05f) / 0.10f).coerceIn(0f, 1f)) *
                    (1f - smoothstep(((v - 0.28f) / 0.14f).coerceIn(0f, 1f)))
                (x * y).coerceIn(0f, 1f)
            }
            HairLayout.SymmetricLongHair -> {
                if (v <= 0.06f || v >= 0.38f) return 0f
                val side = when {
                    u < 0.38f -> smoothstep(((0.38f - u) / 0.18f).coerceIn(0f, 1f))
                    u > 0.62f -> smoothstep(((u - 0.62f) / 0.18f).coerceIn(0f, 1f))
                    else -> 0f
                }
                if (side <= 0f) return 0f
                val y = smoothstep(((v - 0.06f) / 0.09f).coerceIn(0f, 1f)) *
                    (1f - smoothstep(((v - 0.27f) / 0.11f).coerceIn(0f, 1f)))
                (side * y).coerceIn(0f, 1f)
            }
        }
    }

    /** Computes continuous full-body deformed mesh vertex positions inside `(dstLeft, dstTop, dstW, dstH)`. */
    fun computeMeshVertices(
        outVerts: FloatArray,
        dstLeft: Float,
        dstTop: Float,
        dstW: Float,
        dstH: Float,
        density: Float,
        spec: AnimeCharacterSpec,
        pose: AnimeMotionEngine.Pose,
        motionStyle: StageMotionStyle,
        actionPhase: Float,
        actionIntensity: Float,
        jumpArcNorm: Float = 0f,
    ) {
        val rig = spec.fullBodyRig
        val active = actionIntensity.coerceIn(0f, 1f)
        val centerX = dstLeft + dstW * ((rig.leftEyeX + rig.rightEyeX) * 0.5f)
        val neckPivotY = dstTop + dstH * rig.neckY
        val footYNorm = rig.footBottomY.coerceIn(0.92f, 0.995f)

        val headRad = Math.toRadians((pose.headTiltDegrees * 0.85f).toDouble())
        val cosH = cos(headRad).toFloat()
        val sinH = sin(headRad).toFloat()
        val headShiftX = pose.headShiftX * 0.62f * density
        val headNodY = pose.headNodY * 0.58f * density

        val breathScale = (pose.torsoBreathScale * 0.996f + 0.004f).coerceIn(0.985f, 1.03f)
        val breathShiftY = pose.torsoShiftY * 0.55f * density

        // Organic human motion amplitudes tailored to dynamic style — smooth, grounded, zero robot bounce.
        val sinG = sin(actionPhase)
        val cosG = cos(actionPhase)
        val slowShift = sin(actionPhase * 0.43f) * 0.68f + cos(actionPhase * 0.27f) * 0.32f

        val hipSwayX = when (motionStyle) {
            StageMotionStyle.Groove -> dstW * 0.032f * active * sinG
            StageMotionStyle.Walk -> dstW * 0.020f * active * sinG
            StageMotionStyle.Hop -> dstW * 0.012f * active * sinG
            StageMotionStyle.Poise -> dstW * 0.014f * max(active, 0.25f) * slowShift
            StageMotionStyle.Calm -> dstW * 0.006f * slowShift
        }
        val torsoCounterX = -hipSwayX * 0.42f

        // Gentle vertical knee-flex dip on every step/groove beat (keeps shoes grounded!).
        val kneeFlexDip = when (motionStyle) {
            StageMotionStyle.Groove -> dstH * 0.010f * active * abs(sinG)
            StageMotionStyle.Walk -> dstH * 0.007f * active * abs(sinG)
            StageMotionStyle.Hop -> dstH * 0.012f * active * max(0f, -sinG)
            StageMotionStyle.Poise -> dstH * 0.0025f * max(active, 0.2f) * (0.5f + 0.5f * cosG)
            StageMotionStyle.Calm -> 0f
        }
        val armSwingAmp = when (motionStyle) {
            StageMotionStyle.Groove -> dstW * 0.026f * active
            StageMotionStyle.Walk -> dstW * 0.034f * active
            StageMotionStyle.Hop -> dstW * 0.018f * active
            StageMotionStyle.Poise -> dstW * 0.009f * max(active, 0.2f)
            StageMotionStyle.Calm -> dstW * 0.003f
        }
        val footLiftAmp = when (motionStyle) {
            StageMotionStyle.Walk -> dstH * 0.016f * active
            StageMotionStyle.Groove -> dstH * 0.009f * active
            StageMotionStyle.Hop -> dstH * jumpArcNorm.coerceIn(0f, 0.14f) * 0.35f
            else -> 0f
        }

        var idx = 0
        for (row in 0..MESH_ROWS) {
            val v = row.toFloat() / MESH_ROWS
            val baseY = dstTop + dstH * v
            val wH = headWeight(v, rig)
            val wT = 1f - wH

            // Smooth vertical weights for pelvis/hips, knees, upper torso, and arms.
            val wHip = smoothBell(v, center = 0.50f, halfSpan = 0.25f)
            val wUpperTorso = smoothBell(v, center = 0.31f, halfSpan = 0.16f)
            val wKneeBend = smoothBell(v, center = 0.72f, halfSpan = 0.18f)
            // Ground lock: goes smoothly to 0f at shoe soles so feet stay firmly planted in Calm/Poise/Groove.
            val aboveFeet = 1f - smoothstep(((v - (footYNorm - 0.14f)) / 0.14f).coerceIn(0f, 1f))
            val bodyDropFactor = smoothstep(((footYNorm - v) / (footYNorm - 0.22f)).coerceIn(0f, 1f))
            val armDepth = smoothstep(((v - 0.25f) / 0.14f).coerceIn(0f, 1f)) *
                (1f - smoothstep(((v - 0.50f) / 0.12f).coerceIn(0f, 1f)))

            for (col in 0..MESH_COLS) {
                val u = col.toFloat() / MESH_COLS
                val baseX = dstLeft + dstW * u

                // 1. Torso breathing anchored cleanly around waist center.
                var tx = centerX + (baseX - centerX) * (1f + (breathScale - 1f) * wUpperTorso)
                var ty = baseY + breathShiftY * wUpperTorso + kneeFlexDip * bodyDropFactor

                // 2. Natural contrapposto pelvis & upper-torso counter-shift.
                tx += hipSwayX * wHip * aboveFeet + torsoCounterX * wUpperTorso

                // 3. Subtle independent shoulder breathing.
                val leftFac = if (u < 0.42f) smoothstep(((0.42f - u) / 0.28f).coerceIn(0f, 1f)) else 0f
                val rightFac = if (u > 0.58f) smoothstep(((u - 0.58f) / 0.28f).coerceIn(0f, 1f)) else 0f
                ty += (pose.leftShoulderShiftY * leftFac + pose.rightShoulderShiftY * rightFac) * wUpperTorso * 0.65f * density

                // 4. Organic opposing arm/sleeve sway during lively speech, groove, or walk.
                if (armDepth > 0.01f && armSwingAmp > 0.01f) {
                    val sideSwing = if (u < 0.5f) leftFac * sinG else rightFac * -sinG
                    tx += sideSwing * armDepth * armSwingAmp
                    ty += abs(sideSwing) * armDepth * armSwingAmp * 0.18f
                }

                // 5. Natural alternating knee & ankle flex during Walk / Groove (zero stick-leg detachment).
                val legSideLeft = if (u < 0.48f) 1f else 0f
                val legSideRight = if (u > 0.52f) 1f else 0f
                val kneeSwingDir = if (u < 0.5f) sinG else -sinG
                tx += kneeSwingDir * dstW * 0.011f * active * wKneeBend * when (motionStyle) {
                    StageMotionStyle.Walk -> 1.15f
                    StageMotionStyle.Groove -> 0.85f
                    else -> 0.15f
                }
                if (v > 0.72f && footLiftAmp > 0.01f) {
                    val footWeight = smoothstep(((v - 0.72f) / (footYNorm - 0.72f).coerceAtLeast(0.08f)).coerceIn(0f, 1f))
                    val liftPhase = when (motionStyle) {
                        StageMotionStyle.Hop -> 1f
                        else -> max(0f, legSideLeft * sinG + legSideRight * -sinG)
                    }
                    ty -= liftPhase * footWeight * footLiftAmp
                }

                // Keep upper torso shift applied seamlessly while head pivots rigidly around neck joint.
                val headBaseX = baseX + torsoCounterX * 0.72f
                val headBaseY = baseY + kneeFlexDip * 0.92f
                val hdx = headBaseX - centerX
                val hdy = headBaseY - (neckPivotY + kneeFlexDip * 0.92f)
                val hx = hdx * cosH - hdy * sinH + centerX + torsoCounterX * 0.72f + headShiftX
                val hy = hdx * sinH + hdy * cosH + neckPivotY + kneeFlexDip * 0.92f + headNodY

                var x = tx * wT + hx * wH
                var y = ty * wT + hy * wH

                // 6. Gentle outer hair sway & inertia lag (face strictly untouched!).
                val wHair = hairWeight(u, v, spec)
                if (wHair > 0.001f) {
                    val swayDeg = when {
                        spec.hairLayout == HairLayout.UpperHairTufts -> pose.topHairShiftDp * 0.9f
                        u < 0.5f -> pose.leftHairSwayDeg * 0.85f
                        else -> -pose.rightHairSwayDeg * 0.85f
                    }
                    val swayPx = (swayDeg * 0.60f + pose.hairLagDeg * 0.35f) * density
                    x += swayPx * wHair
                    y += abs(swayPx) * 0.12f * wHair
                }

                outVerts[idx++] = x
                outVerts[idx++] = y
            }
        }
    }

    /**
     * Subtle, natural facial expressions anchored strictly inside the rigid head transform of the
     * seamless `9:16` full-body anime character:
     * - Living iris catchlight sparkle micro-shift
     * - Warm cheek blush ovals (Happy, Funny, Listening, Curiosity)
     * - Smooth skin-matched eyelid blink curve during natural blinks
     * - Crisp live voice-synced anime talking mouth (opens only while `Phase.Speaking && mouthOpen > 0.06f`)
     */
    fun DrawScope.drawFullBodyExpressionOverlay(
        spec: AnimeCharacterSpec,
        pose: AnimeMotionEngine.Pose,
        emotion: AnimeEmotion,
        mouthOpen: Float,
        mouthWidth: Float,
        blink: Float,
        dstLeft: Float,
        dstTop: Float,
        dstW: Float,
        dstH: Float,
    ) {
        val rig = spec.fullBodyRig
        val eyeY = dstTop + dstH * rig.eyeY
        val leftEyeX = dstLeft + dstW * rig.leftEyeX
        val rightEyeX = dstLeft + dstW * rig.rightEyeX
        val eyeSpan = abs(rightEyeX - leftEyeX).coerceAtLeast(dstW * 0.08f)
        val mouthX = (leftEyeX + rightEyeX) * 0.5f
        val mouthY = dstTop + dstH * rig.mouthY

        // 1. Delicate living iris catchlight micro-shift when eyes are open.
        if (blink < 0.32f) {
            val gazeShiftX = pose.eyeGazeX * eyeSpan * 0.045f
            val gazeShiftY = pose.eyeGazeY * dstH * 0.0022f
            val glintAlpha = ((1f - blink / 0.32f) * 0.30f).coerceIn(0f, 0.30f)
            val glintR = (dstW * 0.0072f).coerceAtLeast(1.0f * density)
            listOf(leftEyeX, rightEyeX).forEach { ex ->
                drawCircle(
                    color = Color.White.copy(alpha = glintAlpha),
                    radius = glintR,
                    center = Offset(ex + gazeShiftX - eyeSpan * 0.03f, eyeY + gazeShiftY - dstH * 0.003f),
                )
            }
        }

        // 2. Soft warm cheek blush ovals.
        if (pose.blushAlpha > 0.01f) {
            val blushY = eyeY + (mouthY - eyeY) * 0.45f
            val blushColor = Color(0xFFFF7AA8)
            val blushR = eyeSpan * 0.34f
            listOf(leftEyeX - eyeSpan * 0.08f, rightEyeX + eyeSpan * 0.08f).forEach { bx ->
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(blushColor.copy(alpha = (pose.blushAlpha * 0.9f).coerceAtMost(0.32f)), Color.Transparent),
                        center = Offset(bx, blushY),
                        radius = blushR,
                    ),
                    radius = blushR,
                    center = Offset(bx, blushY),
                )
            }
        }

        // 3. Natural skin-matched eye blink lid + crisp lash curve.
        val blinkAlpha = ((blink - 0.14f) / 0.72f).coerceIn(0f, 1f)
        if (blinkAlpha > 0.05f) {
            val smoothB = blinkAlpha * blinkAlpha * (3f - 2f * blinkAlpha)
            val lidW = eyeSpan * 0.50f
            val lidH = eyeSpan * 0.34f * smoothB
            val lashColor = lerp(Color(0xFF2B2127), Color.Black, 0.25f)
            listOf(leftEyeX, rightEyeX).forEach { ex ->
                drawOval(
                    color = rig.skinColor.copy(alpha = smoothB * 0.96f),
                    topLeft = Offset(ex - lidW * 0.5f, eyeY - lidH * 0.55f),
                    size = Size(lidW, lidH.coerceAtLeast(1f)),
                )
                val arc = Path().apply {
                    moveTo(ex - lidW * 0.46f, eyeY)
                    quadraticTo(ex, eyeY + lidH * 0.34f, ex + lidW * 0.46f, eyeY)
                }
                drawPath(
                    path = arc,
                    color = lashColor.copy(alpha = smoothB * 0.86f),
                    style = Stroke(width = max(1.4f, dstW * 0.0085f), cap = StrokeCap.Round),
                )
            }
        }

        // 4. Crisp live voice-synced anime talking mouth (only opens while speaking).
        if (mouthOpen > 0.06f) {
            val openNorm = ((mouthOpen - 0.06f) / 0.78f).coerceIn(0f, 1f)
            val mW = (eyeSpan * 0.34f * mouthWidth.coerceIn(0.9f, 1.08f))
            val mH = (eyeSpan * (0.04f + 0.20f * openNorm))
            val cavity = Color(0xFF8C3542)
            val tongue = Color(0xFFEA7E8B)
            val lipLine = Color(0xFF5A2A2D)

            // Subtle feathered skin blend right over the static closed smile line so opening looks seamless.
            drawOval(
                color = rig.skinColor.copy(alpha = (0.65f + 0.3f * openNorm).coerceAtMost(0.95f)),
                topLeft = Offset(mouthX - mW * 0.68f, mouthY - mH * 0.55f - dstH * 0.002f),
                size = Size(mW * 1.36f, mH * 1.25f + dstH * 0.006f),
            )
            // Dark warm mouth cavity.
            drawOval(
                color = cavity,
                topLeft = Offset(mouthX - mW * 0.5f, mouthY - mH * 0.38f),
                size = Size(mW, mH),
            )
            // Soft pink inner tongue hint on wider vowels.
            if (openNorm > 0.32f) {
                drawOval(
                    color = tongue.copy(alpha = 0.88f),
                    topLeft = Offset(mouthX - mW * 0.32f, mouthY + mH * 0.14f),
                    size = Size(mW * 0.64f, mH * 0.38f),
                )
            }
            // Delicate upper lip outline for crisp anime finish.
            val topLip = Path().apply {
                moveTo(mouthX - mW * 0.52f, mouthY - mH * 0.15f)
                quadraticTo(mouthX, mouthY - mH * 0.50f, mouthX + mW * 0.52f, mouthY - mH * 0.15f)
            }
            drawPath(
                path = topLip,
                color = lipLine.copy(alpha = 0.78f),
                style = Stroke(width = max(1.1f, dstW * 0.0065f), cap = StrokeCap.Round),
            )
        }

        // Subtle laugh squint under eyes when Funny.
        if (emotion == AnimeEmotion.Funny && blink < 0.45f) {
            val sqW = eyeSpan * 0.24f
            val sy = eyeY + (mouthY - eyeY) * 0.28f
            val col = Color(0xFF5A3E36).copy(alpha = 0.30f)
            listOf(leftEyeX, rightEyeX).forEach { ex ->
                val p = Path().apply {
                    moveTo(ex - sqW, sy)
                    quadraticTo(ex, sy - eyeSpan * 0.06f, ex + sqW, sy)
                }
                drawPath(p, color = col, style = Stroke(width = max(1.0f, dstW * 0.006f), cap = StrokeCap.Round))
            }
        }
    }

    private fun smoothBell(v: Float, center: Float, halfSpan: Float): Float {
        val d = abs(v - center)
        if (d >= halfSpan) return 0f
        return 1f - smoothstep((d / halfSpan).coerceIn(0f, 1f))
    }

    private fun smoothstep(t: Float): Float = t * t * (3f - 2f * t)
}
