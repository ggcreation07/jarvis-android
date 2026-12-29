package app.shilex.android.ui.avatar3d

import app.shilex.android.assistant.Phase
import app.shilex.android.data.AssistantCategory
import app.shilex.android.ui.AnimeEmotion
import app.shilex.android.ui.StageActionContext
import app.shilex.android.ui.StageMotionStyle
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Euler joint angles `(rx, ry, rz)` in degrees. */
internal data class JointRot(val rx: Float = 0f, val ry: Float = 0f, val rz: Float = 0f)

/** Full hierarchical 3D bone pose driving front/side/back articulation with ZERO pixel stretching. */
internal data class Anime3DPose(
    val rootX: Float = 0f,
    val rootZ: Float = 0f,
    val rootYawDeg: Float = 0f,
    val pelvisOffsetX: Float = 0f,
    val pelvisY: Float = 0.85f,
    val pelvisRot: JointRot = JointRot(),
    val spineRot: JointRot = JointRot(),
    val headRot: JointRot = JointRot(),
    val shoulderL: JointRot = JointRot(rz = 10f),
    val elbowL: JointRot = JointRot(rx = -12f),
    val shoulderR: JointRot = JointRot(rz = -10f),
    val elbowR: JointRot = JointRot(rx = -12f),
    val hipL: JointRot = JointRot(),
    val kneeL: JointRot = JointRot(),
    val ankleL: JointRot = JointRot(),
    val hipR: JointRot = JointRot(),
    val kneeR: JointRot = JointRot(),
    val ankleR: JointRot = JointRot(),
    val skirtPitchDeg: Float = 0f,
    val skirtRollDeg: Float = 0f,
    val backHairPitchDeg: Float = 6f,
    val backHairRollDeg: Float = 0f,
    val breathScaleXZ: Float = 1f,
    val blinkL: Float = 0f,
    val blinkR: Float = 0f,
    val gazeX: Float = 0f,
    val gazeY: Float = 0f,
    val mouthOpen: Float = 0f,
    val mouthWidth: Float = 1f,
    val smile: Float = 0f,
    val browLiftL: Float = 0f,
    val browLiftR: Float = 0f,
)

/**
 * Pure JVM-testable 3D skeletal pose engine with exact floor-grounding solver.
 *
 * Strictly enforces:
 * - Female-exclusive actions (`Catwalk`, curvy waist/hip figure-8 sway) NEVER run on Male avatars.
 * - Lowest foot sole ALWAYS sits flush on the floor plane (`y = 0f`) across Walk, Catwalk, Sit, BendBow,
 *   HipHop, Wave, NodYes, ShakeNo, TurnAround, Poise, and Calm idle!
 */
internal object Anime3DPoseEngine {
    /** Computes lowest foot sole Y across both left & right legs using exact forward kinematics. */
    fun computeLowestFootY(profile: Anime3DProfile, pose: Anime3DPose): Float {
        fun footY(side: Float, hip: JointRot, knee: JointRot, ankle: JointRot): Float {
            val m = Mat4.identity()
            Mat4.translate(m, pose.rootX + pose.pelvisOffsetX, pose.pelvisY, pose.rootZ)
            Mat4.rotateY(m, pose.rootYawDeg)
            Mat4.rotateX(m, pose.pelvisRot.rx)
            Mat4.rotateY(m, pose.pelvisRot.ry)
            Mat4.rotateZ(m, pose.pelvisRot.rz)
            Mat4.translate(m, side * profile.hipHalfWidth * 0.62f, -0.02f, 0f)
            Mat4.rotateX(m, hip.rx); Mat4.rotateY(m, hip.ry); Mat4.rotateZ(m, hip.rz)
            Mat4.translate(m, 0f, -profile.thighLen, 0f)
            Mat4.rotateX(m, knee.rx); Mat4.rotateY(m, knee.ry); Mat4.rotateZ(m, knee.rz)
            Mat4.translate(m, 0f, -profile.shinLen, 0f)
            Mat4.rotateX(m, ankle.rx); Mat4.rotateY(m, ankle.ry); Mat4.rotateZ(m, ankle.rz)
            val heel = Mat4.transformPoint(m, Vec3(0f, -profile.footHeight, -0.04f)).y
            val toe = Mat4.transformPoint(m, Vec3(0f, -profile.footHeight, 0.13f)).y
            return min(heel, toe)
        }
        val ly = footY(-1f, pose.hipL, pose.kneeL, pose.ankleL)
        val ry = footY(1f, pose.hipR, pose.kneeR, pose.ankleR)
        return min(ly, ry)
    }

    /** Computes a complete grounded [Anime3DPose] for the current animation frame. */
    fun evaluate(
        profile: Anime3DProfile,
        requestedStyle: StageMotionStyle,
        actionPhase: Float,
        actionIntensity: Float,
        clockSeconds: Float,
        phase: Phase,
        emotion: AnimeEmotion,
        blink: Float,
        winkAmount: Float,
        gazeX: Float,
        gazeY: Float,
        mouthOpen: Float,
        mouthWidth: Float,
        browLiftL: Float,
        browLiftR: Float,
        turnSpinDeg: Float = 0f,
    ): Anime3DPose {
        val isF = profile.isFemale
        val style = StageActionContext.enforceGenderPolicy(requestedStyle, profile.category)
        val act = actionIntensity.coerceIn(0f, 1f)
        val s = sin(actionPhase)
        val c = cos(actionPhase)
        val breath = sin(clockSeconds * 1.45f)
        val idleSway = sin(clockSeconds * 0.68f) * 0.62f + cos(clockSeconds * 0.43f) * 0.38f
        val idleLookY = sin(clockSeconds * 0.52f) * 6.5f + cos(clockSeconds * 0.31f) * 3.5f
        val idleLookX = sin(clockSeconds * 0.77f + 0.6f) * 2.4f

        val basePelvisY = profile.standingPelvisY
        var pelvisOffX = 0f
        var pelvisRot = JointRot()
        var spineRot = JointRot()
        var headRot = JointRot(rx = idleLookX, ry = idleLookY, rz = idleSway * (if (isF) 4.2f else 2.6f))
        var shL = JointRot(rx = breath * 1.8f, rz = if (isF) 13f else 17f)
        var elL = JointRot(rx = -14f - abs(idleSway) * 5f)
        var shR = JointRot(rx = -breath * 1.8f, rz = if (isF) -13f else -17f)
        var elR = JointRot(rx = -14f - abs(idleSway) * 5f)
        var hipL = JointRot(rz = if (isF) -2.2f else -4.0f)
        var kneeL = JointRot(rx = 2f)
        var ankleL = JointRot(rx = -2f)
        var hipR = JointRot(rz = if (isF) 2.2f else 4.0f)
        var kneeR = JointRot(rx = 2f)
        var ankleR = JointRot(rx = -2f)
        var skirtPitch = 0f
        var skirtRoll = 0f
        var hairPitch = 5f + breath * 2.5f
        var hairRoll = idleSway * 3.5f
        var rootX = 0f
        var rootYaw = turnSpinDeg
        var dropY = 0f

        when (style) {
            StageMotionStyle.TurnAround -> {
                val spinT = (actionPhase * 0.55f)
                rootYaw = turnSpinDeg + (spinT * 180f / PI.toFloat()) % 360f
                val step = sin(actionPhase * 1.4f)
                hipL = JointRot(rx = step * 10f * act, rz = -2.5f)
                hipR = JointRot(rx = -step * 10f * act, rz = 2.5f)
                kneeL = JointRot(rx = max(0f, -step) * 14f * act)
                kneeR = JointRot(rx = max(0f, step) * 14f * act)
                hairRoll = 16f * act
                hairPitch = 14f * act
                skirtRoll = 14f * act
            }
            StageMotionStyle.Walk -> {
                val stride = 28f * act
                hipL = JointRot(rx = s * stride, rz = -2.5f)
                hipR = JointRot(rx = -s * stride, rz = 2.5f)
                kneeL = JointRot(rx = max(0f, -s) * 44f * act + 4f)
                kneeR = JointRot(rx = max(0f, s) * 44f * act + 4f)
                ankleL = JointRot(rx = -hipL.rx * 0.45f - kneeL.rx * 0.45f)
                ankleR = JointRot(rx = -hipR.rx * 0.45f - kneeR.rx * 0.45f)
                pelvisOffX = s * (if (isF) 0.026f else 0.014f) * act
                pelvisRot = JointRot(rx = 4f * act, ry = -s * 8f * act, rz = s * (if (isF) 5.5f else 3.0f) * act)
                spineRot = JointRot(rx = 3f * act, ry = s * 9f * act, rz = -pelvisRot.rz * 0.65f)
                shL = JointRot(rx = -s * 26f * act, rz = if (isF) 13f else 17f)
                shR = JointRot(rx = s * 26f * act, rz = if (isF) -13f else -17f)
                elL = JointRot(rx = -(18f + max(0f, -s) * 20f * act))
                elR = JointRot(rx = -(18f + max(0f, s) * 20f * act))
                skirtPitch = 8f * act + abs(s) * 6f * act
                skirtRoll = -pelvisRot.rz * 0.9f
                hairPitch = 14f * act + abs(c) * 8f * act
                hairRoll = -s * 9f * act
                rootX = sin(clockSeconds * 0.9f) * 0.06f * act
            }
            StageMotionStyle.Catwalk -> {
                // Strictly Female-only graceful runway stride (male already remapped to Walk above!).
                val stride = 31f * act
                hipL = JointRot(rx = s * stride, rz = 4.5f * act) // subtle crossing step
                hipR = JointRot(rx = -s * stride, rz = -4.5f * act)
                kneeL = JointRot(rx = max(0f, -s) * 40f * act + 3f)
                kneeR = JointRot(rx = max(0f, s) * 40f * act + 3f)
                ankleL = JointRot(rx = -hipL.rx * 0.40f - kneeL.rx * 0.45f)
                ankleR = JointRot(rx = -hipR.rx * 0.40f - kneeR.rx * 0.45f)
                pelvisOffX = s * 0.052f * act
                pelvisRot = JointRot(rx = 3f * act, ry = -s * 16f * act, rz = s * 10.5f * act)
                spineRot = JointRot(rx = -3f * act, ry = s * 14f * act, rz = -pelvisRot.rz * 0.85f)
                headRot = JointRot(rx = -4.5f * act, ry = -s * 6f * act, rz = s * 3.5f * act)
                shL = JointRot(rx = -s * 20f * act, rz = 16f)
                shR = JointRot(rx = s * 20f * act, rz = -16f)
                elL = JointRot(rx = -(14f + max(0f, -s) * 14f * act))
                elR = JointRot(rx = -(14f + max(0f, s) * 14f * act))
                skirtPitch = 10f * act + abs(s) * 8f * act
                skirtRoll = -s * 14f * act
                hairPitch = 16f * act + abs(s) * 10f * act
                hairRoll = -s * 14f * act
                rootX = sin(clockSeconds * 0.78f) * 0.08f * act
            }
            StageMotionStyle.NodYes -> {
                val nod = sin(actionPhase * 1.6f)
                headRot = JointRot(rx = nod * 24f * act + 6f * act, ry = idleLookY * 0.2f, rz = idleSway * 2f)
                spineRot = JointRot(rx = max(0f, nod) * 6f * act)
                hairPitch = 8f + abs(nod) * 10f * act
            }
            StageMotionStyle.ShakeNo -> {
                val shake = sin(actionPhase * 1.55f)
                headRot = JointRot(rx = 2f, ry = shake * 32f * act, rz = shake * 4f * act)
                spineRot = JointRot(ry = -shake * 5f * act)
                hairRoll = -shake * 14f * act
            }
            StageMotionStyle.Wave -> {
                val wave = sin(actionPhase * 1.9f)
                shR = JointRot(rx = -18f * act, ry = 10f * act, rz = -132f * act)
                elR = JointRot(rx = -18f * act, ry = 0f, rz = (-34f + wave * 28f) * act)
                shL = JointRot(rx = -4f, rz = if (isF) 22f else 18f)
                elL = JointRot(rx = -22f)
                headRot = JointRot(rx = -3f, ry = -6f * act, rz = 6f * act)
                pelvisRot = JointRot(rz = 3f * act)
                hairRoll = wave * 4f * act
            }
            StageMotionStyle.BendBow -> {
                val bowCurve = (sin(actionPhase) * 0.5f + 0.5f).coerceIn(0f, 1f) * act
                pelvisRot = JointRot(rx = 26f * bowCurve)
                spineRot = JointRot(rx = 24f * bowCurve)
                headRot = JointRot(rx = 16f * bowCurve)
                shL = JointRot(rx = -16f * bowCurve, rz = 10f)
                shR = JointRot(rx = -16f * bowCurve, rz = -10f)
                elL = JointRot(rx = -28f * bowCurve)
                elR = JointRot(rx = -28f * bowCurve)
                kneeL = JointRot(rx = 6f * bowCurve)
                kneeR = JointRot(rx = 6f * bowCurve)
                hairPitch = 28f * bowCurve
                skirtPitch = -18f * bowCurve
            }
            StageMotionStyle.Sit -> {
                val t = act
                dropY = 0.28f * t
                pelvisRot = JointRot(rx = -6f * t)
                spineRot = JointRot(rx = 8f * t)
                hipL = JointRot(rx = -78f * t, rz = -8f * t)
                hipR = JointRot(rx = -78f * t, rz = 8f * t)
                kneeL = JointRot(rx = 84f * t)
                kneeR = JointRot(rx = 84f * t)
                ankleL = JointRot(rx = -6f * t)
                ankleR = JointRot(rx = -6f * t)
                shL = JointRot(rx = -34f * t, rz = 14f)
                shR = JointRot(rx = -34f * t, rz = -14f)
                elL = JointRot(rx = -48f * t)
                elR = JointRot(rx = -48f * t)
                skirtPitch = -56f * t
                hairPitch = 10f * t
            }
            StageMotionStyle.HipHop -> {
                val bounce = (0.5f + 0.5f * cos(actionPhase * 2f)) * act
                kneeL = JointRot(rx = 16f * bounce + 6f)
                kneeR = JointRot(rx = 16f * bounce + 6f)
                hipL = JointRot(rx = -8f * bounce, rz = -4f)
                hipR = JointRot(rx = -8f * bounce, rz = 4f)
                if (isF) {
                    // Curvy female waist-hip figure-8 isolation groove.
                    pelvisOffX = s * 0.064f * act
                    pelvisRot = JointRot(rx = 6f * bounce, ry = -s * 18f * act, rz = s * 13f * act)
                    spineRot = JointRot(rx = -5f * bounce, ry = s * 14f * act, rz = -s * 11f * act)
                    shL = JointRot(rx = -32f * act + s * 22f * act, rz = 26f)
                    shR = JointRot(rx = -32f * act - s * 22f * act, rz = -26f)
                    elL = JointRot(rx = -54f * act)
                    elR = JointRot(rx = -54f * act)
                    headRot = JointRot(rx = 12f * bounce, ry = s * 8f * act, rz = -s * 8f * act)
                    skirtRoll = -s * 18f * act
                    hairRoll = -s * 18f * act
                    hairPitch = 14f + bounce * 10f
                } else {
                    // Cool masculine hip-hop shoulder-chest pop & bounce (restrained hip sway!).
                    pelvisOffX = s * 0.016f * act
                    pelvisRot = JointRot(rx = 8f * bounce, ry = -s * 6f * act, rz = s * 3.5f * act)
                    spineRot = JointRot(rx = 14f * bounce, ry = s * 12f * act, rz = -s * 7f * act)
                    shL = JointRot(rx = -42f * act + s * 26f * act, rz = 28f)
                    shR = JointRot(rx = -42f * act - s * 26f * act, rz = -28f)
                    elL = JointRot(rx = -68f * act)
                    elR = JointRot(rx = -68f * act)
                    headRot = JointRot(rx = 16f * bounce, ry = -s * 10f * act, rz = s * 6f * act)
                    hairPitch = 10f + bounce * 8f
                }
            }
            StageMotionStyle.Poise -> {
                val speakBeat = sin(clockSeconds * 3.4f)
                pelvisOffX = idleSway * 0.018f
                pelvisRot = JointRot(rz = idleSway * 3.2f)
                spineRot = JointRot(rx = 2f, ry = sin(clockSeconds * 0.9f) * 5f, rz = -idleSway * 2.5f)
                shL = JointRot(rx = (-22f + speakBeat * 10f) * act, rz = if (isF) 16f else 20f)
                elL = JointRot(rx = -(36f + abs(speakBeat) * 18f) * act)
                shR = JointRot(rx = (-18f - speakBeat * 10f) * act, rz = if (isF) -16f else -20f)
                elR = JointRot(rx = -(30f + abs(c) * 18f) * act)
                headRot = JointRot(rx = -2f + sin(clockSeconds * 2.6f) * 4.5f, ry = idleLookY * 0.6f, rz = idleSway * 5f)
            }
            else -> {
                // Alive unscripted Calm idle (breathing, weight shift, gentle arm settle — never frozen like a statue!).
                pelvisOffX = idleSway * (if (isF) 0.016f else 0.010f)
                pelvisRot = JointRot(rz = idleSway * (if (isF) 3.0f else 1.5f))
                spineRot = JointRot(rx = breath * 1.4f, ry = sin(clockSeconds * 0.48f) * 3.5f, rz = -pelvisRot.rz * 0.65f)
            }
        }

        val smile = when (emotion) {
            AnimeEmotion.Happy, AnimeEmotion.Excited, AnimeEmotion.Funny -> 0.85f
            AnimeEmotion.Playful -> 0.55f
            AnimeEmotion.Sad, AnimeEmotion.Crying -> -0.65f
            else -> if (phase == Phase.Listening) 0.25f else 0.12f
        }

        val rawPose = Anime3DPose(
            rootX = rootX,
            rootYawDeg = rootYaw,
            pelvisOffsetX = pelvisOffX,
            pelvisY = basePelvisY - dropY,
            pelvisRot = pelvisRot,
            spineRot = spineRot,
            headRot = headRot,
            shoulderL = shL,
            elbowL = elL,
            shoulderR = shR,
            elbowR = elR,
            hipL = hipL,
            kneeL = kneeL,
            ankleL = ankleL,
            hipR = hipR,
            kneeR = kneeR,
            ankleR = ankleR,
            skirtPitchDeg = skirtPitch,
            skirtRollDeg = skirtRoll,
            backHairPitchDeg = hairPitch,
            backHairRollDeg = hairRoll,
            breathScaleXZ = 1f + breath * 0.016f,
            blinkL = blink.coerceIn(0f, 1f),
            blinkR = max(blink, winkAmount).coerceIn(0f, 1f),
            gazeX = gazeX.coerceIn(-1f, 1f),
            gazeY = gazeY.coerceIn(-1f, 1f),
            mouthOpen = mouthOpen.coerceIn(0f, 1f),
            mouthWidth = mouthWidth.coerceIn(0.8f, 1.25f),
            smile = smile,
            browLiftL = browLiftL,
            browLiftR = browLiftR,
        )

        // Exact automatic floor grounding solver so shoes kiss y = 0.0f without floating OR sinking!
        val lowestY = computeLowestFootY(profile, rawPose)
        return rawPose.copy(pelvisY = rawPose.pelvisY - lowestY)
    }
}
