package app.shilex.android.tools

import app.shilex.android.bed.BedLanguage
import app.shilex.android.bed.BedLessonGenerator
import app.shilex.android.bed.BedNavigator
import app.shilex.android.bed.BedRequest
import app.shilex.android.bed.BedStore
import app.shilex.android.bed.BedTab
import app.shilex.android.data.KeyVault
import org.json.JSONObject

/**
 * Gemini Live voice/text tools for the B.Ed. Lesson Planner & Smart Teaching Assistant.
 * Reuses Jarvis's existing Gemini API key (`KeyVault.GEMINI_KEY`) and `ToolHost.http`.
 */
object BedTools {
    fun all(): List<PhoneTool> = listOf(
        OpenPlanner,
        GenerateLesson,
        EditLesson,
        LessonSummary,
    )

    private object OpenPlanner : PhoneTool {
        override val name = "bed_open_planner"

        override fun declaration() = Schema.function(
            name,
            "Opens the B.Ed. Lesson Planner & Smart Teaching Assistant screen on a specific tab.",
            Schema.string(
                "tab",
                "Which tab to show.",
                required = false,
                choices = listOf("lesson_plan", "activity_table", "script", "images", "blackboard", "saved"),
            ),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val tab = BedTab.fromName(args.text("tab"))
            BedNavigator.openDashboard(tab)
            return Results.done("Opened the B.Ed. Lesson Planner on the ${tab.label} tab.")
        }
    }

    private object GenerateLesson : PhoneTool {
        override val name = "bed_generate_lesson"

        override fun declaration() = Schema.function(
            name,
            "Generates a complete classroom-ready Lesson Plan / Tachan (पाठ टाचण) in Marathi, Hindi, or English via Gemini Live (Previous Knowledge, Learning Outcomes, Teaching Method, Teaching Points, 5-column Content | Teacher's Activity | Student's Activity | Material Used | Evaluation table, Key Words, Solved Exercises, ready-to-copy Blackboard Writing, all 22 B.Ed. sections, 6-part Teaching Script, Gemini image prompts, and Blackboard Drawing Guide). Asks naturally for clarification if Class, Subject, or Topic is missing.",
            Schema.string("class_name", "Class or grade (e.g. 2nd Standard, Class 4, इयत्ता ४ थी, कक्षा 6).", required = false),
            Schema.string("subject", "Subject (e.g. Marathi, Mathematics, Science, Hindi, English).", required = false),
            Schema.string("unit_name", "Unit name or number if mentioned (e.g. Unit Four).", required = false),
            Schema.string("topic", "Lesson / Chapter / Topic name (e.g. 4.1 Read a Book, काळ, Fractions).", required = false),
            Schema.string("language", "Lesson language: auto, mr (Marathi), hi (Hindi), or en (English).", required = false, choices = listOf("auto", "mr", "hi", "en")),
            Schema.integer("duration_minutes", "Teaching duration in minutes (default 35)."),
            Schema.string("age_group", "Student age group (optional)."),
            Schema.string("teaching_method", "Preferred teaching method (optional)."),
            Schema.string("college_format", "College-specific lesson format instructions (optional)."),
            Schema.string("additional_instructions", "Any extra requirements from the user (optional)."),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val className = args.text("class_name")
            val subject = args.text("subject")
            val unitName = args.text("unit_name")
            val topic = args.text("topic")
            val explicitLang = BedLanguage.fromCode(args.text("language").takeUnless { it.equals("auto", true) })
            val detectedLang = explicitLang ?: BedLanguage.detect("$className $subject $topic ${host.recentUserSpeech()}")

            val req = BedRequest(
                className = className,
                subject = subject,
                topic = topic,
                language = detectedLang,
                durationMinutes = args.optInt("duration_minutes", 35).takeIf { it in 10..120 } ?: 35,
                ageGroup = args.text("age_group"),
                teachingMethod = args.text("teaching_method"),
                collegeFormat = args.text("college_format"),
                additionalInstructions = args.text("additional_instructions"),
                unitName = unitName,
            )
            val missing = req.missingEssentialFields()
            if (missing.isNotEmpty()) {
                return Results.ask(
                    "Ask the user naturally for: ${missing.joinToString(", ")}. Also confirm teaching language if unclear.",
                    missing,
                )
            }

            val apiKey = KeyVault(host.context).read(KeyVault.GEMINI_KEY).orEmpty()
            val store = BedStore.get(host.context)
            BedNavigator.openDashboard(BedTab.LessonPlan)
            store.setGenerating(true, "Generating ${detectedLang.nativeName} B.Ed. lesson plan for ${req.className} ${req.subject}: ${req.topic}...")

            return BedLessonGenerator.generateFullLesson(host.http, apiKey, req).fold(
                onSuccess = { lesson ->
                    store.saveLesson(lesson, select = true)
                    store.setStatus("Ready: ${lesson.displayTitle} (${lesson.request.language.nativeName})")
                    Results.done(
                        "Generated and opened the complete ${lesson.request.language.englishName} B.Ed. lesson plan for " +
                            "${lesson.request.className} ${lesson.request.subject} — '${lesson.displayTitle}'. " +
                            "Includes ${lesson.sections.size} academic sections, ${lesson.activityTable.size} Teaching Activity Table rows, " +
                            "6-part Classroom Teaching Script, ${lesson.imagePrompts.size} Gemini image prompt(s) with Placement Guide, and Blackboard Drawing Guide. " +
                            "Give a short friendly summary and tell the user it is open on screen with Copy buttons (do NOT read the full lesson aloud).",
                    )
                },
                onFailure = { err ->
                    val msg = err.message ?: "Could not generate lesson plan."
                    store.setError(msg)
                    Results.failed("bed_generate_failed", msg)
                },
            )
        }
    }

    private object EditLesson : PhoneTool {
        override val name = "bed_edit_lesson"

        override fun declaration() = Schema.function(
            name,
            "Edits the active B.Ed. lesson plan / Tachan using conversation context — updates ONLY the requested section when possible (e.g. Introduction, Teaching Activities, Evaluation, Key Words, Solved Exercises, ready-to-copy Blackboard Writing / 'blak bord writing', Image Prompts, Teaching Script) or converts language (Marathi/Hindi/English).",
            Schema.string("instruction", "Exact change requested by the user.", required = true),
            Schema.string(
                "section",
                "Optional target section to focus on (e.g. introduction, previous_knowledge, teaching_points, evaluation, blackboard_writing, activity_table, teaching_script, images, all).",
                required = false,
            ),
            Schema.string("target_language", "Optional new language for full conversion.", required = false, choices = listOf("mr", "hi", "en")),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val store = BedStore.get(host.context)
            val existing = store.selectedLesson()
                ?: return Results.failed("no_lesson", "No active B.Ed. lesson plan yet. Generate one first with class, subject, and topic.")
            val instruction = args.text("instruction")
            if (instruction.isEmpty()) {
                return Results.failed("missing_instruction", "Tell me what change you want in the lesson plan.")
            }
            val section = args.text("section")
            val targetLang = BedLanguage.fromCode(args.text("target_language"))
            val apiKey = KeyVault(host.context).read(KeyVault.GEMINI_KEY).orEmpty()

            val targetTab = when (section.lowercase()) {
                "activity_table", "table", "activities" -> BedTab.ActivityTable
                "teaching_script", "script" -> BedTab.Script
                "images", "image_prompts", "diagrams" -> BedTab.Images
                "blackboard_writing", "blackboard", "board" -> BedTab.Blackboard
                else -> BedTab.LessonPlan
            }
            BedNavigator.openDashboard(targetTab)
            store.setGenerating(true, "Updating lesson plan: ${instruction.take(70)}...")

            return BedLessonGenerator.editLesson(host.http, apiKey, existing, instruction, section, targetLang).fold(
                onSuccess = { updated ->
                    store.saveLesson(updated, select = true)
                    store.setStatus("Updated: ${instruction.take(60)}")
                    Results.done(
                        "Updated '${updated.displayTitle}' (${updated.request.language.englishName}) based on '$instruction'. " +
                            "The updated ${targetTab.label} tab is open on screen. Summarize briefly what changed without reading all sections aloud.",
                    )
                },
                onFailure = { err ->
                    val msg = err.message ?: "Could not update lesson plan."
                    store.setError(msg)
                    Results.failed("bed_edit_failed", msg)
                },
            )
        }
    }

    private object LessonSummary : PhoneTool {
        override val name = "bed_lesson_summary"

        override fun declaration() = Schema.function(
            name,
            "Reads a summary of the active B.Ed. lesson plan or lists all saved B.Ed. lesson plans.",
            Schema.string("mode", "summary or list_saved", required = false, choices = listOf("summary", "list_saved")),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val store = BedStore.get(host.context)
            val snap = store.current()
            if (args.text("mode") == "list_saved") {
                if (snap.lessons.isEmpty()) return Results.done("No B.Ed. lesson plans saved yet.")
                val list = snap.lessons.take(10).joinToString("; ") { l ->
                    val mark = if (l.id == snap.selectedLessonId) " [active]" else ""
                    "${l.request.className} ${l.request.subject}: ${l.displayTitle} (${l.request.language.nativeName})$mark"
                }
                return Results.done("Saved B.Ed. lesson plans (${snap.lessons.size}): $list")
            }
            val ctx = store.buildPromptContext(1600)
            return Results.done(ctx.ifBlank { "No active B.Ed. lesson plan yet. Ask for class, subject, and topic to create one." })
        }
    }
}
