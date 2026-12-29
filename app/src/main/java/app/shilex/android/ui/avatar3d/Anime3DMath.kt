package app.shilex.android.ui.avatar3d

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/** Lightweight immutable 3D vector for pure JVM-testable skeletal math & geometry generation. */
internal data class Vec3(val x: Float = 0f, val y: Float = 0f, val z: Float = 0f) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Float) = Vec3(x * s, y * s, z * s)
    fun length(): Float = sqrt(x * x + y * y + z * z)
    fun normalized(): Vec3 {
        val len = length()
        return if (len > 1e-6f) Vec3(x / len, y / len, z / len) else Vec3(0f, 1f, 0f)
    }
    fun cross(o: Vec3) = Vec3(
        y * o.z - z * o.y,
        z * o.x - x * o.z,
        x * o.y - y * o.x,
    )
    fun dot(o: Vec3): Float = x * o.x + y * o.y + z * o.z
}

/** Pure JVM-testable column-major 4×4 matrix utilities matching OpenGL ES conventions. */
internal object Mat4 {
    fun identity(): FloatArray = FloatArray(16).apply {
        this[0] = 1f; this[5] = 1f; this[10] = 1f; this[15] = 1f
    }

    fun setIdentity(m: FloatArray) {
        for (i in 0..15) m[i] = 0f
        m[0] = 1f; m[5] = 1f; m[10] = 1f; m[15] = 1f
    }

    fun copy(dst: FloatArray, src: FloatArray) {
        System.arraycopy(src, 0, dst, 0, 16)
    }

    fun multiply(out: FloatArray, a: FloatArray, b: FloatArray) {
        val r = FloatArray(16)
        for (col in 0..3) {
            val b0 = b[col * 4]
            val b1 = b[col * 4 + 1]
            val b2 = b[col * 4 + 2]
            val b3 = b[col * 4 + 3]
            r[col * 4] = a[0] * b0 + a[4] * b1 + a[8] * b2 + a[12] * b3
            r[col * 4 + 1] = a[1] * b0 + a[5] * b1 + a[9] * b2 + a[13] * b3
            r[col * 4 + 2] = a[2] * b0 + a[6] * b1 + a[10] * b2 + a[14] * b3
            r[col * 4 + 3] = a[3] * b0 + a[7] * b1 + a[11] * b2 + a[15] * b3
        }
        System.arraycopy(r, 0, out, 0, 16)
    }

    fun translate(m: FloatArray, x: Float, y: Float, z: Float) {
        m[12] += m[0] * x + m[4] * y + m[8] * z
        m[13] += m[1] * x + m[5] * y + m[9] * z
        m[14] += m[2] * x + m[6] * y + m[10] * z
        m[15] += m[3] * x + m[7] * y + m[11] * z
    }

    fun scale(m: FloatArray, sx: Float, sy: Float, sz: Float) {
        for (i in 0..3) {
            m[i] *= sx
            m[4 + i] *= sy
            m[8 + i] *= sz
        }
    }

    fun rotateX(m: FloatArray, deg: Float) {
        if (deg == 0f) return
        val rad = deg * (PI.toFloat() / 180f)
        val c = cos(rad)
        val s = sin(rad)
        val rot = identity().apply {
            this[5] = c; this[6] = s
            this[9] = -s; this[10] = c
        }
        multiply(m, m, rot)
    }

    fun rotateY(m: FloatArray, deg: Float) {
        if (deg == 0f) return
        val rad = deg * (PI.toFloat() / 180f)
        val c = cos(rad)
        val s = sin(rad)
        val rot = identity().apply {
            this[0] = c; this[2] = -s
            this[8] = s; this[10] = c
        }
        multiply(m, m, rot)
    }

    fun rotateZ(m: FloatArray, deg: Float) {
        if (deg == 0f) return
        val rad = deg * (PI.toFloat() / 180f)
        val c = cos(rad)
        val s = sin(rad)
        val rot = identity().apply {
            this[0] = c; this[1] = s
            this[4] = -s; this[5] = c
        }
        multiply(m, m, rot)
    }

    fun perspective(out: FloatArray, fovYDeg: Float, aspect: Float, near: Float, far: Float) {
        val f = 1f / kotlin.math.tan((fovYDeg * PI.toDouble() / 360.0)).toFloat()
        for (i in 0..15) out[i] = 0f
        out[0] = f / aspect.coerceAtLeast(0.1f)
        out[5] = f
        out[10] = (far + near) / (near - far)
        out[11] = -1f
        out[14] = (2f * far * near) / (near - far)
    }

    fun lookAt(out: FloatArray, eye: Vec3, center: Vec3, up: Vec3) {
        val f = (center - eye).normalized()
        val s = f.cross(up).normalized()
        val u = s.cross(f)
        out[0] = s.x; out[4] = s.y; out[8] = s.z; out[12] = -s.dot(eye)
        out[1] = u.x; out[5] = u.y; out[9] = u.z; out[13] = -u.dot(eye)
        out[2] = -f.x; out[6] = -f.y; out[10] = -f.z; out[14] = f.dot(eye)
        out[3] = 0f; out[7] = 0f; out[11] = 0f; out[15] = 1f
    }

    fun transformPoint(m: FloatArray, p: Vec3): Vec3 = Vec3(
        x = m[0] * p.x + m[4] * p.y + m[8] * p.z + m[12],
        y = m[1] * p.x + m[5] * p.y + m[9] * p.z + m[13],
        z = m[2] * p.x + m[6] * p.y + m[10] * p.z + m[14],
    )

    fun damp(current: Float, target: Float, rate: Float, dt: Float): Float =
        current + (target - current) * (1f - exp(-rate * dt))

    fun dampAngleDeg(current: Float, target: Float, rate: Float, dt: Float): Float {
        var delta = (target - current) % 360f
        if (delta > 180f) delta -= 360f
        if (delta < -180f) delta += 360f
        return current + delta * (1f - exp(-rate * dt))
    }
}
