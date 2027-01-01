package app.shilex.android.live

import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

/**
 * JSON for the Gemini Live WebSocket (BidiGenerateContent). Pure functions, so they
 * are unit-tested without a phone. The session settings match the desktop app.
 */
object LiveProtocol {
    const val INPUT_SAMPLE_RATE = 16_000
    private const val DEFAULT_OUTPUT_RATE = 24_000
    private val RATE = Regex("""rate=(\d+)""")

    data class Setup(
        val model: String,
        val systemInstruction: String,
        val voice: String?,
        val languages: List<String>,
        val resumeHandle: String?,
        /** Function declarations (name, description, parameters) the model may call. */
        val tools: JSONArray = JSONArray(),
        /** Built-in Gemini Live Google Search grounding for real-time answers by voice. */
        val googleSearch: Boolean = false,
        /** Built-in Gemini Live backend code execution for accurate math/data analysis. */
        val codeExecution: Boolean = false,
        /** Emotional tone-adaptive voice replies (supported on native-audio Live models). */
        val enableAffectiveDialog: Boolean = false,
        /** Proactive audio listening so Gemini replies only when addressed. */
        val proactiveAudio: Boolean = false,
        /** Optional extended thinking level: "LOW", "MEDIUM", or "HIGH". */
        val thinkingLevel: String? = null,
        val includeThoughts: Boolean = false,
    )

    fun setupMessage(setup: Setup): String {
        val generation = JSONObject().put("responseModalities", JSONArray().put("AUDIO"))
        if (!setup.voice.isNullOrBlank()) {
            generation.put(
                "speechConfig",
                JSONObject().put(
                    "voiceConfig",
                    JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", setup.voice)),
                ),
            )
        }
        val normalizedThinking = setup.thinkingLevel?.trim()?.uppercase()?.takeIf { it in THINKING_LEVELS }
        if (normalizedThinking != null) {
            generation.put(
                "thinkingConfig",
                JSONObject()
                    .put("thinkingLevel", normalizedThinking)
                    .apply { if (setup.includeThoughts) put("includeThoughts", true) },
            )
        }
        val inputTranscription = JSONObject()
        if (setup.languages.isNotEmpty()) {
            inputTranscription.put("languageCodes", JSONArray(setup.languages))
        }
        val resumption = JSONObject()
        if (!setup.resumeHandle.isNullOrBlank()) resumption.put("handle", setup.resumeHandle)

        val toolsArray = JSONArray().apply {
            if (setup.tools.length() > 0) {
                put(JSONObject().put("functionDeclarations", setup.tools))
            }
            if (setup.googleSearch) {
                put(JSONObject().put("googleSearch", JSONObject()))
            }
            if (setup.codeExecution) {
                put(JSONObject().put("codeExecution", JSONObject()))
            }
        }

        val body = JSONObject()
            .put("model", "models/${setup.model}")
            .put("generationConfig", generation)
            .put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", setup.systemInstruction))),
            )
            .put("inputAudioTranscription", inputTranscription)
            .apply {
                if (toolsArray.length() > 0) {
                    put("tools", toolsArray)
                }
                if (setup.enableAffectiveDialog) {
                    put("enableAffectiveDialog", true)
                }
                if (setup.proactiveAudio) {
                    put("proactivity", JSONObject().put("proactiveAudio", true))
                }
            }
            .put("outputAudioTranscription", JSONObject())
            .put("sessionResumption", resumption)
            .put("contextWindowCompression", JSONObject().put("slidingWindow", JSONObject()))
            .put(
                "realtimeInputConfig",
                JSONObject()
                    .put("activityHandling", "START_OF_ACTIVITY_INTERRUPTS")
                    .put(
                        "automaticActivityDetection",
                        // Client LiveSpeechGate filters room noise, clicks, and fan hum before streaming,
                        // so HIGH server sensitivity with 600 ms silence commits turns quickly and naturally.
                        JSONObject().put("startOfSpeechSensitivity", "START_SENSITIVITY_HIGH")
                            .put("endOfSpeechSensitivity", "END_SENSITIVITY_HIGH")
                            .put("prefixPaddingMs", 150).put("silenceDurationMs", 600),
                    ),
            )
        return JSONObject().put("setup", body).toString()
    }

    fun audioMessage(pcm: ByteArray): String {
        val audio = JSONObject()
            .put("data", Base64.getEncoder().encodeToString(pcm))
            .put("mimeType", "audio/pcm;rate=$INPUT_SAMPLE_RATE")
        return JSONObject().put("realtimeInput", JSONObject().put("audio", audio)).toString()
    }

    fun audioStreamEndMessage(): String =
        JSONObject().put("realtimeInput", JSONObject().put("audioStreamEnd", true)).toString()

    /** One live screen frame (JPEG) sent over Gemini Live realtimeInput.video. */
    fun videoMessage(jpeg: ByteArray): String {
        val video = JSONObject()
            .put("data", Base64.getEncoder().encodeToString(jpeg))
            .put("mimeType", "image/jpeg")
        return JSONObject().put("realtimeInput", JSONObject().put("video", video)).toString()
    }

    /** Words the user already said, heard by the phone's own recogniser. */
    fun userTextMessage(text: String): String {
        val turn = JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", text)))
        return JSONObject().put("clientContent", JSONObject().put("turns", JSONArray().put(turn)).put("turnComplete", true))
            .toString()
    }

    /**
     * A note from the app itself (not the user's words), e.g. a permission answer or silent context update.
     * Pass [expectReply] = true only when the model should immediately speak a reply to the note.
     */
    fun appNoteMessage(note: String, expectReply: Boolean = false): String {
        val turn = JSONObject().put("role", "user")
            .put("parts", JSONArray().put(JSONObject().put("text", "[Note from the app, not the user] $note")))
        return JSONObject().put("clientContent", JSONObject().put("turns", JSONArray().put(turn)).put("turnComplete", expectReply))
            .toString()
    }

    fun toolResponseMessage(results: List<FunctionResult>): String {
        val responses = JSONArray()
        results.forEach {
            responses.put(JSONObject().put("id", it.id).put("name", it.name).put("response", it.response))
        }
        return JSONObject().put("toolResponse", JSONObject().put("functionResponses", responses)).toString()
    }

    /** One server message can carry several events; they come out in a stable order. */
    fun parse(text: String): List<LiveEvent> {
        val message = runCatching { JSONObject(text) }.getOrNull() ?: return emptyList()
        val events = mutableListOf<LiveEvent>()
        if (message.has("setupComplete")) events += LiveEvent.SetupComplete
        message.optJSONObject("sessionResumptionUpdate")?.let { update ->
            val handle = update.optString("newHandle")
            if (update.optBoolean("resumable", true) && handle.isNotEmpty()) {
                events += LiveEvent.ResumeHandle(handle)
            }
        }
        message.optJSONObject("serverContent")?.let { events += parseContent(it) }
        message.optJSONObject("toolCall")?.optJSONArray("functionCalls")?.let { calls ->
            val parsed = (0 until calls.length()).mapNotNull { i ->
                val call = calls.optJSONObject(i) ?: return@mapNotNull null
                val name = call.optString("name").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                FunctionCall(call.optString("id"), name, call.optJSONObject("args") ?: JSONObject())
            }
            if (parsed.isNotEmpty()) events += LiveEvent.ToolCall(parsed)
        }
        message.optJSONObject("toolCallCancellation")?.optJSONArray("ids")?.let { ids ->
            events += LiveEvent.ToolCancelled((0 until ids.length()).map { ids.optString(it) })
        }
        if (message.has("goAway")) events += LiveEvent.GoAway
        message.optJSONObject("usageMetadata")?.let { usage ->
            val prompt = usage.optInt("promptTokenCount", 0)
            val response = usage.optInt("responseTokenCount", 0)
            val total = usage.optInt("totalTokenCount", prompt + response)
            if (total > 0) events += LiveEvent.Usage(prompt, response, total)
        }
        return events
    }

    private fun parseContent(content: JSONObject): List<LiveEvent> {
        val events = mutableListOf<LiveEvent>()
        if (content.optBoolean("interrupted")) events += LiveEvent.Interrupted
        content.optJSONObject("inputTranscription")?.optString("text")
            ?.takeIf { it.isNotEmpty() }?.let { events += LiveEvent.UserText(it) }
        val parts = content.optJSONObject("modelTurn")?.optJSONArray("parts")
        for (i in 0 until (parts?.length() ?: 0)) {
            val part = parts!!.optJSONObject(i) ?: continue
            part.optJSONObject("inlineData")?.let { blob ->
                val mime = blob.optString("mimeType")
                val data = blob.optString("data")
                if (mime.startsWith("audio/") && data.isNotEmpty()) {
                    runCatching { Base64.getDecoder().decode(data) }.getOrNull()?.let { pcm ->
                        events += LiveEvent.Audio(pcm, sampleRate(mime))
                    }
                }
            }
            if (part.optBoolean("thought", false)) {
                part.optString("text").takeIf { it.isNotBlank() }?.let { events += LiveEvent.ThoughtText(it.trim()) }
            }
            part.optJSONObject("executableCode")?.let { codeObj ->
                val lang = codeObj.optString("language", "CODE")
                if (codeObj.optString("code").isNotBlank()) {
                    events += LiveEvent.CodeActivity("Running $lang calculation")
                }
            }
            part.optJSONObject("codeExecutionResult")?.let { resObj ->
                val outcome = resObj.optString("outcome", "")
                val output = resObj.optString("output").trim().take(120)
                if (outcome.isNotEmpty() || output.isNotEmpty()) {
                    events += LiveEvent.CodeActivity(listOf(outcome, output).filter { it.isNotBlank() }.joinToString(": "))
                }
            }
        }
        content.optJSONObject("groundingMetadata")?.let { meta ->
            val chunks = meta.optJSONArray("groundingChunks")
            if (chunks != null && chunks.length() > 0) {
                val titles = mutableListOf<String>()
                val urls = mutableListOf<String>()
                for (i in 0 until minOf(chunks.length(), 8)) {
                    val web = chunks.optJSONObject(i)?.optJSONObject("web") ?: continue
                    val title = web.optString("title").trim()
                    val uri = web.optString("uri").trim()
                    if (uri.startsWith("https://", ignoreCase = true) || uri.startsWith("http://", ignoreCase = true)) {
                        titles += title.ifEmpty { uri }
                        urls += uri
                    }
                }
                if (urls.isNotEmpty()) events += LiveEvent.GroundingSources(titles, urls)
            }
        }
        content.optJSONObject("outputTranscription")?.optString("text")
            ?.takeIf { it.isNotEmpty() }?.let { events += LiveEvent.AssistantText(it) }
        if (content.optBoolean("turnComplete")) events += LiveEvent.TurnComplete
        return events
    }

    private val THINKING_LEVELS = setOf("LOW", "MEDIUM", "HIGH")

    private fun sampleRate(mime: String): Int =
        RATE.find(mime)?.groupValues?.get(1)?.toIntOrNull() ?: DEFAULT_OUTPUT_RATE

    /** A short, user-facing reason for a closed session. Never includes the key. */
    fun describeClose(code: Int, reason: String): String {
        val lower = reason.lowercase()
        return when {
            "api key" in lower || "permission" in lower || "unauth" in lower ||
                "invalid key" in lower || code == 401 || code == 403 ->
                "Gemini rejected the key. Check it in settings."
            "quota" in lower || "exceeded" in lower || "rate" in lower ||
                "resource_exhausted" in lower || code == 429 ->
                "Gemini rate limit reached. Try again in a minute."
            "not found" in lower || ("model" in lower && "invalid" in lower) || code == 404 ->
                "That Gemini voice model wasn't found."
            code == 1000 -> "Gemini ended the session."
            code == 1009 -> "Gemini connection message was too large."
            else -> "Lost the connection to Gemini."
        }
    }

    /** True when the session closed due to a temporary rate limit / quota window. */
    fun isRateLimitClose(code: Int, problem: String?): Boolean =
        code == 429 || problem?.lowercase()?.let { "rate limit" in it || "quota" in it } == true

    /** True when a pre-ready error suggests the session resume handle is expired or rejected. */
    fun isInvalidResumeClose(code: Int, reason: String): Boolean {
        val lower = reason.lowercase()
        return "resume" in lower || "session" in lower || "handle" in lower || code == 1007 || code == 1008
    }
}

/** Suppresses identical repeated notes/notices within [cooldownMs] without relying on Android APIs. */
internal class NoteDeduplicator(private val cooldownMs: Long) {
    private var lastText: String? = null
    private var lastSentMs: Long = Long.MIN_VALUE

    @Synchronized
    fun shouldSend(text: String, nowMs: Long): Boolean {
        val normalized = text.trim()
        if (normalized.isEmpty()) return false
        val same = normalized == lastText
        val elapsed = if (lastSentMs == Long.MIN_VALUE) Long.MAX_VALUE else nowMs - lastSentMs
        if (same && elapsed in 0L until cooldownMs) return false
        lastText = normalized
        lastSentMs = nowMs
        return true
    }
}
