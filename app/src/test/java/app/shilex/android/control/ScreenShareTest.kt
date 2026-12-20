package app.shilex.android.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenShareTest {
    @Test
    fun matchesStartPhrasesInHindiAndEnglish() {
        val positives = listOf(
            "mere phone ki screen dekho",
            "Jarvis mere phone ki screen dekho",
            "meri screen dekho",
            "screen dekho",
            "screen share karo",
            "screen sharing on karo",
            "live screen dekh sakte ho",
            "look at my screen",
            "share my screen",
            "start screen sharing",
            "see my phone screen",
        )
        positives.forEach { phrase ->
            assertTrue("Expected start match for: $phrase", ScreenShareIntent.matchesStart(phrase))
            assertFalse("Did not expect stop match for: $phrase", ScreenShareIntent.matchesStop(phrase))
        }
    }

    @Test
    fun matchesStopPhrasesAndRejectsStartOnStop() {
        val stops = listOf(
            "screen share band karo",
            "screen sharing stop",
            "stop sharing my screen",
            "stop watching my screen",
            "screen band karo",
            "screen dekhna band karo",
            "screen sharing khatam karo",
        )
        stops.forEach { phrase ->
            assertTrue("Expected stop match for: $phrase", ScreenShareIntent.matchesStop(phrase))
            assertFalse("Did not expect start match for: $phrase", ScreenShareIntent.matchesStart(phrase))
        }
    }

    @Test
    fun ignoresUnrelatedCommands() {
        val negatives = listOf(
            "",
            "brightness full karo",
            "screen light badhao",
            "whatsapp kholo",
            "call mummy",
            "aaj mausam kaisa hai",
        )
        negatives.forEach { phrase ->
            assertFalse("Unexpected start match for: $phrase", ScreenShareIntent.matchesStart(phrase))
            assertFalse("Unexpected stop match for: $phrase", ScreenShareIntent.matchesStop(phrase))
        }
    }

    @Test
    fun scalesLargeFramesPreservingAspectRatio() {
        assertEquals(345 to 768, ScreenShareRules.scaleSize(1080, 2400, 768))
        assertEquals(768 to 384, ScreenShareRules.scaleSize(2000, 1000, 768))
        assertEquals(500 to 600, ScreenShareRules.scaleSize(500, 600, 768))
        assertEquals(0 to 0, ScreenShareRules.scaleSize(0, 1080, 768))
    }

    @Test
    fun mayCaptureRespectsLockAndBlockedApps() {
        assertTrue(ScreenShareRules.mayCapture("com.whatsapp", locked = false))
        assertTrue(ScreenShareRules.mayCapture("com.instagram.android", locked = false))
        assertFalse(ScreenShareRules.mayCapture("com.whatsapp", locked = true))
        assertFalse(ScreenShareRules.mayCapture("com.phonepe.app", locked = false))
        assertFalse(ScreenShareRules.mayCapture("app.shilex.android", locked = false))
    }
}
