package app.shilex.android.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantProfileTest {
    @Test
    fun categoryDefaultsAndLookup() {
        assertEquals(AssistantCategory.Male, AssistantCategory.fromId(null))
        assertEquals(AssistantCategory.Male, AssistantCategory.fromId("unknown"))
        assertEquals(AssistantCategory.Female, AssistantCategory.fromId("female"))
        assertEquals("JARVIS", AssistantCategory.Male.defaultName)
        assertEquals("FRIDAY", AssistantCategory.Female.defaultName)
        assertEquals("Puck", AssistantCategory.Male.defaultVoice)
        assertEquals("Aoede", AssistantCategory.Female.defaultVoice)
    }

    @Test
    fun voiceValidationRespectsCategory() {
        assertEquals("Aoede", AssistantCatalog.validVoiceFor(AssistantCategory.Female, "Puck"))
        assertEquals("Kore", AssistantCatalog.validVoiceFor(AssistantCategory.Female, "kore"))
        assertEquals("Puck", AssistantCatalog.validVoiceFor(AssistantCategory.Male, "Aoede"))
        assertEquals("Fenrir", AssistantCatalog.validVoiceFor(AssistantCategory.Male, "Fenrir"))
        assertTrue(AssistantCatalog.voicesFor(AssistantCategory.Male).none { it.id == "Aoede" })
        assertTrue(AssistantCatalog.voicesFor(AssistantCategory.Female).none { it.id == "Puck" })
    }

    @Test
    fun normalizeNameFallsBackAndCapsLength() {
        assertEquals("FRIDAY", AssistantCatalog.normalizeName("   ", AssistantCategory.Female))
        assertEquals("JARVIS", AssistantCatalog.normalizeName("", AssistantCategory.Male))
        assertEquals("Maya", AssistantCatalog.normalizeName("  Maya  ", AssistantCategory.Female))
        val longName = "A".repeat(80)
        assertEquals(AssistantCatalog.MAX_NAME_LENGTH, AssistantCatalog.normalizeName(longName, AssistantCategory.Male).length)
    }

    @Test
    fun expandedVoiceCatalogContainsYouthfulOptions() {
        val maleIds = AssistantCatalog.voicesFor(AssistantCategory.Male).map { it.id }
        val femaleIds = AssistantCatalog.voicesFor(AssistantCategory.Female).map { it.id }
        assertEquals(8, maleIds.size)
        assertEquals(8, femaleIds.size)
        assertTrue(maleIds.containsAll(listOf("Puck", "Achird", "Sadachbia", "Zubenelgenubi", "Enceladus")))
        assertTrue(femaleIds.containsAll(listOf("Leda", "Zephyr", "Autonoe", "Callirrhoe", "Laomedeia", "Achernar")))
    }
}
