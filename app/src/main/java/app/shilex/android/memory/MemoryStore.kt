package app.shilex.android.memory

import android.content.Context
import app.shilex.android.speaker.SpeakerMemoryScope
import org.json.JSONArray
import org.json.JSONObject

/**
 * Notes and routines in JARVIS's private storage on this phone. Never backed up or moved to
 * another device (see data_extraction_rules.xml); a note reaches Gemini only when recalled.
 */
class MemoryStore(context: Context) {
    private val prefs = context.getSharedPreferences("memory", Context.MODE_PRIVATE)

    fun notes(): List<Note> = array(NOTES).let { a ->
        (0 until a.length()).mapNotNull { i ->
            a.optJSONObject(i)?.let { Note(it.optString("t"), it.optLong("at"), it.optString("sid", "")) }
        }
    }

    fun notesForSpeaker(speakerId: String?, scope: SpeakerMemoryScope): List<Note> =
        MemoryRules.filterForSpeaker(notes(), speakerId, scope)

    fun addNote(text: String, speakerId: String = "") {
        val kept = (notes() + Note(text, System.currentTimeMillis(), speakerId)).takeLast(MemoryRules.MAX_NOTES)
        saveNotes(kept)
    }

    /** Removes the notes matching [query] (all of them for "all"); returns how many. */
    fun forget(query: String): Int {
        val all = notes()
        val gone = if (query.trim().equals("all", ignoreCase = true)) all else MemoryRules.find(query, all, limit = 1)
        if (gone.isNotEmpty()) saveNotes(all - gone.toSet())
        return gone.size
    }

    /** Removes notes matching [query] strictly within [speakerId]'s permitted [scope]. */
    fun forgetForSpeaker(query: String, speakerId: String?, scope: SpeakerMemoryScope): Int {
        if (scope == SpeakerMemoryScope.NONE) return 0
        val all = notes()
        val visible = MemoryRules.filterForSpeaker(all, speakerId, scope)
        val gone = if (query.trim().equals("all", ignoreCase = true)) {
            if (speakerId.isNullOrBlank()) visible else visible.filter { it.speakerId == speakerId }
        } else {
            MemoryRules.find(query, visible, limit = 1)
        }
        if (gone.isNotEmpty()) saveNotes(all - gone.toSet())
        return gone.size
    }

    /** Deletes all personal notes and chat highlights tagged exclusively to [speakerId]. */
    fun deleteSpeakerMemory(speakerId: String) {
        if (speakerId.isBlank()) return
        saveNotes(notes().filterNot { it.speakerId == speakerId })
        saveChatMemoryList(CHAT_HIGHLIGHTS, chatHighlights().filterNot { it.speakerId == speakerId })
    }

    fun routines(): List<Routine> {
        val a = array(ROUTINES)
        val saved = (0 until a.length()).mapNotNull { i ->
            a.optJSONObject(i)?.let { o ->
                val steps = o.optJSONArray("steps") ?: JSONArray()
                Routine(o.optString("name"), (0 until steps.length()).map { steps.optString(it) })
            }
        }
        val builtIn = MemoryRules.GOOD_MORNING.takeUnless { gm -> saved.any { MemoryRules.key(it.name) == MemoryRules.key(gm.name) } }
        return listOfNotNull(builtIn) + saved
    }

    /** Saves or replaces the routine with the same name. */
    fun saveRoutine(routine: Routine) {
        val others = savedRoutines().filter { MemoryRules.key(it.name) != MemoryRules.key(routine.name) }
        writeRoutines((others + routine).takeLast(MemoryRules.MAX_ROUTINES))
    }

    fun deleteRoutine(name: String) = writeRoutines(savedRoutines().filter { MemoryRules.key(it.name) != MemoryRules.key(name) })

    fun clearNotes() = saveNotes(emptyList())

    fun busyCalls(): List<CallMemory> = array(BUSY_CALLS).let { a ->
        (0 until a.length()).mapNotNull { i ->
            a.optJSONObject(i)?.let { o ->
                val callerArr = o.optJSONArray("callerLines") ?: JSONArray()
                val assistantArr = o.optJSONArray("assistantLines") ?: JSONArray()
                CallMemory(
                    callerName = o.optString("callerName").ifBlank { "Unknown caller" },
                    summary = o.optString("summary"),
                    callerLines = (0 until callerArr.length()).map { callerArr.optString(it) }.filter { it.isNotBlank() },
                    assistantLines = (0 until assistantArr.length()).map { assistantArr.optString(it) }.filter { it.isNotBlank() },
                    atMillis = o.optLong("at"),
                    usedAi = o.optBoolean("usedAi", true),
                    seenByOwner = o.optBoolean("seen", false),
                )
            }
        }
    }

    fun addBusyCall(call: CallMemory) {
        val safeCaller = call.callerLines.filterNot(MemoryRules::looksSecret).map(ConversationMemoryRules::cleanLine)
        val safeAssistant = call.assistantLines.filterNot(MemoryRules::looksSecret).map(ConversationMemoryRules::cleanLine)
        val safeSummary = if (MemoryRules.looksSecret(call.summary)) "Summary withheld for privacy." else call.summary.take(400)
        val sanitized = call.copy(summary = safeSummary, callerLines = safeCaller, assistantLines = safeAssistant)
        val kept = (busyCalls() + sanitized).takeLast(ConversationMemoryRules.MAX_CALLS)
        saveBusyCalls(kept)
    }

    fun markBusyCallsSeen() {
        val current = busyCalls()
        if (current.none { !it.seenByOwner }) return
        saveBusyCalls(current.map { it.copy(seenByOwner = true) })
    }

    fun clearBusyCalls() = saveBusyCalls(emptyList())

    fun chatHighlights(): List<ChatMemory> = array(CHAT_HIGHLIGHTS).let { a ->
        (0 until a.length()).mapNotNull { i ->
            a.optJSONObject(i)?.let { o ->
                val text = o.optString("t")
                if (text.isBlank()) null else ChatMemory(text, o.optBoolean("u", true), o.optLong("at"), o.optString("sid", ""))
            }
        }
    }

    fun highlightsForSpeaker(speakerId: String?, scope: SpeakerMemoryScope): List<ChatMemory> =
        ConversationMemoryRules.filterChatsForSpeaker(chatHighlights(), speakerId, scope)

    fun addChatHighlight(
        text: String,
        fromUser: Boolean,
        atMillis: Long = System.currentTimeMillis(),
        speakerId: String = "",
    ) {
        if (!ConversationMemoryRules.isImportantLine(text, fromUser)) return
        val clean = ConversationMemoryRules.cleanLine(text)
        val current = chatHighlights()
        // Avoid saving the exact same line twice in a row for the same speaker.
        if (current.takeLast(8).any { it.fromUser == fromUser && it.speakerId == speakerId && it.text.equals(clean, ignoreCase = true) }) return
        val kept = (current + ChatMemory(clean, fromUser, atMillis, speakerId)).takeLast(ConversationMemoryRules.MAX_HIGHLIGHTS)
        saveChatMemoryList(CHAT_HIGHLIGHTS, kept)
    }

    fun clearChatHighlights() = saveChatMemoryList(CHAT_HIGHLIGHTS, emptyList())

    fun recentTranscript(): List<ChatMemory> = array(RECENT_TRANSCRIPT).let { a ->
        (0 until a.length()).mapNotNull { i ->
            a.optJSONObject(i)?.let { o ->
                val text = o.optString("t")
                val cmds = o.optJSONArray("cmds")?.let { arr ->
                    (0 until arr.length()).mapNotNull { idx -> arr.optString(idx).trim().takeIf { it.isNotEmpty() } }
                }.orEmpty()
                if (text.isBlank() && cmds.isEmpty()) null else ChatMemory(text, o.optBoolean("u", true), o.optLong("at"), o.optString("sid", ""), cmds)
            }
        }
    }

    fun saveRecentTranscript(lines: List<ChatMemory>) {
        val safe = lines
            .filter { (it.text.isNotBlank() || it.commands.isNotEmpty()) && !MemoryRules.looksSecret(it.text) }
            .map {
                it.copy(
                    text = ConversationMemoryRules.cleanLine(it.text),
                    commands = it.commands.filterNot(MemoryRules::looksSecret),
                )
            }
            .takeLast(ConversationMemoryRules.MAX_TRANSCRIPT)
        saveChatMemoryList(RECENT_TRANSCRIPT, safe)
    }

    fun clearRecentTranscript() = saveChatMemoryList(RECENT_TRANSCRIPT, emptyList())

    fun clearAllMemories() {
        saveNotes(emptyList())
        saveBusyCalls(emptyList())
        saveChatMemoryList(CHAT_HIGHLIGHTS, emptyList())
        saveChatMemoryList(RECENT_TRANSCRIPT, emptyList())
    }

    private fun savedRoutines() = routines().filter { it !== MemoryRules.GOOD_MORNING }

    private fun saveNotes(notes: List<Note>) = prefs.edit().putString(
        NOTES,
        JSONArray(
            notes.map {
                JSONObject().put("t", it.text).put("at", it.atMillis).apply {
                    if (it.speakerId.isNotEmpty()) put("sid", it.speakerId)
                }
            },
        ).toString(),
    ).apply()

    private fun saveBusyCalls(calls: List<CallMemory>) = prefs.edit().putString(
        BUSY_CALLS,
        JSONArray(
            calls.map { c ->
                JSONObject()
                    .put("callerName", c.callerName)
                    .put("summary", c.summary)
                    .put("callerLines", JSONArray(c.callerLines))
                    .put("assistantLines", JSONArray(c.assistantLines))
                    .put("at", c.atMillis)
                    .put("usedAi", c.usedAi)
                    .put("seen", c.seenByOwner)
            },
        ).toString(),
    ).apply()

    private fun saveChatMemoryList(key: String, items: List<ChatMemory>) = prefs.edit().putString(
        key,
        JSONArray(
            items.map {
                JSONObject().put("t", it.text).put("u", it.fromUser).put("at", it.atMillis).apply {
                    if (it.speakerId.isNotEmpty()) put("sid", it.speakerId)
                    if (it.commands.isNotEmpty()) put("cmds", JSONArray(it.commands))
                }
            },
        ).toString(),
    ).apply()

    private fun writeRoutines(routines: List<Routine>) = prefs.edit().putString(
        ROUTINES,
        JSONArray(routines.map { JSONObject().put("name", it.name).put("steps", JSONArray(it.steps)) }).toString(),
    ).apply()

    private fun array(key: String) = runCatching { JSONArray(prefs.getString(key, "[]")) }.getOrDefault(JSONArray())

    private companion object {
        const val NOTES = "notes"
        const val ROUTINES = "routines"
        const val BUSY_CALLS = "busy_calls"
        const val CHAT_HIGHLIGHTS = "chat_highlights"
        const val RECENT_TRANSCRIPT = "recent_transcript"
    }
}
