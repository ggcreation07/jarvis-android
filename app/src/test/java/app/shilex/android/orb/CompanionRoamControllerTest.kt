package app.shilex.android.orb

import app.shilex.android.ui.vrm.VrmActionMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class CompanionRoamControllerTest {
    private val screenW = 1080
    private val screenH = 2400
    private val baseW = 460
    private val baseH = 680
    private val safeTop = 96
    private val safeBottom = 120

    @Test
    fun strollStaysInsideScreenBoundsAndUsesWalkAction() {
        val ctrl = CompanionRoamController(Random(7))
        ctrl.forceBehaviorForTest(CompanionRoamBehavior.Stroll, screenW, screenH, baseW, baseH, safeTop, safeBottom)
        var last = ctrl.step(0.05f, false, screenW, screenH, baseW, baseH, safeTop, safeBottom)
        repeat(40) {
            last = ctrl.step(0.08f, false, screenW, screenH, baseW, baseH, safeTop, safeBottom)
            assertTrue("x out of bounds: ${last.xPx}", last.xPx >= 0 && last.xPx <= screenW - last.widthPx + 1)
            assertTrue("y out of bounds: ${last.yPx}", last.yPx >= safeTop && last.yPx <= screenH - last.heightPx - safeBottom + 1)
        }
        assertEquals(CompanionRoamBehavior.Stroll, last.behavior)
        assertEquals(VrmActionMode.Walk, last.actionMode)
        assertTrue("Stroll should scale smaller than talking baseline", last.sizeScale < CompanionRoamController.SCALE_TALKING)
    }

    @Test
    fun sitOnEdgeShrinksToPerchSizeAndUsesSitWhenArrived() {
        val ctrl = CompanionRoamController(Random(11))
        ctrl.forceBehaviorForTest(CompanionRoamBehavior.SitOnEdge, screenW, screenH, baseW, baseH, safeTop, safeBottom)
        var frame = ctrl.step(0.05f, false, screenW, screenH, baseW, baseH, safeTop, safeBottom)
        repeat(90) {
            frame = ctrl.step(0.05f, false, screenW, screenH, baseW, baseH, safeTop, safeBottom)
        }
        assertEquals(VrmActionMode.Sit, frame.actionMode)
        assertTrue("Perch size should shrink close to SCALE_PERCH: ${frame.sizeScale}", frame.sizeScale <= 0.75f)
        val atLeft = frame.xPx <= 2
        val atRight = frame.xPx + frame.widthPx >= screenW - 2
        assertTrue("SitOnEdge should perch at left or right edge (x=${frame.xPx}, w=${frame.widthPx})", atLeft || atRight)
    }

    @Test
    fun peekLeftAndRightSlidePartiallyOffScreenAndShrinkCompactly() {
        val ctrl = CompanionRoamController(Random(3))
        ctrl.forceBehaviorForTest(CompanionRoamBehavior.PeekLeft, screenW, screenH, baseW, baseH, safeTop, safeBottom)
        var leftFrame = ctrl.step(0.05f, false, screenW, screenH, baseW, baseH, safeTop, safeBottom)
        repeat(80) {
            leftFrame = ctrl.step(0.05f, false, screenW, screenH, baseW, baseH, safeTop, safeBottom)
        }
        assertTrue("PeekLeft should slide partially off left edge: x=${leftFrame.xPx}", leftFrame.xPx < -20)
        assertTrue("PeekLeft must still remain mostly visible: x=${leftFrame.xPx}", leftFrame.xPx > -leftFrame.widthPx * 0.5f)
        assertTrue("PeekLeft should shrink compactly", leftFrame.sizeScale <= 0.73f)

        ctrl.forceBehaviorForTest(CompanionRoamBehavior.PeekRight, screenW, screenH, baseW, baseH, safeTop, safeBottom)
        var rightFrame = ctrl.step(0.05f, false, screenW, screenH, baseW, baseH, safeTop, safeBottom)
        repeat(110) {
            rightFrame = ctrl.step(0.05f, false, screenW, screenH, baseW, baseH, safeTop, safeBottom)
        }
        assertTrue(
            "PeekRight should slide partially off right edge: x=${rightFrame.xPx}, w=${rightFrame.widthPx}",
            rightFrame.xPx + rightFrame.widthPx > screenW + 20,
        )
    }

    @Test
    fun talkingExpandsToBaselineAndDraggingPausesAutonomousMotion() {
        val ctrl = CompanionRoamController(Random(19))
        ctrl.forceBehaviorForTest(CompanionRoamBehavior.SitOnEdge, screenW, screenH, baseW, baseH, safeTop, safeBottom)
        repeat(30) { ctrl.step(0.05f, false, screenW, screenH, baseW, baseH, safeTop, safeBottom) }

        var talkFrame = ctrl.step(0.05f, true, screenW, screenH, baseW, baseH, safeTop, safeBottom)
        repeat(40) { talkFrame = ctrl.step(0.05f, true, screenW, screenH, baseW, baseH, safeTop, safeBottom) }
        assertEquals(CompanionRoamBehavior.Talking, talkFrame.behavior)
        assertTrue("Talking should expand toward 1.0x baseline: ${talkFrame.sizeScale}", talkFrame.sizeScale >= 0.96f)

        ctrl.onDragStart()
        ctrl.onDragMove(240, 820)
        val dragFrame = ctrl.step(0.10f, false, screenW, screenH, baseW, baseH, safeTop, safeBottom)
        assertEquals(CompanionRoamBehavior.Dragging, dragFrame.behavior)
        assertEquals(240, dragFrame.xPx)
        assertEquals(820, dragFrame.yPx)

        ctrl.onDragEnd(screenW, screenH, baseW, baseH, safeTop, safeBottom)
        assertEquals(CompanionRoamBehavior.SitOnEdge, ctrl.behavior)
    }

    @Test
    fun playfulHopAndSpinPeekTriggerJumpAndTurnAround() {
        val ctrl = CompanionRoamController(Random(23))
        ctrl.forceBehaviorForTest(CompanionRoamBehavior.PlayfulHop, screenW, screenH, baseW, baseH, safeTop, safeBottom)
        val hop = ctrl.step(0.05f, false, screenW, screenH, baseW, baseH, safeTop, safeBottom)
        assertEquals(VrmActionMode.Jump, hop.actionMode)

        ctrl.forceBehaviorForTest(CompanionRoamBehavior.SpinPeek, screenW, screenH, baseW, baseH, safeTop, safeBottom)
        val spin = ctrl.step(0.05f, false, screenW, screenH, baseW, baseH, safeTop, safeBottom)
        assertEquals(VrmActionMode.TurnAround, spin.actionMode)
    }
}
