package app.shilex.android.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnimePointerMathTest {
    @Test
    fun opacityClampsAndHidesAtZero() {
        assertEquals(0f, AnimePointerMath.clampOpacity(-0.4f), 0.0001f)
        assertEquals(1f, AnimePointerMath.clampOpacity(1.7f), 0.0001f)
        assertEquals(1f, AnimePointerMath.clampOpacity(Float.NaN), 0.0001f)
        assertEquals(0.45f, AnimePointerMath.clampOpacity(0.45f), 0.0001f)

        assertTrue(AnimePointerMath.isHidden(0f))
        assertTrue(AnimePointerMath.isHidden(0.008f))
        assertFalse(AnimePointerMath.isHidden(0.10f))
        assertFalse(AnimePointerMath.isHidden(1f))
    }

    @Test
    fun avatarAnchorStaysOnScreenAndAvoidsCoveringTapPoint() {
        val sw = 1080f
        val sh = 2400f
        val avatar = 192f
        val margin = 36f
        val gap = 66f

        val leftTap = AnimePointerMath.avatarAnchorFor(140f, 900f, sw, sh, avatar, margin, gap)
        assertTrue("Expected avatar placed right of left tap", leftTap.x > 140f)
        assertTrue(leftTap.x in margin..(sw - avatar - margin))
        assertTrue(leftTap.y in margin..(sh - avatar - margin))

        val rightTap = AnimePointerMath.avatarAnchorFor(960f, 900f, sw, sh, avatar, margin, gap)
        assertTrue("Expected avatar placed left of right tap", rightTap.x + avatar < 960f)
        assertTrue(rightTap.x in margin..(sw - avatar - margin))

        val cornerTap = AnimePointerMath.avatarAnchorFor(10f, 10f, sw, sh, avatar, margin, gap, topSafePx = 180f, bottomSafePx = 140f)
        assertTrue(cornerTap.x >= margin && cornerTap.y >= 180f)
    }

    @Test
    fun menuAnchorAlwaysFitsWithinScreenBounds() {
        val sw = 1080f
        val sh = 2400f
        val avatar = 192f
        val mw = 672f
        val mh = 560f
        val margin = 36f

        val corners = listOf(
            AnimePointerMath.Point(10f, 100f),
            AnimePointerMath.Point(sw - avatar - 10f, 100f),
            AnimePointerMath.Point(10f, sh - avatar - 100f),
            AnimePointerMath.Point(sw - avatar - 10f, sh - avatar - 100f),
        )
        corners.forEach { c ->
            val p = AnimePointerMath.menuAnchorFor(c.x, c.y, avatar, mw, mh, sw, sh, margin, topSafePx = 180f, bottomSafePx = 140f)
            assertTrue("menu x out of bounds: ${p.x}", p.x in margin..(sw - mw - margin))
            assertTrue("menu y out of bounds: ${p.y}", p.y in 180f..(sh - mh - 140f))
        }
    }

    @Test
    fun handExtensionAndSwipeInterpolationAreSmooth() {
        assertEquals(0f, AnimePointerMath.handExtension(0f, AnimePointerMath.GestureKind.Tap), 0.001f)
        assertEquals(1f, AnimePointerMath.handExtension(0.4f, AnimePointerMath.GestureKind.Tap), 0.001f)
        assertEquals(0f, AnimePointerMath.handExtension(1f, AnimePointerMath.GestureKind.Tap), 0.001f)

        assertEquals(1f, AnimePointerMath.handExtension(0.5f, AnimePointerMath.GestureKind.LongPress), 0.001f)
        assertEquals(1f, AnimePointerMath.handExtension(0.5f, AnimePointerMath.GestureKind.Swipe), 0.001f)
        assertEquals(0f, AnimePointerMath.handExtension(0.5f, AnimePointerMath.GestureKind.Idle), 0.001f)

        val start = AnimePointerMath.pointAlongSwipe(500f, 1600f, 500f, 600f, 0f)
        val mid = AnimePointerMath.pointAlongSwipe(500f, 1600f, 500f, 600f, 0.5f)
        val end = AnimePointerMath.pointAlongSwipe(500f, 1600f, 500f, 600f, 1f)
        assertEquals(1600f, start.y, 0.01f)
        assertEquals(1100f, mid.y, 0.01f)
        assertEquals(600f, end.y, 0.01f)
    }

    @Test
    fun roamStaysInsideSafeBoundsAndStationaryCheckWorks() {
        val sw = 1080f
        val sh = 2400f
        val avatar = 192f
        val margin = 36f
        val pts = (0..40).map {
            AnimePointerMath.roamPosition(it * 0.4f, sw, sh, avatar, margin, topSafePx = 180f, bottomSafePx = 140f)
        }
        assertTrue(pts.all { it.x in margin..(sw - avatar - margin) && it.y in 180f..(sh - avatar - 140f) })
        assertTrue("Expected noticeable roaming vertical travel", pts.maxOf { it.y } - pts.minOf { it.y } > 250f)

        assertTrue(AnimePointerMath.isStationaryGesture(400f, 800f, 404f, 803f))
        assertFalse(AnimePointerMath.isStationaryGesture(400f, 800f, 400f, 1050f))
    }
}
