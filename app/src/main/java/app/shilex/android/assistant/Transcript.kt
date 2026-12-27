package app.shilex.android.assistant

data class Line(
    val id: Long,
    val fromUser: Boolean,
    val text: String,
    val speakerId: String? = null,
    val speakerLabel: String? = null,
    val commands: List<String> = emptyList(),
)

/** Builds conversation lines from streamed transcription pieces, splitting when active user speaker switches. */
class Transcript(private val limit: Int = 60) {
    private val lines = ArrayList<Line>()
    private var nextId = 0L
    private var open = false

    @Synchronized
    fun add(
        fromUser: Boolean,
        piece: String,
        speakerId: String? = null,
        speakerLabel: String? = null,
    ): List<Line> {
        val last = lines.lastOrNull()
        val sameSpeaker = !fromUser || last == null || (last.speakerId == speakerId && last.speakerLabel == speakerLabel)
        if (open && last != null && last.fromUser == fromUser && sameSpeaker) {
            val joined = if (last.text.isEmpty()) piece else last.text + piece
            lines[lines.lastIndex] = last.copy(text = joined.replace(HORIZONTAL_SPACES, " ").trim(' ', '\t'))
        } else {
            lines += Line(
                id = nextId++,
                fromUser = fromUser,
                text = piece.replace(HORIZONTAL_SPACES, " ").trim(' ', '\t'),
                speakerId = speakerId,
                speakerLabel = speakerLabel,
            )
            if (lines.size > limit) lines.removeAt(0)
            open = true
        }
        return lines.toList()
    }

    /** Attaches exact, standalone commands to the current or new assistant turn (separate from chat prose). */
    @Synchronized
    fun attachCommands(rawCommands: List<String>): List<Line> {
        val clean = rawCommands
            .map { it.trim().removePrefix("$ ").trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        if (clean.isEmpty()) return lines.toList()
        val last = lines.lastOrNull()
        if (open && last != null && !last.fromUser) {
            val merged = (last.commands + clean).distinct()
            lines[lines.lastIndex] = last.copy(commands = merged)
        } else {
            lines += Line(id = nextId++, fromUser = false, text = "", commands = clean)
            if (lines.size > limit) lines.removeAt(0)
            open = true
        }
        return lines.toList()
    }

    /** Updates the currently open user turn's speaker tag once acoustic verification finishes. */
    @Synchronized
    fun retagOpenUserLine(speakerId: String?, speakerLabel: String?): List<Line> {
        val lastIdx = lines.lastIndex
        if (open && lastIdx >= 0 && lines[lastIdx].fromUser) {
            val last = lines[lastIdx]
            if (last.speakerId != speakerId || last.speakerLabel != speakerLabel) {
                lines[lastIdx] = last.copy(speakerId = speakerId, speakerLabel = speakerLabel)
            }
        }
        return lines.toList()
    }

    /** The next piece starts a new line, even from the same side. */
    @Synchronized
    fun endTurn() {
        open = false
    }

    @Synchronized
    fun isOpenUserTurn(): Boolean = open && lines.lastOrNull()?.fromUser == true

    @Synchronized
    fun snapshot(): List<Line> = lines.toList()

    @Synchronized
    fun clear() {
        lines.clear()
        open = false
    }

    private companion object {
        val HORIZONTAL_SPACES = Regex("""[ \t]+""")
    }
}
