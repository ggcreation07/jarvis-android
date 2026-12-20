package app.shilex.android.reminders

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime

class ReminderRulesTest {
    private val now = LocalDateTime.of(2026, 11, 1, 18, 0, 30)

    @Test
    fun minutesFromNow() {
        assertEquals(LocalDateTime.of(2026, 11, 1, 18, 20), ReminderRules.whenDue("", 20, now))
    }

    @Test
    fun clockTimeIsTheNextOne() {
        assertEquals(LocalDateTime.of(2026, 11, 1, 21, 15), ReminderRules.whenDue("21:15", 0, now))
        assertEquals(LocalDateTime.of(2026, 11, 2, 7, 0), ReminderRules.whenDue("07:00", 0, now))
    }

    @Test
    fun fullDateTimeMustBeInTheFuture() {
        assertEquals(LocalDateTime.of(2026, 11, 3, 9, 0), ReminderRules.whenDue("2026-11-03T09:00", 0, now))
        assertNull(ReminderRules.whenDue("2026-10-30T09:00", 0, now))
        assertNull(ReminderRules.whenDue("tomorrow", 0, now))
        assertNull(ReminderRules.whenDue("", 0, now))
    }

    @Test
    fun storageRoundTripsSortedByTime() {
        val later = Reminder(2, "call mummy", LocalDateTime.of(2026, 11, 2, 9, 0))
        val sooner = Reminder(1, "take medicine", LocalDateTime.of(2026, 11, 1, 21, 0))
        val back = ReminderRules.decode(ReminderRules.encode(listOf(later, sooner)))
        assertEquals(listOf(sooner, later), back)
        assertEquals(emptyList<Reminder>(), ReminderRules.decode("not json"))
    }

    @Test
    fun cancelMatchesWords() {
        val list = listOf(Reminder(1, "Take medicine", now), Reminder(2, "Call Mummy", now))
        assertEquals(listOf(2L), ReminderRules.matching(list, "mummy").map { it.id })
        assertEquals(emptyList<Reminder>(), ReminderRules.matching(list, " "))
    }

    @Test
    fun shouldSpeakGuardsCallsAndSilentMode() {
        org.junit.Assert.assertTrue(ReminderRules.shouldSpeak(ringerNormal = true, inCall = false))
        org.junit.Assert.assertFalse(ReminderRules.shouldSpeak(ringerNormal = false, inCall = false))
        org.junit.Assert.assertFalse(ReminderRules.shouldSpeak(ringerNormal = true, inCall = true))
        org.junit.Assert.assertFalse(ReminderRules.shouldSpeak(ringerNormal = false, inCall = true))
    }

    @Test
    fun spokenAlertFormatsHinglishAndEnglishClearly() {
        val hinglish = ReminderRules.spokenAlert("dawai leni hai.", userName = "Rohit", replyLanguage = "hinglish")
        org.junit.Assert.assertTrue(hinglish.contains("Rohit, aapka reminder hai."))
        org.junit.Assert.assertTrue(hinglish.contains("dawai leni hai"))
        org.junit.Assert.assertFalse(hinglish.contains(".."))

        val english = ReminderRules.spokenAlert("Call the bank!", userName = "", replyLanguage = "english")
        org.junit.Assert.assertTrue(english.contains("This is your reminder."))
        org.junit.Assert.assertTrue(english.contains("Call the bank"))
    }
}
