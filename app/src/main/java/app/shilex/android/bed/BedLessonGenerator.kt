package app.shilex.android.bed

import app.shilex.android.Diag
import app.shilex.android.data.LiveModels
import app.shilex.android.live.LiveProtocol
import java.io.IOException
import java.util.Base64
import java.util.UUID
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
 * Generates and edits structured B.Ed. lesson plans exclusively through Jarvis's active
 * **Gemini Live** WebSocket (`BidiGenerateContent`) reusing the user's Gemini API key and
 * OkHttpClient. No non-live REST models (`gemini-2.0-flash`, `gemini-2.5-flash`, `gemini-flash-latest`)
 * are used. Tries `responseModalities: ["TEXT"]` first, and if a native-audio Live model rejects
 * text-only output, retries on the **same Gemini Live model** using `["AUDIO"]` with
 * `outputAudioTranscription` enabled to capture the JSON text.
 */
object BedLessonGenerator {
    private const val LIVE_WS_URL = "wss://generativelanguage.googleapis.com/ws/" +
        "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    private const val DEFAULT_LIVE_MODEL = "gemini-3.1-flash-live-preview"
    private const val LIVE_TEXT_TIMEOUT_MS = 75_000L
    private const val LIVE_AUDIO_TIMEOUT_MS = 120_000L

    /** Gemini Live WebSocket model candidates (always `-live-` models only). */
    fun liveModelCandidates(): List<String> {
        val currentLive = runCatching { LiveModels.current() }
            .getOrDefault(DEFAULT_LIVE_MODEL)
        return listOf(currentLive, DEFAULT_LIVE_MODEL)
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.contains("live", ignoreCase = true) }
            .distinct()
    }

    /** Ordered model list used by the B.Ed. Lesson Planner: Gemini Live models only. */
    fun getModelCandidates(): List<String> = liveModelCandidates()

    /** Lightweight JPEG payload for textbook pages sent over Gemini Live WebSocket. */
    data class BedInputImage(
        val bytes: ByteArray,
        val mimeType: String = "image/jpeg",
        val label: String = "Textbook Page",
    )

    suspend fun generateFullLesson(
        http: OkHttpClient,
        apiKey: String,
        request: BedRequest,
        images: List<BedInputImage> = emptyList(),
    ): Result<BedLessonPlan> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("Add your Gemini API key in Jarvis Settings first to generate B.Ed. lesson plans."),
            )
        }
        val effectiveReq = if (images.isNotEmpty() && !request.hasTextbookImages) {
            request.copy(hasTextbookImages = true)
        } else {
            request
        }
        val prompt = buildGenerationPrompt(effectiveReq, imageCount = images.size)
        callGeminiJson(http, apiKey, prompt, temperature = 0.35, images = images).mapCatching { rawJson ->
            parseGeneratedLesson(rawJson, effectiveReq)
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

    /** Builds the strict academic prompt covering clean Tachan summary, all 22 B.Ed. sections, 5-column evaluation table, key words, solved exercises, script, image prompts & ready-to-copy blackboard writing. */
    fun buildGenerationPrompt(req: BedRequest, imageCount: Int = 0): String {
        val langName = req.language.englishName
        val nativeName = req.language.nativeName
        val classDisplay = req.className.ifBlank { "read directly from the attached textbook page(s)" }
        val subjectDisplay = req.subject.ifBlank { "read directly from the attached textbook page(s)" }
        val topicDisplay = req.topic.ifBlank { "read directly from the attached textbook page(s)" }
        val unitDisplay = req.unitName.ifBlank { "read from textbook page(s) if visible, otherwise blank" }
        val ageLine = req.ageGroup.ifBlank { if (req.className.isNotBlank()) "appropriate for ${req.className} students" else "appropriate for the class shown on the textbook page(s)" }
        val methodLine = req.teachingMethod.ifBlank { "Direct Method, Demonstration Method & Activity-based method appropriate to the topic" }
        val collegeLine = if (req.collegeFormat.isNotBlank()) {
            "College-specific format requirements: ${req.collegeFormat}"
        } else {
            "Follow clean Maharashtra/Indian school 'Tachan' (पाठ टाचण) and B.Ed. lesson plan format: ultra-crisp numbered points for Previous Knowledge, Learning Outcomes, Teaching Method, and Teaching Points; a clear 5-column table (Content | Teacher's Activity | Student's Activity | Material Used | Evaluation) covering EVERY activity on the textbook page(s); key vocabulary words; solved textbook exercises; and ready-to-copy Blackboard Writing."
        }
        val imageRule = if (imageCount > 0) {
            """
IMPORTANT — TEXTBOOK PAGES ATTACHED ($imageCount photo(s)):
- Carefully read EVERY visible heading, poem, story, picture caption, activity (e.g. Look and say, Listen and sing, Discuss with your friends, Look, listen and learn, Read, complete and repeat), vocabulary word, and fill-in-the-blank/exercise from ALL attached textbook pages.
- In "activityTable", include ONE ROW per textbook heading/activity in the exact order shown on the page(s) so "teachingPoint" (Content) matches the real textbook titles.
- In "keyWords", extract the important vocabulary words actually appearing on the textbook pages (e.g. Riddles, Paper, Puzzles, Pictures, Writer, Poet, Cover Page, Back Page, Story, Poem).
- In "solvedExercises", provide accurate answers for EVERY visible exercise / complete-the-sentences / question on the textbook page(s).
- Populate "meta" (className, subject, unitName, lessonTitle) accurately from the page(s).
            """.trimIndent()
        } else {
            ""
        }
        val extraLine = if (req.additionalInstructions.isNotBlank()) {
            "Additional user instructions: ${req.additionalInstructions}"
        } else {
            ""
        }
        val sectionKeys = BedSection.entries.joinToString("\n") {
            "  \"${it.key}\": \"content for ${it.number}. ${it.shortTitle(req.language)} (${it.englishTitle})\""
        }

        return """
You are an expert B.Ed. Pedagogy Professor, Curriculum Designer, and Master School Teacher.
Create a complete, classroom-ready, crystal-clear Lesson Plan (Tachan / पाठ टाचण) STRICTLY in $langName ($nativeName).

Lesson Details:
- Class / Grade: $classDisplay
- Subject: $subjectDisplay
- Unit: $unitDisplay
- Topic / Lesson: $topicDisplay
- Language: $langName ($nativeName) ONLY (do NOT mix other languages except necessary textbook words/proper nouns)
- Teaching Duration: ${req.durationMinutes} minutes
- Student Age Group: $ageLine
- Teaching Method: $methodLine
- $collegeLine
$imageRule
$extraLine

Formatting & Quality Rules:
1. Keep "previous_knowledge", "learning_outcomes", "teaching_methods", and "teaching_points" crisp, clear, numbered points (1. ..., 2. ..., 3. ...) like a clean textbook lesson plan — no bloated paragraphs.
2. In "activityTable", use 5 crisp columns mapped cleanly:
   - "teachingPoint" = Content / Textbook heading or teaching point
   - "teacherActivity" = Teacher's Activity (clear 1-2 sentence action)
   - "studentActivity" = Student's Activity (clear 1-2 sentence response)
   - "teachingAid" = Material Used (pictures, textbook, flashcards, blackboard, chart)
   - "evaluation" = Concrete Evaluation question/check aligned to that row
   - "expectedOutcome" = Short measurable outcome
3. Provide "keyWords" as a JSON array of important vocabulary words from the lesson.
4. Provide "solvedExercises" as a JSON array of solved fill-in-the-blank / textbook exercise sentences or Q&A.
5. Provide "blackboardSummary" as ready-to-copy classroom Blackboard Writing (clean numbered headings + short bullet points, e.g. "1. Types of Books\n• Newspaper\n• Magazine\n\n2. New Words\n• Writer\n• Poet"). Mirror this in sections.blackboard_writing.
6. Write ALL 22 sections, examples, Q&A, Teaching Activity Table, Classroom Teaching Script, Blackboard Writing & Drawing Guide, and Diagram Labels inside Image Prompts in $langName ($nativeName).
7. Match difficulty, vocabulary, and examples to $classDisplay ($ageLine). Ensure educational facts and grammar are 100% accurate.
8. Generate 2 to 4 useful educational image prompts specifying: educational notebook drawing style, pencil sketch, hand-drawn notebook illustration, clean black outlines, simple line drawings, minimal shading, white notebook background, clear readable labels strictly in $langName, blackboard-friendly clarity.
9. Do NOT invent page numbers in the Image Placement Guide; always reference the EXACT section heading and teaching point.

Return ONLY valid JSON matching this exact schema (no markdown commentary outside JSON):
{
  "meta": {
    "className": "e.g. 2nd Standard",
    "subject": "e.g. English",
    "unitName": "e.g. Unit Four",
    "lessonTitle": "e.g. 4.1 – Read a Book"
  },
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
      "teachingPoint": "Content / exact textbook activity heading in $langName",
      "teacherActivity": "concise teacher action and questions asked",
      "studentActivity": "concise expected student actions and responses",
      "teachingAid": "material used (pictures / textbook / blackboard / flashcards)",
      "evaluation": "quick evaluation question or observation check for this activity",
      "expectedOutcome": "measurable learning outcome"
    }
  ],
  "keyWords": ["word 1", "word 2", "word 3"],
  "solvedExercises": [
    "Complete sentence or textbook exercise answer 1",
    "Complete sentence or textbook exercise answer 2"
  ],
  "blackboardSummary": "Clean ready-to-copy Blackboard Writing with numbered headings and bullet points strictly in $langName",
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
Ensure at least 3 introQa items, at least 4 evaluationQa items, at least 4-6 rich activityTable rows (covering every textbook activity), 5-12 keyWords, solvedExercises when applicable, clean blackboardSummary, and 2-4 detailed imagePrompts.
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
                "FULL LANGUAGE CONVERSION: Convert the ENTIRE lesson plan (all 22 sections, introQa, evaluationQa, activityTable including evaluation, keyWords, solvedExercises, blackboardSummary, teachingScript, imagePrompts including labels inside promptText, and blackboardGuide) accurately into ${lang.englishName} (${lang.nativeName}). Return all updated fields."
            targetSection.isNotBlank() ->
                "TARGETED EDIT: Focus ONLY on '$targetSection' as requested. Return ONLY the JSON keys that actually change; omit untouched sections so existing content is preserved."
            else ->
                "SMART PARTIAL EDIT: Return ONLY the JSON keys that need updating to fulfill the user's request. Keep unchanged sections omitted so they are preserved."
        }
        val compactExisting = JSONObject()
            .put("request", existing.request.toJson())
            .put("unitName", existing.effectiveUnitName)
            .put("sections", JSONObject().apply { existing.sections.forEach { (k, v) -> put(k, v) } })
            .put("introQa", JSONArray().apply { existing.introQa.forEach { put(it.toJson()) } })
            .put("evaluationQa", JSONArray().apply { existing.evaluationQa.forEach { put(it.toJson()) } })
            .put("activityTable", JSONArray().apply { existing.activityTable.forEach { put(it.toJson()) } })
            .put("keyWords", JSONArray(existing.keyWords))
            .put("solvedExercises", JSONArray(existing.solvedExercises))
            .put("blackboardSummary", existing.effectiveBlackboardWriting)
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
- Return ONLY a valid JSON object containing the changed keys (any subset of: "meta", "sections", "introQa", "evaluationQa", "activityTable", "keyWords", "solvedExercises", "blackboardSummary", "teachingScript", "imagePrompts", "blackboardGuide").
- When editing "blackboard_writing" or asked for "Blackboard Writing", write crisp ready-to-copy numbered headings with short bullet points in "blackboardSummary" (and matching "sections.blackboard_writing").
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
        val metaObj = root.optJSONObject("meta")
        val resolvedClass = request.className.ifBlank { metaObj?.optString("className")?.trim().orEmpty() }
        val resolvedSubject = request.subject.ifBlank { metaObj?.optString("subject")?.trim().orEmpty() }
        val resolvedUnit = request.unitName.ifBlank { metaObj?.optString("unitName")?.trim().orEmpty() }
        val resolvedTopic = request.topic.ifBlank { metaObj?.optString("lessonTitle")?.trim().orEmpty() }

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
            sections[BedSection.LESSON_NAME.key] = resolvedTopic.ifBlank { "Lesson Plan" }
        }
        val finalTopic = resolvedTopic.ifBlank { sections[BedSection.LESSON_NAME.key].orEmpty().lineSequence().firstOrNull()?.trim().orEmpty() }
        val resolvedReq = request.copy(
            className = resolvedClass,
            subject = resolvedSubject,
            topic = finalTopic,
            unitName = resolvedUnit,
        )

        val introQa = parseQaList(root.optJSONArray("introQa"))
        val evalQa = parseQaList(root.optJSONArray("evaluationQa"))
        val table = parseActivityTable(root.optJSONArray("activityTable"))
        val keyWords = parseStringList(root.optJSONArray("keyWords"))
        val solvedExercises = parseStringList(root.optJSONArray("solvedExercises"))
        val blackboardSummary = root.optString("blackboardSummary").trim()
            .ifBlank { sections[BedSection.BLACKBOARD_WRITING.key].orEmpty().trim() }
        if (sections[BedSection.BLACKBOARD_WRITING.key].isNullOrBlank() && blackboardSummary.isNotBlank()) {
            sections[BedSection.BLACKBOARD_WRITING.key] = blackboardSummary
        }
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
            request = resolvedReq,
            sections = sections,
            activityTable = table,
            introQa = introQa,
            evaluationQa = evalQa,
            teachingScript = script,
            imagePrompts = images,
            blackboardGuide = board,
            editHistory = emptyList(),
            unitName = resolvedUnit,
            keyWords = keyWords,
            solvedExercises = solvedExercises,
            blackboardSummary = blackboardSummary,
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
        val keyWords = if (patch.has("keyWords")) parseStringList(patch.optJSONArray("keyWords")).ifEmpty { existing.keyWords } else existing.keyWords
        val solvedExercises = if (patch.has("solvedExercises")) parseStringList(patch.optJSONArray("solvedExercises")).ifEmpty { existing.solvedExercises } else existing.solvedExercises
        val blackboardSummary = patch.optString("blackboardSummary").trim().ifBlank {
            if (patch.optJSONObject("sections")?.has(BedSection.BLACKBOARD_WRITING.key) == true) {
                mergedSections[BedSection.BLACKBOARD_WRITING.key].orEmpty()
            } else {
                existing.blackboardSummary
            }
        }
        val unitName = patch.optJSONObject("meta")?.optString("unitName")?.trim()?.takeIf { it.isNotEmpty() }
            ?: existing.unitName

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

        val nextReq = (if (targetLanguage != null) existing.request.copy(language = targetLanguage) else existing.request)
            .copy(unitName = unitName)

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
            unitName = unitName,
            keyWords = keyWords,
            solvedExercises = solvedExercises,
            blackboardSummary = blackboardSummary,
        )
    }

    private fun parseStringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optString(i).trim().takeIf { it.isNotEmpty() }
        }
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
        images: List<BedInputImage> = emptyList(),
    ): Result<String> {
        val client = http.newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()

        var lastError = "Could not generate lesson plan via Gemini Live right now."

        for (model in liveModelCandidates()) {
            // 1. Try direct TEXT output on Gemini Live first (exact JSON when supported).
            Diag.i("bed-gen: trying Gemini Live ($model) [TEXT, images=${images.size}]")
            val textResult = callGeminiLive(
                client = client,
                apiKey = apiKey,
                setupJson = buildLiveTextSetupMessage(model, temperature),
                prompt = prompt,
                images = images,
                timeoutMs = LIVE_TEXT_TIMEOUT_MS,
            )
            if (textResult.isSuccess) {
                val raw = textResult.getOrThrow()
                if (isValidJsonObject(raw)) {
                    Diag.i("bed-gen: succeeded via Gemini Live ($model) [TEXT]")
                    return Result.success(raw)
                }
                lastError = "Gemini Live returned a non-JSON response."
                Diag.w("bed-gen: Gemini Live ($model) [TEXT] returned non-JSON; trying AUDIO transcription")
            } else {
                val err = textResult.exceptionOrNull()
                if (err is AuthRejectedException) return Result.failure(err)
                lastError = err?.message ?: lastError
                Diag.w("bed-gen: Gemini Live ($model) [TEXT] unavailable ($lastError); trying AUDIO transcription")
            }

            // 2. Native-audio Live models (e.g., gemini-3.1-flash-live-preview) only accept AUDIO modality
            //    with outputAudioTranscription enabled — still 100% Gemini Live WebSocket.
            Diag.i("bed-gen: trying Gemini Live ($model) [AUDIO+transcription, images=${images.size}]")
            val audioResult = callGeminiLive(
                client = client,
                apiKey = apiKey,
                setupJson = buildLiveAudioTranscriptionSetupMessage(model, temperature),
                prompt = prompt,
                images = images,
                timeoutMs = LIVE_AUDIO_TIMEOUT_MS,
                sendImagesAsRealtimeVideo = false,
            )
            if (audioResult.isSuccess) {
                val raw = audioResult.getOrThrow()
                if (isValidJsonObject(raw)) {
                    Diag.i("bed-gen: succeeded via Gemini Live ($model) [AUDIO+transcription]")
                    return Result.success(raw)
                }
                lastError = "Gemini Live returned incomplete JSON. Please try again."
                Diag.w("bed-gen: Gemini Live ($model) [AUDIO+transcription] returned non-JSON")
            } else {
                val err = audioResult.exceptionOrNull()
                if (err is AuthRejectedException) return Result.failure(err)
                lastError = err?.message ?: lastError
                Diag.w("bed-gen: Gemini Live ($model) [AUDIO+transcription] failed ($lastError)")
            }

            // 3. Fallback for Live models that prefer realtimeInput.video frames over clientContent inlineData.
            if (images.isNotEmpty()) {
                Diag.i("bed-gen: trying Gemini Live ($model) [AUDIO+realtimeVideo]")
                val videoResult = callGeminiLive(
                    client = client,
                    apiKey = apiKey,
                    setupJson = buildLiveAudioTranscriptionSetupMessage(model, temperature),
                    prompt = prompt,
                    images = images,
                    timeoutMs = LIVE_AUDIO_TIMEOUT_MS,
                    sendImagesAsRealtimeVideo = true,
                )
                if (videoResult.isSuccess) {
                    val raw = videoResult.getOrThrow()
                    if (isValidJsonObject(raw)) {
                        Diag.i("bed-gen: succeeded via Gemini Live ($model) [AUDIO+realtimeVideo]")
                        return Result.success(raw)
                    }
                    lastError = "Gemini Live returned incomplete JSON. Please try again."
                } else {
                    val err = videoResult.exceptionOrNull()
                    if (err is AuthRejectedException) return Result.failure(err)
                    lastError = err?.message ?: lastError
                }
            }
        }
        return Result.failure(IllegalStateException(lastError))
    }

    /** Builds a Gemini Live clientContent turn carrying optional textbook JPEG pages + text prompt. */
    internal fun buildLiveMultimodalUserMessage(
        prompt: String,
        images: List<BedInputImage>,
    ): String {
        if (images.isEmpty()) return LiveProtocol.userTextMessage(prompt)
        val parts = JSONArray()
        images.forEachIndexed { idx, img ->
            parts.put(JSONObject().put("text", "${img.label} ${idx + 1}:"))
            parts.put(
                JSONObject().put(
                    "inlineData",
                    JSONObject()
                        .put("mimeType", img.mimeType.ifBlank { "image/jpeg" })
                        .put("data", Base64.getEncoder().encodeToString(img.bytes)),
                ),
            )
        }
        parts.put(JSONObject().put("text", prompt))
        val turn = JSONObject().put("role", "user").put("parts", parts)
        return JSONObject()
            .put("clientContent", JSONObject().put("turns", JSONArray().put(turn)).put("turnComplete", true))
            .toString()
    }

    private suspend fun callGeminiLive(
        client: OkHttpClient,
        apiKey: String,
        setupJson: String,
        prompt: String,
        images: List<BedInputImage> = emptyList(),
        timeoutMs: Long,
        sendImagesAsRealtimeVideo: Boolean = false,
    ): Result<String> {
        val result = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val done = AtomicBoolean(false)
                val promptSent = AtomicBoolean(false)
                val directText = StringBuilder()
                val transcriptText = StringBuilder()

                fun currentOutput(): String {
                    val direct = directText.toString().trim()
                    if (direct.isNotEmpty()) return direct
                    return transcriptText.toString().trim()
                }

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
                            handleLiveMessage(webSocket, text)
                        }

                        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                            handleLiveMessage(webSocket, bytes.utf8())
                        }

                        private fun handleLiveMessage(webSocket: WebSocket, raw: String) {
                            val json = runCatching { JSONObject(raw) }.getOrNull() ?: return
                            if (json.has("setupComplete") && promptSent.compareAndSet(false, true)) {
                                val sentOk = if (images.isNotEmpty() && sendImagesAsRealtimeVideo) {
                                    images.all { webSocket.send(LiveProtocol.videoMessage(it.bytes)) } &&
                                        webSocket.send(LiveProtocol.userTextMessage(prompt))
                                } else {
                                    webSocket.send(buildLiveMultimodalUserMessage(prompt, images))
                                }
                                if (!sentOk) {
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
                                if (chunk.isNotEmpty()) directText.append(chunk)
                            }
                            content.optJSONObject("outputTranscription")?.optString("text")
                                ?.takeIf { it.isNotEmpty() }
                                ?.let { transcriptText.append(it) }

                            if (content.optBoolean("turnComplete", false)) {
                                val text = currentOutput()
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
                            val text = currentOutput()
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
                                IllegalStateException("Gemini Live closed ($code): ${reason.ifBlank { "no output" }}")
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

    internal fun buildLiveAudioTranscriptionSetupMessage(model: String, temperature: Double): String {
        val generation = JSONObject()
            .put("responseModalities", JSONArray().put("AUDIO"))
            .put("temperature", temperature)
        val body = JSONObject()
            .put("model", "models/$model")
            .put("generationConfig", generation)
            .put("outputAudioTranscription", JSONObject())
            .put(
                "systemInstruction",
                JSONObject().put(
                    "parts",
                    JSONArray().put(
                        JSONObject().put("text", "Output ONLY valid JSON matching the user's exact schema with no extra commentary before or after the JSON object."),
                    ),
                ),
            )
        return JSONObject().put("setup", body).toString()
    }

    private fun isValidJsonObject(raw: String): Boolean =
        runCatching { JSONObject(stripJsonFence(raw)) }.isSuccess

    private class AuthRejectedException(message: String) : IllegalStateException(message)
}
