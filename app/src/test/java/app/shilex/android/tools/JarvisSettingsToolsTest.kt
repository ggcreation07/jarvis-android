package app.shilex.android.tools

import app.shilex.android.assistant.Instructions
import app.shilex.android.assistant.Languages
import app.shilex.android.data.AssistantCategory
import app.shilex.android.data.AvatarStyle
import app.shilex.android.task.Capabilities
import app.shilex.android.task.Risk
import app.shilex.android.ui.AnimeCharacterCatalog
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JarvisSettingsToolsTest {

    @Test
    fun toolsAreRegisteredInCapabilitiesWithLowRiskAndNeverExposeDeveloperVerification() {
        val getCap = Capabilities.of("jarvis_settings_get")
        val setCap = Capabilities.of("jarvis_settings_set")
        assertNotNull(getCap)
        assertNotNull(setCap)
        assertEquals(Risk.Low, getCap!!.risk)
        assertEquals(Risk.Low, setCap!!.risk)

        val toolMap = JarvisSettingsTools.all().associateBy { it.name }
        assertEquals(setOf("jarvis_settings_get", "jarvis_settings_set"), toolMap.keys)

        val props = toolMap["jarvis_settings_set"]!!.declaration()
            .getJSONObject("parameters")
            .getJSONObject("properties")
        assertFalse("Developer verification must never be writable via tool", props.has("is_developer_verified"))
        assertFalse("Developer verification must never be writable via tool", props.has("developer_verified"))
        assertTrue(props.has("voice"))
        assertTrue(props.has("assistant_name"))
        assertTrue(props.has("avatar_character"))
        assertTrue(props.has("reply_language"))
        assertTrue(props.has("open_screen"))
    }

    @Test
    fun resolverMatchesAll12CatalogCharactersExactIdsNamesAndCategories() {
        val catalog = AnimeCharacterCatalog.all
        assertEquals(12, JarvisSettingsResolver.CHARACTERS.size)
        catalog.forEach { spec ->
            val byId = JarvisSettingsResolver.resolveCharacter(spec.id)
            val byName = JarvisSettingsResolver.resolveCharacter(spec.name)
            assertNotNull("Missing resolver entry for id=${spec.id}", byId)
            assertNotNull("Missing resolver entry for name=${spec.name}", byName)
            assertEquals(spec.id, byId!!.id)
            assertEquals(spec.id, byName!!.id)
            assertEquals(spec.category, byId.category)
        }
        assertNull(JarvisSettingsResolver.resolveCharacter("nonexistent_avatar"))
    }

    @Test
    fun resolverHandlesCategoryVoiceAvatarLanguageAndListenWindowAliases() {
        assertEquals(AssistantCategory.Female, JarvisSettingsResolver.parseCategory("female"))
        assertEquals(AssistantCategory.Female, JarvisSettingsResolver.parseCategory("ladki"))
        assertEquals(AssistantCategory.Male, JarvisSettingsResolver.parseCategory("boy"))
        assertNull(JarvisSettingsResolver.parseCategory("robot"))

        assertEquals(AvatarStyle.Anime, JarvisSettingsResolver.parseAvatarStyle("3d"))
        assertEquals(AvatarStyle.Anime, JarvisSettingsResolver.parseAvatarStyle("anime"))
        assertEquals(AvatarStyle.Orb, JarvisSettingsResolver.parseAvatarStyle("orb"))
        assertNull(JarvisSettingsResolver.parseAvatarStyle("banana"))

        assertEquals(AssistantCategory.Female to "Aoede", JarvisSettingsResolver.resolveVoice("aoede"))
        assertEquals(AssistantCategory.Male to "Fenrir", JarvisSettingsResolver.resolveVoice("FENRIR"))
        assertNull(JarvisSettingsResolver.resolveVoice("unknown_voice"))

        assertEquals(Languages.HINGLISH, JarvisSettingsResolver.resolveLanguage("hinglish"))
        assertEquals(Languages.GAVTHI_MARATHI, JarvisSettingsResolver.resolveLanguage("gavthi marathi"))
        assertEquals(Languages.GAVTHI_MARATHI, JarvisSettingsResolver.resolveLanguage("deshi marathi"))
        assertEquals(Languages.AUTO, JarvisSettingsResolver.resolveLanguage("automatic"))
        assertEquals("gu", JarvisSettingsResolver.resolveLanguage("Gujarati"))
        assertEquals("en", JarvisSettingsResolver.resolveLanguage("english"))
        assertNull(JarvisSettingsResolver.resolveLanguage("klingon_xyz"))

        assertEquals(0, JarvisSettingsResolver.normalizeListenSeconds(0))
        assertEquals(0, JarvisSettingsResolver.normalizeListenSeconds(-5))
        assertEquals(15, JarvisSettingsResolver.normalizeListenSeconds(12))
        assertEquals(30, JarvisSettingsResolver.normalizeListenSeconds(28))
        assertEquals(60, JarvisSettingsResolver.normalizeListenSeconds(90))

        assertEquals("jarvis_settings", JarvisSettingsResolver.normalizeOpenScreen("settings"))
        assertEquals("accessibility", JarvisSettingsResolver.normalizeOpenScreen("accessibility permission"))
        assertEquals("default_assistant", JarvisSettingsResolver.normalizeOpenScreen("set default"))
        assertEquals("overlay", JarvisSettingsResolver.normalizeOpenScreen("display over other apps"))
        assertEquals("notification_access", JarvisSettingsResolver.normalizeOpenScreen("notification access"))
        assertNull(JarvisSettingsResolver.normalizeOpenScreen("secret_root_menu"))
    }

    @Test
    fun systemPromptInstructsJarvisToManageItsOwnSettings() {
        val prompt = Instructions.build(replyLanguage = "hinglish", now = ZonedDateTime.now())
        assertTrue(prompt.contains("jarvis_settings_get"))
        assertTrue(prompt.contains("jarvis_settings_set"))
    }

    @Test
    fun tolerantResolversHandleDecoratedVoicesCharactersSizesAndPersonalities() {
        assertEquals(AssistantCategory.Female to "Aoede", JarvisSettingsResolver.resolveVoice("Aoede (Warm & expressive)"))
        assertEquals(AssistantCategory.Male to "Fenrir", JarvisSettingsResolver.resolveVoice("Fenrir - deep voice"))
        assertEquals(AssistantCategory.Female to "Aoede", JarvisSettingsResolver.resolveVoice("ladki ki awaaz"))
        assertEquals(AssistantCategory.Male to "Fenrir", JarvisSettingsResolver.resolveVoice("deep voice"))

        assertEquals("f_cloud", JarvisSettingsResolver.resolveCharacter("Mina (Street)")?.id)
        assertEquals("f_cloud", JarvisSettingsResolver.resolveCharacter("jade")?.id)
        assertEquals("f_yuki", JarvisSettingsResolver.resolveCharacter("hoodie girl")?.id)
        assertEquals("m_aarav", JarvisSettingsResolver.resolveCharacter("desi boy")?.id)
        assertEquals("f_cyber", JarvisSettingsResolver.resolveCharacter("Nova - Cyber")?.id)

        assertEquals(app.shilex.android.data.AssistantAvatarSize.Compact, JarvisSettingsResolver.parseAvatarSize("chota"))
        assertEquals(app.shilex.android.data.AssistantAvatarSize.Medium, JarvisSettingsResolver.parseAvatarSize("normal"))
        assertEquals(app.shilex.android.data.AssistantAvatarSize.Large, JarvisSettingsResolver.parseAvatarSize("bada"))

        assertEquals(app.shilex.android.data.PersonalityMode.Human, JarvisSettingsResolver.parsePersonalityMode("insaan"))
        assertEquals(app.shilex.android.data.PersonalityMode.Bold, JarvisSettingsResolver.parsePersonalityMode("savage"))
        assertEquals(app.shilex.android.data.PersonalityMode.Bold, JarvisSettingsResolver.parsePersonalityMode("attitude"))
        assertEquals(app.shilex.android.data.PersonalityMode.Polite, JarvisSettingsResolver.parsePersonalityMode("calm"))
        assertNull(JarvisSettingsResolver.parsePersonalityMode("alien"))

        assertEquals(app.shilex.android.data.ThinkingLevel.Off, JarvisSettingsResolver.parseThinkingLevel("fast"))
        assertEquals(app.shilex.android.data.ThinkingLevel.High, JarvisSettingsResolver.parseThinkingLevel("deep"))

        val props = JarvisSettingsTools.all().first { it.name == "jarvis_settings_set" }
            .declaration()
            .getJSONObject("parameters")
            .getJSONObject("properties")
        assertTrue(props.has("avatar_size"))
        assertTrue(props.has("companion_roam_enabled"))
        assertTrue(props.has("personality_mode"))
        assertTrue(props.has("gemini_google_search"))
        assertTrue(props.has("gemini_thinking_level"))
    }

    @Test
    fun personalityModePromptsReflectAttitudeAndKeepSafeBoundaries() {
        val now = ZonedDateTime.now()
        val human = Instructions.build("hinglish", now, personalityMode = app.shilex.android.data.PersonalityMode.Human)
        assertTrue(human.contains("DO NOT robotically spam"))
        assertTrue(human.contains("NO".lowercase()) || human.contains("Never use hate speech"))

        val bold = Instructions.build("hinglish", now, personalityMode = app.shilex.android.data.PersonalityMode.Bold)
        assertTrue(bold.contains("Bold & Savage"))
        assertTrue(bold.contains("NO sexually explicit/NSFW/erotic chat"))

        val polite = Instructions.build("hinglish", now, personalityMode = app.shilex.android.data.PersonalityMode.Polite)
        assertTrue(polite.contains("Personality & attitude (Polite)"))
    }
}
