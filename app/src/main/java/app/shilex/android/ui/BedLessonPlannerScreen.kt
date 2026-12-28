package app.shilex.android.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import android.graphics.BitmapFactory
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.shilex.android.bed.BedChecklistField
import app.shilex.android.bed.BedLanguage
import app.shilex.android.bed.BedLessonGenerator
import app.shilex.android.bed.BedNavigator
import app.shilex.android.bed.BedRequest
import app.shilex.android.bed.BedStore
import app.shilex.android.bed.BedTab
import app.shilex.android.data.KeyVault
import app.shilex.android.media.AttachmentKind
import app.shilex.android.media.ChatAttachment
import app.shilex.android.media.ChatAttachmentProcessor
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/**
 * Full-screen B.Ed. Lesson Planner & Smart Teaching Assistant.
 * Reuses Jarvis's existing Gemini API key (`KeyVault.GEMINI_KEY`) and integrates seamlessly
 * with Gemini Live voice tools (`BedTools`).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BedLessonPlannerScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val store = remember { BedStore.get(context) }
    val snap by store.snapshot.collectAsStateWithLifecycle()
    val activeTab by BedNavigator.activeTab.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val http = remember {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    val activeLesson = snap.selectedLesson
    var showGenerator by remember(activeLesson == null) { mutableStateOf(activeLesson == null) }
    var feedback by remember { mutableStateOf("") }

    // Generator form state
    var className by remember { mutableStateOf("") }
    var subject by remember { mutableStateOf("") }
    var unitName by remember { mutableStateOf("") }
    var topic by remember { mutableStateOf("") }
    var languageChoice by remember { mutableStateOf<BedLanguage?>(null) } // null = auto
    var durationText by remember { mutableStateOf("35") }
    var ageGroup by remember { mutableStateOf("") }
    var teachingMethod by remember { mutableStateOf("") }
    var collegeFormat by remember { mutableStateOf("") }
    var extraInstructions by remember { mutableStateOf("") }
    var showMoreOptions by remember { mutableStateOf(false) }
    var textbookPhotos by remember { mutableStateOf<List<ChatAttachment>>(emptyList()) }

    val pickTextbookPages = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 4),
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            val added = mutableListOf<ChatAttachment>()
            for (uri in uris) {
                ChatAttachmentProcessor.importUri(context, uri).onSuccess { item ->
                    if (item.kind == AttachmentKind.Photo) added += item
                }
            }
            if (added.isNotEmpty()) {
                textbookPhotos = (textbookPhotos + added).take(4)
                feedback = "Added ${added.size} textbook page photo(s)."
            } else {
                store.setError("Could not load selected photo(s).")
            }
        }
    }

    // Interactive edit bar state
    var editInstruction by remember { mutableStateOf("") }

    val copyWithFeedback: (String, String) -> Unit = { label, text ->
        copyToClipboard(context, label, text)
        feedback = "Copied $label!"
    }

    val runGenerate: () -> Unit = {
        val reqLang = languageChoice ?: BedLanguage.detect("$className $subject $unitName $topic $extraInstructions")
        val req = BedRequest(
            className = className.trim(),
            subject = subject.trim(),
            topic = topic.trim(),
            language = reqLang,
            durationMinutes = durationText.toIntOrNull()?.coerceIn(10, 120) ?: 35,
            ageGroup = ageGroup.trim(),
            teachingMethod = teachingMethod.trim(),
            collegeFormat = collegeFormat.trim(),
            additionalInstructions = extraInstructions.trim(),
            unitName = unitName.trim(),
            hasTextbookImages = textbookPhotos.isNotEmpty(),
        )
        val missing = req.missingEssentialFields()
        if (missing.isNotEmpty()) {
            store.setError("Attach textbook page photo(s) OR fill: ${missing.joinToString(", ")}.")
        } else {
            val apiKey = KeyVault(context).read(KeyVault.GEMINI_KEY).orEmpty()
            val inputImages = textbookPhotos.mapIndexedNotNull { idx, item ->
                val bytes = runCatching { File(item.localPath).readBytes() }.getOrNull()
                    ?.takeIf { it.isNotEmpty() } ?: return@mapIndexedNotNull null
                BedLessonGenerator.BedInputImage(
                    bytes = bytes,
                    mimeType = item.mimeType.ifBlank { "image/jpeg" },
                    label = "Textbook Page ${idx + 1}",
                )
            }
            scope.launch {
                val msg = if (inputImages.isNotEmpty()) {
                    "Reading ${inputImages.size} textbook page(s) with Gemini Live..."
                } else {
                    "Creating ${reqLang.nativeName} Lesson Plan (Tachan) for ${req.className} ${req.subject}..."
                }
                store.setGenerating(true, msg)
                BedLessonGenerator.generateFullLesson(http, apiKey, req, images = inputImages).fold(
                    onSuccess = { lesson ->
                        store.saveLesson(lesson, select = true)
                        showGenerator = false
                        BedNavigator.selectTab(BedTab.LessonPlan)
                        feedback = "Ready: ${lesson.displayTitle} (${lesson.request.language.nativeName})"
                    },
                    onFailure = { err ->
                        store.setError(err.message ?: "Failed to generate lesson plan.")
                    },
                )
            }
        }
    }

    val runEdit: (String, String, BedLanguage?) -> Unit = { rawInstr, targetSection, targetLang ->
        val lesson = activeLesson
        val clean = rawInstr.trim()
        if (lesson != null && clean.isNotEmpty()) {
            val apiKey = KeyVault(context).read(KeyVault.GEMINI_KEY).orEmpty()
            scope.launch {
                store.setGenerating(true, "Updating lesson plan: ${clean.take(60)}...")
                BedLessonGenerator.editLesson(http, apiKey, lesson, clean, targetSection, targetLang).fold(
                    onSuccess = { updated ->
                        store.saveLesson(updated, select = true)
                        editInstruction = ""
                        if (targetSection == "blackboard_writing") {
                            BedNavigator.selectTab(BedTab.Blackboard)
                        }
                        feedback = "Updated '${updated.displayTitle}'!"
                    },
                    onFailure = { err ->
                        store.setError(err.message ?: "Could not edit lesson plan.")
                    },
                )
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .safeDrawingPadding(),
        ) {
            // Top bar
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("bed_back_button"),
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
                Column(Modifier.weight(1f)) {
                    Text("B.Ed. Lesson Planner", style = MaterialTheme.typography.titleLarge)
                    Text(
                        activeLesson?.let {
                            "${it.request.className} · ${it.request.subject} · ${it.displayTitle} (${it.request.language.nativeName})"
                        } ?: "Marathi · Hindi · English Smart Teaching Assistant",
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                    )
                }
                TextButton(
                    onClick = { showGenerator = !showGenerator },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("bed_toggle_generator_button"),
                ) { Text(if (showGenerator && activeLesson != null) "Close" else "+ New") }
                if (activeLesson != null) {
                    TextButton(
                        onClick = { copyWithFeedback("Full Lesson Plan", activeLesson.toNotebookText()) },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("bed_copy_all_button"),
                    ) { Text("Copy All") }
                }
            }

            // Tab strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BedTab.entries.forEach { tab ->
                    FilterChip(
                        selected = activeTab == tab,
                        onClick = { BedNavigator.selectTab(tab) },
                        label = {
                            Text(if (tab == BedTab.Saved) "Saved (${snap.lessons.size})" else tab.label)
                        },
                        modifier = Modifier.testTag("bed_tab_${tab.name.lowercase()}"),
                    )
                }
            }

            // Live generation / error / copy feedback strip
            if (snap.isGenerating) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(10.dp))
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(snap.statusText.ifBlank { "Working..." }, style = MaterialTheme.typography.bodySmall)
                }
            } else if (snap.errorText.isNotBlank()) {
                Text(
                    snap.errorText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            } else if (feedback.isNotBlank()) {
                Text(
                    feedback,
                    style = MaterialTheme.typography.bodySmall,
                    color = Accent,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }

            // Scrollable main content
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                AnimatedVisibility(visible = showGenerator || activeLesson == null) {
                    Section("Create Dynamic B.Ed. Lesson Plan") {
                        Text(
                            "Attach textbook page photo(s) OR enter Class, Subject & Lesson — powered by Gemini Live.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Muted,
                            modifier = Modifier.padding(top = 6.dp, bottom = 6.dp),
                        )
                        // Zero-permission Android Photo Picker for textbook pages
                        OutlinedButton(
                            enabled = !snap.isGenerating && textbookPhotos.size < 4,
                            onClick = {
                                pickTextbookPages.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                )
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("bed_attach_textbook_button"),
                        ) {
                            Icon(AttachPhotoIcon, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (textbookPhotos.isEmpty()) "Attach Textbook Page Photos (Optional)"
                                else "Add More Pages (${textbookPhotos.size}/4)",
                            )
                        }
                        if (textbookPhotos.isNotEmpty()) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                textbookPhotos.forEach { photo ->
                                    val bmp = remember(photo.localPath) {
                                        runCatching { BitmapFactory.decodeFile(photo.localPath) }.getOrNull()
                                    }
                                    Box(modifier = Modifier.size(width = 92.dp, height = 108.dp)) {
                                        if (bmp != null) {
                                            Image(
                                                bitmap = bmp.asImageBitmap(),
                                                contentDescription = photo.displayName,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp)),
                                            )
                                        }
                                        IconButton(
                                            onClick = {
                                                ChatAttachmentProcessor.removeLocalFiles(photo)
                                                textbookPhotos = textbookPhotos.filterNot { it.id == photo.id }
                                            },
                                            modifier = Modifier.align(Alignment.TopEnd).testTag("bed_remove_photo_${photo.id.take(6)}"),
                                        ) {
                                            Box(
                                                Modifier
                                                    .size(24.dp)
                                                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f), RoundedCornerShape(12.dp)),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Icon(
                                                    Icons.Filled.Close,
                                                    contentDescription = "Remove page photo",
                                                    modifier = Modifier.size(16.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        FlowRow(
                            Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            listOf(
                                Triple("Class 4", "Marathi", "काळ") to BedLanguage.MARATHI,
                                Triple("Class 5", "Mathematics", "Fractions") to BedLanguage.ENGLISH,
                                Triple("Class 2", "English", "4.1 Read a Book") to BedLanguage.ENGLISH,
                                Triple("Class 6", "Hindi", "संज्ञा") to BedLanguage.HINDI,
                                Triple("Class 7", "Science", "Water Cycle") to BedLanguage.ENGLISH,
                            ).forEach { (triple, lang) ->
                                FilterChip(
                                    selected = false,
                                    onClick = {
                                        className = triple.first
                                        subject = triple.second
                                        topic = triple.third
                                        languageChoice = lang
                                    },
                                    label = { Text("${triple.first} · ${triple.third}") },
                                )
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = className,
                                onValueChange = { className = it },
                                singleLine = true,
                                label = { Text(if (textbookPhotos.isNotEmpty()) "Class (auto)" else "Class / Grade") },
                                modifier = Modifier.weight(1f).testTag("bed_input_class"),
                            )
                            OutlinedTextField(
                                value = subject,
                                onValueChange = { subject = it },
                                singleLine = true,
                                label = { Text(if (textbookPhotos.isNotEmpty()) "Subject (auto)" else "Subject") },
                                modifier = Modifier.weight(1f).testTag("bed_input_subject"),
                            )
                        }
                        Row(
                            Modifier.fillMaxWidth().padding(top = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedTextField(
                                value = unitName,
                                onValueChange = { unitName = it },
                                singleLine = true,
                                label = { Text("Unit (optional)") },
                                modifier = Modifier.weight(0.45f).testTag("bed_input_unit"),
                            )
                            OutlinedTextField(
                                value = topic,
                                onValueChange = { topic = it },
                                singleLine = true,
                                label = { Text(if (textbookPhotos.isNotEmpty()) "Lesson (auto)" else "Lesson / Topic") },
                                modifier = Modifier.weight(0.55f).testTag("bed_input_topic"),
                            )
                        }
                        FlowRow(
                            Modifier.fillMaxWidth().padding(vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            listOf(null to "Auto", BedLanguage.MARATHI to "मराठी", BedLanguage.HINDI to "हिन्दी", BedLanguage.ENGLISH to "English")
                                .forEach { (lang, label) ->
                                    FilterChip(
                                        selected = languageChoice == lang,
                                        onClick = { languageChoice = lang },
                                        label = { Text(label) },
                                        modifier = Modifier.testTag("bed_lang_${lang?.code ?: "auto"}"),
                                    )
                                }
                        }
                        TextButton(
                            onClick = { showMoreOptions = !showMoreOptions },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(if (showMoreOptions) "Hide Extra Details" else "More Details (Duration, Method, College Format)") }
                        AnimatedVisibility(visible = showMoreOptions) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = durationText,
                                        onValueChange = { durationText = it.filter(Char::isDigit).take(3) },
                                        singleLine = true,
                                        label = { Text("Duration (min)") },
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        modifier = Modifier.weight(1f),
                                    )
                                    OutlinedTextField(
                                        value = ageGroup,
                                        onValueChange = { ageGroup = it },
                                        singleLine = true,
                                        label = { Text("Age Group") },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                OutlinedTextField(
                                    value = teachingMethod,
                                    onValueChange = { teachingMethod = it },
                                    singleLine = true,
                                    label = { Text("Teaching Method (optional)") },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                OutlinedTextField(
                                    value = collegeFormat,
                                    onValueChange = { collegeFormat = it },
                                    label = { Text("College-Specific Format (optional)") },
                                    minLines = 2,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                OutlinedTextField(
                                    value = extraInstructions,
                                    onValueChange = { extraInstructions = it },
                                    label = { Text("Additional Instructions (optional)") },
                                    minLines = 2,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                        Button(
                            enabled = !snap.isGenerating,
                            onClick = runGenerate,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).heightIn(min = 48.dp).testTag("bed_generate_button"),
                        ) {
                            Text(
                                when {
                                    snap.isGenerating -> "Generating with Gemini Live..."
                                    textbookPhotos.isNotEmpty() -> "Generate Lesson Plan from ${textbookPhotos.size} Page(s)"
                                    else -> "Generate Lesson Plan (Tachan)"
                                },
                            )
                        }
                    }
                }

                if (activeTab == BedTab.Saved) {
                    BedSavedLessonsView(
                        lessons = snap.lessons,
                        selectedId = snap.selectedLessonId,
                        onSelect = { id ->
                            store.selectLesson(id)
                            showGenerator = false
                            BedNavigator.selectTab(BedTab.LessonPlan)
                        },
                        onCopyAll = { l -> copyWithFeedback(l.displayTitle, l.toNotebookText()) },
                        onDelete = { id -> store.deleteLesson(id) },
                    )
                } else if (activeLesson != null) {
                    when (activeTab) {
                        BedTab.LessonPlan -> BedSectionsView(activeLesson, copyWithFeedback)
                        BedTab.ActivityTable -> BedActivityTableView(activeLesson, copyWithFeedback)
                        BedTab.Script -> BedScriptView(activeLesson, copyWithFeedback)
                        BedTab.Images -> BedImagesView(
                            lesson = activeLesson,
                            onCopyPrompt = { imageId, title, prompt ->
                                copyWithFeedback(title, prompt)
                                store.toggleChecklist(activeLesson.id, imageId, BedChecklistField.PROMPT_COPIED, true)
                            },
                            onToggleChecklist = { imageId, field ->
                                store.toggleChecklist(activeLesson.id, imageId, field)
                            },
                        )
                        BedTab.Blackboard -> BedBlackboardView(activeLesson, copyWithFeedback)
                        BedTab.Saved -> Unit
                    }
                }

                Spacer(Modifier.height(12.dp))
            }

            // Sticky interactive edit bar when a lesson is active
            if (activeLesson != null && activeTab != BedTab.Saved) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .windowInsetsPadding(WindowInsets.navigationBars)
                        .imePadding()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        listOf(
                            Triple("Blackboard Writing", "Create crisp ready-to-copy Blackboard Writing points (numbered headings + bullet points) in blackboardSummary and blackboard_writing", "blackboard_writing") to null,
                            Triple("Detail Intro", "Make the introduction more detailed with daily-life examples", "introduction") to null,
                            Triple("More Activities", "Add more practical teacher and student activities with evaluation column", "activity_table") to null,
                            Triple("Change Q&A", "Replace previous knowledge and evaluation questions with better ones", "evaluation_qa") to null,
                            Triple("Add Diagrams", "Suggest 2 more accurate educational diagram prompts", "images") to null,
                            Triple("Simple Script", "Rewrite the teaching script in simpler classroom language", "teaching_script") to null,
                            Triple("→ मराठी", "Convert the entire lesson plan into accurate Marathi", "all") to BedLanguage.MARATHI,
                            Triple("→ हिन्दी", "Convert the entire lesson plan into accurate Hindi", "all") to BedLanguage.HINDI,
                            Triple("→ English", "Convert the entire lesson plan into accurate English", "all") to BedLanguage.ENGLISH,
                        ).forEach { (item, targetLang) ->
                            OutlinedButton(
                                enabled = !snap.isGenerating,
                                onClick = { runEdit(item.second, item.third, targetLang) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text(item.first, style = MaterialTheme.typography.labelMedium) }
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = editInstruction,
                            onValueChange = { editInstruction = it },
                            singleLine = true,
                            label = { Text("Edit active lesson (section or language)") },
                            modifier = Modifier.weight(1f).testTag("bed_edit_input"),
                        )
                        Button(
                            enabled = !snap.isGenerating && editInstruction.isNotBlank(),
                            onClick = { runEdit(editInstruction, "", null) },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("bed_apply_edit_button"),
                        ) { Text("Update") }
                    }
                }
            }
        }
    }
}
