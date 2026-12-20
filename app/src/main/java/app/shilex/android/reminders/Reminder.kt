package app.shilex.android.reminders

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

data class Reminder(val id: Long, val text: String, val at: LocalDateTime)

/** Pure parts of reminders (time parsing, storage format), unit-tested without a phone. */
object ReminderRules {
    private val SPOKEN = DateTimeFormatter.ofPattern("EEE d MMM, h:mm a")

    /**
     * [at] is "YYYY-MM-DDTHH:MM" or "HH:MM" (today, or tomorrow if that time has passed);
     * [inMinutes] counts from [now]. Returns null if neither gives a future time.
     */
    fun whenDue(at: String, inMinutes: Int, now: LocalDateTime): LocalDateTime? {
        if (inMinutes > 0) return now.plusMinutes(inMinutes.toLong()).withSecond(0).withNano(0)
        val text = at.trim()
        if (text.isEmpty()) return null
        val parsed = try {
            if ('T' in text) {
                LocalDateTime.parse(text)
            } else {
                val time = LocalTime.parse(text)
                val today = LocalDateTime.of(LocalDate.from(now), time)
                if (today.isAfter(now)) today else today.plusDays(1)
            }
        } catch (_: DateTimeParseException) {
            return null
        }
        return parsed.takeIf { it.isAfter(now) }
    }

    fun spoken(at: LocalDateTime): String = at.format(SPOKEN)

    /** Speak a reminder aloud only when not in a phone call and not on silent/vibrate. */
    fun shouldSpeak(ringerNormal: Boolean, inCall: Boolean): Boolean = ringerNormal && !inCall

    /**
     * Natural spoken phrasing explaining why the reminder was set and what the user needs to do.
     * Adapts cleanly to English vs Hindi/Hinglish and the user's saved name.
     */
    fun spokenAlert(
        text: String,
        userName: String = "",
        replyLanguage: String = "hinglish",
    ): String {
        val clean = text.trim().trimEnd('.', '!', '?')
        val owner = userName.trim()
        val isEnglish = replyLanguage.equals("english", ignoreCase = true)
        return if (isEnglish) {
            val prefix = if (owner.isNotEmpty()) "$owner, this is your reminder." else "This is your reminder."
            "$prefix You asked me to remind you: $clean. It's time to do this now."
        } else {
            val prefix = if (owner.isNotEmpty()) "$owner, aapka reminder hai." else "Aapka reminder hai."
            "$prefix Aapne yaad dilane ko kaha tha: $clean. Ab ye karne ka time ho gaya hai."
        }
    }

    fun encode(reminders: List<Reminder>): String = JSONArray().apply {
        reminders.forEach { put(JSONObject().put("id", it.id).put("text", it.text).put("at", it.at.toString())) }
    }.toString()

    fun decode(json: String?): List<Reminder> {
        val list = runCatching { JSONArray(json ?: "[]") }.getOrDefault(JSONArray())
        return (0 until list.length()).mapNotNull { i ->
            val item = list.optJSONObject(i) ?: return@mapNotNull null
            runCatching {
                Reminder(item.getLong("id"), item.getString("text"), LocalDateTime.parse(item.getString("at")))
            }.getOrNull()
        }.sortedBy { it.at }
    }

    /** Reminders whose text contains [words] (case-insensitive). */
    fun matching(reminders: List<Reminder>, words: String): List<Reminder> {
        val q = words.lowercase().trim()
        return if (q.isEmpty()) emptyList() else reminders.filter { q in it.text.lowercase() }
    }
}
