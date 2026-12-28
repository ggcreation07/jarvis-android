package app.shilex.android.bed

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BedLessonPlannerTest {

    @Test
    fun detectLanguageRecognizesMarathiHindiAndEnglish() {
        assertEquals(BedLanguage.MARATHI, BedLanguage.detect("Class 4, Marathi, Topic: काळ"))
        assertEquals(BedLanguage.MARATHI, BedLanguage.detect("इयत्ता ४ मराठी काळ"))
        assertEquals(BedLanguage.MARATHI, BedLanguage.detect("मराठी पाठ योजना तयार करा"))
        assertEquals(BedLanguage.MARATHI, BedLanguage.detect("इयत्ता ४ साठी काळ पाठाचे नियोजन द्या"))

        assertEquals(BedLanguage.HINDI, BedLanguage.detect("Class 6, Hindi, Topic: संज्ञा"))
        assertEquals(BedLanguage.HINDI, BedLanguage.detect("कक्षा 6 हिन्दी संज्ञा"))
        assertEquals(BedLanguage.HINDI, BedLanguage.detect("हिंदी में संज्ञा पर पाठ योजना बनाओ"))
        assertEquals(BedLanguage.HINDI, BedLanguage.detect("कक्षा ६ के लिए संज्ञा और उसके भेद समझाएं"))

        assertEquals(BedLanguage.ENGLISH, BedLanguage.detect("Class 5, Mathematics, Topic: Fractions"))
        assertEquals(BedLanguage.ENGLISH, BedLanguage.detect("Class 3, English, Topic: My Family"))
        assertEquals(BedLanguage.ENGLISH, BedLanguage.detect("Class 7, Science, Topic: Water Cycle"))
        assertEquals(BedLanguage.ENGLISH, BedLanguage.detect("इंग्रजी पाठ योजना बनवा"))
        assertEquals(BedLanguage.ENGLISH, BedLanguage.detect("अंग्रेजी में पाठ योजना बनाओ"))
        assertEquals(BedLanguage.ENGLISH, BedLanguage.detect(""))
    }

    @Test
    fun missingEssentialFieldsFlagsBlankClassSubjectAndTopic() {
        val allMissing = BedRequest(
            className = "",
            subject = "  ",
            topic = "",
            language = BedLanguage.ENGLISH,
        )
        assertEquals(
            listOf("Class / Grade", "Subject", "Topic / Lesson"),
            allMissing.missingEssentialFields(),
        )

        val missingTopic = allMissing.copy(className = "Class 7", subject = "Science")
        assertEquals(listOf("Topic / Lesson"), missingTopic.missingEssentialFields())

        val complete = missingTopic.copy(topic = "Water Cycle")
        assertTrue(complete.missingEssentialFields().isEmpty())
    }

    @Test
    fun buildGenerationPromptIncludesAll22SectionsScriptImagesBlackboardAndLanguageRules() {
        val req = BedRequest(
            className = "Class 7",
            subject = "Science",
            topic = "Water Cycle",
            language = BedLanguage.MARATHI,
            durationMinutes = 40,
            ageGroup = "12-13 years",
            teachingMethod = "Demonstration & Inquiry",
            collegeFormat = "Pune University B.Ed. Format",
            additionalInstructions = "Include a simple diagram-based group activity",
        )
        val prompt = BedLessonGenerator.buildGenerationPrompt(req)

        BedSection.entries.forEach { sec ->
            assertTrue("Prompt missing section key ${sec.key}", prompt.contains("\"${sec.key}\""))
        }
        assertTrue(prompt.contains("Marathi (मराठी) ONLY"))
        assertTrue(prompt.contains("Pune University B.Ed. Format"))
        assertTrue(prompt.contains("Include a simple diagram-based group activity"))
        assertTrue(prompt.contains("\"activityTable\""))
        assertTrue(prompt.contains("\"teachingPoint\""))
        assertTrue(prompt.contains("\"teacherActivity\""))
        assertTrue(prompt.contains("\"studentActivity\""))
        assertTrue(prompt.contains("\"teachingAid\""))
        assertTrue(prompt.contains("\"expectedOutcome\""))
        assertTrue(prompt.contains("\"teachingScript\""))
        assertTrue(prompt.contains("previousKnowledgeTesting"))
        assertTrue(prompt.contains("pencil sketch"))
        assertTrue(prompt.contains("hand-drawn notebook illustration"))
        assertTrue(prompt.contains("white notebook background"))
        assertTrue(prompt.contains("Do NOT invent page numbers"))
        assertTrue(prompt.contains("\"blackboardGuide\""))
    }

    @Test
    fun parseGeneratedLessonParsesMarkdownFencedJsonIntoCompletePlan() {
        val req = BedRequest(
            className = "Class 4",
            subject = "Marathi",
            topic = "काळ",
            language = BedLanguage.MARATHI,
            durationMinutes = 35,
        )
        val sectionsJson = BedSection.entries.joinToString(",") { sec ->
            "\"${sec.key}\": \"${sec.number} - ${sec.marathiTitle} सामग्री\""
        }
        val fencedJson = """
            ```json
            {
              "sections": { $sectionsJson },
              "introQa": [
                { "question": "काल तुम्ही शाळेत आला होता का?", "expectedAnswer": "होय, आम्ही आलो होतो." }
              ],
              "evaluationQa": [
                { "question": "काळाचे मुख्य तीन प्रकार कोणते?", "expectedAnswer": "वर्तमानकाळ, भूतकाळ, भविष्यकाळ." }
              ],
              "activityTable": [
                {
                  "teachingPoint": "काळाची ओळख",
                  "teacherActivity": "फळ्यावर तीन वाक्ये लिहून चर्चा करते.",
                  "studentActivity": "वाक्ये वाचून क्रिया केव्हा घडली ते सांगतात.",
                  "teachingAid": "फळा, फ्लॅशकार्ड",
                  "expectedOutcome": "विद्यार्थी काळाचा अर्थ सांगतात."
                }
              ],
              "teachingScript": {
                "opening": "सुप्रभात मुलांनो!",
                "previousKnowledgeTesting": "काल तुम्ही काय केले?",
                "introduction": "आज आपण वेळेची गंमत पाहणार आहोत.",
                "mainTeaching": "तीन वाक्य कार्ड दाखवून समजावते.",
                "assessment": "तोंडी प्रश्न विचारते.",
                "conclusion": "गृहपाठ फळ्यावरून लिहून घ्या."
              },
              "imagePrompts": [
                {
                  "index": 1,
                  "title": "काळाचे तीन प्रकार",
                  "purpose": "तीन काळांची तुलना समजण्यासाठी",
                  "teachingPoint": "काळाचे प्रकार",
                  "sectionName": "विषयाचे स्पष्टीकरण",
                  "placeUnderHeading": "काळाचे प्रकार",
                  "suggestedSize": "अर्धे वहीचे पान",
                  "howTeacherExplains": "डावीकडून उजवीकडे बाण दाखवून समजावते.",
                  "whatStudentsLearn": "भूत, वर्तमान व भविष्यकाळातील फरक.",
                  "orientation": "Landscape",
                  "promptText": "Simple pencil sketch hand-drawn notebook illustration with clean black outlines, white background, labels in Marathi: भूतकाळ, वर्तमानकाळ, भविष्यकाळ."
                }
              ],
              "blackboardGuide": {
                "whereToStart": "फळ्याच्या मध्यभागी वरून सुरुवात करा.",
                "shapesAndObjects": "तीन समांतर चौकोन काढा.",
                "labelsPlacement": "प्रत्येक चौकोनावर काळाचे नाव लिहा.",
                "arrowsAndConnections": "डावीकडून उजवीकडे बाण जोडा.",
                "explanationSteps": "प्रत्येक चौकोनाखाली एक उदाहरण लिहा.",
                "finalPresentation": "स्वच्छ व नीटनेटका फळा."
              }
            }
            ```
        """.trimIndent()

        val plan = BedLessonGenerator.parseGeneratedLesson(fencedJson, req)
        assertEquals(22, plan.sections.size)
        assertEquals(1, plan.introQa.size)
        assertEquals(1, plan.evaluationQa.size)
        assertEquals(1, plan.activityTable.size)
        assertFalse(plan.teachingScript.isEmpty())
        assertEquals("सुप्रभात मुलांनो!", plan.teachingScript.opening)
        assertEquals(1, plan.imagePrompts.size)
        assertEquals("काळाचे तीन प्रकार", plan.imagePrompts[0].title)
        assertEquals("फळ्याच्या मध्यभागी वरून सुरुवात करा.", plan.blackboardGuide.whereToStart)
    }

    @Test
    fun parseEditPatchPreservesUntouchedSectionsAndImageChecklistAndHandlesLanguageConversion() {
        val req = BedRequest(
            className = "Class 6",
            subject = "Hindi",
            topic = "संज्ञा",
            language = BedLanguage.HINDI,
        )
        val initial = BedLessonPlan(
            id = "lesson-1",
            request = req,
            sections = mapOf(
                BedSection.LESSON_NAME.key to "संज्ञा",
                BedSection.INTRODUCTION.key to "पुरानी प्रस्तावना",
                BedSection.HOMEWORK.key to "5 संज्ञा शब्द लिखो",
            ),
            activityTable = listOf(
                BedActivityRow("संज्ञा की परिभाषा", "उदाहरण बताती हैं", "ध्यान से सुनते हैं", "चार्ट", "परिभाषा समझेंगे"),
            ),
            introQa = listOf(BedQaPair("आपका नाम क्या है?", "मेरा नाम आरव है।")),
            evaluationQa = listOf(BedQaPair("संज्ञा किसे कहते हैं?", "नाम बताने वाले शब्द को।")),
            teachingScript = BedTeachingScript(opening = "नमस्ते बच्चों", mainTeaching = "मुख्य भाग"),
            imagePrompts = listOf(
                BedImagePrompt(
                    id = "img-1",
                    index = 1,
                    title = "संज्ञा वृक्ष",
                    purpose = "भेद दिखाना",
                    teachingPoint = "संज्ञा के प्रकार",
                    sectionName = "विषय की व्याख्या",
                    placeUnderHeading = "मुख्य प्रकार",
                    suggestedSize = "Half page",
                    howTeacherExplains = "शाखाएँ दिखाएँ",
                    whatStudentsLearn = "तीनों भेद",
                    orientation = "Portrait",
                    promptText = "Hand-drawn pencil sketch of noun tree in Hindi",
                    checklist = BedImageChecklist(promptCopied = true, imageGenerated = true),
                ),
            ),
            blackboardGuide = BedBlackboardGuide(whereToStart = "केंद्र से शुरू करें"),
        )

        val partialPatchJson = """
            {
              "sections": { "introduction": "नई रोचक प्रस्तावना — कक्षा में वस्तुओं के नाम पूछें" },
              "imagePrompts": [
                {
                  "index": 1,
                  "title": "संज्ञा वृक्ष (अपडेटेड)",
                  "purpose": "उदाहरण सहित भेद दिखाना",
                  "teachingPoint": "संज्ञा के प्रकार",
                  "sectionName": "विषय की व्याख्या",
                  "placeUnderHeading": "मुख्य प्रकार",
                  "suggestedSize": "Half page",
                  "howTeacherExplains": "शाखाओं पर उदाहरण जोड़ें",
                  "whatStudentsLearn": "भेद और उदाहरण",
                  "orientation": "Portrait",
                  "promptText": "Updated pencil sketch noun tree with Hindi labels"
                }
              ]
            }
        """.trimIndent()

        val patched = BedLessonGenerator.parseEditPatch(
            rawText = partialPatchJson,
            existing = initial,
            instruction = "Make introduction more engaging",
            targetLanguage = null,
        )
        assertEquals("नई रोचक प्रस्तावना — कक्षा में वस्तुओं के नाम पूछें", patched.sections[BedSection.INTRODUCTION.key])
        assertEquals("5 संज्ञा शब्द लिखो", patched.sections[BedSection.HOMEWORK.key])
        assertEquals("संज्ञा", patched.sections[BedSection.LESSON_NAME.key])
        assertEquals(BedLanguage.HINDI, patched.request.language)
        assertEquals("img-1", patched.imagePrompts[0].id)
        assertTrue(patched.imagePrompts[0].checklist.promptCopied)
        assertTrue(patched.imagePrompts[0].checklist.imageGenerated)
        assertFalse(patched.imagePrompts[0].checklist.imageSaved)
        assertEquals(1, patched.editHistory.size)

        val convertPrompt = BedLessonGenerator.buildEditPrompt(
            existing = patched,
            instruction = "Convert full plan to Marathi",
            targetSection = "",
            targetLanguage = BedLanguage.MARATHI,
        )
        assertTrue(convertPrompt.contains("FULL LANGUAGE CONVERSION"))
        assertTrue(convertPrompt.contains("Marathi (मराठी)"))

        val converted = BedLessonGenerator.parseEditPatch(
            rawText = """{ "sections": { "lesson_name": "नाम" } }""",
            existing = patched,
            instruction = "Convert full plan to Marathi",
            targetLanguage = BedLanguage.MARATHI,
        )
        assertEquals(BedLanguage.MARATHI, converted.request.language)
        assertEquals("नाम", converted.sections[BedSection.LESSON_NAME.key])
    }

    @Test
    fun lessonPlanJsonRoundTripFilePersistenceAndNotebookExportWorkCleanly() {
        val plan = BedLessonPlan(
            id = "rt-1",
            request = BedRequest("Class 5", "Mathematics", "Fractions", BedLanguage.ENGLISH, durationMinutes = 40),
            sections = mapOf(
                BedSection.LESSON_NAME.key to "Understanding Fractions",
                BedSection.HOMEWORK.key to "Shade 1/2, 1/3, and 1/4 in your notebook.",
            ),
            activityTable = listOf(
                BedActivityRow("Equal Parts", "Folds paper strip into 4 equal parts", "Observe and count parts", "Paper strip", "Identifies denominator"),
            ),
            introQa = listOf(BedQaPair("If you share 1 roti equally between 2 friends, how much does each get?", "Half (1/2)")),
            evaluationQa = listOf(BedQaPair("What does the bottom number represent?", "Total equal parts")),
            teachingScript = BedTeachingScript(opening = "Good morning class!", conclusion = "Let us revise."),
            imagePrompts = listOf(
                BedImagePrompt(
                    id = "frac-img-1",
                    index = 1,
                    title = "Fraction Strips",
                    purpose = "Compare 1/2, 1/3, 1/4",
                    teachingPoint = "Equal parts of a whole",
                    sectionName = "Topic Explanation",
                    placeUnderHeading = "Visualizing Equal Parts",
                    suggestedSize = "Half page",
                    howTeacherExplains = "Point to each strip row",
                    whatStudentsLearn = "Smaller denominator means larger share",
                    orientation = "Landscape",
                    promptText = "Hand-drawn pencil sketch of fraction strips on white background.",
                    checklist = BedImageChecklist(promptCopied = true, imageGenerated = false, imageSaved = true, insertedInSection = false),
                ),
            ),
            blackboardGuide = BedBlackboardGuide(
                whereToStart = "Top center",
                shapesAndObjects = "4 equal rectangles",
                labelsPlacement = "Label 1/2, 1/3, 1/4 beside strips",
                arrowsAndConnections = "Bracket showing 1 whole",
                explanationSteps = "Shade one part at a time",
                finalPresentation = "Clean fraction wall",
            ),
            editHistory = listOf("Added paper-folding activity"),
        )

        val tempFile = File.createTempFile("bed_lesson_test_", ".json")
        try {
            tempFile.writeText(plan.toJson().toString(), Charsets.UTF_8)
            val restored = BedLessonPlan.fromJson(JSONObject(tempFile.readText(Charsets.UTF_8)))
            assertEquals(plan.id, restored.id)
            assertEquals(plan.request, restored.request)
            assertEquals(plan.sections, restored.sections)
            assertEquals(plan.activityTable, restored.activityTable)
            assertEquals(plan.introQa, restored.introQa)
            assertEquals(plan.evaluationQa, restored.evaluationQa)
            assertEquals(plan.teachingScript, restored.teachingScript)
            assertEquals(plan.imagePrompts, restored.imagePrompts)
            assertEquals(2, restored.imagePrompts[0].checklist.completedCount())
            assertEquals(plan.blackboardGuide, restored.blackboardGuide)
            assertEquals(plan.editHistory, restored.editHistory)

            val notebook = restored.toNotebookText()
            assertTrue(notebook.contains("Understanding Fractions"))
            assertTrue(notebook.contains("Teaching Activity Table"))
            assertTrue(notebook.contains("Classroom Teaching Script"))
            assertTrue(notebook.contains("Gemini Prompt:"))
            assertTrue(notebook.contains("Blackboard Drawing Guide"))
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun navigatorOpensDashboardSwitchesTabsAndMapsAliases() {
        assertEquals(BedTab.ActivityTable, BedTab.fromName("table"))
        assertEquals(BedTab.Script, BedTab.fromName("teaching_script"))
        assertEquals(BedTab.Images, BedTab.fromName("image_prompts"))
        assertEquals(BedTab.Blackboard, BedTab.fromName("board"))
        assertEquals(BedTab.Saved, BedTab.fromName("history"))
        assertEquals(BedTab.LessonPlan, BedTab.fromName("unknown"))

        BedNavigator.openDashboard(BedTab.Images)
        assertTrue(BedNavigator.dashboardOpen.value)
        assertEquals(BedTab.Images, BedNavigator.activeTab.value)
        BedNavigator.selectTab(BedTab.Blackboard)
        assertEquals(BedTab.Blackboard, BedNavigator.activeTab.value)
        BedNavigator.closeDashboard()
        assertFalse(BedNavigator.dashboardOpen.value)
    }

    @Test
    fun modelCandidatesUsesGeminiLiveModelsOnly() {
        val candidates = BedLessonGenerator.getModelCandidates()
        assertTrue(candidates.isNotEmpty())
        assertTrue(candidates.all { it.contains("live", ignoreCase = true) })
        assertFalse(candidates.contains("gemini-2.0-flash"))
        assertFalse(candidates.contains("gemini-2.5-flash"))
        assertFalse(candidates.contains("gemini-flash-latest"))

        val liveModels = BedLessonGenerator.liveModelCandidates()
        assertEquals(liveModels, candidates)

        val textSetup = org.json.JSONObject(
            BedLessonGenerator.buildLiveTextSetupMessage(liveModels.first(), 0.35),
        ).getJSONObject("setup")
        assertEquals("models/${liveModels.first()}", textSetup.getString("model"))
        assertEquals(
            "TEXT",
            textSetup.getJSONObject("generationConfig").getJSONArray("responseModalities").getString(0),
        )

        val audioSetup = org.json.JSONObject(
            BedLessonGenerator.buildLiveAudioTranscriptionSetupMessage(liveModels.first(), 0.35),
        ).getJSONObject("setup")
        assertEquals("models/${liveModels.first()}", audioSetup.getString("model"))
        assertEquals(
            "AUDIO",
            audioSetup.getJSONObject("generationConfig").getJSONArray("responseModalities").getString(0),
        )
        assertTrue(audioSetup.has("outputAudioTranscription"))
    }

    @Test
    fun tachanFormatDetectionMultimodalPayloadAndParsingWorkCorrectly() {
        assertTrue(BedLessonPlan.isLessonPlanRequest("Tachan kadhun dhya english class 2nd"))
        assertTrue(BedLessonPlan.isLessonPlanRequest("पाठ टाचण तयार करा"))
        assertTrue(BedLessonPlan.isLessonPlanRequest("Blak bord writing"))
        assertTrue(BedLessonPlan.isLessonPlanRequest("blackboard writing de"))
        assertFalse(BedLessonPlan.isLessonPlanRequest("What is the weather today?"))

        // Photo-backed requests do not block on missing typed fields.
        val photoReq = BedRequest(
            className = "",
            subject = "",
            topic = "",
            language = BedLanguage.ENGLISH,
            hasTextbookImages = true,
        )
        assertTrue(photoReq.missingEssentialFields().isEmpty())

        val genPrompt = BedLessonGenerator.buildGenerationPrompt(photoReq, imageCount = 2)
        assertTrue(genPrompt.contains("TEXTBOOK PAGES ATTACHED (2 photo(s))"))
        assertTrue(genPrompt.contains("\"evaluation\""))
        assertTrue(genPrompt.contains("\"keyWords\""))
        assertTrue(genPrompt.contains("\"solvedExercises\""))
        assertTrue(genPrompt.contains("\"blackboardSummary\""))

        val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        val mmMsg = JSONObject(
            BedLessonGenerator.buildLiveMultimodalUserMessage(
                prompt = "Generate tachan",
                images = listOf(BedLessonGenerator.BedInputImage(fakeJpeg, "image/jpeg", "Textbook Page 1")),
            ),
        )
        val parts = mmMsg.getJSONObject("clientContent")
            .getJSONArray("turns")
            .getJSONObject(0)
            .getJSONArray("parts")
        assertTrue(parts.length() >= 3)
        assertEquals("image/jpeg", parts.getJSONObject(1).getJSONObject("inlineData").getString("mimeType"))

        val tachanJson = """
            {
              "meta": {
                "className": "2nd Standard",
                "subject": "English",
                "unitName": "Unit Four",
                "lessonTitle": "4.1 – Read a Book"
              },
              "sections": {
                "previous_knowledge": "1. Students know names of some books.\n2. Students can read simple words.",
                "learning_outcomes": "1. Students will identify types of books.",
                "teaching_methods": "1. Direct Method\n2. Demonstration Method",
                "teaching_points": "1. Types of books\n2. New words"
              },
              "activityTable": [
                {
                  "teachingPoint": "Look and say",
                  "teacherActivity": "Shows pictures of newspaper, magazine, comics.",
                  "studentActivity": "Observe and name the pictures.",
                  "teachingAid": "Picture cards",
                  "evaluation": "Ask students to name two types of books.",
                  "expectedOutcome": "Identifies pictures"
                }
              ],
              "keyWords": ["Riddles", "Paper", "Puzzles", "Writer", "Poet"],
              "solvedExercises": ["Bina brings a big blue bag."],
              "blackboardSummary": "1. Types of Books\n• Newspaper\n• Magazine\n\n2. New Words\n• Writer\n• Poet"
            }
        """.trimIndent()

        val plan = BedLessonGenerator.parseGeneratedLesson(tachanJson, photoReq)
        assertEquals("2nd Standard", plan.request.className)
        assertEquals("English", plan.request.subject)
        assertEquals("Unit Four", plan.effectiveUnitName)
        assertEquals("4.1 – Read a Book", plan.displayTitle)
        assertEquals("Ask students to name two types of books.", plan.activityTable[0].effectiveEvaluation)
        assertEquals(listOf("Riddles", "Paper", "Puzzles", "Writer", "Poet"), plan.keyWords)
        assertEquals(listOf("Bina brings a big blue bag."), plan.solvedExercises)
        assertTrue(plan.effectiveBlackboardWriting.contains("Types of Books"))

        val tachanText = plan.toTachanText()
        assertTrue(tachanText.contains("Lesson Plan – English"))
        assertTrue(tachanText.contains("Unit: Unit Four"))
        assertTrue(tachanText.contains("Content | Teacher's Activity | Student's Activity | Material Used | Evaluation"))
        assertTrue(tachanText.contains("Riddles, Paper, Puzzles, Writer, Poet"))
        assertTrue(tachanText.contains("Bina brings a big blue bag."))
        assertTrue(tachanText.contains("Blackboard Writing:"))

        // Round-trip & backwards compatibility (legacy JSON without new fields).
        val roundTripped = BedLessonPlan.fromJson(plan.toJson())
        assertEquals(plan.unitName, roundTripped.unitName)
        assertEquals(plan.keyWords, roundTripped.keyWords)
        assertEquals(plan.solvedExercises, roundTripped.solvedExercises)
        assertEquals(plan.blackboardSummary, roundTripped.blackboardSummary)

        val legacyRow = BedActivityRow.fromJson(
            JSONObject("""{"teachingPoint":"T","teacherActivity":"TA","studentActivity":"SA","teachingAid":"Aid","expectedOutcome":"Legacy outcome"}"""),
        )
        assertEquals("Legacy outcome", legacyRow.effectiveEvaluation)
    }
}
