package app.shilex.android.media

import app.shilex.android.Diag
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Sends attached photos, videos (inline <= 8 MB or sampled keyframes), PDFs, and extracted
 * document text to Gemini using Jarvis's existing `KeyVault.GEMINI_KEY` setup.
 */
object ChatAttachmentAnalyzer {
    private const val ENDPOINT = "https://generativelanguage.googleapis.com/v1beta/models"
    private val MODEL_CANDIDATES = listOf("gemini-flash-latest", "gemini-2.5-flash", "gemini-2.0-flash")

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
        val requestJson = buildRequestBody(
            attachments = attachments,
            userQuestion = userQuestion,
            assistantName = assistantName,
            replyLanguage = replyLanguage,
            recentContext = recentContext,
        ).toString()

        val client = http.newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()

        var lastError = "Could not analyze the attached file right now."
        for (model in MODEL_CANDIDATES) {
            val req = Request.Builder()
                .url("$ENDPOINT/$model:generateContent")
                .header("x-goog-api-key", apiKey)
                .post(requestJson.toRequestBody("application/json".toMediaType()))
                .build()
            try {
                client.newCall(req).execute().use { resp ->
                    val bodyStr = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        Diag.w("chat-attach: $model HTTP ${resp.code}")
                        lastError = when (resp.code) {
                            401, 403 -> "Gemini API key was rejected (HTTP ${resp.code}). Check Settings."
                            413 -> "The attached file is too large for one request. Try a smaller clip or screenshot."
                            429 -> "Gemini rate limit reached (HTTP 429). Wait a moment and retry."
                            else -> "Gemini returned HTTP ${resp.code}."
                        }
                        if (resp.code == 401 || resp.code == 403 || resp.code == 413) {
                            return@withContext Result.failure(IllegalStateException(lastError))
                        }
                        return@use
                    }
                    val answer = extractResponseText(bodyStr)
                    if (!answer.isNullOrBlank()) {
                        return@withContext Result.success(answer)
                    }
                    lastError = "Gemini returned an empty response."
                }
            } catch (e: IOException) {
                Diag.w("chat-attach: $model IO ${e.javaClass.simpleName}")
                lastError = "Network error while uploading to Gemini. Check your internet and try again."
                break
            } catch (e: Throwable) {
                Diag.w("chat-attach: $model err ${e.javaClass.simpleName}: ${e.message}")
                lastError = e.message ?: lastError
            }
        }
        Result.failure(IllegalStateException(lastError))
    }

    /** Builds the multimodal Gemini `generateContent` JSON body (public for unit testing). */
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
                                "\n[Attached video: ${item.displayName}$durText — showing ${item.framePaths.size} evenly-spaced frames (video > 8 MB; audio not included)]",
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
                                    "\n[Attached document: ${item.displayName} (${item.mimeType}, ${item.sizeLabel}) — Note: This binary format could not be parsed directly on device. Explain honestly and suggest exporting as PDF, TXT, DOCX, or screenshot if detailed reading is needed.]",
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

    /** Safely extracts the first text reply from a Gemini `generateContent` response JSON. */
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
}
