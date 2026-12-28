package app.shilex.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.shilex.android.bed.BedChecklistField
import app.shilex.android.bed.BedLessonPlan
import app.shilex.android.bed.BedSection

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BedSectionsView(
    lesson: BedLessonPlan,
    onCopy: (label: String, text: String) -> Unit,
) {
    val lang = lesson.request.language
    var showFullBed by remember(lesson.id) { mutableStateOf(false) }

    val coreSections = listOf(
        BedSection.PREVIOUS_KNOWLEDGE,
        BedSection.LEARNING_OUTCOMES,
        BedSection.TEACHING_METHODS,
        BedSection.TEACHING_POINTS,
    )
    val coreKeys = remember { coreSections.map { it.key }.toSet() }
    val remainingSections = remember { BedSection.entries.filterNot { it.key in coreKeys } }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // 1. Clean Tachan Header Card (matches Class / Unit / Lesson layout)
        Column(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
                .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f), RoundedCornerShape(14.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "Lesson Plan – ${lesson.request.subject.ifBlank { lesson.request.language.nativeName }}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    if (lesson.request.className.isNotBlank()) {
                        Text(
                            "Class: ${lesson.request.className}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                    if (lesson.effectiveUnitName.isNotBlank()) {
                        Text(
                            "Unit: ${lesson.effectiveUnitName}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                    if (lesson.displayTitle.isNotBlank()) {
                        Text(
                            "Lesson: ${lesson.displayTitle}",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
                OutlinedButton(
                    onClick = { onCopy("Tachan Lesson Plan", lesson.toTachanText()) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("bed_copy_tachan_button"),
                ) { Text("Copy") }
            }
        }

        // 2. Core 4 Crisp Sections (1. Previous Knowledge .. 4. Teaching Points)
        coreSections.forEachIndexed { idx, sec ->
            val body = lesson.sections[sec.key].orEmpty().trim()
            if (body.isBlank()) return@forEachIndexed
            Section("${idx + 1}. ${sec.shortTitle(lang)}") {
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        sec.englishTitle,
                        style = MaterialTheme.typography.labelMedium,
                        color = Accent,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = { onCopy(sec.englishTitle, "${idx + 1}. ${sec.shortTitle(lang)}\n$body") },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("bed_copy_sec_${sec.key}"),
                    ) { Text("Copy") }
                }
                Text(
                    body,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(bottom = 10.dp),
                )
            }
        }

        // 3. Inline Horizontally Scrollable 5-Column Activity Table
        if (lesson.activityTable.isNotEmpty()) {
            BedInlineFiveColumnTable(lesson = lesson, onCopy = onCopy)
        }

        // 4. Key Words / Vocabulary
        if (lesson.keyWords.isNotEmpty()) {
            Section(lesson.keyWordsHeading()) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "${lesson.keyWords.size} key words",
                        style = MaterialTheme.typography.labelMedium,
                        color = Muted,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = {
                            onCopy(
                                "Key Words",
                                "${lesson.keyWordsHeading()}\n${lesson.keyWords.joinToString(", ")}",
                            )
                        },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("bed_copy_keywords"),
                    ) { Text("Copy") }
                }
                FlowRow(
                    Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    lesson.keyWords.forEach { word ->
                        Pill(word, Accent)
                    }
                }
            }
        }

        // 5. Solved Textbook Exercises / Complete the Sentences
        if (lesson.solvedExercises.isNotEmpty()) {
            Section(lesson.exercisesHeading()) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Textbook answers",
                        style = MaterialTheme.typography.labelMedium,
                        color = Muted,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = {
                            val text = lesson.solvedExercises.mapIndexed { i, ex -> "${i + 1}. $ex" }
                                .joinToString("\n")
                            onCopy("Exercise Answers", "${lesson.exercisesHeading()}\n$text")
                        },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("bed_copy_exercises"),
                    ) { Text("Copy") }
                }
                Column(
                    Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    lesson.solvedExercises.forEachIndexed { idx, ex ->
                        val clean = ex.trim()
                        val display = if (clean.startsWith("${idx + 1}.") || clean.startsWith("${idx + 1})")) {
                            clean
                        } else {
                            "${idx + 1}. $clean"
                        }
                        Text(display, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }

        // 6. Quick Ready-to-Copy Blackboard Writing Card
        if (lesson.effectiveBlackboardWriting.isNotBlank()) {
            BedBlackboardWritingCard(
                text = lesson.effectiveBlackboardWriting,
                onCopy = onCopy,
            )
        }

        // 7. Full 22 B.Ed. Notebook Sections (collapsible so Tachan stays clean & scannable)
        OutlinedButton(
            onClick = { showFullBed = !showFullBed },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("bed_toggle_full_sections"),
        ) {
            Text(if (showFullBed) "Hide Full B.Ed. Sections" else "Show All 22 B.Ed. Notebook Sections")
        }

        if (showFullBed) {
            remainingSections.forEach { sec ->
                val body = lesson.sections[sec.key].orEmpty()
                val showIntroQa = sec == BedSection.INTRODUCTION_QA && lesson.introQa.isNotEmpty()
                val showEvalQa = sec == BedSection.EVALUATION_QA && lesson.evaluationQa.isNotEmpty()
                if (body.isBlank() && !showIntroQa && !showEvalQa) return@forEach

                Section("${sec.number}. ${sec.title(lang)}") {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            sec.shortTitle(lang),
                            style = MaterialTheme.typography.titleSmall,
                            color = Accent,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = { onCopy(sec.englishTitle, lesson.sectionCopyText(sec)) },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("bed_copy_sec_${sec.key}"),
                        ) { Text("Copy") }
                    }
                    if (body.isNotBlank() && !showIntroQa && !showEvalQa) {
                        Text(
                            body,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(bottom = 10.dp),
                        )
                    }
                    if (showIntroQa) {
                        lesson.introQa.forEachIndexed { idx, qa ->
                            BedQaCard(index = idx + 1, question = qa.question, answer = qa.expectedAnswer)
                        }
                        Spacer(Modifier.height(6.dp))
                    }
                    if (showEvalQa) {
                        lesson.evaluationQa.forEachIndexed { idx, qa ->
                            BedQaCard(index = idx + 1, question = qa.question, answer = qa.expectedAnswer)
                        }
                        Spacer(Modifier.height(6.dp))
                    }
                }
            }
        }
    }
}

private fun activityHeadersFor(langCode: String): List<String> = when (langCode) {
    "mr" -> listOf("आशय (Content)", "शिक्षक कृती", "विद्यार्थी कृती", "शैक्षणिक साहित्य", "मूल्यमापन")
    "hi" -> listOf("विषय-वस्तु", "शिक्षक गतिविधि", "छात्र गतिविधि", "शिक्षण सामग्री", "मूल्यांकन")
    else -> listOf("Content", "Teacher's Activity", "Student's Activity", "Material Used", "Evaluation")
}

@Composable
private fun BedInlineFiveColumnTable(
    lesson: BedLessonPlan,
    onCopy: (label: String, text: String) -> Unit,
) {
    val headers = activityHeadersFor(lesson.request.language.code)
    val copyText = remember(lesson) {
        buildString {
            appendLine(headers.joinToString(" | "))
            appendLine("------------------------------------------------------------")
            lesson.activityTable.forEach { r ->
                appendLine("${r.teachingPoint} | ${r.teacherActivity} | ${r.studentActivity} | ${r.teachingAid} | ${r.effectiveEvaluation}")
            }
        }.trim()
    }
    Section("5. Content – Teacher's Activity – Student's Activity") {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Swipe sideways for Material & Evaluation →",
                style = MaterialTheme.typography.labelSmall,
                color = Muted,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = { onCopy("Lesson Plan Table", copyText) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("bed_copy_inline_table"),
            ) { Text("Copy Table") }
        }
        BedFiveColumnGrid(headers = headers, lesson = lesson)
    }
}

@Composable
private fun BedFiveColumnGrid(
    headers: List<String>,
    lesson: BedLessonPlan,
) {
    val hScroll = rememberScrollState()
    Column(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(hScroll)
            .padding(bottom = 10.dp),
    ) {
        Row(
            Modifier
                .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp))
                .padding(vertical = 10.dp),
        ) {
            headers.forEachIndexed { idx, h ->
                Text(
                    h,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.width(if (idx == 1 || idx == 2) 190.dp else 145.dp).padding(horizontal = 8.dp),
                )
            }
        }
        lesson.activityTable.forEachIndexed { rIdx, row ->
            Row(
                Modifier
                    .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
                    .background(
                        if (rIdx % 2 == 0) MaterialTheme.colorScheme.surfaceContainer else MaterialTheme.colorScheme.background,
                    )
                    .padding(vertical = 10.dp),
            ) {
                val cells = listOf(
                    row.teachingPoint,
                    row.teacherActivity,
                    row.studentActivity,
                    row.teachingAid,
                    row.effectiveEvaluation,
                )
                cells.forEachIndexed { cIdx, cell ->
                    Text(
                        cell,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = if (cIdx == 0) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier.width(if (cIdx == 1 || cIdx == 2) 190.dp else 145.dp).padding(horizontal = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun BedBlackboardWritingCard(
    text: String,
    onCopy: (label: String, text: String) -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(androidx.compose.ui.graphics.Color(0xFF1B3A2D), RoundedCornerShape(14.dp))
            .border(2.dp, androidx.compose.ui.graphics.Color(0xFF6B4F2A), RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Blackboard Writing (फळालेखन)",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = androidx.compose.ui.graphics.Color(0xFFF3F6F1),
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                onClick = { onCopy("Blackboard Writing", text) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("bed_copy_blackboard_writing"),
            ) {
                Text("Copy", color = androidx.compose.ui.graphics.Color(0xFFF3F6F1))
            }
        }
        HorizontalDivider(color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.2f))
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = androidx.compose.ui.graphics.Color(0xFFF6F9F4),
        )
    }
}

@Composable
private fun BedQaCard(index: Int, question: String, answer: String) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(10.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text("Q$index: $question", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        Text("Expected: $answer", style = MaterialTheme.typography.bodySmall, color = Muted)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BedActivityTableView(
    lesson: BedLessonPlan,
    onCopy: (label: String, text: String) -> Unit,
) {
    // Default to clean horizontally-scrollable 5-Column Table view (ChatGPT-style).
    var gridMode by remember(lesson.id) { mutableStateOf(true) }
    val headers = activityHeadersFor(lesson.request.language.code)

    val tableCopyText = remember(lesson) {
        buildString {
            appendLine(headers.joinToString(" | "))
            appendLine("------------------------------------------------------------")
            lesson.activityTable.forEachIndexed { i, r ->
                appendLine("${i + 1}. ${r.teachingPoint} | ${r.teacherActivity} | ${r.studentActivity} | ${r.teachingAid} | ${r.effectiveEvaluation}")
            }
        }.trim()
    }

    Section("Lesson Plan Table (${lesson.activityTable.size} rows)") {
        FlowRow(
            Modifier.fillMaxWidth().padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FilterChip(
                selected = gridMode,
                onClick = { gridMode = true },
                label = { Text("5-Column Table") },
                modifier = Modifier.testTag("bed_table_grid_mode"),
            )
            FilterChip(
                selected = !gridMode,
                onClick = { gridMode = false },
                label = { Text("Card View") },
                modifier = Modifier.testTag("bed_table_card_mode"),
            )
            OutlinedButton(
                onClick = { onCopy("Lesson Plan Table", tableCopyText) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("bed_copy_activity_table"),
            ) { Text("Copy Table") }
        }

        if (lesson.activityTable.isEmpty()) {
            Text(
                "No teaching activity table rows yet. Use the edit bar below and ask 'Add teaching activity table rows'.",
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
                modifier = Modifier.padding(vertical = 10.dp),
            )
            return@Section
        }

        if (gridMode) {
            Text(
                "Swipe sideways to view all 5 columns →",
                style = MaterialTheme.typography.labelSmall,
                color = Muted,
                modifier = Modifier.padding(bottom = 6.dp),
            )
            BedFiveColumnGrid(headers = headers, lesson = lesson)
        } else {
            lesson.activityTable.forEachIndexed { idx, row ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp)
                        .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(12.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        "${idx + 1}. ${headers[0]}: ${row.teachingPoint}",
                        style = MaterialTheme.typography.titleSmall,
                        color = Accent,
                    )
                    BedLabeledBlock(headers[1], row.teacherActivity)
                    BedLabeledBlock(headers[2], row.studentActivity)
                    BedLabeledBlock(headers[3], row.teachingAid)
                    BedLabeledBlock(headers[4], row.effectiveEvaluation)
                }
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
internal fun BedScriptView(
    lesson: BedLessonPlan,
    onCopy: (label: String, text: String) -> Unit,
) {
    val parts = lesson.teachingScript.parts()
    val fullScript = remember(lesson) {
        parts.filter { it.third.isNotBlank() }.joinToString("\n\n") { "${it.second}\n${it.third}" }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Complete Classroom Teaching Script", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            OutlinedButton(
                onClick = { onCopy("Teaching Script", fullScript) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("bed_copy_full_script"),
            ) { Text("Copy Script") }
        }
        parts.forEach { (key, heading, body) ->
            if (body.isBlank()) return@forEach
            Section(heading) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.weight(1f))
                    TextButton(
                        onClick = { onCopy(heading, "$heading\n$body") },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("bed_copy_script_$key"),
                    ) { Text("Copy") }
                }
                Text(body, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 10.dp))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BedImagesView(
    lesson: BedLessonPlan,
    onCopyPrompt: (imageId: String, title: String, promptText: String) -> Unit,
    onToggleChecklist: (imageId: String, field: BedChecklistField) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Section("Image Generation Workflow") {
            Text(
                "1. Open required Image Prompt below.\n" +
                    "2. Tap 'Copy Prompt' (marks checklist automatically).\n" +
                    "3. Open Google Gemini app.\n" +
                    "4. Paste prompt & generate pencil-sketch notebook image.\n" +
                    "5. Save image to your phone.\n" +
                    "6. Follow Image Placement Guide below & paste under the exact heading.",
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        }

        if (lesson.imagePrompts.isEmpty()) {
            Section("Educational Diagrams") {
                Text(
                    "No image prompts yet. Type 'Suggest educational diagrams and Gemini prompts' in the edit bar below.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                    modifier = Modifier.padding(vertical = 10.dp),
                )
            }
            return@Column
        }

        lesson.imagePrompts.forEach { img ->
            Section("IMAGE ${img.index}: ${img.title}") {
                FlowRow(
                    Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Pill(img.orientation, Accent)
                    Pill(img.suggestedSize, Muted)
                    Pill("${img.checklist.completedCount()}/4 Done", if (img.checklist.completedCount() == 4) Accent else Warning)
                }
                Spacer(Modifier.height(4.dp))
                BedLabeledBlock("Purpose", img.purpose)
                BedLabeledBlock("Teaching Point", img.teachingPoint)
                BedLabeledBlock("Exact Section in Lesson Plan", img.sectionName)
                BedLabeledBlock("Place Under Heading", img.placeUnderHeading)
                BedLabeledBlock("How Teacher Explains in Class", img.howTeacherExplains)
                BedLabeledBlock("What Students Learn", img.whatStudentsLearn)

                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
                Text("Google Gemini Image Prompt (Notebook Pencil Sketch)", style = MaterialTheme.typography.labelLarge)
                Text(
                    img.promptText,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp)
                        .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(10.dp))
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                        .padding(10.dp),
                )
                Button(
                    onClick = { onCopyPrompt(img.id, "IMAGE ${img.index} Prompt", img.promptText) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("bed_copy_image_prompt_${img.index}"),
                ) { Text("Copy Prompt") }

                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
                Text("Progress Checklist", style = MaterialTheme.typography.labelLarge)
                BedCheckRow("Prompt copied", img.checklist.promptCopied) {
                    onToggleChecklist(img.id, BedChecklistField.PROMPT_COPIED)
                }
                BedCheckRow("Image generated", img.checklist.imageGenerated) {
                    onToggleChecklist(img.id, BedChecklistField.IMAGE_GENERATED)
                }
                BedCheckRow("Image saved", img.checklist.imageSaved) {
                    onToggleChecklist(img.id, BedChecklistField.IMAGE_SAVED)
                }
                BedCheckRow("Inserted in correct section", img.checklist.insertedInSection) {
                    onToggleChecklist(img.id, BedChecklistField.INSERTED)
                }
            }
        }
    }
}

@Composable
private fun BedCheckRow(label: String, checked: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = { onToggle() })
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun BedBlackboardView(
    lesson: BedLessonPlan,
    onCopy: (label: String, text: String) -> Unit,
) {
    val g = lesson.blackboardGuide
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (lesson.effectiveBlackboardWriting.isNotBlank()) {
            BedBlackboardWritingCard(
                text = lesson.effectiveBlackboardWriting,
                onCopy = onCopy,
            )
        }
        Section("Step-by-Step Blackboard Drawing Guide") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Classroom-friendly guide", style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.weight(1f))
                OutlinedButton(
                    onClick = { onCopy("Blackboard Guide", g.toCopyText()) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("bed_copy_blackboard_guide"),
                ) { Text("Copy Guide") }
            }
            Spacer(Modifier.height(6.dp))
            BedLabeledBlock("1. Where to Start", g.whereToStart)
            BedLabeledBlock("2. Shapes & Objects", g.shapesAndObjects)
            BedLabeledBlock("3. Labels Placement", g.labelsPlacement)
            BedLabeledBlock("4. Arrows & Connections", g.arrowsAndConnections)
            BedLabeledBlock("5. How to Explain While Drawing", g.explanationSteps)
            BedLabeledBlock("6. Final Blackboard Presentation", g.finalPresentation)
            Spacer(Modifier.height(6.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BedSavedLessonsView(
    lessons: List<BedLessonPlan>,
    selectedId: String?,
    onSelect: (String) -> Unit,
    onCopyAll: (BedLessonPlan) -> Unit,
    onDelete: (String) -> Unit,
) {
    if (lessons.isEmpty()) {
        Section("Saved Lesson Plans") {
            Text(
                "No saved B.Ed. lesson plans yet. Generate your first lesson above!",
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
                modifier = Modifier.padding(vertical = 12.dp),
            )
        }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        lessons.forEach { lesson ->
            val active = lesson.id == selectedId
            Section(if (active) "Active Lesson" else null) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(lesson.displayTitle, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            "${lesson.request.className} · ${lesson.request.subject} · ${lesson.request.durationMinutes} min",
                            style = MaterialTheme.typography.bodySmall,
                            color = Muted,
                        )
                    }
                    Pill(lesson.request.language.nativeName, if (active) Accent else Muted)
                }
                FlowRow(
                    Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = { onSelect(lesson.id) },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("bed_open_saved_${lesson.id.take(6)}"),
                    ) { Text("Open") }
                    OutlinedButton(
                        onClick = { onCopyAll(lesson) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("Copy Full") }
                    TextButton(
                        onClick = { onDelete(lesson.id) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }
}

@Composable
private fun BedLabeledBlock(label: String, value: String) {
    if (value.isBlank()) return
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = Accent, fontWeight = FontWeight.SemiBold)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}
