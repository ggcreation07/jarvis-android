package app.shilex.android.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationMemoryTest {
    @Test
    fun filtersFillerAndSecretsWhileKeepingImportantChats() {
        assertFalse(ConversationMemoryRules.isImportantLine("hi", fromUser = true))
        assertFalse(ConversationMemoryRules.isImportantLine("ok thanks", fromUser = true))
        assertFalse(ConversationMemoryRules.isImportantLine("my ATM PIN is 4821", fromUser = true))
        assertFalse(ConversationMemoryRules.isImportantLine("OTP was 123456 for login", fromUser = true))
        assertFalse(ConversationMemoryRules.isImportantLine("[Note from the app, not the user] Call ringing", fromUser = false))

        assertTrue(ConversationMemoryRules.isImportantLine("kal subah 10 baje meeting hai office me", fromUser = true))
        assertTrue(ConversationMemoryRules.isImportantLine("Rahul ka birthday 15 January ko hai", fromUser = true))
        assertTrue(ConversationMemoryRules.isImportantLine("Remember I parked on floor 2 near the lift", fromUser = true))
        assertTrue(ConversationMemoryRules.isImportantLine("Meeting reminder saved for tomorrow at 10 AM in the office.", fromUser = false))
    }

    @Test
    fun findsBusyCallsByCallerOrTopicOrGenericCallQuery() {
        val calls = listOf(
            CallMemory(
                callerName = "Rahul",
                summary = "Kal 5 baje milna hai",
                callerLines = listOf("Kal 5 baje station par milna hai"),
                assistantLines = listOf("Theek hai, main bata dunga"),
                atMillis = 2_000L,
                usedAi = true,
                seenByOwner = false,
            ),
            CallMemory(
                callerName = "Papa",
                summary = "Ghar aate waqt doodh lana",
                callerLines = listOf("Ghar aate waqt doodh le aana"),
                assistantLines = listOf("Okay, I will pass that on"),
                atMillis = 1_000L,
                usedAi = true,
                seenByOwner = true,
            ),
        )

        assertEquals("Rahul", ConversationMemoryRules.findCalls("Rahul ne kya bola", calls).first().callerName)
        assertEquals("Papa", ConversationMemoryRules.findCalls("doodh", calls).first().callerName)
        assertEquals("Rahul", ConversationMemoryRules.findCalls("kis ki call aayi thi", calls).first().callerName)
        assertEquals(2, ConversationMemoryRules.findCalls("", calls).size)
    }

    @Test
    fun buildsPromptContextWithUnseenCallsNotesAndHighlights() {
        val context = ConversationMemoryRules.buildPromptContext(
            notes = listOf(Note("Wi-Fi is on the hall table", 1_000L)),
            calls = listOf(
                CallMemory(
                    callerName = "Amit",
                    summary = "Project file bhej dena",
                    callerLines = listOf("Project file shaam tak bhej dena"),
                    assistantLines = listOf("Main unhe bata dunga"),
                    atMillis = 3_000L,
                    usedAi = true,
                    seenByOwner = false,
                ),
            ),
            highlights = listOf(
                ChatMemory("Kal Delhi ki flight 8 baje hai", fromUser = true, atMillis = 2_000L),
            ),
        )
        assertTrue(context.contains("[UNSEEN"))
        assertTrue(context.contains("Amit"))
        assertTrue(context.contains("Project file shaam tak bhej dena"))
        assertTrue(context.contains("Main unhe bata dunga"))
        assertTrue(context.contains("Wi-Fi is on the hall table"))
        assertTrue(context.contains("Kal Delhi ki flight 8 baje hai"))
    }

    @Test
    fun buildsBriefingNoteForUnseenCallsOnly() {
        assertEquals("", ConversationMemoryRules.unseenCallsBriefingNote(emptyList()))
        val note = ConversationMemoryRules.unseenCallsBriefingNote(
            listOf(
                CallMemory(
                    callerName = "Priya",
                    summary = "Call back urgently",
                    callerLines = listOf("Please call me back before 6 PM"),
                    assistantLines = emptyList(),
                    atMillis = 5_000L,
                    usedAi = true,
                    seenByOwner = false,
                ),
            ),
        )
        assertTrue(note.contains("Priya"))
        assertTrue(note.contains("Please call me back before 6 PM"))
    }
}
