package app.shilex.android.memory

import app.shilex.android.speaker.SpeakerMemoryScope
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Persistent record of a call answered by the assistant while the user was busy. */
data class CallMemory(
    val callerName: String,
    val summary: String,
    val callerLines: List<String>,
    val assistantLines: List<String>,
    val atMillis: Long,
    val usedAi: Boolean,
    val seenByOwner: Boolean = false,
) {
    val timeLabel: String
        get() = SimpleDateFormat("d MMM, h:mm a", Locale.ENGLISH).format(Date(atMillis))
}

/** Persistent chat line or important highlight saved on this phone only. */
data class ChatMemory(
    val text: String,
    val fromUser: Boolean,
    val atMillis: Long,
    val speakerId: String = "",
    val commands: List<String> = emptyList(),
)

/**
 * Pure filtering, search, and prompt-context building rules for persistent call logs and
 * important conversation memory. Never stores passwords, PINs, OTPs, or card numbers.
 */
object ConversationMemoryRules {
    const val MAX_CALLS = 30
    const val MAX_HIGHLIGHTS = 60
    const val MAX_TRANSCRIPT = 40
    const val MAX_LINE_LENGTH = 280

    private val FILLER = setOf(
        "hi", "hii", "hello", "hey", "ok", "okay", "hmm", "hm", "yes", "yeah", "no", "nope",
        "ha", "haan", "nahi", "theek", "theek hai", "thik hai", "accha", "acha", "bye",
        "goodbye", "thanks", "thank you", "shukriya", "dhanyavad", "stop", "jarvis",
        "hey jarvis", "sun", "suno", "are", "bhai", "ji", "sir", "mam", "good morning",
        "good afternoon", "good evening", "good night", "namaste", "hello jarvis",
    )

    private val IMPORTANT_HINT = Regex(
        """\b(remember|yaad|kal|parso|today|tomorrow|next\s+week|meeting|appointment|interview|""" +
            """deadline|exam|birthday|bday|anniversary|flight|train|bus|ticket|hotel|hospital|doctor|""" +
            """medicine|bill|rent|salary|office|college|school|project|plan|schedule|busy|call|""" +
            """message|whatsapp|email|remind|reminder|alarm|order|delivery|address|location|""" +
            """park|parked|size|favorite|favourite|pasand|name\s+is|naam|important|urgent|zaruri|""" +
            """promise|wada|task|todo|list|buy|kharid|shop|paisa|rupee|rs|budget|note|saved|""" +
            """scheduled|booked|sent|replied|answered|told|bola|kaha|bataya)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val STOP_WORDS = setOf(
        "the", "a", "an", "my", "i", "is", "was", "were", "are", "where", "what", "who",
        "when", "did", "do", "to", "of", "in", "on", "at", "for", "and", "or", "that",
        "this", "me", "about", "kya", "kaha", "kahan", "kab", "kis", "kiski", "kaun",
        "hai", "hain", "tha", "thi", "the", "mera", "meri", "mere", "ka", "ki", "ke",
        "se", "ko", "ne", "pe", "par", "bhi", "aur", "call", "calls", "chat", "chats",
        "pichli", "pichla", "baat", "bola", "kaha", "aya", "aaya", "ayi", "aayi", "thi",
    )

    /** True if a conversation line carries durable info worth remembering (and is not a secret). */
    fun isImportantLine(rawText: String, fromUser: Boolean): Boolean {
        val text = cleanLine(rawText)
        if (text.length < 8) return false
        if (MemoryRules.looksSecret(text)) return false
        val normalized = text.lowercase().replace(Regex("[^\\p{L}\\p{N} ]"), " ").replace(Regex("\\s+"), " ").trim()
        if (normalized in FILLER) return false
        // Skip internal relay tags or transient status noise.
        if (text.startsWith("[Note from the app", ignoreCase = true)) return false
        if (text.startsWith("[Call connected", ignoreCase = true)) return false

        val wordCount = normalized.split(' ').count { it.length >= 2 }
        if (IMPORTANT_HINT.containsMatchIn(text)) return wordCount >= 3
        // Keep substantive user statements or concrete assistant confirmations.
        return if (fromUser) wordCount >= 5 || text.length >= 30 else wordCount >= 8 || text.length >= 52
    }

    fun cleanLine(text: String): String =
        text.replace(Regex("\\s+"), " ").trim().take(MAX_LINE_LENGTH)

    /** Searches saved busy calls; empty or generic query returns newest first. */
    fun findCalls(query: String, calls: List<CallMemory>, limit: Int = 5): List<CallMemory> {
        if (calls.isEmpty()) return emptyList()
        val wanted = keywords(query)
        val newest = calls.sortedByDescending { it.atMillis }
        if (wanted.isEmpty()) return newest.take(limit)
        val scored = newest.map { call ->
            val haystack = buildString {
                append(call.callerName).append(' ')
                append(call.summary).append(' ')
                call.callerLines.forEach { append(it).append(' ') }
                call.assistantLines.forEach { append(it).append(' ') }
            }
            val hit = keywords(haystack).count { w -> wanted.any { q -> w.startsWith(q) || q.startsWith(w) } }
            call to hit
        }.filter { it.second > 0 }
        return if (scored.isEmpty()) {
            // If user asked about "call"/"aayi thi" with no extra matching keyword, show latest calls.
            val lower = query.lowercase()
            if ("call" in lower || "phone" in lower || "miss" in lower || "busy" in lower) newest.take(limit) else emptyList()
        } else {
            scored.sortedWith(compareByDescending<Pair<CallMemory, Int>> { it.second }.thenByDescending { it.first.atMillis })
                .take(limit)
                .map { it.first }
        }
    }

    /** Searches saved important chat highlights; empty query returns newest first. */
    fun findChats(query: String, highlights: List<ChatMemory>, limit: Int = 6): List<ChatMemory> {
        if (highlights.isEmpty()) return emptyList()
        val wanted = keywords(query)
        val newest = highlights.sortedByDescending { it.atMillis }
        if (wanted.isEmpty()) return newest.take(limit)
        return newest
            .map { item -> item to keywords(item.text).count { w -> wanted.any { q -> w.startsWith(q) || q.startsWith(w) } } }
            .filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<ChatMemory, Int>> { it.second }.thenByDescending { it.first.atMillis })
            .take(limit)
            .map { it.first }
    }

    /** Chat highlights permitted for [speakerId] under [scope]. */
    fun filterChatsForSpeaker(
        highlights: List<ChatMemory>,
        speakerId: String?,
        scope: SpeakerMemoryScope,
    ): List<ChatMemory> = when (scope) {
        SpeakerMemoryScope.NONE -> emptyList()
        SpeakerMemoryScope.PERSONAL_ONLY -> if (speakerId.isNullOrBlank()) emptyList() else highlights.filter { it.speakerId == speakerId }
        SpeakerMemoryScope.PERSONAL_AND_SHARED -> if (speakerId.isNullOrBlank()) {
            highlights.filter { it.speakerId.isEmpty() }
        } else {
            highlights.filter { it.speakerId == speakerId || it.speakerId.isEmpty() }
        }
    }

    /** Builds a compact persistent memory snapshot for the assistant's system prompt (unlocked phone only). */
    fun buildPromptContext(
        notes: List<Note>,
        calls: List<CallMemory>,
        highlights: List<ChatMemory>,
    ): String {
        val parts = mutableListOf<String>()

        val recentCalls = calls.sortedByDescending { it.atMillis }.take(4)
        if (recentCalls.isNotEmpty()) {
            val lines = recentCalls.map { call ->
                val tag = if (!call.seenByOwner) "[UNSEEN - tell user when asked or greeting]" else "[Earlier]"
                val said = if (call.callerLines.isNotEmpty()) {
                    "Caller said: \"${call.callerLines.joinToString(" / ").take(240)}\""
                } else {
                    "Summary: ${call.summary.take(180)}"
                }
                val replied = call.assistantLines.take(2).joinToString(" ").take(160)
                val replyPart = if (replied.isNotEmpty()) " | You told them: \"$replied\"" else ""
                "- $tag ${call.callerName} (${call.timeLabel}): $said$replyPart"
            }
            parts += "Busy calls you handled:\n" + lines.joinToString("\n")
        }

        val recentNotes = notes.sortedByDescending { it.atMillis }.take(8)
        if (recentNotes.isNotEmpty()) {
            parts += "Saved notes:\n" + recentNotes.joinToString("\n") { "- ${it.text.take(160)}" }
        }

        val recentChats = highlights.sortedByDescending { it.atMillis }
            .distinctBy { it.text.lowercase() }
            .take(10)
            .reversed()
        if (recentChats.isNotEmpty()) {
            parts += "Important moments from previous chats:\n" + recentChats.joinToString("\n") {
                val who = if (it.fromUser) "User" else "You"
                "- $who: ${it.text.take(160)}"
            }
        }

        return parts.joinToString("\n\n")
    }

    /** Builds a strictly speaker-scoped prompt snapshot (withholds all notes/calls when privacy-guarded). */
    fun buildScopedPromptContext(
        notes: List<Note>,
        calls: List<CallMemory>,
        highlights: List<ChatMemory>,
        speakerId: String?,
        scope: SpeakerMemoryScope,
        includeCalls: Boolean = false,
    ): String {
        val scopedNotes = MemoryRules.filterForSpeaker(notes, speakerId, scope)
        val scopedChats = filterChatsForSpeaker(highlights, speakerId, scope)
        val scopedCalls = if (includeCalls && scope != SpeakerMemoryScope.NONE) calls else emptyList()
        return buildPromptContext(scopedNotes, scopedCalls, scopedChats)
    }

    /** Formats a brief relay note for unseen busy calls when the user reactivates Jarvis. */
    fun unseenCallsBriefingNote(unseen: List<CallMemory>): String {
        if (unseen.isEmpty()) return ""
        val details = unseen.sortedByDescending { it.atMillis }.take(3).joinToString("; ") { call ->
            val what = if (call.callerLines.isNotEmpty()) {
                "said \"${call.callerLines.joinToString(". ").take(180)}\""
            } else {
                call.summary.take(140)
            }
            "${call.callerName} at ${call.timeLabel} ($what)"
        }
        return "While the user was away/busy, you handled ${unseen.size} call(s): $details. " +
            "Briefly tell the user right now who called and what they said in 1 to 2 natural sentences."
    }

    private fun keywords(text: String): List<String> =
        text.lowercase()
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.length >= 2 && it !in STOP_WORDS }
}
