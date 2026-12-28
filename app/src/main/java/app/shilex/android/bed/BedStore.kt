package app.shilex.android.bed

import android.content.Context
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class BedSnapshot(
    val lessons: List<BedLessonPlan> = emptyList(),
    val selectedLessonId: String? = null,
    val isGenerating: Boolean = false,
    val statusText: String = "",
    val errorText: String = "",
) {
    val selectedLesson: BedLessonPlan?
        get() = lessons.firstOrNull { it.id == selectedLessonId } ?: lessons.firstOrNull()
}

/** Field selector for each image generation workflow checklist item. */
enum class BedChecklistField { PROMPT_COPIED, IMAGE_GENERATED, IMAGE_SAVED, INSERTED }

/**
 * Isolated app-private persistence for generated B.Ed. lesson plans (`filesDir/bed_lessons/lessons.json`).
 * Keeps the active plan available across app restarts and injects concise context into Gemini Live.
 */
class BedStore private constructor(private val file: File) {
    private val lock = Any()
    private val _snapshot = MutableStateFlow(loadFromDisk())
    val snapshot: StateFlow<BedSnapshot> = _snapshot.asStateFlow()

    fun current(): BedSnapshot = _snapshot.value

    fun selectedLesson(): BedLessonPlan? = _snapshot.value.selectedLesson

    fun saveLesson(lesson: BedLessonPlan, select: Boolean = true) {
        synchronized(lock) {
            val prev = _snapshot.value
            val updated = (listOf(lesson) + prev.lessons.filterNot { it.id == lesson.id }).take(MAX_LESSONS)
            val next = prev.copy(
                lessons = updated,
                selectedLessonId = if (select) lesson.id else prev.selectedLessonId,
                isGenerating = false,
                errorText = "",
            )
            _snapshot.value = next
            persistLocked(next)
        }
    }

    fun selectLesson(lessonId: String) {
        synchronized(lock) {
            val prev = _snapshot.value
            if (prev.lessons.none { it.id == lessonId }) return
            val next = prev.copy(selectedLessonId = lessonId, errorText = "")
            _snapshot.value = next
            persistLocked(next)
        }
    }

    fun deleteLesson(lessonId: String) {
        synchronized(lock) {
            val prev = _snapshot.value
            val remaining = prev.lessons.filterNot { it.id == lessonId }
            val nextSelected = if (prev.selectedLessonId == lessonId) remaining.firstOrNull()?.id else prev.selectedLessonId
            val next = prev.copy(lessons = remaining, selectedLessonId = nextSelected)
            _snapshot.value = next
            persistLocked(next)
        }
    }

    fun toggleChecklist(lessonId: String, imageId: String, field: BedChecklistField, forceValue: Boolean? = null) {
        synchronized(lock) {
            val prev = _snapshot.value
            val updated = prev.lessons.map { lesson ->
                if (lesson.id != lessonId) return@map lesson
                lesson.copy(
                    imagePrompts = lesson.imagePrompts.map { img ->
                        if (img.id != imageId) return@map img
                        val c = img.checklist
                        val nextChecklist = when (field) {
                            BedChecklistField.PROMPT_COPIED -> c.copy(promptCopied = forceValue ?: !c.promptCopied)
                            BedChecklistField.IMAGE_GENERATED -> c.copy(imageGenerated = forceValue ?: !c.imageGenerated)
                            BedChecklistField.IMAGE_SAVED -> c.copy(imageSaved = forceValue ?: !c.imageSaved)
                            BedChecklistField.INSERTED -> c.copy(insertedInSection = forceValue ?: !c.insertedInSection)
                        }
                        img.copy(checklist = nextChecklist)
                    },
                    updatedAtMs = System.currentTimeMillis(),
                )
            }
            val next = prev.copy(lessons = updated)
            _snapshot.value = next
            persistLocked(next)
        }
    }

    fun setGenerating(active: Boolean, status: String = "") {
        _snapshot.value = _snapshot.value.copy(
            isGenerating = active,
            statusText = status,
            errorText = if (active) "" else _snapshot.value.errorText,
        )
    }

    fun setStatus(message: String) {
        _snapshot.value = _snapshot.value.copy(statusText = message, errorText = "")
    }

    fun setError(message: String) {
        _snapshot.value = _snapshot.value.copy(isGenerating = false, errorText = message)
    }

    fun clearFeedback() {
        _snapshot.value = _snapshot.value.copy(statusText = "", errorText = "")
    }

    /** Compact prompt summary injected into Gemini Live so follow-up voice edits know the active lesson. */
    fun buildPromptContext(maxChars: Int = 900): String {
        val snap = _snapshot.value
        val active = snap.selectedLesson ?: return ""
        return buildString {
            appendLine("Active B.Ed. Lesson Plan (${snap.lessons.size} saved):")
            appendLine("- Class: ${active.request.className}, Subject: ${active.request.subject}, Topic: ${active.displayTitle}")
            appendLine("- Language: ${active.request.language.englishName} (${active.request.language.nativeName}), Duration: ${active.request.durationMinutes} min")
            appendLine("- Activity rows: ${active.activityTable.size}, Image prompts: ${active.imagePrompts.size}, Script ready: ${!active.teachingScript.isEmpty()}")
            if (active.editHistory.isNotEmpty()) {
                appendLine("- Recent edits: ${active.editHistory.takeLast(3).joinToString("; ")}")
            }
            append("Use bed_edit_lesson to update individual sections or convert language without regenerating from scratch when possible.")
        }.take(maxChars)
    }

    private fun loadFromDisk(): BedSnapshot {
        if (!file.exists()) return BedSnapshot()
        return runCatching {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val arr = root.optJSONArray("lessons") ?: JSONArray()
            val list = (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let(BedLessonPlan::fromJson)
            }
            BedSnapshot(
                lessons = list,
                selectedLessonId = root.optString("selectedLessonId").takeIf { it.isNotBlank() } ?: list.firstOrNull()?.id,
            )
        }.getOrDefault(BedSnapshot())
    }

    private fun persistLocked(snapshot: BedSnapshot) {
        runCatching {
            file.parentFile?.mkdirs()
            val root = JSONObject()
                .put("selectedLessonId", snapshot.selectedLessonId.orEmpty())
                .put("lessons", JSONArray().apply { snapshot.lessons.forEach { put(it.toJson()) } })
            file.writeText(root.toString(), Charsets.UTF_8)
        }
    }

    companion object {
        private const val MAX_LESSONS = 40
        @Volatile private var instance: BedStore? = null

        fun get(context: Context): BedStore = instance ?: synchronized(this) {
            instance ?: BedStore(
                File(context.applicationContext.filesDir, "bed_lessons/lessons.json"),
            ).also { instance = it }
        }
    }
}
