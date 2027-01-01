package app.shilex.android.live

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveReplyDedupTest {

    @Test
    fun appNoteDefaultsToSilentWithoutTriggeringDuplicateTurn() {
        val silent = JSONObject(LiveProtocol.appNoteMessage("Speaker changed to Rahul"))
            .getJSONObject("clientContent")
        assertFalse("Passive app notes must not trigger an extra spoken turn", silent.getBoolean("turnComplete"))

        val reply = JSONObject(LiveProtocol.appNoteMessage("Incoming call from Mom", expectReply = true))
            .getJSONObject("clientContent")
        assertTrue("Explicit reply notes must set turnComplete=true", reply.getBoolean("turnComplete"))
        assertEquals(1, reply.getJSONArray("turns").length())
    }

    @Test
    fun noteDeduplicatorSuppressesRepeatedNotesWithinCooldown() {
        val dedup = NoteDeduplicator(cooldownMs = 3_000L)
        assertFalse("Blank notes are suppressed", dedup.shouldSend("   ", 100L))
        assertTrue(dedup.shouldSend("Reminder set", 1_000L))
        assertFalse("Same note inside cooldown must be suppressed", dedup.shouldSend("Reminder set", 2_500L))
        assertTrue("Different note sends immediately", dedup.shouldSend("Alarm set", 2_600L))
        assertTrue("Same note allowed again after cooldown", dedup.shouldSend("Alarm set", 6_000L))
    }
}
