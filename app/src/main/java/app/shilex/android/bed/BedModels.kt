package app.shilex.android.bed

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Supported teaching & lesson plan output languages. */
enum class BedLanguage(val code: String, val nativeName: String, val englishName: String) {
    MARATHI("mr", "मराठी", "Marathi"),
    HINDI("hi", "हिन्दी", "Hindi"),
    ENGLISH("en", "English", "English");

    companion object {
        fun fromCode(raw: String?): BedLanguage? {
            val clean = raw?.trim()?.lowercase().orEmpty()
            return when {
                clean in setOf("mr", "marathi", "मराठी") -> MARATHI
                clean in setOf("hi", "hindi", "हिन्दी", "हिंदी") -> HINDI
                clean in setOf("en", "english", "इंग्रजी", "अंग्रेजी") -> ENGLISH
                else -> null
            }
        }

        /** Detects Marathi, Hindi, or English naturally from the user's request text. */
        fun detect(text: String): BedLanguage {
            val clean = text.trim()
            if (clean.isEmpty()) return ENGLISH
            val lower = clean.lowercase()

            // Explicit language name always wins (avoid \b on Devanagari where Java regex treats marks as non-word chars).
            if (Regex("""\bmarathi\b""").containsMatchIn(lower) || clean.contains("मराठी")) return MARATHI
            if (Regex("""\bhindi\b""").containsMatchIn(lower) || clean.contains("हिन्दी") || clean.contains("हिंदी")) return HINDI
            if (Regex("""\benglish\b""").containsMatchIn(lower) || clean.contains("इंग्रजी") || clean.contains("अंग्रेजी")) return ENGLISH

            val marathiHints = listOf(
                "ळ", "पाठाचे", "काळ", "इयत्ता", "अध्यापन", "उद्दिष्टे", "अध्ययन", "विद्यार्थी",
                "फळालेखन", "शैक्षणिक", "स्वाध्याय", "मूल्यमापन", "गृहपाठ", "प्रस्तावना प्रश्न आणि",
                "आहे", "आहेत", "नाही", "करा", "सांगा", "द्या", "बदला", "करायचा", "मध्ये", "साठी",
            )
            val hindiHints = listOf(
                "कक्षा", "संज्ञा", "सर्वनाम", "विशेषण", "क्रिया", "गृहकार्य", "मूल्यांकन", "शिक्षण",
                "छात्र", "उद्देश्य", "प्रस्तावना प्रश्न और", "है", "हैं", "करें", "बनाओ", "लिखो",
                "बदलो", "जोड़ो", "के लिए", "में", "और",
            )

            val mrScore = marathiHints.count { clean.contains(it, ignoreCase = true) }
            val hiScore = hindiHints.count { clean.contains(it, ignoreCase = true) }
            val hasDevanagari = clean.any { it in '\u0900'..'\u097F' }

            return when {
                mrScore > hiScore -> MARATHI
                hiScore > mrScore -> HINDI
                hasDevanagari -> MARATHI
                else -> ENGLISH
            }
        }
    }
}

/** All 22 required academic B.Ed. lesson plan sections with language-aware headings. */
enum class BedSection(
    val number: Int,
    val key: String,
    val marathiTitle: String,
    val hindiTitle: String,
    val englishTitle: String,
) {
    LESSON_NAME(1, "lesson_name", "पाठाचे नाव", "पाठ का नाम", "Lesson Name"),
    GENERAL_INFO(2, "general_info", "सामान्य माहिती", "सामान्य जानकारी", "General Information"),
    GENERAL_OBJECTIVES(3, "general_objectives", "सामान्य उद्दिष्टे", "सामान्य उद्देश्य", "General Objectives"),
    SPECIFIC_OBJECTIVES(4, "specific_objectives", "विशिष्ट उद्दिष्टे", "विशिष्ट उद्देश्य", "Specific Objectives"),
    LEARNING_OUTCOMES(5, "learning_outcomes", "अध्ययन निष्पत्ती", "अधिगम प्रतिफल", "Learning Outcomes"),
    PREVIOUS_KNOWLEDGE(6, "previous_knowledge", "पूर्वज्ञान", "पूर्व ज्ञान", "Previous Knowledge"),
    INTRODUCTION(7, "introduction", "प्रस्तावना", "प्रस्तावना", "Introduction"),
    INTRODUCTION_QA(8, "introduction_qa", "प्रस्तावना प्रश्न आणि अपेक्षित उत्तरे", "प्रस्तावना प्रश्न और अपेक्षित उत्तर", "Introduction Questions & Expected Answers"),
    ANNOUNCEMENT(9, "announcement", "पाठाची घोषणा", "पाठ की घोषणा", "Announcement of Topic"),
    TEACHING_POINTS(10, "teaching_points", "अध्यापन मुद्दे", "शिक्षण बिंदु", "Teaching Points"),
    TEACHER_ACTIVITY(11, "teacher_activity", "शिक्षक कृती", "शिक्षक गतिविधि", "Teacher Activity"),
    STUDENT_ACTIVITY(12, "student_activity", "विद्यार्थी कृती", "छात्र गतिविधि", "Student Activity"),
    TEACHING_METHODS(13, "teaching_methods", "अध्यापन पद्धती", "शिक्षण विधियाँ", "Teaching Methods"),
    TEACHING_MATERIALS(14, "teaching_materials", "शैक्षणिक साहित्य", "शिक्षण अधिगम सामग्री", "Teaching Learning Materials"),
    TOPIC_EXPLANATION(15, "topic_explanation", "विषयाचे स्पष्टीकरण", "विषय की व्याख्या", "Topic Explanation"),
    EXAMPLES(16, "examples", "उदाहरणे", "उदाहरण", "Examples"),
    BLACKBOARD_WRITING(17, "blackboard_writing", "फळालेखन", "श्यामपट्ट कार्य", "Blackboard Writing"),
    EVALUATION(18, "evaluation", "मूल्यमापन", "मूल्यांकन", "Evaluation"),
    EVALUATION_QA(19, "evaluation_qa", "मूल्यमापन प्रश्न आणि अपेक्षित उत्तरे", "मूल्यांकन प्रश्न और अपेक्षित उत्तर", "Evaluation Questions & Expected Answers"),
    HOMEWORK(20, "homework", "गृहपाठ", "गृहकार्य", "Homework"),
    SELF_STUDY(21, "self_study", "स्वाध्याय", "स्वाध्याय", "Self-study"),
    TEACHER_REFLECTION(22, "teacher_reflection", "शिक्षकाचे निरीक्षण", "शिक्षक चिंतन", "Teacher Reflection");

    fun title(lang: BedLanguage): String = when (lang) {
        BedLanguage.MARATHI -> "$marathiTitle / $englishTitle"
        BedLanguage.HINDI -> "$hindiTitle / $englishTitle"
        BedLanguage.ENGLISH -> englishTitle
    }

    fun shortTitle(lang: BedLanguage): String = when (lang) {
        BedLanguage.MARATHI -> marathiTitle
        BedLanguage.HINDI -> hindiTitle
        BedLanguage.ENGLISH -> englishTitle
    }

    companion object {
        fun fromKey(raw: String?): BedSection? {
            val clean = raw?.trim()?.lowercase()?.replace(' ', '_')?.replace('-', '_').orEmpty()
            return entries.firstOrNull { it.key == clean || it.name.lowercase() == clean }
        }
    }
}

data class BedRequest(
    val className: String,
    val subject: String,
    val topic: String,
    val language: BedLanguage,
    val durationMinutes: Int = 35,
    val ageGroup: String = "",
    val teachingMethod: String = "",
    val collegeFormat: String = "",
    val additionalInstructions: String = "",
    val unitName: String = "",
    val hasTextbookImages: Boolean = false,
) {
    /** Returns missing essential fields so Jarvis can ask for clarification naturally. */
    fun missingEssentialFields(): List<String> {
        // When textbook page photos are attached, Gemini Live reads Class/Subject/Lesson from them.
        if (hasTextbookImages) return emptyList()
        return buildList {
            if (className.isBlank()) add("Class / Grade")
            if (subject.isBlank()) add("Subject")
            if (topic.isBlank()) add("Topic / Lesson")
        }
    }

    fun toJson(): JSONObject = JSONObject()
        .put("className", className)
        .put("subject", subject)
        .put("topic", topic)
        .put("language", language.code)
        .put("durationMinutes", durationMinutes)
        .put("ageGroup", ageGroup)
        .put("teachingMethod", teachingMethod)
        .put("collegeFormat", collegeFormat)
        .put("additionalInstructions", additionalInstructions)
        .put("unitName", unitName)
        .put("hasTextbookImages", hasTextbookImages)

    companion object {
        fun fromJson(obj: JSONObject): BedRequest = BedRequest(
            className = obj.optString("className").trim(),
            subject = obj.optString("subject").trim(),
            topic = obj.optString("topic").trim(),
            language = BedLanguage.fromCode(obj.optString("language")) ?: BedLanguage.ENGLISH,
            durationMinutes = obj.optInt("durationMinutes", 35).coerceIn(10, 120),
            ageGroup = obj.optString("ageGroup").trim(),
            teachingMethod = obj.optString("teachingMethod").trim(),
            collegeFormat = obj.optString("collegeFormat").trim(),
            additionalInstructions = obj.optString("additionalInstructions").trim(),
            unitName = obj.optString("unitName").trim(),
            hasTextbookImages = obj.optBoolean("hasTextbookImages", false),
        )
    }
}

data class BedQaPair(
    val question: String,
    val expectedAnswer: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("question", question)
        .put("expectedAnswer", expectedAnswer)

    companion object {
        fun fromJson(obj: JSONObject) = BedQaPair(
            question = obj.optString("question").trim(),
            expectedAnswer = obj.optString("expectedAnswer").trim(),
        )
    }
}

data class BedActivityRow(
    val teachingPoint: String,
    val teacherActivity: String,
    val studentActivity: String,
    val teachingAid: String,
    val expectedOutcome: String,
    val evaluation: String = "",
) {
    /** 5th column value: prefers concrete Evaluation check, falling back to expectedOutcome for older plans. */
    val effectiveEvaluation: String
        get() = evaluation.ifBlank { expectedOutcome }

    fun toJson(): JSONObject = JSONObject()
        .put("teachingPoint", teachingPoint)
        .put("teacherActivity", teacherActivity)
        .put("studentActivity", studentActivity)
        .put("teachingAid", teachingAid)
        .put("expectedOutcome", expectedOutcome)
        .put("evaluation", evaluation)

    companion object {
        fun fromJson(obj: JSONObject) = BedActivityRow(
            teachingPoint = obj.optString("teachingPoint").trim(),
            teacherActivity = obj.optString("teacherActivity").trim(),
            studentActivity = obj.optString("studentActivity").trim(),
            teachingAid = obj.optString("teachingAid").trim(),
            expectedOutcome = obj.optString("expectedOutcome").trim(),
            evaluation = obj.optString("evaluation").trim(),
        )
    }
}

data class BedTeachingScript(
    val opening: String = "",
    val previousKnowledgeTesting: String = "",
    val introduction: String = "",
    val mainTeaching: String = "",
    val assessment: String = "",
    val conclusion: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("opening", opening)
        .put("previousKnowledgeTesting", previousKnowledgeTesting)
        .put("introduction", introduction)
        .put("mainTeaching", mainTeaching)
        .put("assessment", assessment)
        .put("conclusion", conclusion)

    fun isEmpty(): Boolean =
        opening.isBlank() && previousKnowledgeTesting.isBlank() && introduction.isBlank() &&
            mainTeaching.isBlank() && assessment.isBlank() && conclusion.isBlank()

    fun parts(): List<Triple<String, String, String>> = listOf(
        Triple("opening", "A. Classroom Opening", opening),
        Triple("prev", "B. Previous Knowledge Testing", previousKnowledgeTesting),
        Triple("intro", "C. Introduction", introduction),
        Triple("main", "D. Main Teaching", mainTeaching),
        Triple("assessment", "E. Assessment", assessment),
        Triple("conclusion", "F. Conclusion", conclusion),
    )

    companion object {
        fun fromJson(obj: JSONObject?) = if (obj == null) BedTeachingScript() else BedTeachingScript(
            opening = obj.optString("opening").trim(),
            previousKnowledgeTesting = obj.optString("previousKnowledgeTesting").trim(),
            introduction = obj.optString("introduction").trim(),
            mainTeaching = obj.optString("mainTeaching").trim(),
            assessment = obj.optString("assessment").trim(),
            conclusion = obj.optString("conclusion").trim(),
        )
    }
}

data class BedImageChecklist(
    val promptCopied: Boolean = false,
    val imageGenerated: Boolean = false,
    val imageSaved: Boolean = false,
    val insertedInSection: Boolean = false,
) {
    fun completedCount(): Int = listOf(promptCopied, imageGenerated, imageSaved, insertedInSection).count { it }

    fun toJson(): JSONObject = JSONObject()
        .put("promptCopied", promptCopied)
        .put("imageGenerated", imageGenerated)
        .put("imageSaved", imageSaved)
        .put("insertedInSection", insertedInSection)

    companion object {
        fun fromJson(obj: JSONObject?) = if (obj == null) BedImageChecklist() else BedImageChecklist(
            promptCopied = obj.optBoolean("promptCopied", false),
            imageGenerated = obj.optBoolean("imageGenerated", false),
            imageSaved = obj.optBoolean("imageSaved", false),
            insertedInSection = obj.optBoolean("insertedInSection", false),
        )
    }
}

data class BedImagePrompt(
    val id: String = UUID.randomUUID().toString(),
    val index: Int,
    val title: String,
    val purpose: String,
    val teachingPoint: String,
    val sectionName: String,
    val placeUnderHeading: String,
    val suggestedSize: String,
    val howTeacherExplains: String,
    val whatStudentsLearn: String,
    val orientation: String = "Landscape",
    val promptText: String,
    val checklist: BedImageChecklist = BedImageChecklist(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("index", index)
        .put("title", title)
        .put("purpose", purpose)
        .put("teachingPoint", teachingPoint)
        .put("sectionName", sectionName)
        .put("placeUnderHeading", placeUnderHeading)
        .put("suggestedSize", suggestedSize)
        .put("howTeacherExplains", howTeacherExplains)
        .put("whatStudentsLearn", whatStudentsLearn)
        .put("orientation", orientation)
        .put("promptText", promptText)
        .put("checklist", checklist.toJson())

    companion object {
        fun fromJson(obj: JSONObject, fallbackIndex: Int) = BedImagePrompt(
            id = obj.optString("id").takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString(),
            index = obj.optInt("index", fallbackIndex).coerceAtLeast(1),
            title = obj.optString("title").trim(),
            purpose = obj.optString("purpose").trim(),
            teachingPoint = obj.optString("teachingPoint").trim(),
            sectionName = obj.optString("sectionName").trim(),
            placeUnderHeading = obj.optString("placeUnderHeading").trim(),
            suggestedSize = obj.optString("suggestedSize").trim().ifBlank { "Half notebook page" },
            howTeacherExplains = obj.optString("howTeacherExplains").trim(),
            whatStudentsLearn = obj.optString("whatStudentsLearn").trim(),
            orientation = obj.optString("orientation").trim().ifBlank { "Landscape" },
            promptText = obj.optString("promptText").trim(),
            checklist = BedImageChecklist.fromJson(obj.optJSONObject("checklist")),
        )
    }
}

data class BedBlackboardGuide(
    val whereToStart: String = "",
    val shapesAndObjects: String = "",
    val labelsPlacement: String = "",
    val arrowsAndConnections: String = "",
    val explanationSteps: String = "",
    val finalPresentation: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("whereToStart", whereToStart)
        .put("shapesAndObjects", shapesAndObjects)
        .put("labelsPlacement", labelsPlacement)
        .put("arrowsAndConnections", arrowsAndConnections)
        .put("explanationSteps", explanationSteps)
        .put("finalPresentation", finalPresentation)

    fun toCopyText(): String = buildString {
        appendLine("Blackboard Drawing Guide")
        if (whereToStart.isNotBlank()) appendLine("\n1. Where to Start:\n$whereToStart")
        if (shapesAndObjects.isNotBlank()) appendLine("\n2. Shapes & Objects:\n$shapesAndObjects")
        if (labelsPlacement.isNotBlank()) appendLine("\n3. Labels Placement:\n$labelsPlacement")
        if (arrowsAndConnections.isNotBlank()) appendLine("\n4. Arrows & Connections:\n$arrowsAndConnections")
        if (explanationSteps.isNotBlank()) appendLine("\n5. How to Explain:\n$explanationSteps")
        if (finalPresentation.isNotBlank()) appendLine("\n6. Final Blackboard Presentation:\n$finalPresentation")
    }.trim()

    companion object {
        fun fromJson(obj: JSONObject?) = if (obj == null) BedBlackboardGuide() else BedBlackboardGuide(
            whereToStart = obj.optString("whereToStart").trim(),
            shapesAndObjects = obj.optString("shapesAndObjects").trim(),
            labelsPlacement = obj.optString("labelsPlacement").trim(),
            arrowsAndConnections = obj.optString("arrowsAndConnections").trim(),
            explanationSteps = obj.optString("explanationSteps").trim(),
            finalPresentation = obj.optString("finalPresentation").trim(),
        )
    }
}

data class BedLessonPlan(
    val id: String = UUID.randomUUID().toString(),
    val request: BedRequest,
    val sections: Map<String, String>,
    val activityTable: List<BedActivityRow>,
    val introQa: List<BedQaPair>,
    val evaluationQa: List<BedQaPair>,
    val teachingScript: BedTeachingScript,
    val imagePrompts: List<BedImagePrompt>,
    val blackboardGuide: BedBlackboardGuide,
    val editHistory: List<String> = emptyList(),
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
    val unitName: String = "",
    val keyWords: List<String> = emptyList(),
    val solvedExercises: List<String> = emptyList(),
    val blackboardSummary: String = "",
) {
    val displayTitle: String
        get() = sections[BedSection.LESSON_NAME.key]?.lineSequence()?.firstOrNull()?.trim().orEmpty()
            .ifBlank { request.topic }

    val effectiveUnitName: String
        get() = unitName.ifBlank { request.unitName }

    val effectiveBlackboardWriting: String
        get() = blackboardSummary.ifBlank { sections[BedSection.BLACKBOARD_WRITING.key].orEmpty() }.trim()

    fun keyWordsHeading(): String = when (request.language) {
        BedLanguage.MARATHI -> "पाठातील महत्त्वाचे शब्द (Key Words):"
        BedLanguage.HINDI -> "पाठ के महत्वपूर्ण शब्द (Key Words):"
        BedLanguage.ENGLISH -> "Key Words / Vocabulary:"
    }

    fun exercisesHeading(): String = when (request.language) {
        BedLanguage.MARATHI -> "स्वाध्याय / वाक्य पूर्ण करा:"
        BedLanguage.HINDI -> "अभ्यास / वाक्य पूर्ण करें:"
        BedLanguage.ENGLISH -> "Complete the Sentences / Exercise Answers:"
    }

    fun sectionCopyText(section: BedSection): String = buildString {
        appendLine("${section.number}. ${section.title(request.language)}")
        val body = sections[section.key].orEmpty().trim()
        if (body.isNotBlank()) appendLine(body)
        if (section == BedSection.INTRODUCTION_QA && introQa.isNotEmpty()) {
            introQa.forEachIndexed { i, qa ->
                appendLine("Q${i + 1}: ${qa.question}")
                appendLine("A${i + 1}: ${qa.expectedAnswer}")
            }
        }
        if (section == BedSection.EVALUATION_QA && evaluationQa.isNotEmpty()) {
            evaluationQa.forEachIndexed { i, qa ->
                appendLine("Q${i + 1}: ${qa.question}")
                appendLine("A${i + 1}: ${qa.expectedAnswer}")
            }
        }
    }.trim()

    /** Returns the clean ChatGPT-style Tachan summary block (header, core 4 sections, table, key words, exercises, board writing). */
    fun toTachanText(): String = buildString {
        appendLine("Lesson Plan – ${request.subject.ifBlank { "Lesson" }}")
        if (request.className.isNotBlank()) appendLine("Class: ${request.className}")
        if (effectiveUnitName.isNotBlank()) appendLine("Unit: $effectiveUnitName")
        if (displayTitle.isNotBlank()) appendLine("Lesson: $displayTitle")
        appendLine()
        val core = listOf(
            BedSection.PREVIOUS_KNOWLEDGE,
            BedSection.LEARNING_OUTCOMES,
            BedSection.TEACHING_METHODS,
            BedSection.TEACHING_POINTS,
        )
        core.forEachIndexed { idx, sec ->
            val body = sections[sec.key].orEmpty().trim()
            if (body.isNotBlank()) {
                appendLine("${idx + 1}. ${sec.shortTitle(request.language)}")
                appendLine(body)
                appendLine()
            }
        }
        if (activityTable.isNotEmpty()) {
            appendLine("Content | Teacher's Activity | Student's Activity | Material Used | Evaluation")
            appendLine("------------------------------------------------------------")
            activityTable.forEach { r ->
                appendLine("${r.teachingPoint} | ${r.teacherActivity} | ${r.studentActivity} | ${r.teachingAid} | ${r.effectiveEvaluation}")
            }
            appendLine()
        }
        if (keyWords.isNotEmpty()) {
            appendLine(keyWordsHeading())
            appendLine(keyWords.joinToString(", "))
            appendLine()
        }
        if (solvedExercises.isNotEmpty()) {
            appendLine(exercisesHeading())
            solvedExercises.forEachIndexed { i, ex ->
                val cleaned = ex.trim()
                if (cleaned.startsWith("${i + 1}.") || cleaned.startsWith("${i + 1})")) {
                    appendLine(cleaned)
                } else {
                    appendLine("${i + 1}. $cleaned")
                }
            }
            appendLine()
        }
        if (effectiveBlackboardWriting.isNotBlank()) {
            appendLine("Blackboard Writing:")
            appendLine(effectiveBlackboardWriting)
        }
    }.trim()

    fun toNotebookText(): String = buildString {
        appendLine("B.Ed. Lesson Plan — ${request.className} | ${request.subject} | ${request.topic} (${request.language.nativeName})")
        if (effectiveUnitName.isNotBlank()) appendLine("Unit: $effectiveUnitName")
        appendLine("============================================================")
        BedSection.entries.forEach { sec ->
            appendLine()
            appendLine(sectionCopyText(sec))
        }
        if (activityTable.isNotEmpty()) {
            appendLine()
            appendLine("Teaching Activity Table")
            appendLine("Content | Teacher's Activity | Student's Activity | Material Used | Evaluation")
            appendLine("------------------------------------------------------------")
            activityTable.forEachIndexed { i, row ->
                appendLine("[Row ${i + 1}] Content: ${row.teachingPoint}")
                appendLine("  Teacher's Activity: ${row.teacherActivity}")
                appendLine("  Student's Activity: ${row.studentActivity}")
                appendLine("  Material Used: ${row.teachingAid}")
                appendLine("  Evaluation: ${row.effectiveEvaluation}")
            }
        }
        if (keyWords.isNotEmpty()) {
            appendLine()
            appendLine(keyWordsHeading())
            appendLine(keyWords.joinToString(", "))
        }
        if (solvedExercises.isNotEmpty()) {
            appendLine()
            appendLine(exercisesHeading())
            solvedExercises.forEachIndexed { i, ex -> appendLine("${i + 1}. $ex") }
        }
        if (effectiveBlackboardWriting.isNotBlank()) {
            appendLine()
            appendLine("Blackboard Writing (Ready to Copy)")
            appendLine("------------------------------------------------------------")
            appendLine(effectiveBlackboardWriting)
        }
        if (!teachingScript.isEmpty()) {
            appendLine()
            appendLine("Classroom Teaching Script")
            appendLine("------------------------------------------------------------")
            teachingScript.parts().forEach { (_, heading, body) ->
                if (body.isNotBlank()) {
                    appendLine()
                    appendLine(heading)
                    appendLine(body)
                }
            }
        }
        if (imagePrompts.isNotEmpty()) {
            appendLine()
            appendLine("Educational Image Prompts & Placement Guide")
            appendLine("------------------------------------------------------------")
            imagePrompts.forEach { img ->
                appendLine()
                appendLine("IMAGE ${img.index}: ${img.title} (${img.orientation}, ${img.suggestedSize})")
                appendLine("Purpose: ${img.purpose}")
                appendLine("Teaching Point: ${img.teachingPoint}")
                appendLine("Section: ${img.sectionName} -> Under: ${img.placeUnderHeading}")
                appendLine("How to Explain: ${img.howTeacherExplains}")
                appendLine("What Students Learn: ${img.whatStudentsLearn}")
                appendLine("Gemini Prompt: ${img.promptText}")
            }
        }
        appendLine()
        appendLine(blackboardGuide.toCopyText())
    }.trim()

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("request", request.toJson())
        .put("sections", JSONObject().apply { sections.forEach { (k, v) -> put(k, v) } })
        .put("activityTable", JSONArray().apply { activityTable.forEach { put(it.toJson()) } })
        .put("introQa", JSONArray().apply { introQa.forEach { put(it.toJson()) } })
        .put("evaluationQa", JSONArray().apply { evaluationQa.forEach { put(it.toJson()) } })
        .put("teachingScript", teachingScript.toJson())
        .put("imagePrompts", JSONArray().apply { imagePrompts.forEach { put(it.toJson()) } })
        .put("blackboardGuide", blackboardGuide.toJson())
        .put("editHistory", JSONArray(editHistory))
        .put("createdAtMs", createdAtMs)
        .put("updatedAtMs", updatedAtMs)
        .put("unitName", unitName)
        .put("keyWords", JSONArray(keyWords))
        .put("solvedExercises", JSONArray(solvedExercises))
        .put("blackboardSummary", blackboardSummary)

    companion object {
        /** Returns true when a user prompt asks for a lesson plan / पाठ टाचण / blackboard writing. */
        fun isLessonPlanRequest(text: String): Boolean {
            val lower = text.trim().lowercase()
            if (lower.isEmpty()) return false
            val keywords = listOf(
                "tachan", "tachen", "taachan", "टाचण", "पाठ टाचण",
                "lesson plan", "पाठ योजना", "पाठ नियोजन", "b.ed", "bed plan",
                "blackboard writing", "blak bord writing", "blakboard", "फळालेखन", "श्यामपट्ट कार्य",
            )
            return keywords.any { lower.contains(it) }
        }

        fun fromJson(obj: JSONObject): BedLessonPlan {
            val secObj = obj.optJSONObject("sections") ?: JSONObject()
            val secMap = linkedMapOf<String, String>()
            BedSection.entries.forEach { sec ->
                val v = secObj.optString(sec.key).trim()
                if (v.isNotEmpty()) secMap[sec.key] = v
            }
            val tableArr = obj.optJSONArray("activityTable") ?: JSONArray()
            val table = (0 until tableArr.length()).mapNotNull { i ->
                tableArr.optJSONObject(i)?.let(BedActivityRow::fromJson)
            }
            val introArr = obj.optJSONArray("introQa") ?: JSONArray()
            val introQa = (0 until introArr.length()).mapNotNull { i ->
                introArr.optJSONObject(i)?.let(BedQaPair::fromJson)
            }
            val evalArr = obj.optJSONArray("evaluationQa") ?: JSONArray()
            val evalQa = (0 until evalArr.length()).mapNotNull { i ->
                evalArr.optJSONObject(i)?.let(BedQaPair::fromJson)
            }
            val imgArr = obj.optJSONArray("imagePrompts") ?: JSONArray()
            val images = (0 until imgArr.length()).mapNotNull { i ->
                imgArr.optJSONObject(i)?.let { BedImagePrompt.fromJson(it, i + 1) }
            }
            val histArr = obj.optJSONArray("editHistory") ?: JSONArray()
            val hist = (0 until histArr.length()).mapNotNull { i ->
                histArr.optString(i).takeIf { it.isNotBlank() }
            }
            val kwArr = obj.optJSONArray("keyWords") ?: JSONArray()
            val keyWords = (0 until kwArr.length()).mapNotNull { i ->
                kwArr.optString(i).trim().takeIf { it.isNotEmpty() }
            }
            val exArr = obj.optJSONArray("solvedExercises") ?: JSONArray()
            val solvedExercises = (0 until exArr.length()).mapNotNull { i ->
                exArr.optString(i).trim().takeIf { it.isNotEmpty() }
            }
            return BedLessonPlan(
                id = obj.optString("id").takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString(),
                request = BedRequest.fromJson(obj.optJSONObject("request") ?: JSONObject()),
                sections = secMap,
                activityTable = table,
                introQa = introQa,
                evaluationQa = evalQa,
                teachingScript = BedTeachingScript.fromJson(obj.optJSONObject("teachingScript")),
                imagePrompts = images,
                blackboardGuide = BedBlackboardGuide.fromJson(obj.optJSONObject("blackboardGuide")),
                editHistory = hist,
                createdAtMs = obj.optLong("createdAtMs", System.currentTimeMillis()),
                updatedAtMs = obj.optLong("updatedAtMs", System.currentTimeMillis()),
                unitName = obj.optString("unitName").trim(),
                keyWords = keyWords,
                solvedExercises = solvedExercises,
                blackboardSummary = obj.optString("blackboardSummary").trim(),
            )
        }
    }
}
