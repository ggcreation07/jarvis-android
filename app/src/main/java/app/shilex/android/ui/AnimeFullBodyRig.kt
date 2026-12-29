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
 * Pure JVM-testable continuous human biomechanical mesh deformer & pixel-locked multi-viseme
 * facial expression renderer for seamless `9:16` full-body anime illustrations (`768 × 1376`).
 *
 * Key guarantees:
 * 1. **Zero head/eye/mouth drift**: Both [computeMeshVertices] and [drawFullBodyExpressionOverlay]
 *    consume the exact same [HeadFrameTransform] computed by [computeHeadTransform], so eyes,
 *    brows, blink lids, blush, tears, and viseme mouth stay mathematically glued to the skull.
 * 2. **Anatomically natural motion (NO diagonal rubber-sheet shearing!)**: Gentle grounded weight
 *    shifts, smooth chest breathing, rolling shoulders, confined outer-arm/hand sway, and lagged
 *    hair/cloth physics keep outfits, hoodies, and proportions crisp while feeling continuously alive.
 * 3. **Grounded weight-bearing shoes**: Feet stay firmly planted on the floor shadow (`dy = 0` at
 *    `v == footBottomY`) with alternating unloaded heel bounce during lively conversation.
 */
internal object AnimeFullBodyRig {
    /** Exact native `height / width` ratio of the bundled `768×1376` full-body illustrations. */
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
        val hairPhysicsScale: Float,
        val clothPhysicsScale: Float,
        val shoulderBreathLift: Float,
        val jawDropY: Float,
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
        mouthOpen: Float = 0f,
    ): BiomechFrame {
        val rig = spec.fullBodyRig
        val p = AnimePersonalityProfile.forSpec(spec)
        val active = actionIntensity.coerceIn(0f, 1f)
        val centerX = dstLeft + dstW * ((rig.leftEyeX + rig.rightEyeX) * 0.5f)
        val neckPivotY = dstTop + dstH * rig.neckY
        val footYNorm = rig.footBottomY.coerceIn(0.92f, 0.995f)

        val sinG = sin(actionPhase)
        val cosG = cos(actionPhase)
        val phraseSlow = sin(actionPhase * 0.27f) * 0.5f + 0.5f
        val phraseAlt = cos(actionPhase * 0.19f + 0.9f) * 0.5f + 0.5f
        val slowShift = sin(actionPhase * 0.37f) * 0.62f + cos(actionPhase * 0.23f) * 0.38f

        // Gentle, natural human weight shift (subtle organic balance even in Calm, zero dance bounce!).
        val swayScale = p.swayWidthScale
        val hipSwayX = when (motionStyle) {
            StageMotionStyle.Groove -> dstW * (0.014f + 0.004f * phraseSlow) * active * sinG * swayScale
            StageMotionStyle.Walk -> dstW * 0.013f * active * sinG * swayScale
            StageMotionStyle.Hop -> dstW * 0.008f * active * sinG * swayScale
            StageMotionStyle.Poise -> dstW * 0.009f * max(active, 0.22f) * slowShift * swayScale
            StageMotionStyle.Calm -> dstW * 0.0065f * active * slowShift * swayScale
        }
        // Subtle aligned counter-balance (never opposing hard enough to skew chest vs waist!).
        val torsoCounterX = -hipSwayX * 0.34f
        val upperBodyTiltOffsetX = when (motionStyle) {
            StageMotionStyle.Groove -> dstW * 0.005f * active * sin(actionPhase + 0.55f) * swayScale
            StageMotionStyle.Walk -> dstW * 0.004f * active * cosG * swayScale
            StageMotionStyle.Poise -> dstW * 0.004f * max(active, 0.20f) * sin(actionPhase * 0.41f) * swayScale
            StageMotionStyle.Hop -> dstW * 0.0025f * active * sin(actionPhase * 0.35f) * swayScale
            StageMotionStyle.Calm -> dstW * 0.0032f * active * sin(actionPhase * 0.33f + 0.4f) * swayScale
        }

        // Subtle knee-relaxation breath dip (grounded, never bouncing!).
        val kneeFlexDip = when (motionStyle) {
            StageMotionStyle.Groove -> dstH * (0.008f + 0.003f * phraseSlow) * active * (0.5f + 0.5f * cos(actionPhase * 2f))
            StageMotionStyle.Walk -> dstH * 0.008f * active * abs(sinG)
            StageMotionStyle.Hop -> dstH * 0.010f * active * max(0f, -sinG)
            StageMotionStyle.Poise -> dstH * 0.0028f * max(active, 0.20f) * (0.5f + 0.5f * cosG)
            StageMotionStyle.Calm -> dstH * 0.0018f * active * (0.5f + 0.5f * sin(actionPhase * 0.42f))
        }

        // Expressive relaxed shoulder breathing & micro-rolls (never stiff/frozen!).
        val shExp = p.shoulderExpressiveness
        val rollMag = when (motionStyle) {
            StageMotionStyle.Groove -> dstH * (0.007f + 0.003f * phraseAlt) * active * shExp
            StageMotionStyle.Walk -> dstH * 0.0055f * active * shExp
            StageMotionStyle.Hop -> dstH * 0.006f * active * shExp
            StageMotionStyle.Poise -> dstH * 0.0042f * max(active, 0.24f) * shExp
            StageMotionStyle.Calm -> dstH * 0.0028f * active * shExp
        }
        val shoulderRollLeft = rollMag * sin(actionPhase + 0.45f)
        val shoulderRollRight = -rollMag * sin(actionPhase + 0.45f)

        // Subtle natural outer-sleeve & hand relaxation/emphasis (zero dance waving!).
        val armSwingAmp = when (motionStyle) {
            StageMotionStyle.Groove -> dstW * (0.016f + 0.006f * phraseAlt) * active * shExp
            StageMotionStyle.Walk -> dstW * 0.018f * active * shExp
            StageMotionStyle.Hop -> dstW * 0.014f * active * shExp
            StageMotionStyle.Poise -> dstW * 0.012f * max(active, 0.22f) * shExp
            StageMotionStyle.Calm -> dstW * 0.0075f * active * shExp
        }
        val armDropSwingAmp = when (motionStyle) {
            StageMotionStyle.Groove -> dstH * (0.010f + 0.004f * phraseSlow) * active * shExp
            StageMotionStyle.Walk -> dstH * 0.009f * active * shExp
            StageMotionStyle.Hop -> dstH * 0.009f * active * shExp
            StageMotionStyle.Poise -> dstH * 0.0062f * max(active, 0.22f) * shExp
            StageMotionStyle.Calm -> dstH * 0.0040f * active * shExp
        }

        // Planted weight-bearing shoes in Calm & Poise (no hopping/dancing!).
        val footLiftAmp = when (motionStyle) {
            StageMotionStyle.Walk -> dstH * 0.020f * active
            StageMotionStyle.Groove -> dstH * (0.008f + 0.004f * phraseSlow) * active
            StageMotionStyle.Hop -> dstH * jumpArcNorm.coerceIn(0f, 0.14f) * 0.22f
            else -> 0f
        }

        // Expressive natural head tilt & subtle organic glances (alive even in Calm!).
        val grooveHeadTilt = when (motionStyle) {
            StageMotionStyle.Groove -> 2.8f * active * sin(actionPhase * 0.55f + 0.35f) * p.headTiltScale
            StageMotionStyle.Walk -> 1.8f * active * sinG * p.headTiltScale
            StageMotionStyle.Poise -> 2.0f * max(active, 0.22f) * slowShift * p.headTiltScale
            StageMotionStyle.Calm -> 1.4f * active * slowShift * p.headTiltScale
            StageMotionStyle.Hop -> 2.0f * active * sin(actionPhase * 0.7f) * p.headTiltScale
        }
        val headTiltGain = if (motionStyle == StageMotionStyle.Calm) 0.78f else 0.88f
        val headTiltDeg = (pose.headTiltDegrees * headTiltGain + grooveHeadTilt).coerceIn(-9.5f, 9.5f)
        val headRad = Math.toRadians(headTiltDeg.toDouble())
        val cosH = cos(headRad).toFloat()
        val sinH = sin(headRad).toFloat()
        val headShiftX = pose.headShiftX * (if (motionStyle == StageMotionStyle.Calm) 0.28f else 0.45f) * density
        // Coupled speaking rhythm: subtle chin/head micro-nod follows mouth opening smoothly.
        val jawMicroNod = mouthOpen.coerceIn(0f, 1f) * dstH * 0.0022f
        val headNodY = pose.headNodY * (if (motionStyle == StageMotionStyle.Calm) 0.44f else 0.48f) * density + jawMicroNod

        val breathScale = (pose.torsoBreathScale * 0.996f + 0.004f).coerceIn(0.985f, 1.032f)
        val breathShiftY = pose.torsoShiftY * (if (motionStyle == StageMotionStyle.Calm) 0.42f else 0.48f) * density
        // Coupled hierarchy: inhaling chest expansion gently lifts shoulders & upper sleeves together.
        val shoulderBreathLift = -((breathScale - 1f).coerceAtLeast(0f)) * dstH * 0.18f
        val jawDropY = mouthOpen.coerceIn(0f, 1f) * dstH * 0.0040f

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
            hairPhysicsScale = p.hairPhysicsScale,
            clothPhysicsScale = p.clothPhysicsScale,
            shoulderBreathLift = shoulderBreathLift,
            jawDropY = jawDropY,
        )
    }

    /**
     * Exact rigid skull transformation applied identically to BOTH the bitmap mesh head vertices
     * AND the facial expression overlay so eyes/brows/blink/blush/mouth can NEVER drift apart.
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
        mouthOpen: Float = 0f,
    ): HeadFrameTransform {
        val f = computeBiomechFrame(
            dstLeft, dstTop, dstW, dstH, density, spec, pose, motionStyle, actionPhase, actionIntensity, jumpArcNorm, mouthOpen,
        )
        val bodyHeadOffsetX = f.torsoCounterX * 0.72f + f.upperBodyTiltOffsetX * 0.95f
        val bodyHeadOffsetY = f.kneeFlexDip * 0.92f + f.shoulderBreathLift * 0.35f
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
        mouthOpen: Float = 0f,
    ) {
        val rig = spec.fullBodyRig
        val active = actionIntensity.coerceIn(0f, 1f)
        val f = computeBiomechFrame(
            dstLeft, dstTop, dstW, dstH, density, spec, pose, motionStyle, actionPhase, actionIntensity, jumpArcNorm, mouthOpen,
        )
        val headBodyX = f.torsoCounterX * 0.72f + f.upperBodyTiltOffsetX * 0.95f
        val headBodyY = f.kneeFlexDip * 0.92f + f.shoulderBreathLift * 0.35f
        val headPivotY = f.neckPivotY + headBodyY
        val headPivotX = f.centerX + headBodyX

        var idx = 0
        for (row in 0..MESH_ROWS) {
            val v = row.toFloat() / MESH_ROWS
            val baseY = dstTop + dstH * v
            val wH = headWeight(v, rig)
            val wT = 1f - wH

            // Smooth vertical biomechanical weights (pelvis, upper torso, spine bend, knee bend).
            val wHip = smoothBell(v, center = 0.52f, halfSpan = 0.28f)
            val wUpperTorso = smoothBell(v, center = 0.31f, halfSpan = 0.18f)
            val wSpineTilt = smoothstep(((0.56f - v) / 0.36f).coerceIn(0f, 1f))
            val wKneeBend = smoothBell(v, center = 0.72f, halfSpan = 0.18f)

            // Ground lock: goes smoothly to 0f at shoe soles so weight-bearing shoes stay glued to the floor!
            val aboveFeet = 1f - smoothstep(((v - (f.footYNorm - 0.16f)) / 0.16f).coerceIn(0f, 1f))
            val bodyDropFactor = smoothstep(((f.footYNorm - v) / (f.footYNorm - 0.22f)).coerceIn(0f, 1f))

            // Outer arm/sleeve sway zone strictly from elbow/sleeve down to fingertips (never warps chest!).
            val armPendulum = smoothstep(((v - 0.28f) / 0.22f).coerceIn(0f, 1f)) *
                (1f - smoothstep(((v - 0.54f) / 0.10f).coerceIn(0f, 1f)))

            for (col in 0..MESH_COLS) {
                val u = col.toFloat() / MESH_COLS
                val baseX = dstLeft + dstW * u

                // 1. Gentle chest breathing & grounded knee-flex dip (zero upward levitation!).
                var tx = f.centerX + (baseX - f.centerX) * (1f + (f.breathScale - 1f) * wUpperTorso)
                var ty = baseY + (f.breathShiftY + f.shoulderBreathLift) * wUpperTorso + f.kneeFlexDip * bodyDropFactor

                // 2. Natural gentle weight transfer (ZERO diagonal parallelogram shearing!).
                tx += f.hipSwayX * wHip * aboveFeet + f.torsoCounterX * wUpperTorso + f.upperBodyTiltOffsetX * wSpineTilt

                // 3. Asymmetric rolling shoulders coupled to breathing lift (natural human rhythm).
                val leftOuter = if (u < 0.42f) smoothstep(((0.42f - u) / 0.26f).coerceIn(0f, 1f)) else 0f
                val rightOuter = if (u > 0.58f) smoothstep(((u - 0.58f) / 0.26f).coerceIn(0f, 1f)) else 0f
                val sleeveLift = f.shoulderBreathLift * 0.55f
                ty += (pose.leftShoulderShiftY * leftOuter * 0.45f * density + f.shoulderRollLeft * leftOuter + sleeveLift * leftOuter) * wUpperTorso
                ty += (pose.rightShoulderShiftY * rightOuter * 0.45f * density + f.shoulderRollRight * rightOuter + sleeveLift * rightOuter) * wUpperTorso

                // 4. Confined outer-sleeve & hand emphasis strictly outside central torso (`u < 0.34 || u > 0.66`),
                //    lagging slightly behind shoulder rolls for realistic connected-joint inertia.
                val sleeveLeft = if (u < 0.34f) smoothstep(((0.34f - u) / 0.22f).coerceIn(0f, 1f)) else 0f
                val sleeveRight = if (u > 0.66f) smoothstep(((u - 0.66f) / 0.22f).coerceIn(0f, 1f)) else 0f
                if (armPendulum > 0.01f && (sleeveLeft > 0f || sleeveRight > 0f) && f.armSwingAmp > 0.01f) {
                    val leftSwing = sin(f.stepPhase + 0.15f) * f.phraseMix + sin(f.stepPhase * 0.5f + 0.1f) * (1f - f.phraseMix)
                    val rightSwing = -leftSwing * 0.85f + cos(f.stepPhase * 0.72f - 0.18f) * 0.22f
                    val armSideOffset = sleeveLeft * leftSwing + sleeveRight * rightSwing
                    val elbowLag = smoothstep(((v - 0.36f) / 0.16f).coerceIn(0f, 1f))
                    val wristLift = (sin(f.stepPhase * 1.15f - 0.82f) * sleeveLeft - cos(f.stepPhase * 1.15f - 0.82f) * sleeveRight) * elbowLag
                    tx += armSideOffset * armPendulum * f.armSwingAmp
                    ty -= (armSideOffset * 0.46f + wristLift * 0.54f) * armPendulum * f.armDropSwingAmp * (if (u < 0.5f) 1f else -1f)
                }

                // 4b. Secondary cloth/hem/ribbon flutter synced to torso weight shift (zero waving when calm!).
                val wHem = smoothBell(v, center = 0.58f, halfSpan = 0.15f)
                if (wHem > 0.01f && active > 0.14f && motionStyle != StageMotionStyle.Calm) {
                    val outerEdge = ((abs(u - 0.5f) - 0.12f) / 0.34f).coerceIn(0f, 1f)
                    if (outerEdge > 0f) {
                        val hemLag = sin(f.stepPhase - 0.9f) * (if (motionStyle == StageMotionStyle.Groove) 1.0f else 0.50f)
                        val flutter = cos(f.stepPhase * 1.75f + u * 6.5f) * 0.24f
                        val hemAmp = dstW * (0.012f * active) * f.clothPhysicsScale
                        tx += (hemLag + flutter) * hemAmp * wHem * outerEdge + f.hipSwayX * 0.22f * wHem * outerEdge
                        ty += abs(hemLag) * dstH * 0.0020f * active * wHem * outerEdge * f.clothPhysicsScale
                    }
                }

                // 5. Subtle knee flex & single-heel lift (planted weight-bearing shoe stays flat on floor!).
                val legSideLeft = if (u < 0.48f) 1f else 0f
                val legSideRight = if (u > 0.52f) 1f else 0f
                val kneeBendDir = if (u < 0.5f) f.sinG else -f.sinG
                if (active > 0.12f && motionStyle != StageMotionStyle.Calm) {
                    tx += kneeBendDir * dstW * 0.008f * active * wKneeBend * when (motionStyle) {
                        StageMotionStyle.Walk -> 1.1f
                        StageMotionStyle.Groove -> 0.95f
                        else -> 0.25f
                    }
                }
                if (v > 0.72f && f.footLiftAmp > 0.01f) {
                    val footWeight = smoothstep(((v - 0.72f) / (f.footYNorm - 0.72f).coerceAtLeast(0.08f)).coerceIn(0f, 1f))
                    val liftPhase = when (motionStyle) {
                        StageMotionStyle.Hop -> 1f
                        else -> max(0f, legSideLeft * f.sinG + legSideRight * -f.sinG)
                    }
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

                // 6. Flowing outer hair sway: delicate gentle settle when Calm, lively follow-through when moving!
                val wHair = hairWeight(u, v, spec)
                if (wHair > 0.001f) {
                    val hairScaleCalm = if (motionStyle == StageMotionStyle.Calm) 0.52f else 1f
                    val swayDeg = when {
                        spec.hairLayout == HairLayout.UpperHairTufts -> pose.topHairShiftDp * 1.10f
                        u < 0.5f -> pose.leftHairSwayDeg * 1.25f
                        else -> -pose.rightHairSwayDeg * 1.25f
                    } * hairScaleCalm
                    val tipAmp = if (motionStyle == StageMotionStyle.Calm) 0.42f else (0.75f + 1.6f * active)
                    val tipFlow = sin(f.stepPhase * 1.15f - v * 5.2f) * tipAmp * f.hairPhysicsScale
                    val swayPx = (swayDeg * 0.78f + pose.hairLagDeg * 0.42f * hairScaleCalm + tipFlow + f.hipSwayX * 0.14f) * density * 0.48f
                    x += swayPx * wHair
                    y += abs(swayPx) * 0.08f * wHair
                }

                outVerts[idx++] = x
                outVerts[idx++] = y
            }
        }
    }

    /**
     * Rich pixel-locked facial expressions drawn inside the shared [computeHeadTransform] space:
     * - Eye tracking dual luminous iris catchlights
     * - Animated asymmetric eyebrows (Curious, Confused, Serious, Surprised, Sad/Crying, Happy, Excited, Playful)
     * - Soft rosy cheek blush with glossy sheen streaks
     * - Smooth eyelid blinks, happy `^ ^` closed-eye smile arcs, and cute playful winks
     * - Real-time multi-viseme anime mouth (`AA`, `EE`, `OH`, `OO`, `MM`, `Laugh`, `Smile`, `Smirk`, `Surprised`, `Sad`)
     * - Glistening teardrops when Crying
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
        viseme: AnimeViseme = AnimeViseme.Rest,
    ) {
        val rig = spec.fullBodyRig
        val eyeY = dstTop + dstH * rig.eyeY
        val leftEyeX = dstLeft + dstW * rig.leftEyeX
        val rightEyeX = dstLeft + dstW * rig.rightEyeX
        val eyeSpan = abs(rightEyeX - leftEyeX).coerceAtLeast(dstW * 0.08f)
        val mouthX = dstLeft + dstW * rig.resolvedMouthX
        val mouthY = dstTop + dstH * rig.mouthY

        // 0. Dual luminous anime iris catchlights with live gaze tracking.
        with(AnimeHdAtmosphere) {
            drawLuminousIrisCatchlights(
                leftEyeX = leftEyeX,
                rightEyeX = rightEyeX,
                eyeY = eyeY,
                eyeSpan = eyeSpan,
                heightRef = dstH,
                gazeX = pose.eyeGazeX,
                gazeY = pose.eyeGazeY,
                blink = max(blink, pose.winkAmount * 0.5f),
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
                    blushAlpha = (pose.blushAlpha * 0.85f).coerceAtMost(0.30f),
                )
            }
        }

        // 2. Animated expressive eyebrows (missing previously on full-body stage!).
        val browSignal = max(abs(pose.leftBrowLift), max(abs(pose.rightBrowLift), abs(pose.browAsymmetryDeg)))
        if (browSignal > 0.16f && blink < 0.78f) {
            val browColor = Color(0xFF3E2F2C).copy(alpha = (browSignal * 0.46f).coerceIn(0f, 0.52f))
            val strokeW = max(1.1f, dstW * 0.0068f)
            val browWidth = eyeSpan * 0.34f
            val browOffsetY = eyeSpan * 0.25f

            val lBaseY = eyeY - browOffsetY - pose.leftBrowLift * eyeSpan * 0.095f
            val lInnerDrop = if (pose.leftBrowLift < 0f) abs(pose.leftBrowLift) * eyeSpan * 0.095f else 0f
            val lOuterLift = if (pose.leftBrowLift > 0.35f) -pose.leftBrowLift * eyeSpan * 0.045f else 0f
            val leftBrow = Path().apply {
                moveTo(leftEyeX - browWidth * 0.56f, lBaseY + lOuterLift + lInnerDrop * 0.55f)
                quadraticTo(leftEyeX, lBaseY - eyeSpan * 0.055f, leftEyeX + browWidth * 0.50f, lBaseY - lInnerDrop)
            }
            drawPath(leftBrow, color = browColor, style = Stroke(width = strokeW, cap = StrokeCap.Round))

            val rBaseY = eyeY - browOffsetY - pose.rightBrowLift * eyeSpan * 0.095f
            val rInnerDrop = if (pose.rightBrowLift < 0f) abs(pose.rightBrowLift) * eyeSpan * 0.095f else 0f
            val rOuterLift = if (pose.rightBrowLift > 0.35f) -pose.rightBrowLift * eyeSpan * 0.045f else 0f
            val rightBrow = Path().apply {
                moveTo(rightEyeX - browWidth * 0.50f, rBaseY - rInnerDrop)
                quadraticTo(rightEyeX, rBaseY - eyeSpan * 0.055f, rightEyeX + browWidth * 0.56f, rBaseY + rOuterLift + rInnerDrop * 0.55f)
            }
            drawPath(rightBrow, color = browColor, style = Stroke(width = strokeW, cap = StrokeCap.Round))
        }

        // 3. Soft skin-matched eyelid blink, cute happy closed-eye arcs (`^ ^`), OR playful single wink!
        val blinkAlpha = ((blink - 0.16f) / 0.70f).coerceIn(0f, 1f)
        val winkAlpha = ((pose.winkAmount - 0.25f) / 0.60f).coerceIn(0f, 1f)
        val strokeW = max(1.3f, dstW * 0.0075f)
        if (blinkAlpha > 0.06f) {
            val isJoyfulBlink = (emotion == AnimeEmotion.Happy || emotion == AnimeEmotion.Funny || emotion == AnimeEmotion.Excited) && blinkAlpha > 0.38f
            if (isJoyfulBlink) {
                with(AnimeHdAtmosphere) {
                    drawHappyClosedEyeArcs(
                        leftEyeX = leftEyeX,
                        rightEyeX = rightEyeX,
                        eyeY = eyeY,
                        eyeSpan = eyeSpan,
                        skinColor = rig.skinColor,
                        alpha = blinkAlpha,
                        strokeWidth = strokeW,
                    )
                }
            } else {
                drawSingleEyelid(leftEyeX, eyeY, eyeSpan, rig.skinColor, blinkAlpha, strokeW, happyArc = false)
                drawSingleEyelid(rightEyeX, eyeY, eyeSpan, rig.skinColor, blinkAlpha, strokeW, happyArc = false)
            }
        } else if (winkAlpha > 0.08f) {
            // Cute single playful wink on right eye!
            drawSingleEyelid(rightEyeX, eyeY, eyeSpan, rig.skinColor, winkAlpha, strokeW, happyArc = true)
        }

        // 4. Multi-viseme real-time voice-synced mouth (crisp skin-blended vowel & expression shapes!).
        drawFullBodyVisemeMouth(
            mouthX = mouthX,
            mouthY = mouthY,
            eyeSpan = eyeSpan,
            dstW = dstW,
            skinColor = rig.skinColor,
            emotion = emotion,
            mouthOpen = mouthOpen,
            mouthWidth = mouthWidth,
            viseme = viseme,
            smileBias = pose.smileBias,
        )

        // 5. Tiny warm laugh curves under eyes when Funny / Excited.
        if ((emotion == AnimeEmotion.Funny || emotion == AnimeEmotion.Excited) && blink < 0.45f) {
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

        // 6. Glistening animated teardrops when Crying.
        if (emotion == AnimeEmotion.Crying) {
            listOf(leftEyeX to 0f, rightEyeX to 0.44f).forEach { (ex, offset) ->
                val p = (clock * 0.9f + offset) % 1f
                val dropY = eyeY + eyeSpan * 0.14f + p * eyeSpan * 0.56f
                val dropAlpha = if (p < 0.15f) p / 0.15f else (1f - (p - 0.15f) / 0.85f)
                val r = eyeSpan * 0.075f
                val tear = Path().apply {
                    moveTo(ex, dropY - r * 1.7f)
                    quadraticTo(ex + r * 1.15f, dropY, ex, dropY + r * 1.15f)
                    quadraticTo(ex - r * 1.15f, dropY, ex, dropY - r * 1.7f)
                    close()
                }
                drawPath(tear, color = Color(0xFF7DD3FC).copy(alpha = (dropAlpha * 0.88f).coerceIn(0f, 1f)))
                drawCircle(
                    color = Color.White.copy(alpha = (dropAlpha * 0.85f).coerceIn(0f, 1f)),
                    radius = r * 0.34f,
                    center = Offset(ex - r * 0.2f, dropY - r * 0.16f),
                )
            }
        }
    }

    private fun DrawScope.drawSingleEyelid(
        ex: Float,
        eyeY: Float,
        eyeSpan: Float,
        skinColor: Color,
        alpha: Float,
        strokeWidth: Float,
        happyArc: Boolean,
    ) {
        val smoothB = alpha * alpha * (3f - 2f * alpha)
        val lidW = eyeSpan * 0.44f
        val lidH = eyeSpan * (if (happyArc) 0.30f else 0.28f * smoothB)
        val lashColor = lerp(Color(0xFF2B2127), Color.Black, 0.22f)
        drawOval(
            brush = Brush.verticalGradient(
                colors = listOf(
                    skinColor.copy(alpha = smoothB * 0.95f),
                    skinColor.copy(alpha = smoothB * 0.90f),
                    skinColor.copy(alpha = 0f),
                ),
                startY = eyeY - lidH * 0.62f,
                endY = eyeY + lidH * 0.66f,
            ),
            topLeft = Offset(ex - lidW * 0.5f, eyeY - lidH * 0.60f),
            size = Size(lidW, (lidH * 1.24f).coerceAtLeast(1f)),
        )
        val arc = if (happyArc) {
            Path().apply {
                moveTo(ex - lidW * 0.40f, eyeY + lidH * 0.08f)
                quadraticTo(ex, eyeY - lidH * 0.34f, ex + lidW * 0.40f, eyeY + lidH * 0.08f)
            }
        } else {
            Path().apply {
                moveTo(ex - lidW * 0.42f, eyeY)
                quadraticTo(ex, eyeY + lidH * 0.28f, ex + lidW * 0.42f, eyeY)
            }
        }
        drawPath(arc, color = lashColor.copy(alpha = smoothB * 0.90f), style = Stroke(width = strokeWidth, cap = StrokeCap.Round))
    }

    private fun DrawScope.drawFullBodyVisemeMouth(
        mouthX: Float,
        mouthY: Float,
        eyeSpan: Float,
        dstW: Float,
        skinColor: Color,
        emotion: AnimeEmotion,
        mouthOpen: Float,
        mouthWidth: Float,
        viseme: AnimeViseme,
        smileBias: Float,
    ) {
        val cavity = Color(0xFF7E2E3B)
        val tongue = Color(0xFFE98594)
        val teeth = Color(0xFFFFF8F6)
        val lipLine = Color(0xFF532428)
        val lipStroke = max(0.95f, dstW * 0.0056f)

        // Subtle closed-mouth emotional expressions while listening / paused / idle.
        if (mouthOpen <= 0.08f) {
            val exprAlpha = when {
                emotion == AnimeEmotion.Sad || emotion == AnimeEmotion.Crying -> 0.72f
                emotion == AnimeEmotion.Playful || viseme == AnimeViseme.Smirk -> 0.66f
                smileBias > 0.45f || emotion == AnimeEmotion.Happy || emotion == AnimeEmotion.Excited || emotion == AnimeEmotion.Funny -> 0.56f
                else -> 0f
            }
            if (exprAlpha <= 0.05f) return
            val w = eyeSpan * 0.22f
            val patchR = w * 1.15f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(skinColor.copy(alpha = exprAlpha * 0.75f), skinColor.copy(alpha = 0f)),
                    center = Offset(mouthX, mouthY),
                    radius = patchR,
                ),
                radius = patchR,
                center = Offset(mouthX, mouthY),
            )
            val curve = when {
                emotion == AnimeEmotion.Sad || emotion == AnimeEmotion.Crying -> Path().apply {
                    moveTo(mouthX - w * 0.72f, mouthY + eyeSpan * 0.024f)
                    quadraticTo(mouthX, mouthY - eyeSpan * 0.036f, mouthX + w * 0.72f, mouthY + eyeSpan * 0.024f)
                }
                emotion == AnimeEmotion.Playful || viseme == AnimeViseme.Smirk -> Path().apply {
                    moveTo(mouthX - w * 0.68f, mouthY + eyeSpan * 0.008f)
                    quadraticTo(mouthX + w * 0.12f, mouthY + eyeSpan * 0.026f, mouthX + w * 0.80f, mouthY - eyeSpan * 0.042f)
                }
                else -> Path().apply {
                    moveTo(mouthX - w * 0.78f, mouthY - eyeSpan * 0.015f)
                    quadraticTo(mouthX, mouthY + eyeSpan * 0.048f, mouthX + w * 0.78f, mouthY - eyeSpan * 0.015f)
                }
            }
            drawPath(curve, color = lipLine.copy(alpha = exprAlpha), style = Stroke(width = lipStroke, cap = StrokeCap.Round))
            return
        }

        // Active speaking multi-viseme shapes driven by real-time audio envelope & spectral balance!
        val openNorm = ((mouthOpen - 0.08f) / 0.76f).coerceIn(0f, 1f)
        val wMul = when (viseme) {
            AnimeViseme.OO -> 0.56f
            AnimeViseme.OH, AnimeViseme.Surprised -> 0.72f
            AnimeViseme.EE -> 1.18f
            AnimeViseme.Laugh -> 1.24f
            AnimeViseme.MM -> 0.86f
            else -> 1.0f
        }
        val hMul = when (viseme) {
            AnimeViseme.OO -> 1.05f
            AnimeViseme.OH, AnimeViseme.Surprised -> 1.22f
            AnimeViseme.EE -> 0.72f
            AnimeViseme.Laugh -> 1.18f
            AnimeViseme.MM -> 0.34f
            else -> 1.0f
        }
        val mW = eyeSpan * 0.27f * mouthWidth.coerceIn(0.90f, 1.10f) * wMul
        val mH = eyeSpan * (0.042f + 0.165f * openNorm) * hMul

        // Smooth feathered skin blend hides static closed line cleanly (zero sticker border!).
        val patchR = max(mW * 0.96f, mH * 1.40f)
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    skinColor.copy(alpha = (0.88f * openNorm + 0.12f).coerceAtMost(0.96f)),
                    skinColor.copy(alpha = 0f),
                ),
                center = Offset(mouthX, mouthY),
                radius = patchR,
            ),
            radius = patchR,
            center = Offset(mouthX, mouthY),
        )

        if (viseme == AnimeViseme.Laugh) {
            // Joyful anime D-shape laugh mouth.
            val dPath = Path().apply {
                moveTo(mouthX - mW * 0.5f, mouthY - mH * 0.28f)
                quadraticTo(mouthX, mouthY - mH * 0.36f, mouthX + mW * 0.5f, mouthY - mH * 0.28f)
                quadraticTo(mouthX + mW * 0.42f, mouthY + mH * 0.65f, mouthX, mouthY + mH * 0.68f)
                quadraticTo(mouthX - mW * 0.42f, mouthY + mH * 0.65f, mouthX - mW * 0.5f, mouthY - mH * 0.28f)
                close()
            }
            drawPath(dPath, color = cavity.copy(alpha = 0.94f))
            drawOval(
                color = tongue.copy(alpha = 0.90f),
                topLeft = Offset(mouthX - mW * 0.30f, mouthY + mH * 0.14f),
                size = Size(mW * 0.60f, mH * 0.44f),
            )
            drawPath(dPath, color = lipLine.copy(alpha = 0.72f), style = Stroke(width = lipStroke * 0.85f, cap = StrokeCap.Round))
            return
        }

        // Warm anime mouth cavity for AA / EE / OH / OO / Surprised / MM.
        drawOval(
            color = cavity.copy(alpha = (0.58f + 0.42f * openNorm).coerceAtMost(0.96f)),
            topLeft = Offset(mouthX - mW * 0.5f, mouthY - mH * 0.36f),
            size = Size(mW, mH.coerceAtLeast(1.5f)),
        )
        // Subtle crisp upper tooth gleam on wide bright vowels ('AA' / 'EE').
        if ((viseme == AnimeViseme.AA || viseme == AnimeViseme.EE) && openNorm > 0.28f) {
            drawOval(
                color = teeth.copy(alpha = (0.76f * openNorm).coerceAtMost(0.84f)),
                topLeft = Offset(mouthX - mW * 0.30f, mouthY - mH * 0.30f),
                size = Size(mW * 0.60f, (mH * 0.24f).coerceAtLeast(1f)),
            )
        }
        // Soft pink inner tongue on open vowels.
        if (openNorm > 0.32f && viseme != AnimeViseme.MM) {
            drawOval(
                color = tongue.copy(alpha = 0.88f),
                topLeft = Offset(mouthX - mW * 0.29f, mouthY + mH * 0.14f),
                size = Size(mW * 0.58f, mH * 0.36f),
            )
        }
        val topLip = Path().apply {
            moveTo(mouthX - mW * 0.48f, mouthY - mH * 0.12f)
            quadraticTo(mouthX, mouthY - mH * 0.46f, mouthX + mW * 0.48f, mouthY - mH * 0.12f)
        }
        drawPath(topLip, color = lipLine.copy(alpha = 0.76f), style = Stroke(width = lipStroke, cap = StrokeCap.Round))
    }

    private fun smoothBell(v: Float, center: Float, halfSpan: Float): Float {
        val d = abs(v - center)
        if (d >= halfSpan) return 0f
        return 1f - smoothstep((d / halfSpan).coerceIn(0f, 1f))
    }

    private fun smoothstep(t: Float): Float = t * t * (3f - 2f * t)
}
