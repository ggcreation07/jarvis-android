package app.shilex.android.live

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class LiveProtocolTest {
    private val setup = LiveProtocol.Setup(
        model = "gemini-3.1-flash-live-preview",
        systemInstruction = "Be brief.",
        voice = "Puck",
        languages = listOf("en-IN", "hi-IN"),
        resumeHandle = null,
    )

    @Test
    fun setupMatchesDesktopSession() {
        val body = JSONObject(LiveProtocol.setupMessage(setup)).getJSONObject("setup")
        assertEquals("models/gemini-3.1-flash-live-preview", body.getString("model"))
        val generation = body.getJSONObject("generationConfig")
        assertEquals("AUDIO", generation.getJSONArray("responseModalities").getString(0))
        assertEquals(
            "Puck",
            generation.getJSONObject("speechConfig").getJSONObject("voiceConfig")
                .getJSONObject("prebuiltVoiceConfig").getString("voiceName"),
        )
        assertEquals("Be brief.", body.getJSONObject("systemInstruction").getJSONArray("parts").getJSONObject(0).getString("text"))
        assertEquals(2, body.getJSONObject("inputAudioTranscription").getJSONArray("languageCodes").length())
        assertTrue(body.has("outputAudioTranscription"))
        assertFalse(body.getJSONObject("sessionResumption").has("handle"))
        val realtime = body.getJSONObject("realtimeInputConfig")
        assertEquals("START_OF_ACTIVITY_INTERRUPTS", realtime.getString("activityHandling"))
        val detection = realtime.getJSONObject("automaticActivityDetection")
        assertEquals("START_SENSITIVITY_HIGH", detection.getString("startOfSpeechSensitivity"))
        assertEquals(600, detection.getInt("silenceDurationMs"))
        assertEquals(150, detection.getInt("prefixPaddingMs"))
        assertEquals("END_SENSITIVITY_HIGH", detection.getString("endOfSpeechSensitivity"))
    }

    @Test
    fun audioStreamEndBuildsRealtimeSignal() {
        val realtime = JSONObject(LiveProtocol.audioStreamEndMessage()).getJSONObject("realtimeInput")
        assertTrue(realtime.getBoolean("audioStreamEnd"))
    }

    @Test
    fun setupCarriesResumeHandle() {
        val body = JSONObject(LiveProtocol.setupMessage(setup.copy(resumeHandle = "abc"))).getJSONObject("setup")
        assertEquals("abc", body.getJSONObject("sessionResumption").getString("handle"))
    }

    @Test
    fun audioIsBase64Pcm16k() {
        val pcm = byteArrayOf(1, 2, 3, 4)
        val audio = JSONObject(LiveProtocol.audioMessage(pcm)).getJSONObject("realtimeInput").getJSONObject("audio")
        assertEquals("audio/pcm;rate=16000", audio.getString("mimeType"))
        assertArrayEquals(pcm, Base64.getDecoder().decode(audio.getString("data")))
    }

    @Test
    fun videoIsBase64Jpeg() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x01, 0x02, 0xFF.toByte(), 0xD9.toByte())
        val video = JSONObject(LiveProtocol.videoMessage(jpeg)).getJSONObject("realtimeInput").getJSONObject("video")
        assertEquals("image/jpeg", video.getString("mimeType"))
        assertArrayEquals(jpeg, Base64.getDecoder().decode(video.getString("data")))
    }

    @Test
    fun parsesServerContentInOrder() {
        val data = Base64.getEncoder().encodeToString(byteArrayOf(9, 9))
        val message = """
            {"serverContent": {
              "inputTranscription": {"text": "namaste"},
              "modelTurn": {"parts": [{"inlineData": {"mimeType": "audio/pcm;rate=24000", "data": "$data"}}]},
              "outputTranscription": {"text": "Hello!"},
              "turnComplete": true
            }}
        """.trimIndent()
        val events = LiveProtocol.parse(message)
        assertEquals(LiveEvent.UserText("namaste"), events[0])
        val audio = events[1] as LiveEvent.Audio
        assertEquals(24000, audio.sampleRate)
        assertArrayEquals(byteArrayOf(9, 9), audio.pcm)
        assertEquals(LiveEvent.AssistantText("Hello!"), events[2])
        assertEquals(LiveEvent.TurnComplete, events[3])
    }

    @Test
    fun parsesControlMessages() {
        assertEquals(listOf(LiveEvent.SetupComplete), LiveProtocol.parse("""{"setupComplete": {}}"""))
        assertEquals(listOf(LiveEvent.GoAway), LiveProtocol.parse("""{"goAway": {"timeLeft": "10s"}}"""))
        assertEquals(
            listOf(LiveEvent.ResumeHandle("h1")),
            LiveProtocol.parse("""{"sessionResumptionUpdate": {"newHandle": "h1", "resumable": true}}"""),
        )
        assertTrue(LiveProtocol.parse("""{"sessionResumptionUpdate": {"resumable": false}}""").isEmpty())
        assertEquals(
            listOf(LiveEvent.Interrupted),
            LiveProtocol.parse("""{"serverContent": {"interrupted": true}}"""),
        )
    }

    @Test
    fun ignoresGarbage() {
        assertTrue(LiveProtocol.parse("not json").isEmpty())
    }

    @Test
    fun closeReasonsAreFriendly() {
        assertTrue("key" in LiveProtocol.describeClose(1007, "API key not valid. Please pass a valid API key."))
        assertTrue("key" in LiveProtocol.describeClose(401, ""))
        assertTrue("key" in LiveProtocol.describeClose(403, ""))
        assertTrue("rate limit" in LiveProtocol.describeClose(1011, "You exceeded your current quota"))
        assertTrue("rate limit" in LiveProtocol.describeClose(429, ""))
        assertTrue("model" in LiveProtocol.describeClose(404, ""))
        assertTrue("too large" in LiveProtocol.describeClose(1009, ""))
        assertEquals("Lost the connection to Gemini.", LiveProtocol.describeClose(-1, ""))
        assertTrue(LiveProtocol.isRateLimitClose(429, "Lost the connection to Gemini."))
        assertTrue(LiveProtocol.isRateLimitClose(-1, "Gemini rate limit reached. Try again in a minute."))
        assertFalse(LiveProtocol.isRateLimitClose(1006, "Lost the connection to Gemini."))
        assertTrue(LiveProtocol.isInvalidResumeClose(1007, ""))
        assertTrue(LiveProtocol.isInvalidResumeClose(1000, "Session handle expired"))
        assertFalse(LiveProtocol.isInvalidResumeClose(1011, "Internal error"))
    }

    @Test
    fun reconnectBackoffRespectsCleanDropsAndRateLimits() {
        assertEquals(200L, app.shilex.android.assistant.VoiceSession.computeRetryDelayMs(cleanReset = true, rateLimited = false, retries = 0))
        assertEquals(350L, app.shilex.android.assistant.VoiceSession.computeRetryDelayMs(cleanReset = false, rateLimited = false, retries = 1))
        assertEquals(850L, app.shilex.android.assistant.VoiceSession.computeRetryDelayMs(cleanReset = false, rateLimited = false, retries = 2))
        assertEquals(6_000L, app.shilex.android.assistant.VoiceSession.computeRetryDelayMs(cleanReset = false, rateLimited = false, retries = 8))
        assertEquals(5_000L, app.shilex.android.assistant.VoiceSession.computeRetryDelayMs(cleanReset = false, rateLimited = true, retries = 1))
        assertEquals(10_000L, app.shilex.android.assistant.VoiceSession.computeRetryDelayMs(cleanReset = false, rateLimited = true, retries = 2))
        assertEquals(20_000L, app.shilex.android.assistant.VoiceSession.computeRetryDelayMs(cleanReset = false, rateLimited = true, retries = 5))
    }
}
