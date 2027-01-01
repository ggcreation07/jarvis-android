package app.shilex.android.orb

import app.shilex.android.ui.vrm.VrmActionMode
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.random.Random

/** Playful autonomous behaviors performed by the roaming anime companion over other apps. */
enum class CompanionRoamBehavior {
    Stroll,
    SitOnEdge,
    PeekLeft,
    PeekRight,
    PlayfulHop,
    SpinPeek,
    Talking,
    Dragging,
}

/** Single-frame window placement, self-adaptive size scale, and 3D skeletal action emitted by [CompanionRoamController]. */
data class CompanionRoamFrame(
    val xPx: Int,
    val yPx: Int,
    val widthPx: Int,
    val heightPx: Int,
    val sizeScale: Float,
    val behavior: CompanionRoamBehavior,
    val actionMode: VrmActionMode,
)

/**
 * Pure-JVM autonomous roaming state machine driving playful companion motion over other apps:
 * - **Stroll**: walks smoothly across the lower safe band with real bent-knee `Walk` animation.
 * - **SitOnEdge**: perches compactly (`0.68×`) at the left/right screen edge using `Sit`.
 * - **PeekLeft / PeekRight**: slides partially off-screen at a bezel to playfully "hide & peek"
 *   (honest OS-supported equivalent of peeking behind icons since Android overlays cannot draw under launcher icons).
 * - **PlayfulHop / SpinPeek**: occasional cute `Jump` or `TurnAround`.
 * - **Talking**: expands smoothly to `1.0×` baseline when voice chat becomes active.
 * - **Self-adaptive sizing**: smoothly scales width/height while clamping safely within the display.
 */
class CompanionRoamController(
    private val rng: Random = Random.Default,
) {
    var behavior: CompanionRoamBehavior = CompanionRoamBehavior.Stroll
        private set

    private var stateRemainingSec = 3.5f
    private var curX = 0f
    private var curY = 0f
    private var targetX = 0f
    private var targetY = 0f
    private var curScale = 0.80f
    private var targetScale = 0.80f
    private var initialized = false
    private var dragging = false
    private var behaviorSeq = 0

    fun initialize(
        startX: Float,
        startY: Float,
        screenW: Int,
        screenH: Int,
        baseW: Int,
        baseH: Int,
        safeTopPx: Int,
        safeBottomPx: Int,
    ) {
        if (initialized) return
        initialized = true
        curX = startX
        curY = startY
        targetX = startX
        targetY = startY
        curScale = SCALE_STROLL
        targetScale = SCALE_STROLL
        pickNextBehavior(
            screenW = screenW,
            screenH = screenH,
            baseW = baseW,
            baseH = baseH,
            safeTopPx = safeTopPx,
            safeBottomPx = safeBottomPx,
            preferred = CompanionRoamBehavior.SitOnEdge,
        )
    }

    fun onDragStart() {
        dragging = true
        behavior = CompanionRoamBehavior.Dragging
        targetScale = SCALE_STROLL
    }

    fun onDragMove(xPx: Int, yPx: Int) {
        curX = xPx.toFloat()
        curY = yPx.toFloat()
        targetX = curX
        targetY = curY
    }

    fun onDragEnd(
        screenW: Int,
        screenH: Int,
        baseW: Int,
        baseH: Int,
        safeTopPx: Int,
        safeBottomPx: Int,
    ) {
        dragging = false
        val perchW = (baseW * SCALE_PERCH).roundToInt()
        val perchH = (baseH * SCALE_PERCH).roundToInt()
        val onLeft = (curX + perchW * 0.5f) < screenW * 0.5f
        behavior = CompanionRoamBehavior.SitOnEdge
        targetScale = SCALE_PERCH
        targetX = if (onLeft) 0f else (screenW - perchW).coerceAtLeast(0).toFloat()
        targetY = curY.coerceIn(safeTopPx.toFloat(), (screenH - perchH - safeBottomPx).coerceAtLeast(safeTopPx).toFloat())
        stateRemainingSec = 5.5f
    }

    fun forceBehaviorForTest(
        next: CompanionRoamBehavior,
        screenW: Int,
        screenH: Int,
        baseW: Int,
        baseH: Int,
        safeTopPx: Int,
        safeBottomPx: Int,
    ) {
        initialized = true
        dragging = next == CompanionRoamBehavior.Dragging
        pickNextBehavior(screenW, screenH, baseW, baseH, safeTopPx, safeBottomPx, preferred = next)
    }

    fun step(
        dtSeconds: Float,
        isVoiceActive: Boolean,
        screenW: Int,
        screenH: Int,
        baseW: Int,
        baseH: Int,
        safeTopPx: Int,
        safeBottomPx: Int,
    ): CompanionRoamFrame {
        val dt = dtSeconds.coerceIn(0.01f, 0.25f)
        val safeBaseW = baseW.coerceAtLeast(120)
        val safeBaseH = baseH.coerceAtLeast(160)
        if (!initialized) {
            initialize(
                startX = (screenW - safeBaseW * SCALE_STROLL) * 0.5f,
                startY = (screenH - safeBaseH * SCALE_STROLL - safeBottomPx).coerceAtLeast(safeTopPx.toFloat()),
                screenW = screenW,
                screenH = screenH,
                baseW = safeBaseW,
                baseH = safeBaseH,
                safeTopPx = safeTopPx,
                safeBottomPx = safeBottomPx,
            )
        }

        if (dragging) {
            val w = (safeBaseW * curScale).roundToInt().coerceAtLeast(96)
            val h = (safeBaseH * curScale).roundToInt().coerceAtLeast(128)
            return CompanionRoamFrame(
                xPx = curX.roundToInt(),
                yPx = curY.roundToInt(),
                widthPx = w,
                heightPx = h,
                sizeScale = curScale,
                behavior = CompanionRoamBehavior.Dragging,
                actionMode = VrmActionMode.Idle,
            )
        }

        if (isVoiceActive) {
            behavior = CompanionRoamBehavior.Talking
            targetScale = SCALE_TALKING
            val tw = (safeBaseW * targetScale).roundToInt()
            val th = (safeBaseH * targetScale).roundToInt()
            targetX = ((screenW - tw) * 0.5f).coerceAtLeast(0f)
            targetY = (screenH - th - safeBottomPx).toFloat().coerceAtLeast(safeTopPx.toFloat())
        } else {
            if (behavior == CompanionRoamBehavior.Talking) {
                pickNextBehavior(screenW, screenH, safeBaseW, safeBaseH, safeTopPx, safeBottomPx)
            } else {
                val closeToTarget = abs(curX - targetX) < 14f && abs(curY - targetY) < 14f
                val holdTimer = (behavior == CompanionRoamBehavior.SitOnEdge ||
                    behavior == CompanionRoamBehavior.PeekLeft ||
                    behavior == CompanionRoamBehavior.PeekRight) && !closeToTarget
                if (!holdTimer) {
                    stateRemainingSec -= dt
                }
                if (stateRemainingSec <= 0f || (behavior == CompanionRoamBehavior.Stroll && closeToTarget)) {
                    pickNextBehavior(screenW, screenH, safeBaseW, safeBaseH, safeTopPx, safeBottomPx)
                }
            }
        }

        val scaleK = 1f - exp(-4.0f * dt)
        curScale += (targetScale - curScale) * scaleK
        val w = (safeBaseW * curScale).roundToInt().coerceAtLeast(96)
        val h = (safeBaseH * curScale).roundToInt().coerceAtLeast(128)

        val moveSpeedPx = when (behavior) {
            CompanionRoamBehavior.Stroll -> 175f
            CompanionRoamBehavior.PeekLeft, CompanionRoamBehavior.PeekRight -> 310f
            CompanionRoamBehavior.SitOnEdge -> 265f
            CompanionRoamBehavior.Talking -> 360f
            else -> 220f
        }
        val dx = targetX - curX
        val dy = targetY - curY
        val dist = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
        if (dist > 1f) {
            val stepPx = (moveSpeedPx * dt).coerceAtMost(dist)
            curX += (dx / dist) * stepPx
            curY += (dy / dist) * stepPx
        } else {
            curX = targetX
            curY = targetY
        }

        val clampedX = when (behavior) {
            CompanionRoamBehavior.PeekLeft -> curX.coerceIn(-w * PEEK_HIDE_FRACTION, screenW.toFloat())
            CompanionRoamBehavior.PeekRight -> curX.coerceIn(0f, screenW - w * (1f - PEEK_HIDE_FRACTION))
            else -> curX.coerceIn(0f, (screenW - w).coerceAtLeast(0).toFloat())
        }
        val clampedY = curY.coerceIn(
            safeTopPx.toFloat(),
            (screenH - h - safeBottomPx).coerceAtLeast(safeTopPx).toFloat(),
        )
        curX = clampedX
        curY = clampedY

        val movingFast = dist > 20f
        val actionMode = when (behavior) {
            CompanionRoamBehavior.Stroll -> VrmActionMode.Walk
            CompanionRoamBehavior.SitOnEdge -> if (movingFast) VrmActionMode.Walk else VrmActionMode.Sit
            CompanionRoamBehavior.PeekLeft, CompanionRoamBehavior.PeekRight ->
                if (movingFast) VrmActionMode.Walk else VrmActionMode.Wave
            CompanionRoamBehavior.PlayfulHop -> VrmActionMode.Jump
            CompanionRoamBehavior.SpinPeek -> VrmActionMode.TurnAround
            CompanionRoamBehavior.Talking, CompanionRoamBehavior.Dragging -> VrmActionMode.Idle
        }

        return CompanionRoamFrame(
            xPx = curX.roundToInt(),
            yPx = curY.roundToInt(),
            widthPx = w,
            heightPx = h,
            sizeScale = curScale,
            behavior = behavior,
            actionMode = actionMode,
        )
    }

    private fun pickNextBehavior(
        screenW: Int,
        screenH: Int,
        baseW: Int,
        baseH: Int,
        safeTopPx: Int,
        safeBottomPx: Int,
        preferred: CompanionRoamBehavior? = null,
    ) {
        val next = preferred ?: run {
            behaviorSeq++
            val roll = rng.nextInt(100)
            when {
                roll < 28 -> CompanionRoamBehavior.Stroll
                roll < 52 -> CompanionRoamBehavior.SitOnEdge
                roll < 68 -> CompanionRoamBehavior.PeekLeft
                roll < 84 -> CompanionRoamBehavior.PeekRight
                roll < 92 -> CompanionRoamBehavior.PlayfulHop
                else -> CompanionRoamBehavior.SpinPeek
            }
        }
        behavior = next
        when (next) {
            CompanionRoamBehavior.Stroll -> {
                targetScale = SCALE_STROLL
                val w = (baseW * targetScale).roundToInt()
                val h = (baseH * targetScale).roundToInt()
                val minX = 12f
                val maxX = (screenW - w - 12).coerceAtLeast(12).toFloat()
                targetX = if (maxX > minX) rng.nextFloat() * (maxX - minX) + minX else minX
                val minY = safeTopPx + (screenH - safeTopPx - safeBottomPx) * 0.42f
                val maxY = (screenH - h - safeBottomPx).toFloat().coerceAtLeast(minY)
                targetY = if (maxY > minY) rng.nextFloat() * (maxY - minY) + minY else minY
                stateRemainingSec = 4.2f + rng.nextFloat() * 2.5f
            }
            CompanionRoamBehavior.SitOnEdge -> {
                targetScale = SCALE_PERCH
                val w = (baseW * targetScale).roundToInt()
                val h = (baseH * targetScale).roundToInt()
                val left = (behaviorSeq + rng.nextInt(2)) % 2 == 0
                targetX = if (left) 0f else (screenW - w).coerceAtLeast(0).toFloat()
                val minY = safeTopPx + (screenH - safeTopPx - safeBottomPx) * 0.25f
                val maxY = (screenH - h - safeBottomPx).toFloat().coerceAtLeast(minY)
                targetY = if (maxY > minY) rng.nextFloat() * (maxY - minY) + minY else minY
                stateRemainingSec = 5.5f + rng.nextFloat() * 3.0f
            }
            CompanionRoamBehavior.PeekLeft -> {
                targetScale = SCALE_PEEK
                val w = (baseW * targetScale).roundToInt()
                val h = (baseH * targetScale).roundToInt()
                targetX = -w * PEEK_HIDE_FRACTION
                val minY = safeTopPx + (screenH - safeTopPx - safeBottomPx) * 0.22f
                val maxY = (screenH - h - safeBottomPx).toFloat().coerceAtLeast(minY)
                targetY = if (maxY > minY) rng.nextFloat() * (maxY - minY) + minY else minY
                stateRemainingSec = 4.2f + rng.nextFloat() * 2.2f
            }
            CompanionRoamBehavior.PeekRight -> {
                targetScale = SCALE_PEEK
                val w = (baseW * targetScale).roundToInt()
                val h = (baseH * targetScale).roundToInt()
                targetX = screenW - w * (1f - PEEK_HIDE_FRACTION)
                val minY = safeTopPx + (screenH - safeTopPx - safeBottomPx) * 0.22f
                val maxY = (screenH - h - safeBottomPx).toFloat().coerceAtLeast(minY)
                targetY = if (maxY > minY) rng.nextFloat() * (maxY - minY) + minY else minY
                stateRemainingSec = 4.2f + rng.nextFloat() * 2.2f
            }
            CompanionRoamBehavior.PlayfulHop -> {
                targetScale = SCALE_PLAY
                val w = (baseW * targetScale).roundToInt()
                val h = (baseH * targetScale).roundToInt()
                targetX = curX.coerceIn(0f, (screenW - w).coerceAtLeast(0).toFloat())
                targetY = curY.coerceIn(safeTopPx.toFloat(), (screenH - h - safeBottomPx).coerceAtLeast(safeTopPx).toFloat())
                stateRemainingSec = 2.4f
            }
            CompanionRoamBehavior.SpinPeek -> {
                targetScale = SCALE_PLAY
                val w = (baseW * targetScale).roundToInt()
                val h = (baseH * targetScale).roundToInt()
                targetX = curX.coerceIn(0f, (screenW - w).coerceAtLeast(0).toFloat())
                targetY = curY.coerceIn(safeTopPx.toFloat(), (screenH - h - safeBottomPx).coerceAtLeast(safeTopPx).toFloat())
                stateRemainingSec = 2.6f
            }
            CompanionRoamBehavior.Talking -> {
                targetScale = SCALE_TALKING
                stateRemainingSec = 2.0f
            }
            CompanionRoamBehavior.Dragging -> {
                targetScale = SCALE_STROLL
                stateRemainingSec = 1.0f
            }
        }
    }

    companion object {
        const val SCALE_PEEK = 0.68f
        const val SCALE_PERCH = 0.70f
        const val SCALE_STROLL = 0.80f
        const val SCALE_PLAY = 0.90f
        const val SCALE_TALKING = 1.00f
        const val PEEK_HIDE_FRACTION = 0.36f
    }
}
