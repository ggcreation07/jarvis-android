package app.shilex.android.tools

import app.shilex.android.Diag
import app.shilex.android.memory.ConversationMemoryRules
import app.shilex.android.memory.MemoryRules
import app.shilex.android.memory.MemoryStore
import app.shilex.android.memory.Routine
import app.shilex.android.speaker.RecognitionStatus
import app.shilex.android.speaker.SpeakerMemoryScope
import app.shilex.android.speaker.SpeakerRecognitionCoordinator
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Memory ("remember I parked on level 2") and routines ("Good morning"), kept on this phone.
 * Saving or changing either is held for the user's Allow after other people's text was read
 * in the turn (TurnTrust), so a message can't plant a memory or a routine.
 */
object MemoryTools {
    fun all(): List<PhoneTool> = listOf(Remember, Recall, Forget, RoutineSave, RoutineRun)

    private data class ActiveSpeakerPolicy(
        val speakerId: String?,
        val speakerName: String?,
        val scope: SpeakerMemoryScope,
        val privacyLocked: Boolean,
    )

    private fun activePolicy(host: ToolHost): ActiveSpeakerPolicy {
        val coord = SpeakerRecognitionCoordinator.get(host.context)
        val enrolled = coord.profiles.value
        if (!coord.isEnabled() || enrolled.isEmpty()) {
            return ActiveSpeakerPolicy(
                speakerId = "",
                speakerName = null,
                scope = SpeakerMemoryScope.PERSONAL_AND_SHARED,
                privacyLocked = false,
            )
        }
        val match = coord.activeMatch.value
        return when (match?.status) {
            RecognitionStatus.IDENTIFIED -> {
                val profile = match.speaker
                ActiveSpeakerPolicy(
                    speakerId = profile?.id,
                    speakerName = profile?.displayName,
                    scope = profile?.memoryScope ?: SpeakerMemoryScope.PERSONAL_ONLY,
                    privacyLocked = false,
                )
            }
            RecognitionStatus.DISABLED, RecognitionStatus.NO_PROFILES -> ActiveSpeakerPolicy(
                speakerId = "",
                speakerName = null,
                scope = SpeakerMemoryScope.PERSONAL_AND_SHARED,
                privacyLocked = false,
            )
            else -> ActiveSpeakerPolicy(
                speakerId = null,
                speakerName = null,
                scope = SpeakerMemoryScope.NONE,
                privacyLocked = true,
            )
        }
    }

    private object Remember : PhoneTool {
        override val name = "remember"

        override fun declaration() = Schema.function(
            name,
            "Saves a short note the user asked to remember (where they parked, a size, a name). Never passwords, PINs, OTPs or card numbers.",
            Schema.string("note", "The note in the user's words, short and self-contained.", required = true),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val note = args.text("note").take(MemoryRules.MAX_LENGTH).ifEmpty { return Results.failed("empty", "Ask what to remember.") }
            if (MemoryRules.looksSecret(note)) {
                return Results.failed("secret", "That looks like a password, PIN, code or card number. Say it isn't kept, for the user's safety.")
            }
            val policy = activePolicy(host)
            if (policy.privacyLocked) {
                return Results.failed(
                    "speaker_unknown",
                    "Speaker is not verified yet. Never guess — politely ask who is speaking before saving a personal note.",
                )
            }
            if (policy.scope == SpeakerMemoryScope.NONE) {
                return Results.failed(
                    "memory_disabled",
                    "Memory is turned off for ${policy.speakerName ?: "this speaker"}. Say you didn't save it per their settings.",
                )
            }
            MemoryStore(host.context).addNote(note, speakerId = policy.speakerId.orEmpty())
            Diag.i("memory: note saved (speaker=${policy.speakerName ?: "default"})")
            return Results.done("Remembered on this phone for ${policy.speakerName ?: "you"}.")
        }
    }

    private object Recall : PhoneTool {
        override val name = "recall"

        override fun declaration() = Schema.function(
            name,
            "Finds remembered notes, busy phone calls you answered (who called and what they said), and important moments from previous chats. Empty query lists the latest.",
            Schema.string("query", "A few key words, e.g. caller name, parked, meeting, call."),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val policy = activePolicy(host)
            if (policy.privacyLocked) {
                return Results.failed(
                    "speaker_unknown",
                    "Current speaker is unverified/unknown. Do NOT reveal saved personal notes or call history; ask who is speaking.",
                )
            }
            if (policy.scope == SpeakerMemoryScope.NONE) {
                return Results.done("Memory access is disabled for ${policy.speakerName ?: "this profile"}.")
            }
            val query = args.text("query")
            val store = MemoryStore(host.context)
            val zone = ZoneId.systemDefault()
            val notes = MemoryRules.find(query, store.notesForSpeaker(policy.speakerId, policy.scope))
            val calls = ConversationMemoryRules.findCalls(query, store.busyCalls())
            val chats = ConversationMemoryRules.findChats(query, store.highlightsForSpeaker(policy.speakerId, policy.scope))
            if (calls.any { !it.seenByOwner }) {
                store.markBusyCallsSeen()
            }
            if (notes.isEmpty() && calls.isEmpty() && chats.isEmpty()) {
                return Results.done("Nothing remembered about that.")
            }
            val sections = mutableListOf<String>()
            if (calls.isNotEmpty()) {
                sections += "Busy calls:\n" + calls.joinToString("\n") { c ->
                    val what = if (c.callerLines.isNotEmpty()) c.callerLines.joinToString(" / ") else c.summary
                    val reply = if (c.assistantLines.isNotEmpty()) " | You replied: ${c.assistantLines.take(2).joinToString(" ")}" else ""
                    "- ${c.callerName} (${c.timeLabel}): \"$what\"$reply"
                }
            }
            if (notes.isNotEmpty()) {
                sections += "Notes:\n" + notes.joinToString("\n") {
                    "- ${it.text} (saved ${DAY.format(Instant.ofEpochMilli(it.atMillis).atZone(zone))})"
                }
            }
            if (chats.isNotEmpty()) {
                sections += "Previous chats:\n" + chats.joinToString("\n") {
                    val who = if (it.fromUser) "User" else "Assistant"
                    "- $who (${DAY.format(Instant.ofEpochMilli(it.atMillis).atZone(zone))}): ${it.text}"
                }
            }
            return Results.done(sections.joinToString("\n\n"))
        }
    }

    private object Forget : PhoneTool {
        override val name = "forget"

        override fun declaration() = Schema.function(
            name,
            "Deletes the remembered note that best matches, or every note for 'all'.",
            Schema.string("query", "Key words of the note, or all.", required = true),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val policy = activePolicy(host)
            if (policy.privacyLocked) {
                return Results.failed(
                    "speaker_unknown",
                    "Speaker is not verified. Ask who is speaking before deleting saved notes.",
                )
            }
            val gone = MemoryStore(host.context).forgetForSpeaker(args.text("query"), policy.speakerId, policy.scope)
            return if (gone == 0) Results.done("No note matched; nothing deleted.") else Results.done("Deleted $gone note(s).")
        }
    }

    private object RoutineSave : PhoneTool {
        override val name = "routine_save"

        override fun declaration() = Schema.function(
            name,
            "Saves a routine: a name and plain-language steps, run later with routine_run. Same name replaces it.",
            Schema.string("name", "e.g. Good night", required = true),
            Schema.strings("steps", "Steps in order, each a short request, e.g. \"Set an alarm for 6:30\"."),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val name = args.text("name").take(40).ifEmpty { return Results.failed("no_name", "Ask what to call the routine.") }
            val list = args.optJSONArray("steps")
            val steps = (0 until (list?.length() ?: 0)).map { list!!.optString(it).trim().take(120) }.filter { it.isNotEmpty() }
            if (steps.isEmpty()) return Results.failed("no_steps", "Ask what the routine should do, step by step.")
            if (steps.size > MemoryRules.MAX_STEPS) return Results.failed("too_long", "At most ${MemoryRules.MAX_STEPS} steps.")
            if (steps.any(MemoryRules::looksSecret)) return Results.failed("secret", "Routines can't hold passwords, PINs, codes or card numbers.")
            MemoryStore(host.context).saveRoutine(Routine(name, steps))
            return Results.done("Saved \"$name\" with ${steps.size} steps. Say \"$name\" to run it.")
        }
    }

    private object RoutineRun : PhoneTool {
        override val name = "routine_run"

        override fun declaration() = Schema.function(
            name,
            "Gets a routine's steps to carry out now, in order, with the normal tools (\"good morning\"). Empty name lists them.",
            Schema.string("name", "The routine's name."),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val all = MemoryStore(host.context).routines()
            val routine = MemoryRules.routine(args.text("name"), all)
                ?: return Results.done("Routines: " + all.joinToString { it.name } + ". Ask which one, or offer to make a new one.")
            return Results.done(
                "Do these steps of \"${routine.name}\" now, in order, with the tools; risky ones still need the user's OK. " +
                    "Then give one short summary.\n" + routine.steps.mapIndexed { i, s -> "${i + 1}. $s" }.joinToString("\n"),
            )
        }
    }

    private val DAY = DateTimeFormatter.ofPattern("d MMM")
}
