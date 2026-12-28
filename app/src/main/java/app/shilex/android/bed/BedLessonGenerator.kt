package app.shilex.android.bed

import app.shilex.android.Diag
import app.shilex.android.data.LiveModels
import app.shilex.android.live.LiveProtocol
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject

/**
 * Generates and edits structured B.Ed. lesson plans by reusing Jarvis's existing Gemini API key
 * and OkHttpClient. Tries the Gemini Live WebSocket first (with `responseModalities: ["TEXT"]`),
 * and automatically falls back to standard non-live REST models if the active native-audio Live
 * model rejects direct text-only output. Never sends `-live-` models to REST `:generateContent`.
 * All prompt builders and JSON parsers are pure/public for offline unit testing.
 */
object BedLessonGenerator {
    private const val ENDPOINT = "https://generativelanguage.googleapis.com/v1beta/models"
    private const val LIVE_WS_URL = "wss://generativelanguage.googleapis.com/ws/" +
        "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    private const val DEFAULT_LIVE_MODEL = "gemini-3.1-flash-live-preview"
    private const val LIVE_TIMEOUT_MS = 75_000L

    /** Gemini Live WebSocket model candidates (always `-live-` models). */
    fun liveModelCandidates(): List<String> {
        val currentLive = runCatching { LiveModels.current() }
            .getOrDefault(DEFAULT_LIVE_MODEL)
        return listOf(currentLive, DEFAULT_LIVE_MODEL)
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.contains("live", ignoreCase = true) }
            .distinct()
    }

    /** Standard non-live REST fallback models for `:generateContent` (excludes `-live-` and `gemini-2.0-flash`). */
    fun restFallbackModels(): List<String> = listOf(
        "gemini-flash-latest",
        "gemini-2.5-flash",
    )

    /** Ordered model preference list: Gemini Live first, then non-live REST fallbacks. */
    fun getModelCandidates(): List<String> =
        (liveModelCandidates() + restFallbackModels()).distinct()

    suspend fun generateFullLesson(
        http: OkHttpClient,
        apiKey: String,
        request: BedRequest,
    ): Result<BedLessonPlan> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("Add your Gemini API key in Jarvis Settings first to generate B.Ed. lesson plans."),
            )
        }
        val prompt = buildGenerationPrompt(request)
        callGeminiJson(http, apiKey, prompt, temperature = 0.35).mapCatching { rawJson ->
            parseGeneratedLesson(rawJson, request)
        }
    }

    suspend fun editLesson(
        http: OkHttpClient,
        apiKey: String,
        existing: BedLessonPlan,
        instruction: String,
        targetSection: String = "",
        targetLanguage: BedLanguage? = null,
    ): Result<BedLessonPlan> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("Add your Gemini API key in Jarvis Settings first to edit lesson plans."),
            )
        }
        val cleanInstruction = instruction.trim()
        if (cleanInstruction.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Enter an edit instruction first."))
        }
        val prompt = buildEditPrompt(existing, cleanInstruction, targetSection, targetLanguage)
        callGeminiJson(http, apiKey, prompt, temperature = 0.3).mapCatching { rawJson ->
            parseEditPatch(rawJson, existing, cleanInstruction, targetLanguage)
        }
    }

    /** Builds the strict academic prompt covering all 22 B.Ed. sections, table, script, image prompts & blackboard guide. */
    fun buildGenerationPrompt(req: BedRequest): String {
        val langName = req.language.englishName
        val nativeName = req.language.nativeName
        val ageLine = req.ageGroup.ifBlank { "appropriate for ${req.className} students" }
        val methodLine = req.teachingMethod.ifBlank { "Interactive, Inductive-Deductive & Activity-based method appropriate to the topic" }
        val collegeLine = if (req.collegeFormat.isNotBlank()) {
            "College-specific format requirements: ${req.collegeFormat}"
        } else {
            "Follow standard Maharashtra/Indian B.Ed. academic notebook lesson plan presentation style (inspired by structured Marathi 'काळ' and English 'My Word Family' reference formats: clear headings, concise numbered points, practical teacher/student actions, blackboard summary, and aligned evaluation)."
        }
        val extraLine = if (req.additionalInstructions.isNotBlank()) {
            "Additional user instructions: ${req.additionalInstructions}"
        } else {
            ""
        }
        val sectionKeys = BedSection.entries.joinToString("\n") {
            "  \"${it.key}\": \"detailed content for ${it.number}. ${it.shortTitle(req.language)} (${it.englishTitle})\""
        }

        return """
You are an expert B.Ed. Pedagogy Professor, Curriculum Designer, and Master School Teacher.
Create a complete, classroom-ready, educationally accurate B.Ed. lesson plan STRICTLY in $langName ($nativeName).

Lesson Details:
- Class / Grade: ${req.className}
- Subject: ${req.subject}
- Topic / Lesson: ${req.topic}
- Language: $langName ($nativeName) ONLY (do NOT mix other languages except necessary technical terms/proper nouns)
- Teaching Duration: ${req.durationMinutes} minutes
- Student Age Group: $ageLine
- Teaching Method: $methodLine
- $collegeLine
$extraLine

Formatting & Quality Rules:
1. Write ALL 22 sections, examples, Q&A, Teaching Activity Table, Classroom Teaching Script, Blackboard Drawing Guide, and Diagram Labels inside Image Prompts in $langName ($nativeName).
2. Match the difficulty, vocabulary, and examples to ${req.className} ($ageLine).
3. Ensure educational facts and grammar in $langName are 100% accurate.
4. Make every classroom activity practical and immediately usable by a B.Ed. trainee teacher.
5. Align evaluation questions directly with the Specific Objectives and Learning Outcomes.
6. Generate 2 to 4 genuinely useful educational image prompts (topic-specific: scientific diagrams for Science, shapes/graphs for Math, maps for Geography, illustrated vocabulary/concept charts for Marathi/Hindi/English).
7. Every image prompt MUST specify: educational notebook drawing style, pencil sketch, hand-drawn notebook illustration, clean black outlines, simple line drawings, minimal shading, white notebook background, clear readable labels strictly in $langName, arrows/numbering where needed, composition, orientation, and easily reproducible on a classroom blackboard.
8. Do NOT invent page numbers in the Image Placement Guide; always reference the EXACT section heading and teaching point.

Return ONLY valid JSON matching this exact schema (no markdown commentary outside JSON):
{
  "sections": {
$sectionKeys
  },
  "introQa": [
    { "question": "previous knowledge / intro question in $langName", "expectedAnswer": "expected student answer in $langName" }
  ],
  "evaluationQa": [
    { "question": "evaluation question aligned with objectives in $langName", "expectedAnswer": "expected student answer in $langName" }
  ],
  "activityTable": [
    {
      "teachingPoint": "concise teaching point in $langName",
      "teacherActivity": "exact step-by-step teacher action, explanation, and questions asked",
      "studentActivity": "expected student actions, responses, and participation",
      "teachingAid": "chalkboard / flashcard / chart / real object used",
      "expectedOutcome": "measurable learning outcome"
    }
  ],
  "teachingScript": {
    "opening": "Natural classroom greeting, attention-grabbing, settling environment in $langName",
    "previousKnowledgeTesting": "Exact oral questions, expected answers, linking to today's topic in $langName",
    "introduction": "Engaging daily-life example story/hook creating curiosity in $langName",
    "mainTeaching": "Step-by-step natural teacher speech explaining every teaching point with examples, teaching aid cues, questions, and student participation in $langName",
    "assessment": "Oral questions and activity-based understanding checks in $langName",
    "conclusion": "Revision summary, key takeaways, and clear homework explanation in $langName"
  },
  "imagePrompts": [
    {
      "index": 1,
      "title": "Short title",
      "purpose": "Educational purpose of this diagram",
      "teachingPoint": "Which exact teaching point it explains",
      "sectionName": "Exact lesson plan section name (e.g. Topic Explanation / विषयाचे स्पष्टीकरण)",
      "placeUnderHeading": "Exact subheading/line under which to paste it in notebook",
      "suggestedSize": "e.g. Half notebook page (12 cm x 8 cm)",
      "howTeacherExplains": "How teacher points to and explains this visual in class",
      "whatStudentsLearn": "Key concept students grasp visually",
      "orientation": "Landscape or Portrait",
      "promptText": "Complete standalone Google Gemini image generation prompt describing exact subject structure, every label strictly in $langName, arrows/numbering, pencil sketch hand-drawn notebook illustration, clean black outlines, simple line drawings, minimal shading, white notebook background, blackboard-friendly clarity, orientation & composition."
    }
  ],
  "blackboardGuide": {
    "whereToStart": "Where on the left/center/right of the blackboard to start",
    "shapesAndObjects": "Simple step-by-step shapes, boxes, lines, or figures to draw",
    "labelsPlacement": "Exact label positions in $langName",
    "arrowsAndConnections": "How arrows, numbering, or flow connections should be drawn",
    "explanationSteps": "How to build and explain the drawing live while teaching",
    "finalPresentation": "Clean final blackboard layout summary (date, subject, topic, diagram, key points, homework)"
  }
}
Ensure at least 3 introQa items, at least 4 evaluationQa items, at least 4 rich activityTable rows, and 2-4 detailed imagePrompts.
        """.trimIndent()
    }

    /** Builds a targeted JSON patch prompt so editing one section never wastes time rewriting untouched sections. */
    fun buildEditPrompt(
        existing: BedLessonPlan,
        instruction: String,
        targetSection: String,
        targetLanguage: BedLanguage?,
    ): String {
        val lang = targetLanguage ?: existing.request.language
        val scopeNote = when {
            targetLanguage != null && targetLanguage != existing.request.language ->
                "FULL LANGUAGE CONVERSION: Convert the ENTIRE lesson plan (all 22 sections, introQa, evaluationQa, activityTable, teachingScript, imagePrompts including labels inside promptText, and blackboardGuide) accurately into ${lang.englishName} (${lang.nativeName}). Return all updated fields."
            targetSection.isNotBlank() ->
                "TARGETED EDIT: Focus ONLY on '$targetSection' as requested. Return ONLY the JSON keys that actually change; omit untouched sections so existing content is preserved."
            else ->
                "SMART PARTIAL EDIT: Return ONLY the JSON keys that need updating to fulfill the user's request. Keep unchanged sections omitted so they are preserved."
        }
        val compactExisting = JSONObject()
            .put("request", existing.request.toJson())
            .put("sections", JSONObject().apply { existing.sections.forEach { (k, v) -> put(k, v) } })
            .put("introQa", JSONArray().apply { existing.introQa.forEach { put(it.toJson()) } })
            .put("evaluationQa", JSONArray().apply { existing.evaluationQa.forEach { put(it.toJson()) } })
            .put("activityTable", JSONArray().apply { existing.activityTable.forEach { put(it.toJson()) } })
            .put("teachingScript", existing.teachingScript.toJson())
            .put("imagePrompts", JSONArray().apply { existing.imagePrompts.forEach { put(it.toJson()) } })
            .put("blackboardGuide", existing.blackboardGuide.toJson())

        return """
You are editing an existing B.Ed. lesson plan based on the teacher's instruction.
$scopeNote

Teacher Edit Instruction:
"$instruction"

Target Output Language: ${lang.englishName} (${lang.nativeName})
Valid section keys inside "sections": ${BedSection.entries.joinToString(", ") { it.key }}

Existing Lesson Plan JSON:
$compactExisting

Rules:
- Return ONLY a valid JSON object containing the changed keys (any subset of: "sections", "introQa", "evaluationQa", "activityTable", "teachingScript", "imagePrompts", "blackboardGuide").
- Inside "sections", include ONLY the section keys you updated.
- For "imagePrompts", preserve pencil sketch hand-drawn notebook illustration style, clean black outlines, white background, minimal shading, readable labels in ${lang.englishName}, blackboard-reproducible clarity, and exact section-heading placement (no page numbers).
- Maintain classroom accuracy for ${existing.request.className} ${existing.request.subject} (${existing.request.topic}).
- No prose outside JSON.
        """.trimIndent()
    }

    /** Strips optional ```json ... ``` fences emitted around JSON replies. */
    fun stripJsonFence(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.startsWith("```")) {
            val withoutStart = trimmed.substringAfter('\n', trimmed)
            return withoutStart.substringBeforeLast("```", withoutStart).trim()
        }
        val firstBrace = trimmed.indexOf('{')
        val lastBrace = trimmed.lastIndexOf('}')
        return if (firstBrace >= 0 && lastBrace > firstBrace) {
            trimmed.substring(firstBrace, lastBrace + 1)
        } else {
            trimmed
        }
    }

    fun parseGeneratedLesson(rawText: String, request: BedRequest): BedLessonPlan {
        val root = JSONObject(stripJsonFence(rawText))
        val secObj = root.optJSONObject("sections") ?: JSONObject()
        val sections = linkedMapOf<String, String>()
        BedSection.entries.forEach { sec ->
            val value = secObj.optString(sec.key).trim()
            if (value.isNotEmpty()) sections[sec.key] = value
        }
        if (sections.isEmpty()) {
            throw IllegalStateException("Gemini did not return structured B.Ed. sections. Please try again.")
        }
        if (sections[BedSection.LESSON_NAME.key].isNullOrBlank()) {
            sections[BedSection.LESSON_NAME.key] = request.topic
        }

        val introQa = parseQaList(root.optJSONArray("introQa"))
        val evalQa = parseQaList(root.optJSONArray("evaluationQa"))
        val table = parseActivityTable(root.optJSONArray("activityTable"))
        val script = BedTeachingScript.fromJson(root.optJSONObject("teachingScript"))
        val images = parseImagePrompts(root.optJSONArray("imagePrompts"))
        val board = BedBlackboardGuide.fromJson(root.optJSONObject("blackboardGuide"))

        // Backfill Q&A text into sections 8 & 19 if the model placed them strictly inside structured arrays.
        if (sections[BedSection.INTRODUCTION_QA.key].isNullOrBlank() && introQa.isNotEmpty()) {
            sections[BedSection.INTRODUCTION_QA.key] = introQa.mapIndexed { i, qa ->
                "Q${i + 1}: ${qa.question}\nA${i + 1}: ${qa.expectedAnswer}"
            }.joinToString("\n\n")
        }
        if (sections[BedSection.EVALUATION_QA.key].isNullOrBlank() && evalQa.isNotEmpty()) {
            sections[BedSection.EVALUATION_QA.key] = evalQa.mapIndexed { i, qa ->
                "Q${i + 1}: ${qa.question}\nA${i + 1}: ${qa.expectedAnswer}"
            }.joinToString("\n\n")
        }

        return BedLessonPlan(
            id = UUID.randomUUID().toString(),
            request = request,
            sections = sections,
            activityTable = table,
            introQa = introQa,
            evaluationQa = evalQa,
            teachingScript = script,
            imagePrompts = images,
            blackboardGuide = board,
            editHistory = emptyList(),
        )
    }

    /** Merges a partial JSON patch onto [existing], preserving every untouched section and checklist state. */
    fun parseEditPatch(
        rawText: String,
        existing: BedLessonPlan,
        instruction: String,
        targetLanguage: BedLanguage? = null,
    ): BedLessonPlan {
        val patch = JSONObject(stripJsonFence(rawText))
        val mergedSections = existing.sections.toMutableMap()
        patch.optJSONObject("sections")?.let { secPatch ->
            BedSection.entries.forEach { sec ->
                if (secPatch.has(sec.key)) {
                    val value = secPatch.optString(sec.key).trim()
                    if (value.isNotEmpty()) mergedSections[sec.key] = value
                }
            }
        }

        val introQa = if (patch.has("introQa")) parseQaList(patch.optJSONArray("introQa")).ifEmpty { existing.introQa } else existing.introQa
        val evalQa = if (patch.has("evaluationQa")) parseQaList(patch.optJSONArray("evaluationQa")).ifEmpty { existing.evaluationQa } else existing.evaluationQa
        val table = if (patch.has("activityTable")) parseActivityTable(patch.optJSONArray("activityTable")).ifEmpty { existing.activityTable } else existing.activityTable

        val script = patch.optJSONObject("teachingScript")?.let { sp ->
            BedTeachingScript(
                opening = sp.optString("opening").trim().ifBlank { existing.teachingScript.opening },
                previousKnowledgeTesting = sp.optString("previousKnowledgeTesting").trim().ifBlank { existing.teachingScript.previousKnowledgeTesting },
                introduction = sp.optString("introduction").trim().ifBlank { existing.teachingScript.introduction },
                mainTeaching = sp.optString("mainTeaching").trim().ifBlank { existing.teachingScript.mainTeaching },
                assessment = sp.optString("assessment").trim().ifBlank { existing.teachingScript.assessment },
                conclusion = sp.optString("conclusion").trim().ifBlank { existing.teachingScript.conclusion },
            )
        } ?: existing.teachingScript

        val images = if (patch.has("imagePrompts")) {
            val fresh = parseImagePrompts(patch.optJSONArray("imagePrompts"))
            if (fresh.isNotEmpty()) {
                fresh.mapIndexed { idx, img ->
                    val oldMatch = existing.imagePrompts.firstOrNull { it.index == img.index }
                        ?: existing.imagePrompts.getOrNull(idx)
                    if (oldMatch != null) img.copy(id = oldMatch.id, checklist = oldMatch.checklist) else img
                }
            } else {
                existing.imagePrompts
            }
        } else {
            existing.imagePrompts
        }

        val board = patch.optJSONObject("blackboardGuide")?.let { bp ->
            BedBlackboardGuide(
                whereToStart = bp.optString("whereToStart").trim().ifBlank { existing.blackboardGuide.whereToStart },
                shapesAndObjects = bp.optString("shapesAndObjects").trim().ifBlank { existing.blackboardGuide.shapesAndObjects },
                labelsPlacement = bp.optString("labelsPlacement").trim().ifBlank { existing.blackboardGuide.labelsPlacement },
                arrowsAndConnections = bp.optString("arrowsAndConnections").trim().ifBlank { existing.blackboardGuide.arrowsAndConnections },
                explanationSteps = bp.optString("explanationSteps").trim().ifBlank { existing.blackboardGuide.explanationSteps },
                finalPresentation = bp.optString("finalPresentation").trim().ifBlank { existing.blackboardGuide.finalPresentation },
            )
        } ?: existing.blackboardGuide

        val nextReq = if (targetLanguage != null) existing.request.copy(language = targetLanguage) else existing.request

        return existing.copy(
            request = nextReq,
            sections = mergedSections,
            activityTable = table,
            introQa = introQa,
            evaluationQa = evalQa,
            teachingScript = script,
            imagePrompts = images,
            blackboardGuide = board,
            editHistory = (existing.editHistory + instruction).takeLast(12),
            updatedAtMs = System.currentTimeMillis(),
        )
    }

    private fun parseQaList(arr: JSONArray?): List<BedQaPair> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let(BedQaPair::fromJson)?.takeIf { it.question.isNotBlank() }
        }
    }

    private fun parseActivityTable(arr: JSONArray?): List<BedActivityRow> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let(BedActivityRow::fromJson)?.takeIf { it.teachingPoint.isNotBlank() }
        }
    }

    private fun parseImagePrompts(arr: JSONArray?): List<BedImagePrompt> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { BedImagePrompt.fromJson(it, i + 1) }?.takeIf { it.promptText.isNotBlank() }
        }
    }

    private suspend fun callGeminiJson(
        http: OkHttpClient,
        apiKey: String,
        prompt: String,
        temperature: Double,
    ): Result<String> {
        val client = http.newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()

        var lastError = "Could not generate lesson plan right now."

        // 1. Try Gemini Live WebSocket first with text-only response modality.
        for (model in liveModelCandidates()) {
            Diag.i("bed-gen: trying Gemini Live WebSocket model $model")
            val liveResult = callGeminiLiveText(client, apiKey, model, prompt, temperature)
            if (liveResult.isSuccess) {
                val raw = liveResult.getOrThrow()
                if (isValidJsonObject(raw)) {
                    Diag.i("bed-gen: succeeded via Gemini Live ($model)")
                    return Result.success(raw)
                }
                Diag.w("bed-gen: live model $model returned non-JSON text; falling back")
                lastError = "Gemini Live returned a non-JSON response."
            } else {
                val err = liveResult.exceptionOrNull()
                if (err is AuthRejectedException) {
                    return Result.failure(err)
                }
                lastError = err?.message ?: lastError
                Diag.w("bed-gen: live model $model unavailable ($lastError); falling back")
            }
        }

        // 2. Fallback to standard non-live REST models if native-audio Live model rejects TEXT output.
        val body = JSONObject()
            .put(
                "contents",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", prompt))),
                ),
            )
            .put(
                "generationConfig",
                JSONObject()
                    .put("responseMimeType", "application/json")
                    .put("temperature", temperature),
            )
            .toString()

        for (model in restFallbackModels()) {
            Diag.i("bed-gen: requesting generation with fallback model $model")
            val request = Request.Builder()
                .url("$ENDPOINT/$model:generateContent")
                .header("x-goog-api-key", apiKey)
                .post(body.toRequestBody("application/json".toMediaType()))
                .build()
            try {
                client.newCall(request).execute().use { response ->
                    val respText = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        Diag.w("bed-gen: $model HTTP ${response.code}")
                        lastError = when (response.code) {
                            401, 403 -> "Gemini API key was rejected (HTTP ${response.code}). Check your key in Settings."
                            429 -> "Gemini API rate limit reached (HTTP 429). Wait a moment and retry."
                            else -> "Gemini returned HTTP ${response.code} for $model."
                        }
                        if (response.code == 401 || response.code == 403) {
                            return Result.failure(IllegalStateException(lastError))
                        }
                        return@use
                    }
                    val extracted = JSONObject(respText)
                        .optJSONArray("candidates")
                        ?.optJSONObject(0)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts")
                        ?.optJSONObject(0)
                        ?.optString("text")
                        .orEmpty()
                    if (extracted.isNotBlank()) return Result.success(extracted)
                    lastError = "Gemini returned an empty response."
                }
            } catch (e: IOException) {
                Diag.w("bed-gen: $model IO ${e.javaClass.simpleName}: ${e.message}")
                lastError = "Network issue while connecting to Gemini. Check your internet and try again."
                break
            } catch (e: Throwable) {
                Diag.w("bed-gen: $model err ${e.javaClass.simpleName}: ${e.message}")
                lastError = e.message ?: lastError
            }
        }
        return Result.failure(IllegalStateException(lastError))
    }

    private suspend fun callGeminiLiveText(
        client: OkHttpClient,
        apiKey: String,
        model: String,
        prompt: String,
        temperature: Double,
    ): Result<String> {
        val result = withTimeoutOrNull(LIVE_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                val done = AtomicBoolean(false)
                val promptSent = AtomicBoolean(false)
                val output = StringBuilder()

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
                            val setupJson = buildLiveTextSetupMessage(model, temperature)
                            if (!webSocket.send(setupJson)) {
                                finish(webSocket, Result.failure(IOException("Failed to send Gemini Live setup.")))
                            }
                        }

                        override fun onMessage(webSocket: WebSocket, text: String) {
                            handleLiveMessage(webSocket, text)
                        }

                        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                            handleLiveMessage(webSocket, bytes.utf8())
                        }

                        private fun handleLiveMessage(webSocket: WebSocket, raw: String) {
                            val json = runCatching { JSONObject(raw) }.getOrNull() ?: return
                            if (json.has("setupComplete") && promptSent.compareAndSet(false, true)) {
                                if (!webSocket.send(LiveProtocol.userTextMessage(prompt))) {
                                    finish(webSocket, Result.failure(IOException("Failed to send prompt to Gemini Live.")))
                                }
                                return
                            }
                            val content = json.optJSONObject("serverContent") ?: return
                            val parts = content.optJSONObject("modelTurn")?.optJSONArray("parts")
                            for (i in 0 until (parts?.length() ?: 0)) {
                                val part = parts?.optJSONObject(i) ?: continue
                                if (part.optBoolean("thought", false)) continue
                                val chunk = part.optString("text")
                                if (chunk.isNotEmpty()) output.append(chunk)
                            }
                            if (content.optBoolean("turnComplete", false)) {
                                val text = output.toString().trim()
                                if (text.isNotEmpty()) {
                                    finish(webSocket, Result.success(text))
                                } else {
                                    finish(
                                        webSocket,
                                        Result.failure(IllegalStateException("Gemini Live returned empty text.")),
                                    )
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
                            val text = output.toString().trim()
                            if (text.isNotEmpty()) {
                                finish(webSocket, Result.success(text))
                                return
                            }
                            val lower = reason.lowercase()
                            val isAuth = code == 401 || code == 403 ||
                                "api key" in lower || "unauth" in lower || "permission" in lower
                            val ex = if (isAuth) {
                                AuthRejectedException("Gemini API key was rejected ($code). Check your key in Settings.")
                            } else {
                                IllegalStateException("Gemini Live closed ($code): ${reason.ifBlank { "no text output" }}")
                            }
                            finish(webSocket, Result.failure(ex))
                        }

                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            val httpCode = response?.code ?: 0
                            val ex = if (httpCode == 401 || httpCode == 403) {
                                AuthRejectedException("Gemini API key was rejected (HTTP $httpCode). Check your key in Settings.")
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

    internal fun buildLiveTextSetupMessage(model: String, temperature: Double): String {
        val generation = JSONObject()
            .put("responseModalities", JSONArray().put("TEXT"))
            .put("temperature", temperature)
        val body = JSONObject()
            .put("model", "models/$model")
            .put("generationConfig", generation)
            .put(
                "systemInstruction",
                JSONObject().put(
                    "parts",
                    JSONArray().put(
                        JSONObject().put("text", "Return ONLY valid JSON matching the user's schema. No markdown prose outside JSON."),
                    ),
                ),
            )
        return JSONObject().put("setup", body).toString()
    }

    private fun isValidJsonObject(raw: String): Boolean =
        runCatching { JSONObject(stripJsonFence(raw)) }.isSuccess

    private class AuthRejectedException(message: String) : IllegalStateException(message)
}
