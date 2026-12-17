package app.shilex.android.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IncomingMonitorTest {
    @Test
    fun callerLabelPrefersSavedNameOverNumber() {
        assertEquals("Rahul Sharma", IncomingFormatter.callerLabel("Rahul Sharma", "+919876543210"))
        assertEquals("+919876543210", IncomingFormatter.callerLabel("", "+919876543210"))
        assertEquals("Unknown caller", IncomingFormatter.callerLabel("", ""))
    }

    @Test
    fun callAndMessageAnnouncementsFormatClearly() {
        assertEquals(
            "Rahul Sharma ka call aa raha hai.",
            IncomingFormatter.callAnnouncement("Rahul Sharma"),
        )
        assertEquals(
            "WhatsApp par Mummy ka call aa raha hai.",
            IncomingFormatter.callAnnouncement("Mummy", isVoip = true, app = "WhatsApp"),
        )
        assertEquals(
            "WhatsApp par Priya ka message aaya hai.",
            IncomingFormatter.messageAnnouncement("Priya", "WhatsApp"),
        )
        assertEquals(
            "Priya ne WhatsApp par likha hai: Ghar aa jao",
            IncomingFormatter.readMessageText("Priya", "WhatsApp", "Ghar aa jao"),
        )
        assertFalse(IncomingFormatter.readMessageText("Bank", "Messages", "123456", isCode = true).contains("123456"))
    }

    @Test
    fun filtersBoilerplateAndActiveCallsAndMatchesActions() {
        assertTrue(IncomingFormatter.isBoilerplateText("Checking for new messages"))
        assertTrue(IncomingFormatter.isBoilerplateText("3 new messages"))
        assertFalse(IncomingFormatter.isBoilerplateText("Hello bhai"))

        assertTrue(IncomingFormatter.isActiveCallStatusText("Ongoing call", "01:23"))
        assertFalse(IncomingFormatter.isActiveCallStatusText("Rahul", "Incoming call"))

        assertTrue(IncomingFormatter.matchesAnswerAction("Answer"))
        assertTrue(IncomingFormatter.matchesAnswerAction("Accept"))
        assertFalse(IncomingFormatter.matchesAnswerAction("Decline"))
        assertFalse(IncomingFormatter.matchesAnswerAction("Reply with message"))

        assertTrue(IncomingFormatter.matchesRejectAction("Decline"))
        assertTrue(IncomingFormatter.matchesRejectAction("Reject"))
        assertTrue(IncomingFormatter.matchesRejectAction("End call"))
    }

    @Test
    fun deduperSuppressesRepeatsWithinWindow() {
        val deduper = IncomingDeduper(windowMs = 10_000L)
        assertTrue(deduper.shouldAnnounce("msg|wa|Rahul|Hi", 1_000L))
        assertFalse(deduper.shouldAnnounce("msg|wa|Rahul|Hi", 5_000L))
        assertTrue(deduper.shouldAnnounce("msg|wa|Rahul|Bye", 5_500L))
        assertTrue(deduper.shouldAnnounce("msg|wa|Rahul|Hi", 12_000L))
    }
}
