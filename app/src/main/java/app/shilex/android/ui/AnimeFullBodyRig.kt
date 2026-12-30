package app.shilex.android.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import app.shilex.android.data.AssistantCategory
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin

/**
 * Pure JVM-testable continuous human biomechanical mesh deformer animating the character's
 * **REAL painted eyes and mouth** directly on the image mesh (`Canvas.drawBitmapMesh`).
 *
 * Key guarantees:
 * 1. **Zero fake/overlaid eyes or mouths**: All drawn cartoon eyelids, brows, blush ovals,
 *    iris catchlights, painted mouths, teeth, and tongues are completely removed. Only the
 *    real painted artwork eyes & mouth move naturally via high-density local mesh deformation.
 * 2. **Strict gender separation**: Female-exclusive actions ([StageMotionStyle.Catwalk], curvy
 *    feminine waist/hip rolls) are strictly blocked on [AssistantCategory.Male] avatars.
 * 3. **Full human kinematics & grounded shoes**: Supports realistic `Walk`, female `Catwalk`,
 *    `NodYes`, `ShakeNo`, `Wave`, `BendBow`, `Sit`, and gender-tailored `HipHop` groove while
 *    keeping weight-bearing feet solidly planted on the floor (`y == dstH`) with zero mesh folding.
 */
internal object AnimeFullBodyRig {
    /** Exact native `height / width` ratio of the bundled `768×1376` full-body illustrations. */
    const val FULL_BODY_HEIGHT_RATIO = 1376f / 768f

    const val MESH_COLS = 24
    const val MESH_ROWS = 64
    const val VERTEX_COUNT = (MESH_COLS + 1) * (MESH_ROWS + 1)
    const val FLOAT_ARRAY_SIZE = VERTEX_COUNT * 2

    /** Exact rigid skull transform shared by BOTH mesh vertices and optional crying tear overlay. */
    internal data class HeadFrameTransform(
        val offsetX: Float,
        val offsetY: Float,
        val pivotX: Float,
        val pivotY: Float,
        val tiltDegrees: Float,
    )

    /** Grounded skeletal frame parameters shared between [computeHeadTransform] and [computeMeshVertices]. */
    private data class BiomechFrame(
        val effectiveStyle: StageMotionStyle,
        val isFemale: Boolean,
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
        val sitDepthPx: Float,
        val bowDepthPx: Float,
        val bowForwardX: Float,
        val waveLift: Float,
        val waveSwing: Float,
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
        val active: Float,
        val bodyTurnYaw: Float,
        val bounceEnergy: Float,
        val handLiftL: Float,
        val handLiftR: Float,
        val armInwardL: Float,
        val armInwardR: Float,
        val fingerFlutter: Float,
        val bodyLeanX: Float,
        val bodyLeanY: Float,
        val shoulderPopL: Float,
        val shoulderPopR: Float,
        val hopOffsetY: Float,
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
        bodyTurnYaw: Float = 0f,
        bounceEnergy: Float = 0f,
        handLiftL: Float = 0f,
        handLiftR: Float = 0f,
        armInwardL: Float = 0f,
        armInwardR: Float = 0f,
        fingerFlutter: Float = 0f,
        bodyLeanX: Float = 0f,
        bodyLeanY: Float = 0f,
        shoulderPopL: Float = 0f,
        shoulderPopR: Float = 0f,
    ): BiomechFrame {
        val rig = spec.fullBodyRig
        val p = AnimePersonalityProfile.forSpec(spec)
        val isFemale = spec.category == AssistantCategory.Female
        // Hard gender safety lock inside the rig itself: males NEVER perform Catwalk!
        val effectiveStyle = StageActionContext.enforceGenderPolicy(motionStyle, spec.category)
        val active = actionIntensity.coerceIn(0f, 1f)
        val yaw = bodyTurnYaw.coerceIn(-1f, 1f)
        val bounce = bounceEnergy.coerceIn(0f, 1f)
        val liftL = handLiftL.coerceIn(-0.25f, 1f)
        val liftR = handLiftR.coerceIn(-0.25f, 1f)
        // Strict gender lock: males never pull cute hands inward near cheeks!
        val inL = if (isFemale) armInwardL.coerceIn(-0.35f, 1f) else armInwardL.coerceIn(-0.35f, 0.56f)
        val inR = if (isFemale) armInwardR.coerceIn(-0.35f, 1f) else armInwardR.coerceIn(-0.35f, 0.56f)
        val flutter = fingerFlutter.coerceIn(0f, 1f)
        val leanX = bodyLeanX.coerceIn(-1f, 1f)
        val leanY = bodyLeanY.coerceIn(-0.5f, 1f)
        val popL = shoulderPopL.coerceIn(-1f, 1f)
        val popR = shoulderPopR.coerceIn(-1f, 1f)
        val hopOffsetY = -jumpArcNorm.coerceIn(0f, 0.12f) * dstH

        val centerX = dstLeft + dstW * ((rig.leftEyeX + rig.rightEyeX) * 0.5f)
        val neckPivotY = dstTop + dstH * rig.neckY
        val footYNorm = rig.footBottomY.coerceIn(0.92f, 0.995f)

        val sinG = sin(actionPhase)
        val cosG = cos(actionPhase)
        val phraseSlow = sin(actionPhase * 0.27f) * 0.5f + 0.5f
        val phraseAlt = cos(actionPhase * 0.19f + 0.9f) * 0.5f + 0.5f
        val slowShift = sin(actionPhase * 0.37f) * 0.62f + cos(actionPhase * 0.23f) * 0.38f

        val swayScale = p.swayWidthScale * (if (isFemale) 1.0f else 0.72f)

        // Hip/waist sway: feminine figure-8 for Female Catwalk/HipHop, plus dynamic yaw weight shift, restrained for Male!
        val yawWeightX = dstW * (if (isFemale) 0.014f else 0.008f) * yaw
        val hipSwayX = when (effectiveStyle) {
            StageMotionStyle.Catwalk -> dstW * 0.044f * active * sinG * swayScale
            StageMotionStyle.HipHop -> {
                if (isFemale) {
                    dstW * (0.048f * sinG + 0.014f * sin(actionPhase * 2f)) * active
                } else {
                    dstW * 0.016f * active * sinG
                }
            }
            StageMotionStyle.Groove -> {
                if (isFemale) {
                    dstW * (0.024f + 0.006f * phraseSlow) * active * sinG * swayScale
                } else {
                    dstW * 0.013f * active * sinG
                }
            }
            StageMotionStyle.Walk -> dstW * (if (isFemale) 0.022f else 0.013f) * active * sinG
            StageMotionStyle.Hop -> dstW * 0.009f * active * sinG * swayScale
            StageMotionStyle.Poise ->
                dstW * (if (isFemale) 0.015f else 0.009f) * max(active, 0.28f) * slowShift + yawWeightX
            StageMotionStyle.Calm ->
                dstW * (if (isFemale) 0.011f else 0.006f) * max(active, 0.16f) * slowShift + yawWeightX * 0.7f
            StageMotionStyle.Wave -> dstW * 0.012f * active * sin(actionPhase * 0.35f) + yawWeightX * 0.5f
            else -> dstW * 0.005f * active * slowShift + yawWeightX * 0.4f
        }

        // Counter-balanced upper torso (keeps spine naturally aligned without ugly parallelogram shear).
        val torsoCounterX = when (effectiveStyle) {
            StageMotionStyle.Catwalk -> -hipSwayX * 0.42f
            StageMotionStyle.HipHop -> if (isFemale) -hipSwayX * 0.36f else dstW * 0.024f * active * sinG
            else -> -hipSwayX * 0.34f
        }
        val upperBodyTiltOffsetX = when (effectiveStyle) {
            StageMotionStyle.Catwalk -> dstW * 0.010f * active * sin(actionPhase + 0.65f)
            StageMotionStyle.HipHop -> if (isFemale) {
                dstW * 0.012f * active * sin(actionPhase + 0.4f)
            } else {
                dstW * 0.018f * active * sin(actionPhase + 0.2f)
            }
            StageMotionStyle.Groove -> dstW * 0.008f * active * sin(actionPhase + 0.55f) * swayScale
            StageMotionStyle.Walk -> dstW * 0.006f * active * cosG
            StageMotionStyle.Poise -> dstW * 0.006f * max(active, 0.25f) * sin(actionPhase * 0.41f) + dstW * 0.006f * yaw
            StageMotionStyle.Calm -> dstW * 0.0045f * max(active, 0.16f) * sin(actionPhase * 0.33f + 0.4f) + dstW * 0.004f * yaw
            else -> 0f
        }

        // Grounded knee-flex dip, smooth sit squat, and respectful forward bend/bow.
        val sitDepthPx = if (effectiveStyle == StageMotionStyle.Sit) {
            dstH * 0.145f * active
        } else {
            0f
        }
        val bowPhase = if (effectiveStyle == StageMotionStyle.BendBow) {
            (sin(actionPhase) * 0.5f + 0.5f).coerceIn(0f, 1f)
        } else {
            0f
        }
        val bowDepthPx = if (effectiveStyle == StageMotionStyle.BendBow) {
            dstH * 0.095f * active * (0.35f + 0.65f * bowPhase)
        } else {
            0f
        }
        val bowForwardX = if (effectiveStyle == StageMotionStyle.BendBow) {
            dstW * 0.016f * active * bowPhase
        } else {
            0f
        }

        val dynamicBounceWave = (0.5f + 0.5f * cos(actionPhase * 1.95f))
        val dynamicBounceDip = dstH * (if (isFemale) 0.0115f else 0.0085f) * bounce * dynamicBounceWave
        val kneeFlexDip = when (effectiveStyle) {
            StageMotionStyle.Sit -> 0f
            StageMotionStyle.BendBow -> 0f
            StageMotionStyle.HipHop -> {
                val b = (0.5f + 0.5f * cos(actionPhase * 2f))
                dstH * (if (isFemale) 0.022f else 0.026f) * active * b
            }
            StageMotionStyle.Catwalk -> dstH * 0.011f * active * abs(sinG)
            StageMotionStyle.Walk -> dstH * 0.013f * active * abs(sinG)
            StageMotionStyle.Groove -> dstH * (0.010f + 0.004f * phraseSlow) * active * (0.5f + 0.5f * cos(actionPhase * 2f)) + dynamicBounceDip * 0.5f
            StageMotionStyle.Hop -> dstH * 0.012f * active * max(0f, -sinG)
            StageMotionStyle.Poise -> dstH * 0.0045f * max(active, 0.25f) * (0.5f + 0.5f * cosG) + dynamicBounceDip
            StageMotionStyle.Calm -> dstH * 0.0030f * max(active, 0.16f) * (0.5f + 0.5f * sin(actionPhase * 0.48f)) + dynamicBounceDip * 0.65f
            else -> dstH * 0.003f * active * abs(sinG)
        }

        // Raised outer arm wave parameters.
        val waveLift = if (effectiveStyle == StageMotionStyle.Wave) active else 0f
        val waveSwing = if (effectiveStyle == StageMotionStyle.Wave) sin(actionPhase * 1.65f) else 0f

        // Shoulder breathing & expressive rolls coupled to alternating hand gestures.
        val shExp = p.shoulderExpressiveness
        val rollMag = when (effectiveStyle) {
            StageMotionStyle.Catwalk -> dstH * 0.011f * active * shExp
            StageMotionStyle.HipHop -> dstH * (if (isFemale) 0.014f else 0.020f) * active
            StageMotionStyle.Groove -> dstH * (0.009f + 0.004f * phraseAlt) * active * shExp
            StageMotionStyle.Walk -> dstH * 0.009f * active * shExp
            StageMotionStyle.Hop -> dstH * 0.007f * active * shExp
            StageMotionStyle.Poise -> dstH * (0.006f + 0.004f * bounce) * max(active, 0.28f) * shExp
            StageMotionStyle.Calm -> dstH * (0.004f + 0.002f * bounce) * max(active, 0.18f) * shExp
            else -> dstH * 0.004f * active
        }
        val shoulderRollLeft = rollMag * sin(actionPhase + 0.45f) - liftL * dstH * 0.0065f - popL * dstH * 0.008f
        val shoulderRollRight = -rollMag * sin(actionPhase + 0.45f) - liftR * dstH * 0.0065f - popR * dstH * 0.008f

        // Arm swing amplitudes.
        val armSwingAmp = when (effectiveStyle) {
            StageMotionStyle.Walk -> dstW * 0.034f * active * shExp
            StageMotionStyle.Catwalk -> dstW * 0.028f * active * shExp
            StageMotionStyle.HipHop -> dstW * (if (isFemale) 0.034f else 0.042f) * active
            StageMotionStyle.Groove -> dstW * (0.022f + 0.008f * phraseAlt) * active * shExp
            StageMotionStyle.Hop -> dstW * 0.016f * active * shExp
            StageMotionStyle.Poise -> dstW * (0.018f + 0.010f * bounce) * max(active, 0.28f) * shExp
            StageMotionStyle.Calm -> dstW * (0.011f + 0.005f * bounce) * max(active, 0.18f) * shExp
            StageMotionStyle.Wave -> dstW * 0.012f * active
            else -> dstW * 0.009f * active
        }
        val armDropSwingAmp = when (effectiveStyle) {
            StageMotionStyle.Walk -> dstH * 0.015f * active * shExp
            StageMotionStyle.Catwalk -> dstH * 0.013f * active * shExp
            StageMotionStyle.HipHop -> dstH * (if (isFemale) 0.018f else 0.022f) * active
            StageMotionStyle.Groove -> dstH * (0.012f + 0.005f * phraseSlow) * active * shExp
            StageMotionStyle.Hop -> dstH * 0.010f * active * shExp
            StageMotionStyle.Poise -> dstH * (0.009f + 0.005f * bounce) * max(active, 0.28f) * shExp
            StageMotionStyle.Calm -> dstH * (0.0055f + 0.003f * bounce) * max(active, 0.18f) * shExp
            else -> dstH * 0.0045f * active
        }

        // Planted weight-bearing shoes in Calm, Poise, Sit, BendBow, NodYes, ShakeNo, Wave (subtle alternating heel tap only when HipHop/Walk/Catwalk/Groove).
        val footLiftAmp = when (effectiveStyle) {
            StageMotionStyle.Walk -> dstH * 0.028f * active
            StageMotionStyle.Catwalk -> dstH * 0.026f * active
            StageMotionStyle.HipHop -> dstH * 0.012f * active
            StageMotionStyle.Groove -> dstH * (0.009f + 0.004f * phraseSlow) * active
            StageMotionStyle.Hop -> dstH * jumpArcNorm.coerceIn(0f, 0.14f) * 0.22f
            else -> 0f
        }

        // Expressive natural head rotation, nod YES, shake NO, and chin lift/bow.
        val styleHeadTilt = when (effectiveStyle) {
            StageMotionStyle.Catwalk -> 2.8f * active * sin(actionPhase + 0.2f)
            StageMotionStyle.HipHop -> (if (isFemale) 4.4f else 5.2f) * active * sin(actionPhase * 0.5f + 0.3f)
            StageMotionStyle.ShakeNo -> 7.5f * active * sin(actionPhase * 1.35f)
            StageMotionStyle.Wave -> 4.4f * active
            StageMotionStyle.Groove -> 3.0f * active * sin(actionPhase * 0.55f + 0.35f) * p.headTiltScale
            StageMotionStyle.Walk -> 2.2f * active * sinG * p.headTiltScale
            StageMotionStyle.Poise -> (2.4f * max(active, 0.26f) * slowShift + yaw * 2.2f + (liftL - liftR) * 1.8f) * p.headTiltScale
            StageMotionStyle.Calm -> (1.9f * max(active, 0.18f) * slowShift + yaw * 1.5f) * p.headTiltScale
            StageMotionStyle.Hop -> 2.2f * active * sin(actionPhase * 0.7f) * p.headTiltScale
            else -> 1.4f * active * slowShift
        }
        val headTiltGain = if (effectiveStyle == StageMotionStyle.Calm) 0.85f else 0.94f
        val headTiltDeg = (pose.headTiltDegrees * headTiltGain + styleHeadTilt).coerceIn(-13.5f, 13.5f)
        val headRad = Math.toRadians(headTiltDeg.toDouble())
        val cosH = cos(headRad).toFloat()
        val sinH = sin(headRad).toFloat()

        // Explicit horizontal head shake (ShakeNo).
        val shakeX = if (effectiveStyle == StageMotionStyle.ShakeNo) {
            dstW * 0.036f * active * sin(actionPhase * 1.35f)
        } else {
            0f
        }
        val headShiftX = pose.headShiftX * (if (effectiveStyle == StageMotionStyle.Calm) 0.34f else 0.50f) * density +
            shakeX + yaw * dstW * 0.005f

        // Explicit vertical head nod (NodYes) + coupled speech micro-nod + bouncy chin beat.
        val nodYesY = if (effectiveStyle == StageMotionStyle.NodYes) {
            dstH * 0.016f * active * sin(actionPhase * 1.55f)
        } else {
            0f
        }
        val hipHopNodY = if (effectiveStyle == StageMotionStyle.HipHop) {
            dstH * 0.009f * active * (0.5f + 0.5f * sin(actionPhase * 2f))
        } else {
            0f
        }
        val catwalkChinLift = if (effectiveStyle == StageMotionStyle.Catwalk) {
            -dstH * 0.004f * active
        } else {
            0f
        }
        val bounceNodY = bounce * dstH * 0.0022f * dynamicBounceWave
        val jawMicroNod = mouthOpen.coerceIn(0f, 1f) * dstH * 0.0022f
        val headNodY = pose.headNodY * (if (effectiveStyle == StageMotionStyle.Calm) 0.48f else 0.54f) * density +
            jawMicroNod + bounceNodY + nodYesY + hipHopNodY + catwalkChinLift

        val breathScale = (pose.torsoBreathScale * 0.996f + 0.004f).coerceIn(0.985f, 1.032f)
        val breathShiftY = pose.torsoShiftY * (if (effectiveStyle == StageMotionStyle.Calm) 0.46f else 0.52f) * density
        val shoulderBreathLift = -((breathScale - 1f).coerceAtLeast(0f)) * dstH * 0.19f

        return BiomechFrame(
            effectiveStyle = effectiveStyle,
            isFemale = isFemale,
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
            sitDepthPx = sitDepthPx,
            bowDepthPx = bowDepthPx,
            bowForwardX = bowForwardX,
            waveLift = waveLift,
            waveSwing = waveSwing,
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
            active = active,
            bodyTurnYaw = yaw,
            bounceEnergy = bounce,
            handLiftL = liftL,
            handLiftR = liftR,
            armInwardL = inL,
            armInwardR = inR,
            fingerFlutter = flutter,
            bodyLeanX = leanX,
            bodyLeanY = leanY,
            shoulderPopL = popL,
            shoulderPopR = popR,
            hopOffsetY = hopOffsetY,
        )
    }

    /**
     * Exact rigid skull transformation applied identically to BOTH the bitmap mesh head vertices
     * AND any optional crying tear overlay so skull motion stays mathematically locked.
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
        bodyTurnYaw: Float = 0f,
        bounceEnergy: Float = 0f,
        handLiftL: Float = 0f,
        handLiftR: Float = 0f,
        armInwardL: Float = 0f,
        armInwardR: Float = 0f,
        fingerFlutter: Float = 0f,
        bodyLeanX: Float = 0f,
        bodyLeanY: Float = 0f,
        shoulderPopL: Float = 0f,
        shoulderPopR: Float = 0f,
    ): HeadFrameTransform {
        val f = computeBiomechFrame(
            dstLeft, dstTop, dstW, dstH, density, spec, pose, motionStyle, actionPhase,
            actionIntensity, jumpArcNorm, mouthOpen, bodyTurnYaw, bounceEnergy, handLiftL, handLiftR,
            armInwardL, armInwardR, fingerFlutter, bodyLeanX, bodyLeanY, shoulderPopL, shoulderPopR,
        )
        val bodyHeadOffsetX = f.torsoCounterX * 0.72f + f.upperBodyTiltOffsetX * 0.95f + f.bowForwardX + f.bodyLeanX * dstW * 0.014f
        val bodyHeadOffsetY = f.kneeFlexDip * 0.92f + f.shoulderBreathLift * 0.35f + f.sitDepthPx + f.bowDepthPx +
            f.bodyLeanY * dstH * 0.024f + f.hopOffsetY
        return HeadFrameTransform(
            offsetX = bodyHeadOffsetX + f.headShiftX,
            offsetY = bodyHeadOffsetY + f.headNodY,
            pivotX = f.centerX,
            pivotY = f.neckPivotY,
            tiltDegrees = (f.headTiltDeg + f.bodyLeanX * 2.2f).coerceIn(-15.5f, 15.5f),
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

    /**
     * Computes continuous grounded full-body deformed mesh vertex positions inside `(dstLeft, dstTop, dstW, dstH)`,
     * directly animating the character's **REAL painted eyes, eyebrows & mouth** plus fluid dynamic body gestures
     * with strict vertical monotonicity (zero folding, zero fake stickers).
     */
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
        blink: Float = 0f,
        mouthWidth: Float = 1f,
        viseme: AnimeViseme = AnimeViseme.Rest,
        emotion: AnimeEmotion = AnimeEmotion.Neutral,
        bodyTurnYaw: Float = 0f,
        bounceEnergy: Float = 0f,
        handLiftL: Float = 0f,
        handLiftR: Float = 0f,
        armInwardL: Float = 0f,
        armInwardR: Float = 0f,
        fingerFlutter: Float = 0f,
        bodyLeanX: Float = 0f,
        bodyLeanY: Float = 0f,
        shoulderPopL: Float = 0f,
        shoulderPopR: Float = 0f,
    ) {
        val rig = spec.fullBodyRig
        val f = computeBiomechFrame(
            dstLeft, dstTop, dstW, dstH, density, spec, pose, motionStyle, actionPhase,
            actionIntensity, jumpArcNorm, mouthOpen, bodyTurnYaw, bounceEnergy, handLiftL, handLiftR,
            armInwardL, armInwardR, fingerFlutter, bodyLeanX, bodyLeanY, shoulderPopL, shoulderPopR,
        )
        val style = f.effectiveStyle
        val active = f.active
        val headBodyX = f.torsoCounterX * 0.72f + f.upperBodyTiltOffsetX * 0.95f + f.bowForwardX + f.bodyLeanX * dstW * 0.014f
        val headBodyY = f.kneeFlexDip * 0.92f + f.shoulderBreathLift * 0.35f + f.sitDepthPx + f.bowDepthPx +
            f.bodyLeanY * dstH * 0.024f + f.hopOffsetY
        val headPivotY = f.neckPivotY + headBodyY
        val headPivotX = f.centerX + headBodyX
        val headRadFull = Math.toRadians((f.headTiltDeg + f.bodyLeanX * 2.2f).coerceIn(-15.5f, 15.5f).toDouble())
        val cosHFull = cos(headRadFull).toFloat()
        val sinHFull = sin(headRadFull).toFloat()

        // Local real-artwork facial deformation parameters.
        val eyeSpanNorm = abs(rig.rightEyeX - rig.leftEyeX).coerceAtLeast(0.06f)
        val eyeHalfX = eyeSpanNorm * 0.44f
        val eyeHalfY = 0.022f
        val browCenterV = rig.eyeY - 0.019f
        val browHalfY = 0.014f
        val leftBlink = blink.coerceIn(0f, 1f)
        val rightBlink = max(blink, pose.winkAmount).coerceIn(0f, 1f)
        val mouthXNorm = rig.resolvedMouthX
        val mouthHalfX = eyeSpanNorm * 0.36f
        val mouthHalfY = 0.017f
        val mOpen = mouthOpen.coerceIn(0f, 1f)

        val visemeWidthDelta = when (viseme) {
            AnimeViseme.OO -> -0.22f
            AnimeViseme.OH, AnimeViseme.Surprised -> -0.14f
            AnimeViseme.EE, AnimeViseme.Laugh -> 0.16f
            AnimeViseme.MM -> -0.04f
            else -> 0.02f * (mouthWidth - 1f) * 8f
        }
        val visemeOpenMul = when (viseme) {
            AnimeViseme.OO -> 1.15f
            AnimeViseme.OH, AnimeViseme.Surprised -> 1.25f
            AnimeViseme.EE -> 0.78f
            AnimeViseme.Laugh -> 1.18f
            AnimeViseme.MM -> 0.25f
            else -> 1.0f
        }
        val smileCornerNorm = when {
            emotion == AnimeEmotion.Sad || emotion == AnimeEmotion.Crying -> -0.35f
            emotion == AnimeEmotion.Happy || emotion == AnimeEmotion.Excited || emotion == AnimeEmotion.Funny -> 0.58f
            emotion == AnimeEmotion.Playful -> 0.42f
            else -> pose.smileBias.coerceIn(-0.4f, 0.6f) * 0.45f
        }
        val happyArchFactor = (max(0f, smileCornerNorm) * 1.1f + pose.eyeSquint * 0.75f).coerceIn(0f, 1f)

        // Precomputed 3/4 torso perspective yaw scaling (applied ONLY below head `wT`, preserving nose-bridge skull lock!).
        val absYaw = abs(f.bodyTurnYaw)
        val yawCompressX = 1f - absYaw * 0.048f

        val cols = MESH_COLS + 1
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

            // Ground lock: smoothly goes to 0f at shoe soles so weight-bearing shoes stay glued to the floor!
            val aboveFeet = 1f - smoothstep(((v - (f.footYNorm - 0.14f)) / 0.14f).coerceIn(0f, 1f))
            val bodyDropFactor = smoothstep(((f.footYNorm - v) / (f.footYNorm - 0.22f)).coerceIn(0f, 1f))

            // Sit lowering factor: shifts pelvis/torso/head down together while flexing knees over planted feet.
            val sitFactor = if (f.sitDepthPx > 0.1f) {
                smoothstep(((f.footYNorm - v) / (f.footYNorm - 0.54f).coerceAtLeast(0.18f)).coerceIn(0f, 1f))
            } else {
                0f
            }
            // Bend/bow lowering factor: lowers ONLY upper body from waist (v < 0.54f) keeping legs upright!
            val bowFactor = if (f.bowDepthPx > 0.1f) {
                smoothstep(((0.56f - v) / 0.32f).coerceIn(0f, 1f))
            } else {
                0f
            }

            // Outer arm/sleeve sway & forearm gesture band (from shoulder/elbow cleanly down to cuffs/hands).
            val armPendulum = smoothstep(((v - 0.25f) / 0.20f).coerceIn(0f, 1f)) *
                (1f - smoothstep(((v - 0.57f) / 0.10f).coerceIn(0f, 1f)))
            val forearmGestureY = smoothstep(((v - 0.30f) / 0.16f).coerceIn(0f, 1f)) *
                (1f - smoothstep(((v - 0.54f) / 0.10f).coerceIn(0f, 1f)))

            for (col in 0..MESH_COLS) {
                val u = col.toFloat() / MESH_COLS
                val baseX = dstLeft + dstW * u

                // 1. Chest breathing, subtle 3/4 torso perspective yaw, knee-flex dip, grounded Sit squat & waist Bend/Bow.
                val yawShiftTorso = f.bodyTurnYaw * dstW * 0.011f * (wUpperTorso + wHip * 0.5f) * aboveFeet
                val perspX = f.centerX + (baseX - f.centerX) * (1f + (f.breathScale - 1f) * wUpperTorso) *
                    (1f - (1f - yawCompressX) * (wUpperTorso + wHip) * wT)
                var tx = perspX + yawShiftTorso
                var ty = baseY + (f.breathShiftY + f.shoulderBreathLift) * wUpperTorso +
                    f.kneeFlexDip * bodyDropFactor +
                    f.sitDepthPx * sitFactor +
                    f.bowDepthPx * bowFactor +
                    f.bodyLeanY * dstH * 0.024f * wSpineTilt +
                    f.hopOffsetY

                // Subtle 3/4 depth parallax: near shoulder rises slightly while far shoulder tucks smoothly.
                if (absYaw > 0.02f && wUpperTorso > 0.01f) {
                    val sideNorm = ((u - 0.5f) * 2f).coerceIn(-1f, 1f)
                    ty -= sideNorm * f.bodyTurnYaw * dstH * 0.0055f * wUpperTorso
                }

                // Subtle knee spread outward when sitting down (keeps squat anatomically believable!).
                if (f.sitDepthPx > 0.1f && wKneeBend > 0.01f) {
                    val spreadSign = if (u < 0.5f) -1f else 1f
                    val spreadAmt = smoothstep((abs(u - 0.5f) / 0.26f).coerceIn(0f, 1f))
                    tx += spreadSign * dstW * 0.048f * (f.sitDepthPx / (dstH * 0.145f).coerceAtLeast(1f)) * wKneeBend * spreadAmt
                }

                // 2. Natural weight transfer, playful side lean & waist/hip sway (gender-gated in computeBiomechFrame!).
                tx += f.hipSwayX * wHip * aboveFeet + f.torsoCounterX * wUpperTorso + f.upperBodyTiltOffsetX * wSpineTilt +
                    f.bowForwardX * bowFactor + f.bodyLeanX * dstW * 0.014f * wSpineTilt

                // 3. Asymmetric rolling shoulders coupled to breathing & hand gesture lift.
                val leftOuter = if (u < 0.42f) smoothstep(((0.42f - u) / 0.26f).coerceIn(0f, 1f)) else 0f
                val rightOuter = if (u > 0.58f) smoothstep(((u - 0.58f) / 0.26f).coerceIn(0f, 1f)) else 0f
                val sleeveLift = f.shoulderBreathLift * 0.55f
                ty += (pose.leftShoulderShiftY * leftOuter * 0.45f * density + f.shoulderRollLeft * leftOuter + sleeveLift * leftOuter) * wUpperTorso
                ty += (pose.rightShoulderShiftY * rightOuter * 0.45f * density + f.shoulderRollRight * rightOuter + sleeveLift * rightOuter) * wUpperTorso

                // 4. Confined outer-sleeve sway + dynamic improvisational forearm/wrist lifts!
                val sleeveLeft = if (u < 0.35f) smoothstep(((0.35f - u) / 0.22f).coerceIn(0f, 1f)) else 0f
                val sleeveRight = if (u > 0.65f) smoothstep(((u - 0.65f) / 0.22f).coerceIn(0f, 1f)) else 0f
                if (armPendulum > 0.01f && (sleeveLeft > 0f || sleeveRight > 0f) && f.armSwingAmp > 0.01f) {
                    val leftSwing = sin(f.stepPhase + 0.15f) * f.phraseMix + sin(f.stepPhase * 0.5f + 0.1f) * (1f - f.phraseMix)
                    val rightSwing = -leftSwing * 0.85f + cos(f.stepPhase * 0.72f - 0.18f) * 0.22f
                    val armSideOffset = sleeveLeft * leftSwing + sleeveRight * rightSwing
                    val elbowLag = smoothstep(((v - 0.36f) / 0.16f).coerceIn(0f, 1f))
                    val wristLift = (sin(f.stepPhase * 1.15f - 0.82f) * sleeveLeft - cos(f.stepPhase * 1.15f - 0.82f) * sleeveRight) * elbowLag
                    tx += armSideOffset * armPendulum * f.armSwingAmp
                    ty -= (armSideOffset * 0.46f + wristLift * 0.54f) * armPendulum * f.armDropSwingAmp * (if (u < 0.5f) 1f else -1f)
                }

                // Dynamic full-body forearm & wrist gestures:
                // - handLiftL/R raises arms high or lowers smoothly
                // - armInwardL/R pulls hands inward near cheeks/face/hoodie (+) OR spreads wide open (-)
                // - fingerFlutter adds delicate wrist/finger cuff micro-articulation
                if (forearmGestureY > 0.01f && (sleeveLeft > 0f || sleeveRight > 0f)) {
                    val wristArc = smoothstep(((v - 0.38f) / 0.14f).coerceIn(0f, 1f))
                    val flutterWave = sin(f.stepPhase * 2.15f + v * 6.0f) * (0.012f * f.fingerFlutter)
                    if (sleeveLeft > 0f && (abs(f.handLiftL) > 0.02f || abs(f.armInwardL) > 0.02f)) {
                        val liftPx = f.handLiftL * dstH * 0.072f * sleeveLeft * forearmGestureY
                        ty -= liftPx
                        tx += (f.armInwardL * 0.044f * wristArc + flutterWave * max(0f, f.handLiftL + 0.25f)) * dstW * sleeveLeft * forearmGestureY
                    }
                    if (sleeveRight > 0f && (abs(f.handLiftR) > 0.02f || abs(f.armInwardR) > 0.02f)) {
                        val liftPx = f.handLiftR * dstH * 0.072f * sleeveRight * forearmGestureY
                        ty -= liftPx
                        tx -= (f.armInwardR * 0.044f * wristArc + flutterWave * max(0f, f.handLiftR + 0.25f)) * dstW * sleeveRight * forearmGestureY
                    }
                }

                // Raised outer right arm & hand greeting arc during Wave!
                if (f.waveLift > 0.01f && u > 0.64f && v in 0.24f..0.58f) {
                    val rArmX = smoothstep(((u - 0.64f) / 0.24f).coerceIn(0f, 1f))
                    val rArmY = smoothstep(((v - 0.24f) / 0.18f).coerceIn(0f, 1f)) *
                        (1f - smoothstep(((v - 0.48f) / 0.10f).coerceIn(0f, 1f)))
                    val forearm = smoothstep(((v - 0.30f) / 0.20f).coerceIn(0f, 1f))
                    tx += (dstW * 0.042f * f.waveLift + dstW * 0.036f * f.waveLift * f.waveSwing * forearm) * rArmX * rArmY
                    ty -= dstH * 0.088f * f.waveLift * rArmX * forearm * (1f - smoothstep(((v - 0.50f) / 0.08f).coerceIn(0f, 1f)))
                }

                // 4b. Secondary cloth/hem/ribbon flutter synced to torso weight shift & dynamic bounce.
                val wHem = smoothBell(v, center = 0.58f, halfSpan = 0.15f)
                val hemActive = max(active, f.bounceEnergy * 0.85f)
                if (wHem > 0.01f && hemActive > 0.14f) {
                    val outerEdge = ((abs(u - 0.5f) - 0.12f) / 0.34f).coerceIn(0f, 1f)
                    if (outerEdge > 0f) {
                        val hemBoost = when (style) {
                            StageMotionStyle.Catwalk -> 1.45f
                            StageMotionStyle.HipHop -> if (f.isFemale) 1.55f else 0.72f
                            StageMotionStyle.Groove -> 1.05f
                            StageMotionStyle.Calm -> 0.32f
                            else -> 0.65f + f.bounceEnergy * 0.45f
                        }
                        val hemLag = sin(f.stepPhase - 0.9f) * hemBoost
                        val flutter = cos(f.stepPhase * 1.75f + u * 6.5f) * 0.24f
                        val hemAmp = dstW * (0.014f * hemActive) * f.clothPhysicsScale
                        tx += (hemLag + flutter) * hemAmp * wHem * outerEdge + f.hipSwayX * 0.24f * wHem * outerEdge
                        ty += abs(hemLag) * dstH * 0.0024f * hemActive * wHem * outerEdge * f.clothPhysicsScale
                    }
                }

                // 5. Realistic stride knee flex & alternating single-heel lift (planted foot stays flat at y == dstH!).
                val legSideLeft = if (u < 0.48f) 1f else 0f
                val legSideRight = if (u > 0.52f) 1f else 0f
                val kneeBendDir = if (u < 0.5f) f.sinG else -f.sinG
                if (active > 0.12f && style != StageMotionStyle.Calm) {
                    tx += kneeBendDir * dstW * 0.010f * active * wKneeBend * when (style) {
                        StageMotionStyle.Catwalk -> 1.35f
                        StageMotionStyle.Walk -> 1.25f
                        StageMotionStyle.HipHop -> 1.15f
                        StageMotionStyle.Groove -> 0.95f
                        else -> 0.28f + f.bounceEnergy * 0.30f
                    }
                }
                if (v > 0.72f && f.footLiftAmp > 0.01f) {
                    val footWeight = smoothstep(((v - 0.72f) / (f.footYNorm - 0.72f).coerceAtLeast(0.08f)).coerceIn(0f, 1f))
                    val liftPhase = when (style) {
                        StageMotionStyle.Hop -> 1f
                        else -> max(0f, legSideLeft * f.sinG + legSideRight * -f.sinG)
                    }
                    ty -= liftPhase * footWeight * f.footLiftAmp
                }

                // 6. Rigid skull transform shared mathematically with [computeHeadTransform].
                val headBaseX = baseX + headBodyX
                val headBaseY = baseY + headBodyY
                val hdx = headBaseX - headPivotX
                val hdy = headBaseY - headPivotY
                val hx = hdx * cosHFull - hdy * sinHFull + headPivotX + f.headShiftX
                val hy = hdx * sinHFull + hdy * cosHFull + headPivotY + f.headNodY

                var x = tx * wT + hx * wH
                var y = ty * wT + hy * wH

                // 7. REAL PAINTED EYES & EYEBROWS: direct mesh blink, happy ^ ^ curve, wink, brow lift & gaze!
                if (wH > 0.95f) {
                    // Strictly zero deformation on nose bridge (both `eyeMidU` and center `0.5f`) so skull lock remains bit-exact.
                    val eyeMidU = (rig.leftEyeX + rig.rightEyeX) * 0.5f
                    val bridgeClearance = smoothstep(((abs(u - eyeMidU) - 0.004f) / 0.014f).coerceIn(0f, 1f)) *
                        smoothstep(((abs(u - 0.5f) - 0.004f) / 0.014f).coerceIn(0f, 1f))
                    val dlx = (u - rig.leftEyeX) / eyeHalfX
                    val drx = (u - rig.rightEyeX) / eyeHalfX
                    val dyEye = (v - rig.eyeY) / eyeHalfY
                    if (bridgeClearance > 0.001f && abs(dyEye) < 1.35f) {
                        val lBell = exp(-(dlx * dlx + dyEye * dyEye) * 1.45f) * bridgeClearance
                        val rBell = exp(-(drx * drx + dyEye * dyEye) * 1.45f) * bridgeClearance
                        // Compress upper/lower real eye rows toward eyeY when blinking or winking (zero fake lids!).
                        val eyePinchY = (rig.eyeY - v) * dstH
                        if (leftBlink > 0.02f && abs(dlx) < 1.35f) {
                            y += eyePinchY * leftBlink * 0.72f * lBell
                            if (happyArchFactor > 0.08f) {
                                // Subtle ^ ^ happy lash curve when smiling brightly with closed/blinking eye.
                                val archProfile = (1f - 1.45f * dlx * dlx).coerceIn(-0.4f, 1f)
                                y -= archProfile * dstH * 0.0022f * leftBlink * happyArchFactor * lBell
                            }
                        }
                        if (rightBlink > 0.02f && abs(drx) < 1.35f) {
                            y += eyePinchY * rightBlink * 0.72f * rBell
                            if (happyArchFactor > 0.08f || pose.winkAmount > 0.25f) {
                                val archProfile = (1f - 1.45f * drx * drx).coerceIn(-0.4f, 1f)
                                val archAmp = max(happyArchFactor, pose.winkAmount * 0.85f)
                                y -= archProfile * dstH * 0.0022f * rightBlink * archAmp * rBell
                            }
                        }
                        // Gentle joyful lower cheek raise when smiling/squinting.
                        if (pose.eyeSquint > 0.05f && v > rig.eyeY) {
                            y -= pose.eyeSquint * dstH * 0.0024f * max(lBell, rBell)
                        }
                        // Gentle gaze micro-shift strictly inside the real iris band.
                        val gazeBell = max(lBell, rBell)
                        if (gazeBell > 0.04f) {
                            x += pose.eyeGazeX * dstW * 0.0045f * gazeBell
                            y += pose.eyeGazeY * dstH * 0.0024f * gazeBell
                        }
                    }

                    // REAL PAINTED EYEBROWS right above eyeY (zero overlap with nose bridge).
                    val dyBrow = (v - browCenterV) / browHalfY
                    if (bridgeClearance > 0.001f && abs(dyBrow) < 1.35f) {
                        if (abs(pose.leftBrowLift) > 0.04f && abs(dlx) < 1.25f) {
                            val lBrowBell = exp(-(dlx * dlx + dyBrow * dyBrow) * 1.55f) * bridgeClearance
                            val innerTilt = (u - rig.leftEyeX) / eyeHalfX * pose.browAsymmetryDeg * 0.22f
                            y -= (pose.leftBrowLift + innerTilt) * dstH * 0.0042f * lBrowBell
                        }
                        if (abs(pose.rightBrowLift) > 0.04f && abs(drx) < 1.25f) {
                            val rBrowBell = exp(-(drx * drx + dyBrow * dyBrow) * 1.55f) * bridgeClearance
                            val innerTilt = -(u - rig.rightEyeX) / eyeHalfX * pose.browAsymmetryDeg * 0.22f
                            y -= (pose.rightBrowLift + innerTilt) * dstH * 0.0042f * rBrowBell
                        }
                    }

                    // 8. REAL PAINTED MOUTH: direct mesh lip-sync opening, vowel width & subtle smile/frown!
                    val dmx = (u - mouthXNorm) / mouthHalfX
                    val dmy = (v - rig.mouthY) / mouthHalfY
                    val upperMouthClip = smoothstep(((v - (rig.mouthY - 0.013f)) / 0.006f).coerceIn(0f, 1f))
                    if (upperMouthClip > 0.001f && abs(dmx) < 1.5f && abs(dmy) < 1.8f) {
                        val mBell = exp(-(dmx * dmx * 1.25f + dmy * dmy * 1.35f)) * upperMouthClip
                        if (mOpen > 0.02f) {
                            // Push lower lip/jaw gently downward and upper lip minimally upward so the real painted mouth opens.
                            val verticalSign = when {
                                v > rig.mouthY + 0.001f -> 1.0f
                                v < rig.mouthY - 0.001f -> -0.35f
                                else -> 0.0f
                            }
                            y += verticalSign * mOpen * visemeOpenMul * dstH * 0.0068f * mBell
                            x += (u - mouthXNorm) * dstW * visemeWidthDelta * mOpen * mBell * 0.45f
                        }
                        // Gentle lip-corner curve for Happy/Playful smile or Sad/Crying downturn.
                        if (abs(smileCornerNorm) > 0.05f) {
                            val cornerWeight = smoothstep((abs(dmx) / 0.95f).coerceIn(0f, 1f)) * mBell
                            y -= smileCornerNorm * dstH * 0.0036f * cornerWeight
                        }
                    }
                }

                // 9. Flowing outer hair sway following head/hips/bounce organically.
                val wHair = hairWeight(u, v, spec)
                if (wHair > 0.001f) {
                    val hairScaleCalm = if (style == StageMotionStyle.Calm) 0.62f else if (style == StageMotionStyle.Catwalk) 1.38f else 1.08f
                    val swayDeg = when {
                        spec.hairLayout == HairLayout.UpperHairTufts -> pose.topHairShiftDp * 1.15f
                        u < 0.5f -> pose.leftHairSwayDeg * 1.30f
                        else -> -pose.rightHairSwayDeg * 1.30f
                    } * hairScaleCalm
                    val tipAmp = if (style == StageMotionStyle.Calm) 0.55f + f.bounceEnergy * 0.6f else (0.95f + 1.9f * max(active, f.bounceEnergy))
                    val tipFlow = sin(f.stepPhase * 1.15f - v * 5.2f) * tipAmp * f.hairPhysicsScale
                    val swayPx = (swayDeg * 0.80f + pose.hairLagDeg * 0.44f * hairScaleCalm + tipFlow + f.hipSwayX * 0.18f) * density * 0.50f
                    x += swayPx * wHair
                    y += abs(swayPx) * 0.09f * wHair
                }

                outVerts[idx++] = x
                outVerts[idx++] = y
            }
        }

        // Guarantee strict vertical monotonicity (`yNext > yCurr`) across EVERY column so real-face blink/lip-sync NEVER folds triangles!
        val minGapY = max(0.35f, (dstH / MESH_ROWS) * 0.18f)
        for (col in 0..MESH_COLS) {
            for (row in 1..MESH_ROWS) {
                val prevIdx = ((row - 1) * cols + col) * 2 + 1
                val currIdx = (row * cols + col) * 2 + 1
                if (outVerts[currIdx] <= outVerts[prevIdx] + minGapY) {
                    outVerts[currIdx] = outVerts[prevIdx] + minGapY
                }
            }
        }
    }

    /**
     * Kept clean on purpose: **ZERO fake painted eyes, eyelids, lashes, brows, blush, catchlights,
     * mouths, teeth, or tongues** are ever drawn over the artwork. Only tiny translucent tears
     * gently fall when the emotion is explicitly [AnimeEmotion.Crying].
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
        if (emotion != AnimeEmotion.Crying) return
        val rig = spec.fullBodyRig
        val eyeY = dstTop + dstH * rig.eyeY
        val leftEyeX = dstLeft + dstW * rig.leftEyeX
        val rightEyeX = dstLeft + dstW * rig.rightEyeX
        val eyeSpan = abs(rightEyeX - leftEyeX).coerceAtLeast(dstW * 0.08f)

        listOf(leftEyeX to 0f, rightEyeX to 0.44f).forEach { (ex, offset) ->
            val p = (clock * 0.9f + offset) % 1f
            val dropY = eyeY + eyeSpan * 0.16f + p * eyeSpan * 0.56f
            val dropAlpha = if (p < 0.15f) p / 0.15f else (1f - (p - 0.15f) / 0.85f)
            val r = eyeSpan * 0.065f
            val tear = Path().apply {
                moveTo(ex, dropY - r * 1.7f)
                quadraticTo(ex + r * 1.1f, dropY, ex, dropY + r * 1.1f)
                quadraticTo(ex - r * 1.1f, dropY, ex, dropY - r * 1.7f)
                close()
            }
            drawPath(tear, color = Color(0xFF7DD3FC).copy(alpha = (dropAlpha * 0.82f).coerceIn(0f, 1f)))
            drawCircle(
                color = Color.White.copy(alpha = (dropAlpha * 0.78f).coerceIn(0f, 1f)),
                radius = r * 0.30f,
                center = Offset(ex - r * 0.2f, dropY - r * 0.15f),
            )
        }
    }

    private fun smoothBell(v: Float, center: Float, halfSpan: Float): Float {
        val d = abs(v - center)
        if (d >= halfSpan) return 0f
        return 1f - smoothstep((d / halfSpan).coerceIn(0f, 1f))
    }

    private fun smoothstep(t: Float): Float = t * t * (3f - 2f * t)
}
