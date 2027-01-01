package app.shilex.android.ui.vrm

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Pure JVM damped spring-chain secondary physics solver for VRM hair strands, fringe bangs,
 * accessories, and radial 360° skirts.
 *
 * Key guarantees:
 * - Classifies chains by [VrmSpringRole]: `Skirt` panels react radially around the pelvis and
 *   part cleanly for forward/backward thigh swings (`Walk`/`Run`/`Sit`/`Jump`) without swinging
 *   detached from the torso or reacting to head nods.
 * - Uses clamped `dt` and spring-damper integration with velocity ceiling so frames stay silky
 *   under frame-time spikes and never explode or produce NaN.
 */
class VrmSpringPhysics {
    private data class ChainState(
        var velX: Float = 0f,
        var velZ: Float = 0f,
        var velY: Float = 0f,
        var angXDeg: Float = 0f,
        var angZDeg: Float = 0f,
        var angYDeg: Float = 0f,
    )

    private val states = HashMap<Int, ChainState>(64)
    private var clock = 0f

    fun reset() {
        states.clear()
        clock = 0f
    }

    /**
     * Advances all spring chains by [dtSeconds] and returns an immutable snapshot of local delta
     * rotations keyed by glTF joint node index.
     */
    fun step(
        dtSeconds: Float,
        chains: List<VrmSpringChain>,
        rootAccel: Vec3,
        bodyTurnAngularVel: Float,
        headYawDeg: Float,
        headPitchDeg: Float,
        bounceEnergy: Float,
        isFemale: Boolean,
        leftThighForwardDeg: Float = 0f,
        rightThighForwardDeg: Float = 0f,
        pelvisPitchDeg: Float = 0f,
        pelvisRollDeg: Float = 0f,
    ): Map<Int, Quat> {
        if (chains.isEmpty()) return emptyMap()
        val dt = dtSeconds.coerceIn(0.001f, 0.04f)
        clock = (clock + dt) % 1000f

        var totalJoints = 0
        for (i in chains.indices) {
            totalJoints += chains[i].jointNodeIndices.size
        }
        val out = HashMap<Int, Quat>(totalJoints + 4)

        // Subtle studio breeze keeping hair and ribbons alive without swinging skirts weirdly.
        val windX = sin(clock * 1.38f) * 0.36f + sin(clock * 0.59f + 1.1f) * 0.22f
        val windZ = sin(clock * 1.12f + 0.8f) * 0.30f + sin(clock * 0.47f + 2.4f) * 0.18f
        val baseSwayScale = if (isFemale) 1.0f else 0.72f

        for (chainIdx in chains.indices) {
            val chain = chains[chainIdx]
            val phase = chainIdx * 1.37f
            val chainLen = chain.jointNodeIndices.size.coerceAtLeast(1)

            when (chain.role) {
                VrmSpringRole.Skirt -> {
                    stepSkirtChain(
                        dt = dt,
                        chain = chain,
                        chainLen = chainLen,
                        phase = phase,
                        rootAccel = rootAccel,
                        bodyTurnAngularVel = bodyTurnAngularVel,
                        bounceEnergy = bounceEnergy,
                        leftThighForwardDeg = leftThighForwardDeg,
                        rightThighForwardDeg = rightThighForwardDeg,
                        pelvisPitchDeg = pelvisPitchDeg,
                        pelvisRollDeg = pelvisRollDeg,
                        windX = windX,
                        windZ = windZ,
                        out = out,
                    )
                }
                VrmSpringRole.Fringe, VrmSpringRole.Hair, VrmSpringRole.Accessory -> {
                    stepHairOrAccessoryChain(
                        dt = dt,
                        chain = chain,
                        chainLen = chainLen,
                        phase = phase,
                        rootAccel = rootAccel,
                        bodyTurnAngularVel = bodyTurnAngularVel,
                        headYawDeg = headYawDeg,
                        headPitchDeg = headPitchDeg,
                        bounceEnergy = bounceEnergy,
                        baseSwayScale = baseSwayScale,
                        windX = windX,
                        windZ = windZ,
                        out = out,
                    )
                }
            }
        }
        return out
    }

    private fun stepSkirtChain(
        dt: Float,
        chain: VrmSpringChain,
        chainLen: Int,
        phase: Float,
        rootAccel: Vec3,
        bodyTurnAngularVel: Float,
        bounceEnergy: Float,
        leftThighForwardDeg: Float,
        rightThighForwardDeg: Float,
        pelvisPitchDeg: Float,
        pelvisRollDeg: Float,
        windX: Float,
        windZ: Float,
        out: MutableMap<Int, Quat>,
    ) {
        // Skirt sits around pelvis: tighter stiffness & higher damping so fabric hugs the body cleanly.
        val stiffness = (42f + chain.stiffness * 28f).coerceIn(32f, 130f)
        val damping = (7.2f + chain.dragForce * 9.0f).coerceIn(5.5f, 16f)
        val maxAngle = MAX_SKIRT_ANGLE_DEG

        val rx = chain.radialDirX
        val rz = chain.radialDirZ
        val hasRadial = (rx * rx + rz * rz) > 0.01f

        // Compute outward radial flare so every skirt panel drapes outward from thighs, never inward.
        val restingFlareDeg = (2.8f + chain.gravityPower * 4.5f).coerceIn(2f, 7f)
        val turnCentrifugalDeg = (abs(bodyTurnAngularVel) * 0.022f).coerceIn(0f, 8f)
        val bounceFlareDeg = (bounceEnergy * 2.8f).coerceIn(0f, 4f)

        // Leg-clearance flare: lift front/side skirt panels cleanly ahead of raising thighs (Sit/Walk/Run/Jump),
        // and gently cushion back panels when legs kick backward so thighs stay inside/behind the garment.
        var thighFlareDeg = 0f
        if (hasRadial) {
            val frontBias = max(0f, rz + 0.35f) / 1.35f
            val backBias = max(0f, -rz + 0.20f) / 1.20f
            val leftWeight = if (rx <= 0.28f) 1f else 0.25f
            val rightWeight = if (rx >= -0.28f) 1f else 0.25f

            val forwardClearanceL = max(0f, leftThighForwardDeg) * 0.68f * leftWeight * frontBias
            val forwardClearanceR = max(0f, rightThighForwardDeg) * 0.68f * rightWeight * frontBias
            val backClearanceL = max(0f, -leftThighForwardDeg) * 0.42f * leftWeight * backBias
            val backClearanceR = max(0f, -rightThighForwardDeg) * 0.42f * rightWeight * backBias
            thighFlareDeg = max(max(forwardClearanceL, forwardClearanceR), max(backClearanceL, backClearanceR))
        }

        val totalRadialFlare = (restingFlareDeg + turnCentrifugalDeg + bounceFlareDeg + thighFlareDeg)
            .coerceIn(0f, maxAngle)

        // Controller convention for hanging -Y bones:
        // -pitchX swings forward (+Z), +rollZ swings right (+X).
        val radialPitch = if (hasRadial) -totalRadialFlare * rz else restingFlareDeg * 0.25f
        val radialRoll = if (hasRadial) totalRadialFlare * rx else 0f

        // Smooth inertial lag from pelvis motion only (zero head coupling, bounded so fabric stays synchronized).
        val inertiaPitch = (-rootAccel.z * 2.1f - pelvisPitchDeg * 0.22f + windZ * 0.75f + sin(clock * 1.5f + phase) * 0.35f)
            .coerceIn(-10f, 10f)
        val inertiaRoll = (-rootAccel.x * 2.0f - pelvisRollDeg * 0.24f + windX * 0.75f)
            .coerceIn(-10f, 10f)
        // Subtle tangential lag during turns (tangent vector around Y is (+rz, -rx) * angVel).
        val tangentialYaw = (-bodyTurnAngularVel * 0.032f).coerceIn(-14f, 14f)

        val basePitch = (radialPitch + inertiaPitch).coerceIn(-maxAngle, maxAngle)
        val baseRoll = (radialRoll + inertiaRoll).coerceIn(-maxAngle, maxAngle)

        chain.jointNodeIndices.forEachIndexed { jointIdx, nodeIdx ->
            val state = states.getOrPut(nodeIdx) { ChainState() }
            // Skirt roots track pelvis closely; lower pleats flare slightly softer.
            val depthFactor = 0.78f + 0.34f * ((jointIdx + 1f) / chainLen.toFloat())
            val targetX = (basePitch * depthFactor).coerceIn(-maxAngle, maxAngle)
            val targetZ = (baseRoll * depthFactor).coerceIn(-maxAngle, maxAngle)
            val targetY = (tangentialYaw * depthFactor).coerceIn(-16f, 16f)

            integrateSpring(state, targetX, targetZ, targetY, stiffness, damping, maxAngle, dt)
            out[nodeIdx] = Quat.fromEulerDeg(
                pitchX = state.angXDeg,
                yawY = state.angYDeg,
                rollZ = state.angZDeg,
            )
        }
    }

    private fun stepHairOrAccessoryChain(
        dt: Float,
        chain: VrmSpringChain,
        chainLen: Int,
        phase: Float,
        rootAccel: Vec3,
        bodyTurnAngularVel: Float,
        headYawDeg: Float,
        headPitchDeg: Float,
        bounceEnergy: Float,
        baseSwayScale: Float,
        windX: Float,
        windZ: Float,
        out: MutableMap<Int, Quat>,
    ) {
        val isFringe = chain.role == VrmSpringRole.Fringe
        val isAccessory = chain.role == VrmSpringRole.Accessory
        val stiffness = (22f + chain.stiffness * 32f).coerceIn(16f, 125f)
        val damping = (4.2f + chain.dragForce * 10.5f).coerceIn(3.2f, 15f)
        val maxAngle = when {
            isFringe -> MAX_FRINGE_ANGLE_DEG
            isAccessory -> MAX_ACCESSORY_ANGLE_DEG
            else -> MAX_JOINT_ANGLE_DEG
        }
        val gravitySag = if (isFringe) {
            (chain.gravityPower * 1.4f).coerceIn(0f, 3f)
        } else {
            (chain.gravityPower * 3.8f).coerceIn(0f, 7.5f)
        }
        val motionScale = when {
            isFringe -> 0.36f
            isAccessory -> 0.68f
            else -> 1.0f
        }

        val localWindX = (windX * 0.68f + sin(clock * 1.85f + phase) * 0.40f) * baseSwayScale * motionScale
        val localWindZ = (windZ * 0.68f + sin(clock * 1.55f + phase * 1.3f) * 0.36f) * baseSwayScale * motionScale

        val forcePitch = ((-rootAccel.z * 5.0f - rootAccel.y * 4.2f + bounceEnergy * 4.2f +
            headPitchDeg * -0.14f) * motionScale + localWindZ * 2.4f + gravitySag)
        val forceRoll = ((-rootAccel.x * 4.8f - bodyTurnAngularVel * 0.24f +
            headYawDeg * -0.12f) * motionScale + localWindX * 2.7f)

        chain.jointNodeIndices.forEachIndexed { jointIdx, nodeIdx ->
            val state = states.getOrPut(nodeIdx) { ChainState() }
            val depthFactor = if (isFringe) {
                0.50f + 0.35f * ((jointIdx + 1f) / chainLen.toFloat())
            } else {
                0.52f + 0.62f * ((jointIdx + 1f) / chainLen.toFloat())
            }
            val targetX = (forcePitch * depthFactor).coerceIn(-maxAngle, maxAngle)
            val targetZ = (forceRoll * depthFactor).coerceIn(-maxAngle, maxAngle)
            val targetY = (targetZ * 0.14f).coerceIn(-12f, 12f)

            integrateSpring(state, targetX, targetZ, targetY, stiffness, damping, maxAngle, dt)
            out[nodeIdx] = Quat.fromEulerDeg(
                pitchX = state.angXDeg,
                yawY = state.angYDeg,
                rollZ = state.angZDeg,
            )
        }
    }

    private fun integrateSpring(
        state: ChainState,
        targetX: Float,
        targetZ: Float,
        targetY: Float,
        stiffness: Float,
        damping: Float,
        maxAngle: Float,
        dt: Float,
    ) {
        val accelX = (targetX - state.angXDeg) * stiffness - state.velX * damping
        val accelZ = (targetZ - state.angZDeg) * stiffness - state.velZ * damping
        val accelY = (targetY - state.angYDeg) * stiffness - state.velY * damping

        state.velX += accelX * dt
        state.velZ += accelZ * dt
        state.velY += accelY * dt

        if (abs(state.velX) > MAX_ANGULAR_VEL) state.velX *= exp(-10f * dt)
        if (abs(state.velZ) > MAX_ANGULAR_VEL) state.velZ *= exp(-10f * dt)
        if (abs(state.velY) > MAX_ANGULAR_VEL) state.velY *= exp(-10f * dt)

        state.angXDeg = (state.angXDeg + state.velX * dt).coerceIn(-maxAngle, maxAngle)
        state.angZDeg = (state.angZDeg + state.velZ * dt).coerceIn(-maxAngle, maxAngle)
        state.angYDeg = (state.angYDeg + state.velY * dt).coerceIn(-16f, 16f)
    }

    companion object {
        const val MAX_JOINT_ANGLE_DEG = 34f
        const val MAX_SKIRT_ANGLE_DEG = 46f
        const val MAX_FRINGE_ANGLE_DEG = 14f
        const val MAX_ACCESSORY_ANGLE_DEG = 24f
        private const val MAX_ANGULAR_VEL = 240f
    }
}
