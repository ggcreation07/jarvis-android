package app.shilex.android.assistant

import app.shilex.android.data.AssistantCategory
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class AssistantPersonaTest {
    private val now = ZonedDateTime.of(2026, 12, 19, 10, 0, 0, 0, ZoneId.of("Asia/Kolkata"))

    @Test
    fun femaleCategoryInjectsCustomNameAndFeminineBehaviour() {
        val prompt = Instructions.build(
            replyLanguage = "hinglish",
            now = now,
            assistantName = "FRIDAY",
            assistantCategory = AssistantCategory.Female,
        )
        assertTrue(prompt.contains("You are FRIDAY, a female voice assistant"))
        assertTrue(prompt.contains("kar rahi hoon"))
        assertTrue(prompt.contains("When Phone control (Accessibility) is on, FRIDAY sends"))
        assertFalse(prompt.contains("You are JARVIS"))
    }

    @Test
    fun maleCategoryInjectsCustomNameAndMasculineBehaviour() {
        val prompt = Instructions.build(
            replyLanguage = "hinglish",
            now = now,
            assistantName = "ATLAS",
            assistantCategory = AssistantCategory.Male,
        )
        assertTrue(prompt.contains("You are ATLAS, a male voice assistant"))
        assertTrue(prompt.contains("kar raha hoon"))
        assertFalse(prompt.contains("kar rahi hoon"))
    }
}
