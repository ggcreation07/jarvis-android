package app.shilex.android.ui.vrm

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

/**
 * Pure JVM damped spring-chain secondary physics solver for VRM hair strands, braids, hoodie cords,
 * ribbons, and skirts.
 *
 * Computes inertial lag from root acceleration + gentle directional wind + gravity sag while
 * clamping per-joint angular deflections so secondary chains remain silky and never explode or jitter.
 */
class VrmSpringPhysics {
    private data class ChainState(
        var velX: Float = 0f,
        var velZ: Float = 0f,
        var angXDeg: Float = 0f,
        var angZDeg: Float = 0f,
    )

    private val states = HashMap<Int, ChainState>()
    private var clock = 0f

    fun reset() {
        states.clear()
        clock = 0f
    }

    /**
     * Advances all spring chains by [dtSeconds] and returns local delta rotations keyed by glTF
     * joint node index. Safe against large frame drops (`dt` clamped to `<= 0.05f`).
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
    ): Map<Int, Quat> {
        if (chains.isEmpty()) return emptyMap()
        val dt = dtSeconds.coerceIn(0.001f, 0.05f)
        clock = (clock + dt) % 1000f

        val out = HashMap<Int, Quat>(chains.size * 3)
        // Subtle ambient studio breeze keeping hair/hoodie cords alive even when idling quietly.
        val windX = sin(clock * 1.45f) * 0.42f + sin(clock * 0.63f + 1.1f) * 0.25f
        val windZ = sin(clock * 1.18f + 0.8f) * 0.35f + sin(clock * 0.51f + 2.4f) * 0.20f

        val baseSwayScale = if (isFemale) 1.0f else 0.72f
        val maxAngle = MAX_JOINT_ANGLE_DEG

        chains.forEachIndexed { chainIdx, chain ->
            val phase = chainIdx * 1.37f
            val stiffness = (18f + chain.stiffness * 34f).coerceIn(14f, 120f)
            val damping = (3.4f + chain.dragForce * 11f).coerceIn(2.6f, 14f)
            val gravitySag = (chain.gravityPower * 4.5f).coerceIn(0f, 9f)
            val chainLen = chain.jointNodeIndices.size.coerceAtLeast(1)

            // Chain-specific lateral phase breaks robotic unison swaying across multiple hair strands.
            val localWindX = (windX * 0.7f + sin(clock * 1.9f + phase) * 0.45f) * baseSwayScale
            val localWindZ = (windZ * 0.7f + sin(clock * 1.6f + phase * 1.3f) * 0.42f) * baseSwayScale

            // Inertia pushes hair opposite root movement & bounce.
            val forcePitch = (-rootAccel.z * 6.5f - rootAccel.y * 5.2f + bounceEnergy * 5.5f +
                headPitchDeg * -0.18f + localWindZ * 2.8f + gravitySag)
            val forceRoll = (-rootAccel.x * 6.2f - bodyTurnAngularVel * 0.32f +
                headYawDeg * -0.15f + localWindX * 3.1f)

            chain.jointNodeIndices.forEachIndexed { jointIdx, nodeIdx ->
                val state = states.getOrPut(nodeIdx) { ChainState() }
                // Tips swing slightly freer than roots for graceful curved follow-through.
                val depthFactor = 0.55f + 0.65f * ((jointIdx + 1f) / chainLen.toFloat())
                val targetX = (forcePitch * depthFactor).coerceIn(-maxAngle, maxAngle)
                val targetZ = (forceRoll * depthFactor).coerceIn(-maxAngle, maxAngle)

                val accelX = (targetX - state.angXDeg) * stiffness - state.velX * damping
                val accelZ = (targetZ - state.angZDeg) * stiffness - state.velZ * damping
                state.velX += accelX * dt
                state.velZ += accelZ * dt
                state.angXDeg = (state.angXDeg + state.velX * dt).coerceIn(-maxAngle, maxAngle)
                state.angZDeg = (state.angZDeg + state.velZ * dt).coerceIn(-maxAngle, maxAngle)

                // Soft exponential settle protects stability on extreme impulses.
                if (abs(state.velX) > 280f) state.velX *= exp(-8f * dt)
                if (abs(state.velZ) > 280f) state.velZ *= exp(-8f * dt)

                out[nodeIdx] = Quat.fromEulerDeg(
                    pitchX = state.angXDeg,
                    yawY = state.angZDeg * 0.16f,
                    rollZ = state.angZDeg,
                )
            }
        }
        return out
    }

    companion object {
        const val MAX_JOINT_ANGLE_DEG = 36f
    }
}
