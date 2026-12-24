package app.shilex.android.audio

import app.shilex.android.assistant.Languages
import app.shilex.android.data.AssistantCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicePreviewTest {

    @Test
    fun sampleLineMatchesLanguageAndGenderGrammar() {
        val maleGavthi = VoicePreviewScript.sampleLine(AssistantCategory.Male, "JARVIS", Languages.GAVTHI_MARATHI)
        val femaleGavthi = VoicePreviewScript.sampleLine(AssistantCategory.Female, "FRIDAY", Languages.GAVTHI_MARATHI)
        assertTrue(maleGavthi.contains("बोलतोय"))
        assertTrue(maleGavthi.contains("JARVIS"))
        assertTrue(femaleGavthi.contains("बोलतेय"))
        assertTrue(femaleGavthi.contains("FRIDAY"))

        val maleHindi = VoicePreviewScript.sampleLine(AssistantCategory.Male, "JARVIS", "hi")
        val femaleHindi = VoicePreviewScript.sampleLine(AssistantCategory.Female, "FRIDAY", "hi")
        assertTrue(maleHindi.contains("बोल रहा हूँ"))
        assertTrue(femaleHindi.contains("बोल रही हूँ"))

        val hinglish = VoicePreviewScript.sampleLine(AssistantCategory.Male, "Aarav", Languages.HINGLISH)
        assertTrue(hinglish.contains("Main Aarav hoon"))

        val english = VoicePreviewScript.sampleLine(AssistantCategory.Female, " ", "en")
        assertEquals("Hi! I'm FRIDAY. This is how my voice sounds.", english)

        val gujarati = VoicePreviewScript.sampleLine(AssistantCategory.Male, "Dev", "gu")
        assertTrue(gujarati.contains("Dev"))
    }

    @Test
    fun cacheKeyNormalizesCaseAndWhitespace() {
        val a = VoicePreviewScript.cacheKey(" Puck ", "gavthi", AssistantCategory.Male, " JARVIS ")
        val b = VoicePreviewScript.cacheKey("puck", Languages.GAVTHI_MARATHI, AssistantCategory.Male, "jarvis")
        assertEquals(a, b)
    }

    @Test
    fun toggleAndStateHelpersWorkCaseInsensitively() {
        val loading = VoicePreviewState(voiceId = "Puck", status = PreviewStatus.Loading)
        assertTrue(loading.isLoading("puck"))
        assertFalse(loading.isPlaying("puck"))
        assertTrue(VoicePreviewScript.shouldToggleOff(loading, "PUCK"))
        assertFalse(VoicePreviewScript.shouldToggleOff(loading, "Aoede"))

        val playing = VoicePreviewState(voiceId = "Aoede", status = PreviewStatus.Playing)
        assertTrue(playing.isPlaying("aoede"))
        assertTrue(VoicePreviewScript.shouldToggleOff(playing, "aoede"))

        val error = VoicePreviewState(voiceId = "Aoede", status = PreviewStatus.Error, message = "Offline")
        assertFalse(VoicePreviewScript.shouldToggleOff(error, "aoede"))
    }

    @Test
    fun promptAndInstructionWrapSampleLine() {
        val prompt = VoicePreviewScript.promptText(AssistantCategory.Female, "Sakura", Languages.GAVTHI_MARATHI)
        val instruction = VoicePreviewScript.systemInstruction(AssistantCategory.Female, "Sakura", Languages.GAVTHI_MARATHI)
        assertTrue(prompt.contains("राम राम! मी Sakura बोलतेय"))
        assertTrue(instruction.contains("Deshi/Gavthi Marathi"))
        assertTrue(instruction.contains("ONLY"))
    }
}
