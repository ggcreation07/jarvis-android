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
        assertFalse(
            IncomingFormatter.readMessageText("HDFC", "Messages", "Rs 4999 debited from a/c XX1234").contains("4999"),
        )
        assertTrue(IncomingFormatter.isSensitiveOtpOrBank("HDFC Bank", "Avl bal Rs 10500, MPIN 4321"))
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
    fun resolvesHumanAppNamesAndFormatsNotificationText() {
        assertEquals("Instagram", IncomingFormatter.resolveAppName("com.instagram.android", "com.instagram.android"))
        assertEquals("Snapchat", IncomingFormatter.resolveAppName("com.snapchat.android", ""))
        assertEquals("YouTube", IncomingFormatter.resolveAppName("com.google.android.youtube", "YouTube"))
        assertEquals("WhatsApp Business", IncomingFormatter.resolveAppName("com.whatsapp.w4b", "com.whatsapp.w4b"))
        assertEquals("Customapp", IncomingFormatter.resolveAppName("com.example.customapp", "com.example.customapp"))

        assertEquals(
            "Instagram par Rahul: Sent a reel",
            IncomingFormatter.readNotificationText("Instagram", "Rahul", "Sent a reel"),
        )
        assertFalse(
            IncomingFormatter.readNotificationText("Messages", "OTP", "Your code is 654321", isCode = true).contains("654321"),
        )
    }

    @Test
    fun deduperSuppressesRepeatsWithinWindow() {
        val deduper = IncomingDeduper(windowMs = 10_000L)
        assertTrue(deduper.shouldAnnounce("msg|wa|Rahul|Hi", 1_000L))
        assertFalse(deduper.shouldAnnounce("msg|wa|Rahul|Hi", 5_000L))
        assertTrue(deduper.shouldAnnounce("msg|wa|Rahul|Bye", 5_500L))
        assertTrue(deduper.shouldAnnounce("msg|wa|Rahul|Hi", 12_000L))
    }

    @Test
    fun voipAnswerVerificationNeverClaimsAnsweredWithoutProof() {
        // Still ringing with answer button visible -> MUST be false even if audio mode changed
        assertFalse(
            IncomingFormatter.isVoipAnswerConfirmed(
                phaseIsActive = false,
                audioModeInCallOrComm = true,
                incomingAnswerUiStillVisible = true,
                activeCallUiVisible = false,
                ringingNotificationStillPresent = true,
            ),
        )
        // Notification sent PendingIntent but still ringing with no active UI/mode -> MUST be false
        assertFalse(
            IncomingFormatter.isVoipAnswerConfirmed(
                phaseIsActive = false,
                audioModeInCallOrComm = false,
                incomingAnswerUiStillVisible = false,
                activeCallUiVisible = false,
                ringingNotificationStillPresent = true,
            ),
        )
        // Notification vanished (e.g. caller cut / missed) with no active audio or UI -> MUST be false
        assertFalse(
            IncomingFormatter.isVoipAnswerConfirmed(
                phaseIsActive = false,
                audioModeInCallOrComm = false,
                incomingAnswerUiStillVisible = false,
                activeCallUiVisible = false,
                ringingNotificationStillPresent = false,
            ),
        )
        // Ongoing call notification posted -> confirmed
        assertTrue(
            IncomingFormatter.isVoipAnswerConfirmed(
                phaseIsActive = true,
                audioModeInCallOrComm = false,
                incomingAnswerUiStillVisible = false,
                activeCallUiVisible = false,
                ringingNotificationStillPresent = false,
            ),
        )
        // Active call UI controls visible and no answer button -> confirmed
        assertTrue(
            IncomingFormatter.isVoipAnswerConfirmed(
                phaseIsActive = false,
                audioModeInCallOrComm = false,
                incomingAnswerUiStillVisible = false,
                activeCallUiVisible = true,
                ringingNotificationStillPresent = false,
            ),
        )
        // AudioManager switched to IN_COMMUNICATION and ringing notification gone -> confirmed
        assertTrue(
            IncomingFormatter.isVoipAnswerConfirmed(
                phaseIsActive = false,
                audioModeInCallOrComm = true,
                incomingAnswerUiStillVisible = false,
                activeCallUiVisible = false,
                ringingNotificationStillPresent = false,
            ),
        )
    }

    @Test
    fun whatsappStatusTextsAndLocalizedActionsClassifyAccurately() {
        assertTrue(IncomingFormatter.isActiveCallStatusText("Rahul", "Ongoing voice call"))
        assertTrue(IncomingFormatter.isActiveCallStatusText("Priya", "00:14"))
        assertTrue(IncomingFormatter.isActiveCallStatusText("WhatsApp", "Tap to return to call"))
        assertTrue(IncomingFormatter.isEndedCallStatusText("Rahul", "Missed voice call"))
        assertTrue(IncomingFormatter.isEndedCallStatusText("Rahul", "Call ended"))
        assertFalse(IncomingFormatter.isEndedCallStatusText("Rahul", "Incoming voice call"))

        assertTrue(IncomingFormatter.matchesAnswerAction("उठाओ"))
        assertTrue(IncomingFormatter.matchesAnswerAction("स्वीकार"))
        assertFalse(IncomingFormatter.matchesAnswerAction("Call back"))
        assertFalse(IncomingFormatter.matchesAnswerAction("Missed call"))
        assertTrue(IncomingFormatter.matchesRejectAction("Leave call"))
    }
}
