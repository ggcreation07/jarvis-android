package app.shilex.android.media

import app.shilex.android.Diag
import app.shilex.android.data.LiveModels
import app.shilex.android.live.LiveProtocol
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject

/**
 * Analyzes attached photos, videos (sampled JPEG frames), PDFs (rendered page JPEG frames),
 * and extracted document text (DOCX/TXT/CSV/code) **exclusively through Jarvis's Gemini Live
 * WebSocket (`BidiGenerateContent`)** reusing `KeyVault.GEMINI_KEY` and `OkHttpClient`.
 */
object ChatAttachmentAnalyzer {
    private const val LIVE_WS_URL = "wss://generativelanguage.googleapis.com/ws/" +
        "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    private const val DEFAULT_LIVE_MODEL = "gemini-3.1-flash-live-preview"
    private const val LIVE_TEXT_TIMEOUT_MS = 60_000L
    private const val LIVE_AUDIO_TIMEOUT_MS = 90_000L

    /** Active Gemini Live WebSocket model candidates (always `-live-` models only). */
    fun liveModelCandidates(): List<String> {
        val current = runCatching { LiveModels.current() }.getOrDefault(DEFAULT_LIVE_MODEL)
        return listOf(current, DEFAULT_LIVE_MODEL)
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.contains("live", ignoreCase = true) }
            .distinct()
    }

    suspend fun analyze(
        http: OkHttpClient,
        apiKey: String,
        attachments: List<ChatAttachment>,
        userQuestion: String,
        assistantName: String,
        replyLanguage: String,
        recentContext: String = "",
    ): Result<String> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("Add your Gemini API key in Settings first to share files with $assistantName."),
            )
        }
        if (attachments.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Select a photo, video, or document first."))
        }

        val (liveTurnJson, promptText, jpegFrames) = buildLivePayload(
            attachments = attachments,
            userQuestion = userQuestion,
            assistantName = assistantName,
            replyLanguage = replyLanguage,
            recentContext = recentContext,
        )

        val client = http.newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(100, TimeUnit.SECONDS)
            .writeTimeout(45, TimeUnit.SECONDS)
            .build()

        var lastError = "Could not analyze the attached file(s) via Gemini Live right now."
        for (model in liveModelCandidates()) {
            // 1. Try TEXT output on Gemini Live first.
            val textAttempt = callGeminiLive(
                client = client,
                apiKey = apiKey,
                setupJson = buildLiveSetup(model, textMode = true, assistantName = assistantName),
                turnJson = liveTurnJson,
                promptText = promptText,
                jpegFrames = jpegFrames,
                timeoutMs = LIVE_TEXT_TIMEOUT_MS,
                sendAsRealtimeVideo = false,
            )
            if (textAttempt.isSuccess) return@withContext textAttempt
            val err1 = textAttempt.exceptionOrNull()
            if (err1 is AuthRejectedException) return@withContext Result.failure(err1)
            lastError = err1?.message ?: lastError
            Diag.w("chat-attach: live TEXT failed ($lastError); retrying AUDIO+transcription")

            // 2. Native-audio Live model fallback (still 100% Gemini Live WebSocket).
            val audioAttempt = callGeminiLive(
                client = client,
                apiKey = apiKey,
                setupJson = buildLiveSetup(model, textMode = false, assistantName = assistantName),
                turnJson = liveTurnJson,
                promptText = promptText,
                jpegFrames = jpegFrames,
                timeoutMs = LIVE_AUDIO_TIMEOUT_MS,
                sendAsRealtimeVideo = false,
            )
            if (audioAttempt.isSuccess) return@withContext audioAttempt
            val err2 = audioAttempt.exceptionOrNull()
            if (err2 is AuthRejectedException) return@withContext Result.failure(err2)
            lastError = err2?.message ?: lastError

            // 3. Realtime video frame fallback if a Live server rejects clientContent inlineData.
            if (jpegFrames.isNotEmpty()) {
                Diag.w("chat-attach: retrying Gemini Live ($model) via realtimeInput.video frames")
                val videoAttempt = callGeminiLive(
                    client = client,
                    apiKey = apiKey,
                    setupJson = buildLiveSetup(model, textMode = false, assistantName = assistantName),
                    turnJson = liveTurnJson,
                    promptText = promptText,
                    jpegFrames = jpegFrames,
                    timeoutMs = LIVE_AUDIO_TIMEOUT_MS,
                    sendAsRealtimeVideo = true,
                )
                if (videoAttempt.isSuccess) return@withContext videoAttempt
                val err3 = videoAttempt.exceptionOrNull()
                if (err3 is AuthRejectedException) return@withContext Result.failure(err3)
                lastError = err3?.message ?: lastError
            }
        }
        Result.failure(IllegalStateException(lastError))
    }

    /** Triple of (clientContent JSON, plain text prompt, raw JPEG bytes for realtimeInput.video fallback). */
    internal fun buildLivePayload(
        attachments: List<ChatAttachment>,
        userQuestion: String,
        assistantName: String,
        replyLanguage: String,
        recentContext: String = "",
    ): Triple<String, String, List<ByteArray>> {
        val question = userQuestion.trim().ifBlank { ChatAttachment.defaultQuestionFor(attachments) }
        val langNote = if (replyLanguage.isNotBlank() && !replyLanguage.equals("Auto", true)) {
            "Reply naturally in $replyLanguage."
        } else {
            "Match the user's language (Hindi, Hinglish, Marathi, or English) naturally."
        }
        val promptHeader = buildString {
            appendLine("You are $assistantName, analyzing files uploaded by the user directly in chat.")
            appendLine(langNote)
            appendLine("Answer clearly and accurately based STRICTLY on what is visible or readable in the attached files. Never invent details that are not present.")
            if (recentContext.isNotBlank()) {
                appendLine()
                appendLine("Recent conversation context:")
                appendLine(recentContext.take(600))
            }
            appendLine()
            append("User request: $question")
        }

        val parts = JSONArray().put(JSONObject().put("text", promptHeader))
        val textSummary = StringBuilder(promptHeader)
        val jpegFrames = mutableListOf<ByteArray>()

        attachments.forEach { item ->
            when (item.kind) {
                AttachmentKind.Photo -> {
                    val bytes = readBytesSafely(item.localPath)
                    if (bytes != null && bytes.isNotEmpty()) {
                        val note = "\n[Attached photo: ${item.displayName}]"
                        parts.put(JSONObject().put("text", note))
                        parts.put(liveInlineDataPart("image/jpeg", bytes))
                        textSummary.append(note)
                        jpegFrames += bytes
                    }
                }
                AttachmentKind.Video -> {
                    val durText = if (item.durationLabel.isNotBlank()) ", duration ${item.durationLabel}" else ""
                    val frameList = item.framePaths.filter { it.isNotBlank() }
                    val note = if (frameList.isNotEmpty()) {
                        "\n[Attached video: ${item.displayName}$durText — ${frameList.size} evenly-spaced visual frames; audio not included]"
                    } else {
                        "\n[Attached video: ${item.displayName}$durText — could not extract frames on device]"
                    }
                    parts.put(JSONObject().put("text", note))
                    textSummary.append(note)
                    frameList.forEachIndexed { idx, path ->
                        val bytes = readBytesSafely(path)
                        if (bytes != null && bytes.isNotEmpty()) {
                            parts.put(JSONObject().put("text", "Video frame ${idx + 1}:"))
                            parts.put(liveInlineDataPart("image/jpeg", bytes))
                            jpegFrames += bytes
                        }
                    }
                }
                AttachmentKind.Document -> {
                    when {
                        ChatAttachment.isPdf(item.mimeType, item.displayName) && item.framePaths.isNotEmpty() -> {
                            val note = "\n[Attached PDF: ${item.displayName} — showing ${item.framePaths.size} rendered page image(s)]"
                            parts.put(JSONObject().put("text", note))
                            textSummary.append(note)
                            item.framePaths.forEachIndexed { idx, path ->
                                val bytes = readBytesSafely(path)
                                if (bytes != null && bytes.isNotEmpty()) {
                                    parts.put(JSONObject().put("text", "PDF Page ${idx + 1}:"))
                                    parts.put(liveInlineDataPart("image/jpeg", bytes))
                                    jpegFrames += bytes
                                }
                            }
                        }
                        item.extractedText.isNotBlank() -> {
                            val docText = "\n[Attached document: ${item.displayName} (${item.mimeType}, ${item.sizeLabel})]\n" +
                                item.extractedText.take(ChatAttachment.MAX_EXTRACTED_TEXT_CHARS) +
                                "\n[End of ${item.displayName}]"
                            parts.put(JSONObject().put("text", docText))
                            textSummary.append(docText)
                        }
                        else -> {
                            val note = "\n[Attached document: ${item.displayName} (${item.mimeType}, ${item.sizeLabel}) — Note: This binary format could not be rendered on device. Explain honestly and suggest exporting as PDF, TXT, DOCX, or screenshot.]"
                            parts.put(JSONObject().put("text", note))
                            textSummary.append(note)
                        }
                    }
                }
            }
        }

        val turn = JSONObject().put("role", "user").put("parts", parts)
        val liveJson = JSONObject()
            .put("clientContent", JSONObject().put("turns", JSONArray().put(turn)).put("turnComplete", true))
            .toString()
        return Triple(liveJson, textSummary.toString(), jpegFrames)
    }

    internal fun buildLiveSetup(model: String, textMode: Boolean, assistantName: String): String {
        val generation = JSONObject()
            .put("responseModalities", JSONArray().put(if (textMode) "TEXT" else "AUDIO"))
            .put("temperature", 0.25)
        val body = JSONObject()
            .put("model", "models/$model")
            .put("generationConfig", generation)
            .apply {
                if (!textMode) put("outputAudioTranscription", JSONObject())
            }
            .put(
                "systemInstruction",
                JSONObject().put(
                    "parts",
                    JSONArray().put(
                        JSONObject().put("text", "You are $assistantName. Answer accurately and concisely based on the attached photos, video frames, PDF pages, or document text."),
                    ),
                ),
            )
        return JSONObject().put("setup", body).toString()
    }

    private suspend fun callGeminiLive(
        client: OkHttpClient,
        apiKey: String,
        setupJson: String,
        turnJson: String,
        promptText: String,
        jpegFrames: List<ByteArray>,
        timeoutMs: Long,
        sendAsRealtimeVideo: Boolean,
    ): Result<String> {
        val result = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val done = AtomicBoolean(false)
                val sent = AtomicBoolean(false)
                val directText = StringBuilder()
                val transcriptText = StringBuilder()

                fun currentOutput(): String = directText.toString().trim().ifEmpty { transcriptText.toString().trim() }

                fun finish(ws: WebSocket?, outcome: Result<String>) {
                    if (done.compareAndSet(false, true)) {
                        runCatching { ws?.close(1000, null) }
                        if (cont.isActive) cont.resume(outcome)
                    }
                }

                val request = Request.Builder()
                    .url(LIVE_WS_URL)
                    .header("x-goog-api-key", apiKey)
                    .build()

                val ws = client.newWebSocket(
                    request,
                    object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            if (!webSocket.send(setupJson)) {
                                finish(webSocket, Result.failure(IOException("Failed to send Gemini Live setup.")))
                            }
                        }

                        override fun onMessage(webSocket: WebSocket, text: String) {
                            handleMessage(webSocket, text)
                        }

                        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                            handleMessage(webSocket, bytes.utf8())
                        }

                        private fun handleMessage(webSocket: WebSocket, raw: String) {
                            val json = runCatching { JSONObject(raw) }.getOrNull() ?: return
                            if (json.has("setupComplete") && sent.compareAndSet(false, true)) {
                                val ok = if (sendAsRealtimeVideo && jpegFrames.isNotEmpty()) {
                                    jpegFrames.all { webSocket.send(LiveProtocol.videoMessage(it)) } &&
                                        webSocket.send(LiveProtocol.userTextMessage(promptText))
                                } else {
                                    webSocket.send(turnJson)
                                }
                                if (!ok) {
                                    finish(webSocket, Result.failure(IOException("Failed to send attachment(s) to Gemini Live.")))
                                }
                                return
                            }
                            val content = json.optJSONObject("serverContent") ?: return
                            val parts = content.optJSONObject("modelTurn")?.optJSONArray("parts")
                            for (i in 0 until (parts?.length() ?: 0)) {
                                val part = parts?.optJSONObject(i) ?: continue
                                if (part.optBoolean("thought", false)) continue
                                val chunk = part.optString("text")
                                if (chunk.isNotEmpty()) directText.append(chunk)
                            }
                            content.optJSONObject("outputTranscription")?.optString("text")
                                ?.takeIf { it.isNotEmpty() }
                                ?.let { transcriptText.append(it) }
                            if (content.optBoolean("turnComplete", false)) {
                                val out = currentOutput()
                                if (out.isNotEmpty()) {
                                    finish(webSocket, Result.success(out))
                                } else {
                                    finish(webSocket, Result.failure(IllegalStateException("Gemini Live returned an empty response.")))
                                }
                            }
                        }

                        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                            handleClose(webSocket, code, reason)
                        }

                        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                            handleClose(webSocket, code, reason)
                        }

                        private fun handleClose(webSocket: WebSocket, code: Int, reason: String) {
                            val out = currentOutput()
                            if (out.isNotEmpty()) {
                                finish(webSocket, Result.success(out))
                                return
                            }
                            val lower = reason.lowercase()
                            val isAuth = code == 401 || code == 403 ||
                                "api key" in lower || "unauth" in lower || "permission" in lower
                            val ex = if (isAuth) {
                                AuthRejectedException("Gemini API key was rejected ($code). Check Settings.")
                            } else {
                                IllegalStateException("Gemini Live closed ($code): ${reason.ifBlank { "no output" }}")
                            }
                            finish(webSocket, Result.failure(ex))
                        }

                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            val httpCode = response?.code ?: 0
                            val ex = if (httpCode == 401 || httpCode == 403) {
                                AuthRejectedException("Gemini API key was rejected (HTTP $httpCode). Check Settings.")
                            } else {
                                IllegalStateException("Gemini Live connection failed: ${t.message ?: t.javaClass.simpleName}")
                            }
                            finish(webSocket, Result.failure(ex))
                        }
                    },
                )

                cont.invokeOnCancellation {
                    done.set(true)
                    runCatching { ws.cancel() }
                }
            }
        }
        return result ?: Result.failure(IllegalStateException("Gemini Live request timed out."))
    }

    /** Builds the multimodal JSON body (retained pure helper for unit testing). */
    fun buildRequestBody(
        attachments: List<ChatAttachment>,
        userQuestion: String,
        assistantName: String,
        replyLanguage: String,
        recentContext: String = "",
    ): JSONObject {
        val question = userQuestion.trim().ifBlank { ChatAttachment.defaultQuestionFor(attachments) }
        val langNote = if (replyLanguage.isNotBlank() && !replyLanguage.equals("Auto", true)) {
            "Reply naturally in $replyLanguage."
        } else {
            "Match the user's language (Hindi, Hinglish, Marathi, or English) naturally."
        }
        val promptHeader = buildString {
            appendLine("You are $assistantName, a helpful multimodal assistant analyzing files uploaded by the user in chat.")
            appendLine(langNote)
            appendLine("Answer accurately and concisely based STRICTLY on what is visible or readable in the attached files. Never invent details that are not present.")
            if (recentContext.isNotBlank()) {
                appendLine()
                appendLine("Recent conversation context:")
                appendLine(recentContext.take(600))
            }
            appendLine()
            append("User request: $question")
        }

        val parts = JSONArray().put(JSONObject().put("text", promptHeader))
        attachments.forEach { item ->
            when (item.kind) {
                AttachmentKind.Photo -> {
                    val bytes = readBytesSafely(item.localPath)
                    if (bytes != null && bytes.isNotEmpty()) {
                        parts.put(JSONObject().put("text", "\n[Attached photo: ${item.displayName}]"))
                        parts.put(inlineDataPart("image/jpeg", bytes))
                    }
                }
                AttachmentKind.Video -> {
                    val durText = if (item.durationLabel.isNotBlank()) ", duration ${item.durationLabel}" else ""
                    if (item.framePaths.isNotEmpty()) {
                        parts.put(
                            JSONObject().put(
                                "text",
                                "\n[Attached video: ${item.displayName}$durText — showing ${item.framePaths.size} evenly-spaced frames (audio not included)]",
                            ),
                        )
                        item.framePaths.forEachIndexed { idx, path ->
                            val bytes = readBytesSafely(path)
                            if (bytes != null && bytes.isNotEmpty()) {
                                parts.put(JSONObject().put("text", "Frame ${idx + 1}:"))
                                parts.put(inlineDataPart("image/jpeg", bytes))
                            }
                        }
                    } else {
                        val bytes = readBytesSafely(item.localPath)
                        if (bytes != null && bytes.isNotEmpty()) {
                            parts.put(JSONObject().put("text", "\n[Attached video: ${item.displayName}$durText]"))
                            parts.put(inlineDataPart(item.mimeType.ifBlank { "video/mp4" }, bytes))
                        }
                    }
                }
                AttachmentKind.Document -> {
                    when {
                        ChatAttachment.isPdf(item.mimeType, item.displayName) -> {
                            val bytes = readBytesSafely(item.localPath)
                            if (bytes != null && bytes.isNotEmpty()) {
                                parts.put(JSONObject().put("text", "\n[Attached PDF document: ${item.displayName}]"))
                                parts.put(inlineDataPart("application/pdf", bytes))
                            }
                        }
                        item.extractedText.isNotBlank() -> {
                            parts.put(
                                JSONObject().put(
                                    "text",
                                    "\n[Attached document: ${item.displayName} (${item.mimeType}, ${item.sizeLabel})]\n" +
                                        item.extractedText.take(ChatAttachment.MAX_EXTRACTED_TEXT_CHARS) +
                                        "\n[End of ${item.displayName}]",
                                ),
                            )
                        }
                        else -> {
                            parts.put(
                                JSONObject().put(
                                    "text",
                                    "\n[Attached document: ${item.displayName} (${item.mimeType}, ${item.sizeLabel}) — Note: This binary format could not be parsed directly on device.]",
                                ),
                            )
                        }
                    }
                }
            }
        }

        return JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put("generationConfig", JSONObject().put("temperature", 0.25))
    }

    /** Safely extracts the first text reply from a Gemini JSON response (retained for unit testing). */
    fun extractResponseText(rawJson: String): String? = runCatching {
        val parts = JSONObject(rawJson)
            .optJSONArray("candidates")
            ?.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts")
            ?: return null
        (0 until parts.length()).mapNotNull { i ->
            parts.optJSONObject(i)?.optString("text")?.takeIf { it.isNotBlank() }
        }.joinToString("\n").trim().takeIf { it.isNotBlank() }
    }.getOrNull()

    private fun liveInlineDataPart(mimeType: String, bytes: ByteArray): JSONObject = JSONObject().put(
        "inlineData",
        JSONObject()
            .put("mimeType", mimeType)
            .put("data", Base64.getEncoder().encodeToString(bytes)),
    )

    private fun inlineDataPart(mimeType: String, bytes: ByteArray): JSONObject = JSONObject().put(
        "inline_data",
        JSONObject()
            .put("mime_type", mimeType)
            .put("data", Base64.getEncoder().encodeToString(bytes)),
    )

    private fun readBytesSafely(path: String): ByteArray? {
        if (path.isBlank()) return null
        val file = File(path)
        if (!file.exists() || !file.canRead()) return null
        return runCatching { file.readBytes() }.getOrNull()
    }

    private class AuthRejectedException(message: String) : IllegalStateException(message)
}
