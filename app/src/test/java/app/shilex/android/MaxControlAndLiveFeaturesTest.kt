package app.shilex.android

import app.shilex.android.assistant.Instructions
import app.shilex.android.camera.LiveCameraRules
import app.shilex.android.data.ThinkingLevel
import app.shilex.android.live.LiveEvent
import app.shilex.android.live.LiveProtocol
import app.shilex.android.task.Capabilities
import app.shilex.android.tools.PhoneControlRules
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZonedDateTime

class MaxControlAndLiveFeaturesTest {

    @Test
    fun liveSetupEmitsEnhancedFeaturesAlongsideFunctionDeclarations() {
        val fn = JSONObject().put("name", "phone_status").put("description", "Status")
        val setup = LiveProtocol.Setup(
            model = "gemini-2.5-flash-native-audio-preview-09-2025",
            systemInstruction = "Help the user.",
            voice = "Puck",
            languages = listOf("en-IN", "hi-IN"),
            resumeHandle = null,
            tools = JSONArray().put(fn),
            googleSearch = true,
            codeExecution = true,
            enableAffectiveDialog = true,
            proactiveAudio = true,
            thinkingLevel = "medium",
            includeThoughts = true,
        )

        val body = JSONObject(LiveProtocol.setupMessage(setup)).getJSONObject("setup")
        assertTrue(body.getBoolean("enableAffectiveDialog"))
        assertTrue(body.getJSONObject("proactivity").getBoolean("proactiveAudio"))

        val thinking = body.getJSONObject("generationConfig").getJSONObject("thinkingConfig")
        assertEquals("MEDIUM", thinking.getString("thinkingLevel"))
        assertTrue(thinking.getBoolean("includeThoughts"))

        val tools = body.getJSONArray("tools")
        assertEquals(3, tools.length())
        assertTrue(tools.getJSONObject(0).has("functionDeclarations"))
        assertTrue(tools.getJSONObject(1).has("googleSearch"))
        assertTrue(tools.getJSONObject(2).has("codeExecution"))
    }

    @Test
    fun liveSetupOmitsEnhancedFieldsByDefaultAndIgnoresUnknownThinkingLevel() {
        val setup = LiveProtocol.Setup(
            model = "gemini-3.1-flash-live-preview",
            systemInstruction = "Short.",
            voice = "Puck",
            languages = listOf("en-IN"),
            resumeHandle = null,
            thinkingLevel = "ultra_invalid",
        )

        val body = JSONObject(LiveProtocol.setupMessage(setup)).getJSONObject("setup")
        assertFalse(body.has("enableAffectiveDialog"))
        assertFalse(body.has("proactivity"))
        assertFalse(body.has("tools"))
        assertFalse(body.getJSONObject("generationConfig").has("thinkingConfig"))
    }

    @Test
    fun liveParseExtractsUsageThoughtsCodeAndOnlySafeGroundingUrls() {
        val json = """
            {
              "serverContent": {
                "modelTurn": {
                  "parts": [
                    {"thought": true, "text": "  Checking weather  "},
                    {"executableCode": {"language": "PYTHON", "code": "print(2+2)"}},
                    {"codeExecutionResult": {"outcome": "OUTCOME_OK", "output": "4\n"}}
                  ]
                },
                "groundingMetadata": {
                  "groundingChunks": [
                    {"web": {"title": "Weather", "uri": "https://example.com/weather"}},
                    {"web": {"title": "HTTP Site", "uri": "http://example.org/info"}},
                    {"web": {"title": "Bad JS", "uri": "javascript:alert(1)"}},
                    {"web": {"title": "Bad File", "uri": "file:///etc/passwd"}},
                    {"web": {"title": "Bad Intent", "uri": "intent://scan"}}
                  ]
                }
              },
              "usageMetadata": {
                "promptTokenCount": 120,
                "responseTokenCount": 45,
                "totalTokenCount": 165
              }
            }
        """.trimIndent()

        val events = LiveProtocol.parse(json)
        assertTrue(events.contains(LiveEvent.ThoughtText("Checking weather")))
        assertTrue(events.contains(LiveEvent.CodeActivity("Running PYTHON calculation")))
        assertTrue(events.contains(LiveEvent.CodeActivity("OUTCOME_OK: 4")))

        val grounding = events.filterIsInstance<LiveEvent.GroundingSources>().single()
        assertEquals(listOf("Weather", "HTTP Site"), grounding.titles)
        assertEquals(listOf("https://example.com/weather", "http://example.org/info"), grounding.urls)

        val usage = events.filterIsInstance<LiveEvent.Usage>().single()
        assertEquals(LiveEvent.Usage(120, 45, 165), usage)
    }

    @Test
    fun phoneControlRulesClampTimeoutsAndFormatSizes() {
        assertEquals(15_000, PhoneControlRules.normalizeTimeoutMs(-5))
        assertEquals(15_000, PhoneControlRules.normalizeTimeoutMs(5))
        assertEquals(60_000, PhoneControlRules.normalizeTimeoutMs(60))
        assertEquals(600_000, PhoneControlRules.normalizeTimeoutMs(9999))

        assertEquals("0.0 GB", PhoneControlRules.formatGb(-10L))
        assertEquals("1.0 GB", PhoneControlRules.formatGb(1024L * 1024L * 1024L))
        assertEquals(0L, PhoneControlRules.toMb(-100L))
        assertEquals(256L, PhoneControlRules.toMb(256L * 1024L * 1024L))
    }

    @Test
    fun liveCameraRulesPreserveAspectRatioAndCapMaxSide() {
        assertEquals(0 to 0, LiveCameraRules.scaleSize(0, 480, 640))
        assertEquals(0 to 0, LiveCameraRules.scaleSize(640, -1, 640))
        assertEquals(320 to 240, LiveCameraRules.scaleSize(320, 240, 640))
        assertEquals(640 to 360, LiveCameraRules.scaleSize(1280, 720, 640))
        assertEquals(224 to 448, LiveCameraRules.scaleSize(1080, 2160, 448))
    }

    @Test
    fun capabilitiesIncludeAllNewPhoneControlAndLiveTools() {
        val expected = listOf(
            "live_camera_share",
            "phone_status",
            "clipboard_control",
            "audio_control",
            "system_control",
            "ui_gesture",
        )
        expected.forEach { tool ->
            assertNotNull("Missing capability for $tool", Capabilities.of(tool))
        }
    }

    @Test
    fun thinkingLevelFromIdFallsBackSafelyToOff() {
        assertEquals(ThinkingLevel.Off, ThinkingLevel.fromId(null))
        assertEquals(ThinkingLevel.Off, ThinkingLevel.fromId("unknown"))
        assertEquals(ThinkingLevel.Low, ThinkingLevel.fromId("LOW"))
        assertEquals(ThinkingLevel.Medium, ThinkingLevel.fromId("medium"))
        assertEquals(ThinkingLevel.High, ThinkingLevel.fromId("High"))
        assertNull(ThinkingLevel.Off.apiValue)
        assertEquals("LOW", ThinkingLevel.Low.apiValue)
        assertEquals("MEDIUM", ThinkingLevel.Medium.apiValue)
        assertEquals("HIGH", ThinkingLevel.High.apiValue)
    }

    @Test
    fun instructionsForStoreStillStripsScreenControlSection() {
        val full = Instructions.build(
            replyLanguage = "hinglish",
            now = ZonedDateTime.parse("2027-01-01T10:00:00+05:30[Asia/Kolkata]"),
        )
        val stripped = Instructions.forStore(full, screenControl = false)
        assertFalse(stripped.contains("Using apps on the phone"))
        assertTrue(stripped.contains("Phone screen: you can't read or tap the screen."))
        assertTrue(stripped.contains("Questions:"))
    }
}
