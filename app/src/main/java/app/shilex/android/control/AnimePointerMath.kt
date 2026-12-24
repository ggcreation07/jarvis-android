package app.shilex.android.control

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Pure math & layout helpers for the floating Anime touch-pointer overlay (JVM unit-testable). */
object AnimePointerMath {
    enum class GestureKind { Idle, Tap, LongPress, Swipe }

    data class Point(val x: Float, val y: Float)

    /** Clamps user-selected opacity into `[0f, 1f]`. */
    fun clampOpacity(raw: Float): Float =
        if (raw.isNaN()) 1f else raw.coerceIn(0f, 1f)

    /** True when the slider is effectively at zero and the floating anime should hide. */
    fun isHidden(opacity: Float): Boolean = clampOpacity(opacity) <= 0.01f

    /**
     * Picks a clean resting anchor for the top-left of the circular mini Anime avatar near `(targetX, targetY)`
     * so its reaching hand points clearly to the touch spot without covering the button being tapped or
     * spilling outside screen bounds.
     */
    fun avatarAnchorFor(
        targetX: Float,
        targetY: Float,
        screenW: Float,
        screenH: Float,
        avatarPx: Float,
        marginPx: Float,
        gapPx: Float,
        topSafePx: Float = marginPx,
        bottomSafePx: Float = marginPx,
    ): Point {
        val safeW = screenW.coerceAtLeast(avatarPx + marginPx * 2f)
        val safeH = screenH.coerceAtLeast(avatarPx + topSafePx + bottomSafePx)
        // Prefer placing the anime on the side with more free room (right of left-side taps, left of right-side taps).
        val placeRight = targetX < safeW * 0.52f
        val rawX = if (placeRight) {
            targetX + gapPx
        } else {
            targetX - gapPx - avatarPx
        }
        val rawY = targetY - avatarPx * 0.72f
        val x = rawX.coerceIn(marginPx, safeW - avatarPx - marginPx)
        val y = rawY.coerceIn(topSafePx, safeH - avatarPx - bottomSafePx)
        return Point(x, y)
    }

    /** Places the Stop + Opacity popup card right next to the mini Anime avatar, clamped inside the screen. */
    fun menuAnchorFor(
        avatarX: Float,
        avatarY: Float,
        avatarPx: Float,
        menuW: Float,
        menuH: Float,
        screenW: Float,
        screenH: Float,
        marginPx: Float,
        topSafePx: Float = marginPx,
        bottomSafePx: Float = marginPx,
    ): Point {
        val avatarCenterX = avatarX + avatarPx * 0.5f
        val rawX = if (avatarCenterX > screenW * 0.5f) {
            (avatarX + avatarPx) - menuW
        } else {
            avatarX
        }
        val belowY = avatarY + avatarPx + marginPx * 0.65f
        val aboveY = avatarY - menuH - marginPx * 0.65f
        val rawY = if (belowY + menuH <= screenH - bottomSafePx) belowY else aboveY
        val x = rawX.coerceIn(marginPx, (screenW - menuW - marginPx).coerceAtLeast(marginPx))
        val y = rawY.coerceIn(topSafePx, (screenH - menuH - bottomSafePx).coerceAtLeast(topSafePx))
        return Point(x, y)
    }

    /** Linear interpolation along a swipe or scroll stroke for `progress` in `[0f, 1f]`. */
    fun pointAlongSwipe(x1: Float, y1: Float, x2: Float, y2: Float, progress: Float): Point {
        val t = easeInOutCubic(progress.coerceIn(0f, 1f))
        return Point(x1 + (x2 - x1) * t, y1 + (y2 - y1) * t)
    }

    /** Smooth hand-extension factor in `[0f, 1f]` (0 = resting near avatar, 1 = touching target). */
    fun handExtension(progress: Float, kind: GestureKind): Float {
        val p = progress.coerceIn(0f, 1f)
        return when (kind) {
            GestureKind.Idle -> 0f
            GestureKind.Tap -> when {
                p < 0.28f -> easeOutCubic(p / 0.28f)
                p < 0.56f -> 1f
                else -> 1f - easeInOutCubic((p - 0.56f) / 0.44f)
            }
            GestureKind.LongPress -> when {
                p < 0.16f -> easeOutCubic(p / 0.16f)
                p < 0.84f -> 1f
                else -> 1f - easeInOutCubic((p - 0.84f) / 0.16f)
            }
            GestureKind.Swipe -> when {
                p < 0.18f -> easeOutCubic(p / 0.18f)
                p < 0.82f -> 1f
                else -> 1f - easeInOutCubic((p - 0.82f) / 0.18f)
            }
        }
    }

    /** Subtle roaming patrol along the outer right/left side edges while JARVIS is active between gestures. */
    fun roamPosition(
        clockSec: Float,
        screenW: Float,
        screenH: Float,
        avatarPx: Float,
        marginPx: Float,
        topSafePx: Float = marginPx,
        bottomSafePx: Float = marginPx,
    ): Point {
        val minY = topSafePx + (screenH - topSafePx - bottomSafePx - avatarPx) * 0.18f
        val maxY = topSafePx + (screenH - topSafePx - bottomSafePx - avatarPx) * 0.68f
        val midY = (minY + maxY) * 0.5f
        val ampY = ((maxY - minY) * 0.45f).coerceAtLeast(12f)
        // Drift smoothly up and down with a gentle horizontal sway along the right edge.
        val rightEdge = (screenW - avatarPx - marginPx).coerceAtLeast(marginPx)
        val swayX = sin(clockSec * 0.72f) * (marginPx * 0.55f)
        val x = (rightEdge - marginPx * 0.35f + swayX).coerceIn(marginPx, rightEdge)
        val y = (midY + sin(clockSec * 0.55f) * ampY + cos(clockSec * 1.9f) * 6f)
            .coerceIn(topSafePx, (screenH - avatarPx - bottomSafePx).coerceAtLeast(topSafePx))
        return Point(x, y)
    }

    /** True when two coordinates are close enough to represent a tap or long press rather than a swipe. */
    fun isStationaryGesture(x1: Float, y1: Float, x2: Float, y2: Float, slopPx: Float = 14f): Boolean =
        hypot(x2 - x1, y2 - y1) < slopPx

    private fun easeOutCubic(t: Float): Float {
        val inv = 1f - t.coerceIn(0f, 1f)
        return 1f - inv * inv * inv
    }

    private fun easeInOutCubic(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return if (x < 0.5f) 4f * x * x * x else 1f - ((-2f * x + 2f) * (-2f * x + 2f) * (-2f * x + 2f)) / 2f
    }

    /** Gentle breathing tilt angle (degrees) while floating. */
    fun idleTiltDegrees(clockSec: Float): Float = sin(clockSec * (PI.toFloat() * 0.55f)) * 4.5f
}
