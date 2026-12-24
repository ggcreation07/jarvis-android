package app.shilex.android.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZonedDateTime

class LanguagesTest {
    @Test
    fun listMatchesTheProvidersNinetyNine() {
        val codes = Languages.ALL.map { it.code }
        assertEquals(99, codes.size)
        assertEquals(99, codes.toSet().size)
        assertTrue(codes.containsAll(listOf("en", "hi", "gu", "mr", "bn", "ta", "te", "kn", "ml", "pa", "ur")))
    }

    @Test
    fun oldSettingsKeepWorking() {
        assertEquals("en", Languages.normalize("english"))
        assertEquals("hi", Languages.normalize("hindi"))
        assertEquals("hinglish", Languages.normalize("hinglish"))
        assertEquals("auto", Languages.normalize("auto"))
        assertEquals("auto", Languages.normalize(null))
        assertEquals("auto", Languages.normalize("klingon"))
        assertEquals("pt-BR", Languages.normalize("pt-br"))
    }

    @Test
    fun namesAreFound() {
        assertEquals("gu", Languages.find("Gujarati"))
        assertEquals("gu", Languages.find("ગુજરાતી"))
        assertEquals("ta", Languages.find("tamil"))
        assertNull(Languages.find("Elvish"))
    }

    @Test
    fun instructionsFollowTheChosenLanguage() {
        val now = ZonedDateTime.parse("2026-11-21T10:00:00+05:30[Asia/Kolkata]")
        val auto = Instructions.build("auto", now)
        assertFalse(auto.contains("(English, Hindi or Hinglish)"))
        assertTrue(auto.contains("language the user is speaking"))
        assertTrue(Instructions.build("gu", now).contains("Reply in Gujarati (ગુજરાતી)"))
        assertTrue(Instructions.build("english", now).contains("Reply in English"))
    }

    @Test
    fun instructionsIncludeUserNameWhenSet() {
        val now = ZonedDateTime.parse("2026-11-21T10:00:00+05:30[Asia/Kolkata]")
        val withName = Instructions.build("hinglish", now, userName = "  Rahul  ")
        assertTrue(withName.contains("The user's name is \"Rahul\""))
        assertTrue(withName.contains("address them naturally as Rahul"))
        val withoutName = Instructions.build("hinglish", now, userName = "   ")
        assertFalse(withoutName.contains("The user's name is"))
    }

    @Test
    fun gavthiMarathiIsSupportedInVoiceChat() {
        assertEquals(Languages.GAVTHI_MARATHI, Languages.normalize("mr-gavthi"))
        assertEquals(Languages.GAVTHI_MARATHI, Languages.normalize("gavthi"))
        assertEquals(Languages.GAVTHI_MARATHI, Languages.find("Deshi Marathi"))
        assertEquals(Languages.GAVTHI_MARATHI, Languages.find("गावठी मराठी"))
        assertTrue(Languages.choices.take(3).contains(Languages.GAVTHI_MARATHI))
        assertTrue(Languages.label(Languages.GAVTHI_MARATHI).contains("Deshi Marathi"))

        val instruction = Languages.replyInstruction(Languages.GAVTHI_MARATHI)
        assertTrue(instruction.contains("Deshi Marathi"))
        assertTrue(instruction.contains("switch naturally"))
    }
}
