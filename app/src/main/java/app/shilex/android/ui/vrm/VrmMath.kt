package app.shilex.android.ui.vrm

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Immutable 3D vector for humanoid rigging, IK targets, and secondary spring physics. */
data class Vec3(val x: Float = 0f, val y: Float = 0f, val z: Float = 0f) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Float) = Vec3(x * s, y * s, z * s)
    operator fun unaryMinus() = Vec3(-x, -y, -z)

    fun dot(o: Vec3): Float = x * o.x + y * o.y + z * o.z
    fun cross(o: Vec3): Vec3 = Vec3(
        y * o.z - z * o.y,
        z * o.x - x * o.z,
        x * o.y - y * o.x,
    )
    fun lengthSq(): Float = x * x + y * y + z * z
    fun length(): Float = sqrt(lengthSq())
    fun normalized(fallback: Vec3 = UP): Vec3 {
        val len = length()
        return if (len > 1e-6f) Vec3(x / len, y / len, z / len) else fallback
    }

    companion object {
        val ZERO = Vec3(0f, 0f, 0f)
        val RIGHT = Vec3(1f, 0f, 0f)
        val UP = Vec3(0f, 1f, 0f)
        val FORWARD = Vec3(0f, 0f, -1f)
    }
}

/** Unit quaternion `(x, y, z, w)` supporting smooth slerp, axis-angle, Euler, and vector rotation. */
data class Quat(val x: Float = 0f, val y: Float = 0f, val z: Float = 0f, val w: Float = 1f) {
    fun normalized(): Quat {
        val len = sqrt(x * x + y * y + z * z + w * w)
        return if (len > 1e-6f) Quat(x / len, y / len, z / len, w / len) else IDENTITY
    }

    fun conjugate(): Quat = Quat(-x, -y, -z, w)

    operator fun times(o: Quat): Quat = Quat(
        x = w * o.x + x * o.w + y * o.z - z * o.y,
        y = w * o.y - x * o.z + y * o.w + z * o.x,
        z = w * o.z + x * o.y - y * o.x + z * o.w,
        w = w * o.w - x * o.x - y * o.y - z * o.z,
    )

    fun rotate(v: Vec3): Vec3 {
        val qv = Vec3(x, y, z)
        val t = qv.cross(v) * 2f
        return v + t * w + qv.cross(t)
    }

    fun slerp(target: Quat, alpha: Float): Quat {
        val t = alpha.coerceIn(0f, 1f)
        var bx = target.x
        var by = target.y
        var bz = target.z
        var bw = target.w
        var dot = x * bx + y * by + z * bz + w * bw
        if (dot < 0f) {
            dot = -dot
            bx = -bx
            by = -by
            bz = -bz
            bw = -bw
        }
        if (dot > 0.9995f) {
            return Quat(
                x + (bx - x) * t,
                y + (by - y) * t,
                z + (bz - z) * t,
                w + (bw - w) * t,
            ).normalized()
        }
        val theta0 = acos(dot.coerceIn(-1f, 1f))
        val sin0 = sin(theta0).coerceAtLeast(1e-6f)
        val theta = theta0 * t
        val s0 = sin(theta0 - theta) / sin0
        val s1 = sin(theta) / sin0
        return Quat(
            x * s0 + bx * s1,
            y * s0 + by * s1,
            z * s0 + bz * s1,
            w * s0 + bw * s1,
        ).normalized()
    }

    companion object {
        val IDENTITY = Quat(0f, 0f, 0f, 1f)

        fun fromAxisAngle(axis: Vec3, radians: Float): Quat {
            val n = axis.normalized(Vec3.UP)
            val half = radians * 0.5f
            val s = sin(half)
            return Quat(n.x * s, n.y * s, n.z * s, cos(half)).normalized()
        }

        /** Right-handed Euler rotation in degrees (`pitch` X, `yaw` Y, `roll` Z). */
        fun fromEulerDeg(pitchX: Float, yawY: Float, rollZ: Float): Quat {
            val qx = fromAxisAngle(Vec3.RIGHT, Math.toRadians(pitchX.toDouble()).toFloat())
            val qy = fromAxisAngle(Vec3.UP, Math.toRadians(yawY.toDouble()).toFloat())
            val qz = fromAxisAngle(Vec3(0f, 0f, 1f), Math.toRadians(rollZ.toDouble()).toFloat())
            return (qy * qx * qz).normalized()
        }

        /** Shortest-arc rotation mapping unit direction [from] onto unit direction [to]. */
        fun fromToRotation(from: Vec3, to: Vec3): Quat {
            val f = from.normalized(Vec3.FORWARD)
            val t = to.normalized(Vec3.FORWARD)
            val dot = f.dot(t).coerceIn(-1f, 1f)
            if (dot > 0.9999f) return IDENTITY
            if (dot < -0.9999f) {
                var ortho = Vec3.RIGHT.cross(f)
                if (ortho.lengthSq() < 1e-5f) ortho = Vec3.UP.cross(f)
                return fromAxisAngle(ortho, Math.PI.toFloat())
            }
            val axis = f.cross(t)
            return Quat(axis.x, axis.y, axis.z, 1f + dot).normalized()
        }
    }
}

/** Column-major 4×4 affine matrix helper matching Google Filament `TransformManager.setTransform`. */
internal object Mat4 {
    fun writeTrs(out: FloatArray, t: Vec3, r: Quat, s: Vec3 = Vec3(1f, 1f, 1f)) {
        val x2 = r.x + r.x
        val y2 = r.y + r.y
        val z2 = r.z + r.z
        val xx = r.x * x2
        val xy = r.x * y2
        val xz = r.x * z2
        val yy = r.y * y2
        val yz = r.y * z2
        val zz = r.z * z2
        val wx = r.w * x2
        val wy = r.w * y2
        val wz = r.w * z2

        out[0] = (1f - (yy + zz)) * s.x
        out[1] = (xy + wz) * s.x
        out[2] = (xz - wy) * s.x
        out[3] = 0f

        out[4] = (xy - wz) * s.y
        out[5] = (1f - (xx + zz)) * s.y
        out[6] = (yz + wx) * s.y
        out[7] = 0f

        out[8] = (xz + wy) * s.z
        out[9] = (yz - wx) * s.z
        out[10] = (1f - (xx + yy)) * s.z
        out[11] = 0f

        out[12] = t.x
        out[13] = t.y
        out[14] = t.z
        out[15] = 1f
    }

    /** Multiplies column-major `a * b` into `out` (safe when `out` aliases neither). */
    fun multiply(a: FloatArray, b: FloatArray, out: FloatArray) {
        for (col in 0 until 4) {
            val c = col * 4
            val b0 = b[c]
            val b1 = b[c + 1]
            val b2 = b[c + 2]
            val b3 = b[c + 3]
            out[c] = a[0] * b0 + a[4] * b1 + a[8] * b2 + a[12] * b3
            out[c + 1] = a[1] * b0 + a[5] * b1 + a[9] * b2 + a[13] * b3
            out[c + 2] = a[2] * b0 + a[6] * b1 + a[10] * b2 + a[14] * b3
            out[c + 3] = a[3] * b0 + a[7] * b1 + a[11] * b2 + a[15] * b3
        }
    }

    fun translationOf(m: FloatArray): Vec3 = Vec3(m[12], m[13], m[14])

    fun scaleOf(m: FloatArray): Vec3 = Vec3(
        sqrt(m[0] * m[0] + m[1] * m[1] + m[2] * m[2]).coerceAtLeast(1e-5f),
        sqrt(m[4] * m[4] + m[5] * m[5] + m[6] * m[6]).coerceAtLeast(1e-5f),
        sqrt(m[8] * m[8] + m[9] * m[9] + m[10] * m[10]).coerceAtLeast(1e-5f),
    )

    fun rotationOf(m: FloatArray): Quat {
        val sc = scaleOf(m)
        val m00 = m[0] / sc.x
        val m01 = m[4] / sc.y
        val m02 = m[8] / sc.z
        val m10 = m[1] / sc.x
        val m11 = m[5] / sc.y
        val m12 = m[9] / sc.z
        val m20 = m[2] / sc.x
        val m21 = m[6] / sc.y
        val m22 = m[10] / sc.z
        val trace = m00 + m11 + m22
        return when {
            trace > 0f -> {
                val s = sqrt(trace + 1f) * 2f
                Quat((m21 - m12) / s, (m02 - m20) / s, (m10 - m01) / s, 0.25f * s)
            }
            m00 > m11 && m00 > m22 -> {
                val s = sqrt(1f + m00 - m11 - m22) * 2f
                Quat(0.25f * s, (m01 + m10) / s, (m02 + m20) / s, (m21 - m12) / s)
            }
            m11 > m22 -> {
                val s = sqrt(1f + m11 - m00 - m22) * 2f
                Quat((m01 + m10) / s, 0.25f * s, (m12 + m21) / s, (m02 - m20) / s)
            }
            else -> {
                val s = sqrt(1f + m22 - m00 - m11) * 2f
                Quat((m02 + m20) / s, (m12 + m21) / s, 0.25f * s, (m10 - m01) / s)
            }
        }.normalized()
    }
}

/** Result of an analytic two-bone Inverse Kinematics solve preserving exact rigid bone lengths. */
data class TwoBoneIkResult(
    val rootWorldDir: Vec3,
    val midJointWorldPos: Vec3,
    val endJointWorldPos: Vec3,
    val rootDelta: Quat,
    val midDelta: Quat,
)

/**
 * Analytic two-bone IK solver (law of cosines) for arms (shoulder-elbow-wrist) and legs
 * (hip-knee-ankle). Never stretches bone lengths; clamps gracefully at full extension/compression.
 */
fun solveTwoBoneIk(
    rootPos: Vec3,
    targetPos: Vec3,
    poleHintPos: Vec3,
    upperLen: Float,
    lowerLen: Float,
    restUpperDir: Vec3,
    restLowerDir: Vec3,
): TwoBoneIkResult {
    val l1 = upperLen.coerceAtLeast(1e-4f)
    val l2 = lowerLen.coerceAtLeast(1e-4f)
    val toTarget = targetPos - rootPos
    val rawDist = toTarget.length()
    val minDist = abs(l1 - l2) + 1e-3f
    val maxDist = (l1 + l2) - 1e-3f
    val dist = rawDist.coerceIn(minDist, maxDist)
    val dir = toTarget.normalized(restUpperDir)

    // Law of cosines for shoulder/hip angle relative to target axis.
    val cosAlpha = ((l1 * l1 + dist * dist - l2 * l2) / (2f * l1 * dist)).coerceIn(-1f, 1f)
    val sinAlpha = sqrt(max(0f, 1f - cosAlpha * cosAlpha))

    // Construct orthonormal bend plane from target direction + pole hint (elbow/knee direction).
    val toPole = poleHintPos - rootPos
    var bendAxis = dir.cross(toPole)
    if (bendAxis.lengthSq() < 1e-6f) {
        bendAxis = dir.cross(Vec3.UP)
        if (bendAxis.lengthSq() < 1e-6f) bendAxis = dir.cross(Vec3.RIGHT)
    }
    val bendNormal = bendAxis.normalized()
    val bendDir = bendNormal.cross(dir).normalized()

    val upperDir = (dir * cosAlpha + bendDir * sinAlpha).normalized()
    val midPos = rootPos + upperDir * l1
    val clampedEnd = rootPos + dir * dist
    val lowerDir = (clampedEnd - midPos).normalized(restLowerDir)

    val rootDelta = Quat.fromToRotation(restUpperDir, upperDir)
    val rotatedRestLower = rootDelta.rotate(restLowerDir)
    val midDelta = Quat.fromToRotation(rotatedRestLower, lowerDir)

    return TwoBoneIkResult(
        rootWorldDir = upperDir,
        midJointWorldPos = midPos,
        endJointWorldPos = clampedEnd,
        rootDelta = rootDelta,
        midDelta = midDelta,
    )
}
