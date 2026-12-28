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
 * Pure JVM-testable continuous human biomechanical mesh deformer & pixel-locked facial overlay
 * renderer for seamless `9:16` full-body anime illustrations (`768 × 1376`).
 *
 * Key guarantees:
 * 1. **Zero head/eye/mouth drift**: Both [computeMeshVertices] and [drawFullBodyExpressionOverlay]
 *    consume the exact same [HeadFrameTransform] computed by [computeHeadTransform], so eyes,
 *    blink lids, blush, and talking mouth stay mathematically glued to the skull (`0.0 px` drift).
 * 2. **Grounded, natural human physics (never floating)**: Weight-bearing feet stay planted on the
 *    floor (`dy = 0` at `v == footBottomY`) while pelvis, ribcage, shoulders, arms, knees, and
 *    head articulate with contrapposto S-curve posture and multi-beat organic choreography.
 */
internal object AnimeFullBodyRig {
    /** Exact native `height / width` ratio of the generated `768×1376` full-body illustrations. */
    const val FULL_BODY_HEIGHT_RATIO = 1376f / 768f

    const val MESH_COLS = 16
    const val MESH_ROWS = 36
    const val VERTEX_COUNT = (MESH_COLS + 1) * (MESH_ROWS + 1)
    const val FLOAT_ARRAY_SIZE = VERTEX_COUNT * 2

    /** Exact rigid skull transform shared by BOTH mesh vertices and facial overlay rendering. */
    internal data class HeadFrameTransform(
        val offsetX: Float,
        val offsetY: Float,
        val pivotX: Float,
        val pivotY: Float,
        val tiltDegrees: Float,
    )

    /** Grounded skeletal frame parameters shared between [computeHeadTransform] and [computeMeshVertices]. */
    private data class BiomechFrame(
        val centerX: Float,
        val neckPivotY: Float,
        val footYNorm: Float,
        val headShiftX: Float,
        val headNodY: Float,
        val headTiltDeg: Float,
        val cosH: Float,
        val sinH: Float,
        val breathScale: Float,
        val breathShiftY: Float,
        val hipSwayX: Float,
        val torsoCounterX: Float,
        val upperBodyTiltOffsetX: Float,
        val kneeFlexDip: Float,
        val armSwingAmp: Float,
        val armDropSwingAmp: Float,
        val footLiftAmp: Float,
        val shoulderRollLeft: Float,
        val shoulderRollRight: Float,
        val stepPhase: Float,
        val sinG: Float,
        val cosG: Float,
        val phraseMix: Float,
    )

    private fun computeBiomechFrame(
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
        jumpArcNorm: Float,
    ): BiomechFrame {
        val rig = spec.fullBodyRig
        val active = actionIntensity.coerceIn(0f, 1f)
        val centerX = dstLeft + dstW * ((rig.leftEyeX + rig.rightEyeX) * 0.5f)
        val neckPivotY = dstTop + dstH * rig.neckY
        val footYNorm = rig.footBottomY.coerceIn(0.92f, 0.995f)

        val sinG = sin(actionPhase)
        val cosG = cos(actionPhase)
        // Multi-beat phrase morphing (0..1) so dancing/moving never loops in one stiff static pose!
        val phraseSlow = sin(actionPhase * 0.27f) * 0.5f + 0.5f
        val phraseAlt = cos(actionPhase * 0.19f + 0.9f) * 0.5f + 0.5f
        val slowShift = sin(actionPhase * 0.37f) * 0.62f + cos(actionPhase * 0.23f) * 0.38f

        // Real human contrapposto hip sway (pelvis leads weight transfer between planted feet).
        val hipSwayX = when (motionStyle) {
            StageMotionStyle.Groove -> dstW * (0.056f + 0.030f * phraseSlow) * active * sinG
            StageMotionStyle.Walk -> dstW * 0.038f * active * sinG
            StageMotionStyle.Hop -> dstW * 0.022f * active * sinG
            StageMotionStyle.Poise -> dstW * 0.026f * max(active, 0.40f) * slowShift
            StageMotionStyle.Calm -> dstW * 0.014f * slowShift
        }
        // Upper torso counter-sways in an organic S-curve rather than tipping rigidly sideways.
        val torsoCounterX = -hipSwayX * when (motionStyle) {
            StageMotionStyle.Groove -> 0.58f + 0.18f * phraseAlt
            StageMotionStyle.Walk -> 0.48f
            else -> 0.42f
        }
        // Extra subtle shoulder-level groove lean that pivots cleanly from the hips (never the head!).
        val upperBodyTiltOffsetX = when (motionStyle) {
            StageMotionStyle.Groove -> dstW * 0.028f * active * (sin(actionPhase + 0.65f) * phraseAlt - sinG * (1f - phraseAlt) * 0.5f)
            StageMotionStyle.Walk -> dstW * 0.012f * active * cosG
            StageMotionStyle.Poise -> dstW * 0.014f * max(active, 0.35f) * sin(actionPhase * 0.41f)
            else -> dstW * 0.004f * sin(actionPhase * 0.35f)
        }

        // Grounded knee-flex dip (torso/hips lower gracefully on beat while planted shoes stay at dy = 0!).
        val doubleBeat = 0.5f + 0.5f * cos(actionPhase * 2f)
        val kneeFlexDip = when (motionStyle) {
            StageMotionStyle.Groove -> dstH * (0.022f + 0.012f * phraseSlow) * active * doubleBeat
            StageMotionStyle.Walk -> dstH * 0.014f * active * abs(sinG)
            StageMotionStyle.Hop -> dstH * 0.020f * active * max(0f, -sinG)
            StageMotionStyle.Poise -> dstH * 0.0055f * max(active, 0.30f) * (0.5f + 0.5f * cosG)
            StageMotionStyle.Calm -> dstH * 0.0028f * (0.5f + 0.5f * cos(actionPhase * 0.45f))
        }

        // Expressive opposing shoulder rolls (cute rhythmic lift-and-drop like natural idol choreography).
        val rollMag = when (motionStyle) {
            StageMotionStyle.Groove -> dstH * (0.015f + 0.010f * phraseAlt) * active
            StageMotionStyle.Walk -> dstH * 0.008f * active
            StageMotionStyle.Hop -> dstH * 0.009f * active
            StageMotionStyle.Poise -> dstH * 0.006f * max(active, 0.35f)
            StageMotionStyle.Calm -> dstH * 0.0028f
        }
        val shoulderRollLeft = rollMag * sin(actionPhase + 0.4f)
        val shoulderRollRight = -rollMag * sin(actionPhase + 0.4f)

        // Articulated opposing arm, elbow & hand sway swinging fluidly from the shoulder sockets.
        val armSwingAmp = when (motionStyle) {
            StageMotionStyle.Groove -> dstW * (0.068f + 0.030f * phraseAlt) * active
            StageMotionStyle.Walk -> dstW * 0.064f * active
            StageMotionStyle.Hop -> dstW * 0.048f * active
            StageMotionStyle.Poise -> dstW * 0.026f * max(active, 0.35f)
            StageMotionStyle.Calm -> dstW * 0.010f
        }
        val armDropSwingAmp = when (motionStyle) {
            StageMotionStyle.Groove -> dstH * (0.022f + 0.012f * phraseSlow) * active
            StageMotionStyle.Walk -> dstH * 0.012f * active
            StageMotionStyle.Hop -> dstH * 0.016f * active
            StageMotionStyle.Poise -> dstH * 0.006f * max(active, 0.35f)
            else -> dstH * 0.003f
        }

        // Alternating heel/foot lift while the opposite weight-bearing shoe stays flat on the floor!
        val footLiftAmp = when (motionStyle) {
            StageMotionStyle.Walk -> dstH * 0.026f * active
            StageMotionStyle.Groove -> dstH * (0.015f + 0.008f * phraseSlow) * active
            StageMotionStyle.Hop -> dstH * jumpArcNorm.coerceIn(0f, 0.14f) * 0.30f
            else -> 0f
        }

        // Expressive human head counter-stabilization & cute rhythmic groove tilt.
        val grooveHeadTilt = when (motionStyle) {
            StageMotionStyle.Groove -> 4.8f * active * sin(actionPhase * 0.55f + 0.35f)
            StageMotionStyle.Walk -> 2.0f * active * sinG
            StageMotionStyle.Poise -> 2.4f * max(active, 0.35f) * slowShift
            else -> 1.1f * slowShift
        }
        val headTiltDeg = (pose.headTiltDegrees * 0.85f + grooveHeadTilt).coerceIn(-11f, 11f)
        val headRad = Math.toRadians(headTiltDeg.toDouble())
        val cosH = cos(headRad).toFloat()
        val sinH = sin(headRad).toFloat()
        val headShiftX = pose.headShiftX * 0.45f * density
        val headNodY = pose.headNodY * 0.45f * density

        val breathScale = (pose.torsoBreathScale * 0.996f + 0.004f).coerceIn(0.985f, 1.03f)
        val breathShiftY = pose.torsoShiftY * 0.45f * density

        return BiomechFrame(
            centerX = centerX,
            neckPivotY = neckPivotY,
            footYNorm = footYNorm,
            headShiftX = headShiftX,
            headNodY = headNodY,
            headTiltDeg = headTiltDeg,
            cosH = cosH,
            sinH = sinH,
            breathScale = breathScale,
            breathShiftY = breathShiftY,
            hipSwayX = hipSwayX,
            torsoCounterX = torsoCounterX,
            upperBodyTiltOffsetX = upperBodyTiltOffsetX,
            kneeFlexDip = kneeFlexDip,
            armSwingAmp = armSwingAmp,
            armDropSwingAmp = armDropSwingAmp,
            footLiftAmp = footLiftAmp,
            shoulderRollLeft = shoulderRollLeft,
            shoulderRollRight = shoulderRollRight,
            stepPhase = actionPhase,
            sinG = sinG,
            cosG = cosG,
            phraseMix = phraseSlow,
        )
    }

    /**
     * Exact rigid skull transformation applied identically to BOTH the bitmap mesh head vertices
     * AND the facial expression overlay so eyes/blink/blush/mouth can NEVER drift apart.
     */
    fun computeHeadTransform(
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
    ): HeadFrameTransform {
        val f = computeBiomechFrame(
            dstLeft, dstTop, dstW, dstH, density, spec, pose, motionStyle, actionPhase, actionIntensity, jumpArcNorm,
        )
        val bodyHeadOffsetX = f.torsoCounterX * 0.72f + f.upperBodyTiltOffsetX * 0.95f
        val bodyHeadOffsetY = f.kneeFlexDip * 0.92f
        return HeadFrameTransform(
            offsetX = bodyHeadOffsetX + f.headShiftX,
            offsetY = bodyHeadOffsetY + f.headNodY,
            pivotX = f.centerX,
            pivotY = f.neckPivotY,
            tiltDegrees = f.headTiltDeg,
        )
    }

    /** Rigid head influence weight (`1f` across face/eyes/mouth/crown -> `0f` cleanly across torso). */
    fun headWeight(v: Float, rig: FullBodyRigSpec): Float {
        val rigidEnd = (rig.mouthY + 0.010f).coerceIn(0.14f, 0.25f)
        val blendEnd = (rig.neckY + 0.044f).coerceIn(rigidEnd + 0.032f, 0.30f)
        if (v <= rigidEnd) return 1f
        if (v >= blendEnd) return 0f
        return 1f - smoothstep(((v - rigidEnd) / (blendEnd - rigidEnd)).coerceIn(0f, 1f))
    }

    /** Outer hair follow-through weight (`0f` strictly across entire face/eyes/mouth/neck box). */
    fun hairWeight(u: Float, v: Float, spec: AnimeCharacterSpec): Float {
        val rig = spec.fullBodyRig
        if (u in 0.35f..0.67f && v in (rig.eyeY - 0.048f)..(rig.neckY + 0.015f)) return 0f
        return when (spec.hairLayout) {
            HairLayout.UpperHairTufts -> {
                val endY = (rig.eyeY - 0.025f).coerceIn(0.08f, 0.16f)
                if (v >= endY) return 0f
                smoothstep(((endY - v) / (endY - 0.02f).coerceAtLeast(0.04f)).coerceIn(0f, 1f))
            }
            HairLayout.CyberLeftFlow -> {
                if (u >= 0.40f || v <= 0.05f || v >= 0.44f) return 0f
                val x = smoothstep(((0.40f - u) / 0.24f).coerceIn(0f, 1f))
                val y = smoothstep(((v - 0.05f) / 0.10f).coerceIn(0f, 1f)) *
                    (1f - smoothstep(((v - 0.28f) / 0.16f).coerceIn(0f, 1f)))
                (x * y).coerceIn(0f, 1f)
            }
            HairLayout.SymmetricLongHair -> {
                if (v <= 0.06f || v >= 0.40f) return 0f
                val side = when {
                    u < 0.36f -> smoothstep(((0.36f - u) / 0.18f).coerceIn(0f, 1f))
                    u > 0.64f -> smoothstep(((u - 0.64f) / 0.18f).coerceIn(0f, 1f))
                    else -> 0f
                }
                if (side <= 0f) return 0f
                val y = smoothstep(((v - 0.06f) / 0.09f).coerceIn(0f, 1f)) *
                    (1f - smoothstep(((v - 0.29f) / 0.11f).coerceIn(0f, 1f)))
                (side * y).coerceIn(0f, 1f)
            }
        }
    }

    /** Computes continuous grounded full-body deformed mesh vertex positions inside `(dstLeft, dstTop, dstW, dstH)`. */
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
        val f = computeBiomechFrame(
            dstLeft, dstTop, dstW, dstH, density, spec, pose, motionStyle, actionPhase, actionIntensity, jumpArcNorm,
        )
        val headBodyX = f.torsoCounterX * 0.72f + f.upperBodyTiltOffsetX * 0.95f
        val headBodyY = f.kneeFlexDip * 0.92f
        val headPivotY = f.neckPivotY + headBodyY
        val headPivotX = f.centerX + headBodyX

        var idx = 0
        for (row in 0..MESH_ROWS) {
            val v = row.toFloat() / MESH_ROWS
            val baseY = dstTop + dstH * v
            val wH = headWeight(v, rig)
            val wT = 1f - wH

            // Smooth vertical biomechanical weights (pelvis, upper torso, spine bend, knee bend, arms).
            val wHip = smoothBell(v, center = 0.50f, halfSpan = 0.26f)
            val wUpperTorso = smoothBell(v, center = 0.30f, halfSpan = 0.16f)
            val wSpineTilt = smoothstep(((0.56f - v) / 0.36f).coerceIn(0f, 1f))
            val wKneeBend = smoothBell(v, center = 0.72f, halfSpan = 0.19f)

            // Ground lock: goes smoothly to 0f at shoe soles so weight-bearing shoes stay glued to the floor!
            val aboveFeet = 1f - smoothstep(((v - (f.footYNorm - 0.14f)) / 0.14f).coerceIn(0f, 1f))
            val bodyDropFactor = smoothstep(((f.footYNorm - v) / (f.footYNorm - 0.22f)).coerceIn(0f, 1f))

            // Arm depth grows smoothly from shoulder socket (0.24) down to fingertips (0.56).
            val armPendulum = smoothstep(((v - 0.24f) / 0.26f).coerceIn(0f, 1f)) *
                (1f - smoothstep(((v - 0.52f) / 0.11f).coerceIn(0f, 1f)))

            for (col in 0..MESH_COLS) {
                val u = col.toFloat() / MESH_COLS
                val baseX = dstLeft + dstW * u

                // 1. Torso breathing & grounded knee-flex dip (zero upward levitation!).
                var tx = f.centerX + (baseX - f.centerX) * (1f + (f.breathScale - 1f) * wUpperTorso)
                var ty = baseY + f.breathShiftY * wUpperTorso + f.kneeFlexDip * bodyDropFactor

                // 2. Real human contrapposto S-curve: pelvis shifts toward planted foot, spine counter-leans.
                tx += f.hipSwayX * wHip * aboveFeet + f.torsoCounterX * wUpperTorso + f.upperBodyTiltOffsetX * wSpineTilt

                // 3. Asymmetric rolling shoulders out-of-phase (natural human groove & breathing).
                val leftOuter = if (u < 0.42f) smoothstep(((0.42f - u) / 0.26f).coerceIn(0f, 1f)) else 0f
                val rightOuter = if (u > 0.58f) smoothstep(((u - 0.58f) / 0.26f).coerceIn(0f, 1f)) else 0f
                ty += (pose.leftShoulderShiftY * leftOuter * 0.45f * density + f.shoulderRollLeft * leftOuter) * wUpperTorso
                ty += (pose.rightShoulderShiftY * rightOuter * 0.45f * density + f.shoulderRollRight * rightOuter) * wUpperTorso

                // 4. Opposing natural arm, forearm & wrist groove anchored at shoulder sockets.
                if (armPendulum > 0.01f && f.armSwingAmp > 0.01f) {
                    val leftSwing = sin(f.stepPhase + 0.35f) * f.phraseMix + sin(f.stepPhase * 0.5f + 0.2f) * (1f - f.phraseMix)
                    val rightSwing = -leftSwing * 0.90f + cos(f.stepPhase * 0.72f) * 0.20f
                    val armSideOffset = leftOuter * leftSwing + rightOuter * rightSwing
                    // Lower forearm bends slightly out-of-phase for soft organic wrist follow-through.
                    val elbowLag = smoothstep(((v - 0.34f) / 0.18f).coerceIn(0f, 1f))
                    val wristLift = (sin(f.stepPhase * 1.15f - 0.7f) * leftOuter - cos(f.stepPhase * 1.15f - 0.7f) * rightOuter) * elbowLag
                    tx += armSideOffset * armPendulum * f.armSwingAmp
                    ty -= (armSideOffset * 0.52f + wristLift * 0.48f) * armPendulum * f.armDropSwingAmp * (if (u < 0.5f) 1f else -1f)
                }

                // 4b. Soft fabric / skirt & jacket hem secondary inertia flare lagging gently behind hip sway.
                val wHem = smoothBell(v, center = 0.58f, halfSpan = 0.16f)
                if (wHem > 0.01f) {
                    val outerEdge = ((abs(u - 0.5f) - 0.08f) / 0.34f).coerceIn(0f, 1f)
                    val hemLag = sin(f.stepPhase - 0.85f) * (if (motionStyle == StageMotionStyle.Groove) 1.0f else 0.48f)
                    val flutter = cos(f.stepPhase * 1.7f + u * 6.0f) * 0.22f
                    val hemAmp = dstW * (0.022f * active + 0.005f)
                    tx += (hemLag + flutter) * hemAmp * wHem * (0.45f + 0.55f * outerEdge)
                    ty += abs(hemLag) * dstH * 0.003f * wHem * outerEdge
                }

                // 5. Alternating knee bend & single-heel lift (planted weight-bearing shoe stays flat on floor!).
                val legSideLeft = if (u < 0.48f) 1f else 0f
                val legSideRight = if (u > 0.52f) 1f else 0f
                val kneeBendDir = if (u < 0.5f) f.sinG else -f.sinG
                tx += kneeBendDir * dstW * 0.022f * active * wKneeBend * when (motionStyle) {
                    StageMotionStyle.Walk -> 1.15f
                    StageMotionStyle.Groove -> 1.12f
                    else -> 0.25f
                }
                if (v > 0.72f && f.footLiftAmp > 0.01f) {
                    val footWeight = smoothstep(((v - 0.72f) / (f.footYNorm - 0.72f).coerceAtLeast(0.08f)).coerceIn(0f, 1f))
                    val liftPhase = when (motionStyle) {
                        StageMotionStyle.Hop -> 1f
                        else -> max(0f, legSideLeft * f.sinG + legSideRight * -f.sinG)
                    }
                    // Unloaded heel lifts subtly while the opposite planted foot remains at dy = 0 on the floor!
                    ty -= liftPhase * footWeight * f.footLiftAmp
                }

                // Rigid skull transform using EXACT shared parameters with [computeHeadTransform].
                val headBaseX = baseX + headBodyX
                val headBaseY = baseY + headBodyY
                val hdx = headBaseX - headPivotX
                val hdy = headBaseY - headPivotY
                val hx = hdx * f.cosH - hdy * f.sinH + headPivotX + f.headShiftX
                val hy = hdx * f.sinH + hdy * f.cosH + headPivotY + f.headNodY

                var x = tx * wT + hx * wH
                var y = ty * wT + hy * wH

                // 6. Flowing multi-harmonic outer hair sway with vertical tip lag (face/eyes/mouth strictly untouched!).
                val wHair = hairWeight(u, v, spec)
                if (wHair > 0.001f) {
                    val swayDeg = when {
                        spec.hairLayout == HairLayout.UpperHairTufts -> pose.topHairShiftDp * 1.05f
                        u < 0.5f -> pose.leftHairSwayDeg * 1.15f
                        else -> -pose.rightHairSwayDeg * 1.15f
                    }
                    val tipFlow = sin(f.stepPhase * 1.15f - v * 5.2f) * (1.2f + 1.6f * active)
                    val swayPx = (swayDeg * 0.72f + pose.hairLagDeg * 0.48f + tipFlow + f.hipSwayX * 0.18f) * density * 0.52f
                    x += swayPx * wHair
                    y += abs(swayPx) * 0.12f * wHair
                }

                outVerts[idx++] = x
                outVerts[idx++] = y
            }
        }
    }

    /**
     * Subtle, natural facial expressions drawn strictly inside the shared [computeHeadTransform]
     * coordinate space so eyes, blink lids, blush, and talking mouth ALWAYS stay locked to the face.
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
        clock: Float = 0f,
    ) {
        val rig = spec.fullBodyRig
        val eyeY = dstTop + dstH * rig.eyeY
        val leftEyeX = dstLeft + dstW * rig.leftEyeX
        val rightEyeX = dstLeft + dstW * rig.rightEyeX
        val eyeSpan = abs(rightEyeX - leftEyeX).coerceAtLeast(dstW * 0.08f)
        val mouthX = dstLeft + dstW * rig.resolvedMouthX
        val mouthY = dstTop + dstH * rig.mouthY

        // 0. Dual luminous anime iris catchlights bringing eyes to HD life.
        with(AnimeHdAtmosphere) {
            drawLuminousIrisCatchlights(
                leftEyeX = leftEyeX,
                rightEyeX = rightEyeX,
                eyeY = eyeY,
                eyeSpan = eyeSpan,
                heightRef = dstH,
                gazeX = pose.eyeGazeX,
                gazeY = pose.eyeGazeY,
                blink = blink,
                clock = clock,
                accentTint = spec.glowPrimary,
            )
        }

        // 1. Soft rosy cheek blush with delicate warm sheen streaks.
        if (pose.blushAlpha > 0.01f) {
            val blushY = eyeY + (mouthY - eyeY) * 0.44f
            with(AnimeHdAtmosphere) {
                drawSoftAnimeBlush(
                    leftEyeX = leftEyeX,
                    rightEyeX = rightEyeX,
                    blushY = blushY,
                    eyeSpan = eyeSpan,
                    blushAlpha = (pose.blushAlpha * 0.82f).coerceAtMost(0.28f),
                )
            }
        }

        // 2. Soft feathered skin-matched eyelid blink OR cute happy closed-eye smile arcs (`^ ^`).
        val blinkAlpha = ((blink - 0.16f) / 0.70f).coerceIn(0f, 1f)
        if (blinkAlpha > 0.06f) {
            val isJoyfulBlink = (emotion == AnimeEmotion.Happy || emotion == AnimeEmotion.Funny) && blinkAlpha > 0.42f
            if (isJoyfulBlink) {
                with(AnimeHdAtmosphere) {
                    drawHappyClosedEyeArcs(
                        leftEyeX = leftEyeX,
                        rightEyeX = rightEyeX,
                        eyeY = eyeY,
                        eyeSpan = eyeSpan,
                        skinColor = rig.skinColor,
                        alpha = blinkAlpha,
                        strokeWidth = max(1.3f, dstW * 0.0075f),
                    )
                }
            } else {
                val smoothB = blinkAlpha * blinkAlpha * (3f - 2f * blinkAlpha)
                val lidW = eyeSpan * 0.42f
                val lidH = eyeSpan * 0.28f * smoothB
                val lashColor = lerp(Color(0xFF2B2127), Color.Black, 0.22f)
                listOf(leftEyeX, rightEyeX).forEach { ex ->
                    drawOval(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                rig.skinColor.copy(alpha = smoothB * 0.94f),
                                rig.skinColor.copy(alpha = smoothB * 0.88f),
                                rig.skinColor.copy(alpha = 0f),
                            ),
                            startY = eyeY - lidH * 0.62f,
                            endY = eyeY + lidH * 0.62f,
                        ),
                        topLeft = Offset(ex - lidW * 0.5f, eyeY - lidH * 0.60f),
                        size = Size(lidW, (lidH * 1.2f).coerceAtLeast(1f)),
                    )
                    val arc = Path().apply {
                        moveTo(ex - lidW * 0.42f, eyeY)
                        quadraticTo(ex, eyeY + lidH * 0.28f, ex + lidW * 0.42f, eyeY)
                    }
                    drawPath(
                        path = arc,
                        color = lashColor.copy(alpha = smoothB * 0.85f),
                        style = Stroke(width = max(1.2f, dstW * 0.0070f), cap = StrokeCap.Round),
                    )
                }
            }
        }

        // 3. Natural live voice-synced anime talking mouth (ONLY opens while speaking, soft feathered edge).
        if (mouthOpen > 0.08f) {
            val openNorm = ((mouthOpen - 0.08f) / 0.76f).coerceIn(0f, 1f)
            val mW = eyeSpan * 0.28f * mouthWidth.coerceIn(0.9f, 1.08f)
            val mH = eyeSpan * (0.04f + 0.16f * openNorm)
            val cavity = Color(0xFF7E2E3B)
            val tongue = Color(0xFFE77E8C)
            val lipLine = Color(0xFF532428)

            // Soft feathered skin blend smoothly masks the static closed line (zero hard sticker edge!).
            val patchR = max(mW * 0.92f, mH * 1.35f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        rig.skinColor.copy(alpha = (0.86f * openNorm + 0.10f).coerceAtMost(0.94f)),
                        rig.skinColor.copy(alpha = 0f),
                    ),
                    center = Offset(mouthX, mouthY),
                    radius = patchR,
                ),
                radius = patchR,
                center = Offset(mouthX, mouthY),
            )
            // Warm anime mouth cavity.
            drawOval(
                color = cavity.copy(alpha = (0.55f + 0.45f * openNorm).coerceAtMost(0.96f)),
                topLeft = Offset(mouthX - mW * 0.5f, mouthY - mH * 0.36f),
                size = Size(mW, mH),
            )
            // Subtle pink inner tongue on wider vowels.
            if (openNorm > 0.35f) {
                drawOval(
                    color = tongue.copy(alpha = 0.86f),
                    topLeft = Offset(mouthX - mW * 0.30f, mouthY + mH * 0.14f),
                    size = Size(mW * 0.60f, mH * 0.34f),
                )
            }
            // Delicate upper lip arc.
            val topLip = Path().apply {
                moveTo(mouthX - mW * 0.48f, mouthY - mH * 0.10f)
                quadraticTo(mouthX, mouthY - mH * 0.44f, mouthX + mW * 0.48f, mouthY - mH * 0.10f)
            }
            drawPath(
                path = topLip,
                color = lipLine.copy(alpha = 0.72f),
                style = Stroke(width = max(0.9f, dstW * 0.0055f), cap = StrokeCap.Round),
            )
        }

        // 4. Tiny warm laugh curve under eyes only when Funny.
        if (emotion == AnimeEmotion.Funny && blink < 0.45f) {
            val sqW = eyeSpan * 0.20f
            val sy = eyeY + (mouthY - eyeY) * 0.28f
            val col = Color(0xFF5A3E36).copy(alpha = 0.26f)
            listOf(leftEyeX, rightEyeX).forEach { ex ->
                val p = Path().apply {
                    moveTo(ex - sqW, sy)
                    quadraticTo(ex, sy - eyeSpan * 0.05f, ex + sqW, sy)
                }
                drawPath(p, color = col, style = Stroke(width = max(0.9f, dstW * 0.005f), cap = StrokeCap.Round))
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
