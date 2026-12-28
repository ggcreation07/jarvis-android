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

@Composable
internal fun BedSectionsView(
    lesson: BedLessonPlan,
    onCopy: (label: String, text: String) -> Unit,
) {
    val lang = lesson.request.language
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        BedSection.entries.forEach { sec ->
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
    var gridMode by remember(lesson.id) { mutableStateOf(false) }
    val headers = when (lesson.request.language.code) {
        "mr" -> listOf("अध्यापन मुद्दे", "शिक्षक कृती", "विद्यार्थी कृती", "शैक्षणिक साहित्य", "अपेक्षित अध्ययन निष्पत्ती")
        "hi" -> listOf("शिक्षण बिंदु", "शिक्षक गतिविधि", "छात्र गतिविधि", "शिक्षण सामग्री", "अपेक्षित अधिगम प्रतिफल")
        else -> listOf("Teaching Point", "Teacher Activity", "Student Activity", "Teaching Material", "Expected Outcome")
    }

    val tableCopyText = remember(lesson) {
        buildString {
            appendLine(headers.joinToString(" | "))
            appendLine("------------------------------------------------------------")
            lesson.activityTable.forEachIndexed { i, r ->
                appendLine("${i + 1}. ${r.teachingPoint} | ${r.teacherActivity} | ${r.studentActivity} | ${r.teachingAid} | ${r.expectedOutcome}")
            }
        }.trim()
    }

    Section("Teaching Activity Table (${lesson.activityTable.size} rows)") {
        FlowRow(
            Modifier.fillMaxWidth().padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FilterChip(
                selected = !gridMode,
                onClick = { gridMode = false },
                label = { Text("Card View") },
                modifier = Modifier.testTag("bed_table_card_mode"),
            )
            FilterChip(
                selected = gridMode,
                onClick = { gridMode = true },
                label = { Text("5-Column Table") },
                modifier = Modifier.testTag("bed_table_grid_mode"),
            )
            OutlinedButton(
                onClick = { onCopy("Teaching Activity Table", tableCopyText) },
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
                        .padding(vertical = 8.dp),
                ) {
                    headers.forEachIndexed { idx, h ->
                        Text(
                            h,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.width(if (idx == 1 || idx == 2) 200.dp else 150.dp).padding(horizontal = 8.dp),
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
                            .padding(vertical = 8.dp),
                    ) {
                        val cells = listOf(row.teachingPoint, row.teacherActivity, row.studentActivity, row.teachingAid, row.expectedOutcome)
                        cells.forEachIndexed { cIdx, cell ->
                            Text(
                                cell,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.width(if (cIdx == 1 || cIdx == 2) 200.dp else 150.dp).padding(horizontal = 8.dp),
                            )
                        }
                    }
                }
            }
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
                    BedLabeledBlock(headers[4], row.expectedOutcome)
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
