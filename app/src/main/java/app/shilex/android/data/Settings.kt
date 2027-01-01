package app.shilex.android.data

import android.content.Context
import android.content.SharedPreferences
import app.shilex.android.assistant.Languages

/** Plain preferences (no secrets). Defaults match the desktop app. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE).also { LiveModels.attach(context) }

    /** The newest live-voice model the key can use ([LiveModels]), unless one was set by hand. */
    var model: String
        get() = prefs.getString("model", null)?.takeIf { it != DEFAULT_MODEL } ?: LiveModels.current()
        set(value) = prefs.edit().putString("model", value).apply()

    var assistantCategory: AssistantCategory
        get() = AssistantCategory.fromId(prefs.getString("assistant_category", null))
        set(value) = prefs.edit().putString("assistant_category", value.id).apply()

    var assistantName: String
        get() {
            val category = assistantCategory
            val stored = prefs.getString("assistant_name", null)?.trim().orEmpty()
            return stored.ifEmpty { category.defaultName }
        }
        set(value) {
            val cleaned = value.trim().take(AssistantCatalog.MAX_NAME_LENGTH)
            prefs.edit().apply {
                if (cleaned.isEmpty()) remove("assistant_name") else putString("assistant_name", cleaned)
            }.apply()
        }

    var voice: String
        get() {
            val category = assistantCategory
            val stored = prefs.getString("voice", null)
            return AssistantCatalog.validVoiceFor(category, stored)
        }
        set(value) {
            val valid = AssistantCatalog.validVoiceFor(assistantCategory, value)
            prefs.edit().putString("voice", valid).apply()
        }

    /** Visual assistant avatar shown on Home and in the floating Home-button overlay. */
    var avatarStyle: AvatarStyle
        get() = AvatarStyle.fromId(prefs.getString("avatar_style", null))
        set(value) = prefs.edit().putString("avatar_style", value.id).apply()

    /** Selected Female anime character ID (e.g. f_cyber, f_sakura, f_cloud, f_star). */
    var femaleAvatarId: String
        get() = prefs.getString("avatar_char_female", null)?.takeIf { it.isNotBlank() } ?: "f_cyber"
        set(value) = prefs.edit().putString("avatar_char_female", value).apply()

    /** Selected Male anime character ID (e.g. m_cyber, m_kaze, m_haru, m_ren). */
    var maleAvatarId: String
        get() = prefs.getString("avatar_char_male", null)?.takeIf { it.isNotBlank() } ?: "m_cyber"
        set(value) = prefs.edit().putString("avatar_char_male", value).apply()

    /** Selected anime character ID for the active [assistantCategory]. */
    fun activeAvatarCharacterId(category: AssistantCategory = assistantCategory): String =
        if (category == AssistantCategory.Female) femaleAvatarId else maleAvatarId

    /** Saves the selected anime character ID for its matching [category]. */
    fun setActiveAvatarCharacterId(id: String, category: AssistantCategory = assistantCategory) {
        if (category == AssistantCategory.Female) femaleAvatarId = id else maleAvatarId = id
    }

    /** Responsive framing scale for the anime assistant on Home and system overlays (defaults to Medium). */
    var assistantAvatarSize: AssistantAvatarSize
        get() = AssistantAvatarSize.fromId(prefs.getString("assistant_avatar_size", null))
        set(value) = prefs.edit().putString("assistant_avatar_size", value.id).apply()

    /** "auto", "hinglish" or a language code (assistant/Languages), as on desktop. Old values
     *  "english"/"hindi" read as "en"/"hi"; unknown ones as "auto". */
    var replyLanguage: String
        get() = Languages.normalize(prefs.getString("reply_language", Languages.HINGLISH))
        set(value) = prefs.edit().putString("reply_language", Languages.normalize(value)).apply()

    /** Mute the mic while the assistant speaks, unless headphones are in use. */
    var halfDuplex: Boolean
        get() = prefs.getBoolean("half_duplex", true)
        set(value) = prefs.edit().putBoolean("half_duplex", value).apply()

    /** Talk over a reply on the loudspeaker (audio/TalkOver, with the echo canceller). */
    var talkOver: Boolean
        get() = prefs.getBoolean("talk_over", true)
        set(value) = prefs.edit().putBoolean("talk_over", value).apply()

    /** Wave over the proximity sensor to cut a reply off (audio/WaveStop). */
    var waveToStop: Boolean
        get() = prefs.getBoolean("wave_to_stop", true)
        set(value) = prefs.edit().putBoolean("wave_to_stop", value).apply()

    /** Dual-mic & DSP noise cancellation during voice chat. */
    var noiseCancellation: Boolean
        get() = prefs.getBoolean("noise_cancellation", true)
        set(value) = prefs.edit().putBoolean("noise_cancellation", value).apply()

    /** Listen on the phone for the wake phrase between sessions (debug builds only for now). */
    var wakeWord: Boolean
        get() = prefs.getBoolean("wake_word", false)
        set(value) = prefs.edit().putBoolean("wake_word", value).apply()

    /**
     * Hands-free mode (opt-in): the wake word stays on in every app, phone navigation by voice
     * ("show numbers", "go back") runs on the phone, and listening comes back after each command.
     */
    var handsFree: Boolean
        get() = prefs.getBoolean("hands_free", false)
        set(value) = prefs.edit().putBoolean("hands_free", value).apply()

    /** Usage statistics: null = not asked yet (off), then the user's answer. Never content. */
    var analyticsConsent: Boolean?
        get() = if (prefs.contains("analytics_consent")) prefs.getBoolean("analytics_consent", false) else null
        set(value) = prefs.edit().apply { if (value == null) remove("analytics_consent") else putBoolean("analytics_consent", value) }.apply()

    /** After the wake word, simple commands run on the phone (no Gemini) when it can hear them. */
    var localCommands: Boolean
        get() = prefs.getBoolean("local_commands", true)
        set(value) = prefs.edit().putBoolean("local_commands", value).apply()

    /**
     * Let local commands use the phone's network speech service when it has no on-device one.
     * Off by default: that service sends the audio to its provider (usually Google).
     */
    var networkSpeech: Boolean
        get() = prefs.getBoolean("network_speech", false)
        set(value) = prefs.edit().putBoolean("network_speech", value).apply()

    /** Learn on the phone how this user uses JARVIS (learn/Habits). */
    /** Opt-in spoken notification briefings ([app.shilex.android.notify.Briefer]). */
    var briefingOn: Boolean
        get() = prefs.getBoolean("briefing_on", false)
        set(value) = prefs.edit().putBoolean("briefing_on", value).apply()

    /** Apps the briefing may read (package names); empty until the user chooses. */
    var briefingApps: Set<String>
        get() = prefs.getStringSet("briefing_apps", emptySet()).orEmpty().toSet()
        set(value) = prefs.edit().putStringSet("briefing_apps", value).apply()

    /** Apps the briefing reads first. */
    var briefingPriority: Set<String>
        get() = prefs.getStringSet("briefing_priority", emptySet()).orEmpty().toSet()
        set(value) = prefs.edit().putStringSet("briefing_priority", value).apply()

    /** Opt-in "Learn my routines": count the user's own successful commands to offer routines. */
    var routinesLearning: Boolean
        get() = prefs.getBoolean("routines_learning", false)
        set(value) = prefs.edit().putBoolean("routines_learning", value).apply()

    /** Approved routines and taught phrases are used (they stay saved when off). */
    var routinesOn: Boolean
        get() = prefs.getBoolean("routines_on", true)
        set(value) = prefs.edit().putBoolean("routines_on", value).apply()

    /** Seconds JARVIS waits for the next command after "Hey Jarvis" (0 = until told to stop). */
    var listenSeconds: Int
        get() = prefs.getInt("listen_seconds", app.shilex.android.local.ListenWindow.DEFAULT_SECONDS)
        set(value) = prefs.edit().putInt("listen_seconds", value).apply()

    /** "Hey Jarvis" works on a locked phone, for safe requests and confirmed calls ([LockedUse]). */
    var lockScreenUse: Boolean
        get() = prefs.getBoolean("lock_screen_use", true)
        set(value) = prefs.edit().putBoolean("lock_screen_use", value).apply()

    var learning: Boolean
        get() = prefs.getBoolean("learning", true)
        set(value) = prefs.edit().putBoolean("learning", value).apply()

    /** The first-run setup was finished (or skipped) once. */
    var onboarded: Boolean
        get() = prefs.getBoolean("onboarded", false)
        set(value) = prefs.edit().putBoolean("onboarded", value).apply()

    /** The floating orb over other apps (needs "Display over other apps"). */
    var floatingOrb: Boolean
        get() = prefs.getBoolean("floating_orb", false)
        set(value) = prefs.edit().putBoolean("floating_orb", value).apply()

    /** Keeps the anime companion playfully roaming over other apps even when voice chat is idle. */
    var companionRoamEnabled: Boolean
        get() = prefs.getBoolean("companion_roam_enabled", false)
        set(value) = prefs.edit().putBoolean("companion_roam_enabled", value).apply()

    /** Where the user last left the floating orb, in screen pixels; -1 = not moved yet. */
    var orbX: Int
        get() = prefs.getInt("orb_x", -1)
        set(value) = prefs.edit().putInt("orb_x", value).apply()

    var orbY: Int
        get() = prefs.getInt("orb_y", -1)
        set(value) = prefs.edit().putInt("orb_y", value).apply()

    /** The last city asked about; weather questions without a city use it. */
    var homeCity: String
        get() = prefs.getString("home_city", "") ?: ""
        set(value) = prefs.edit().putString("home_city", value).apply()

    /** Optional name the user asked JARVIS to recognize and call them by. */
    var userName: String
        get() = prefs.getString("user_name", "")?.trim().orEmpty()
        set(value) = prefs.edit().putString("user_name", value.trim().take(60)).apply()

    /** True once the real developer password (verified via MD5 hash) has been entered in Settings. */
    var isDeveloperVerified: Boolean
        get() = prefs.getBoolean("developer_verified", false)
        set(value) = prefs.edit().putBoolean("developer_verified", value).apply()

    /** Busy call assistant mode: enables talking to callers on the user's behalf when busy. */
    var busyCallMode: Boolean
        get() = prefs.getBoolean("busy_call_mode", false)
        set(value) = prefs.edit().putBoolean("busy_call_mode", value).apply()

    /** Auto-answer incoming calls after ~2.5s when Busy call assistant mode is active. */
    var busyAutoAnswer: Boolean
        get() = prefs.getBoolean("busy_auto_answer", false)
        set(value) = prefs.edit().putBoolean("busy_auto_answer", value).apply()

    /** Custom reason spoken to callers when the user is busy. */
    var busyCallReason: String
        get() = prefs.getString("busy_call_reason", DEFAULT_BUSY_REASON)?.trim().orEmpty().ifEmpty { DEFAULT_BUSY_REASON }
        set(value) {
            val cleaned = value.trim().take(100)
            prefs.edit().apply {
                if (cleaned.isEmpty()) remove("busy_call_reason") else putString("busy_call_reason", cleaned)
            }.apply()
        }

    /** Guarded AEC-safe speakerphone volume (72%) to avoid speaker clipping & modem AEC/NS suppression. */
    var busyAecSafeMode: Boolean
        get() = prefs.getBoolean("busy_aec_safe_mode", false)
        set(value) = prefs.edit().putBoolean("busy_aec_safe_mode", value).apply()

    /** Universal on-device speaker identification & per-speaker personalization (disabled). */
    var speakerRecognitionEnabled: Boolean
        get() = prefs.getBoolean("speaker_recognition_enabled", false)
        set(value) = prefs.edit().putBoolean("speaker_recognition_enabled", value).apply()

    /** Gemini Live API built-in Google Search grounding for live real-time answers by voice. */
    var geminiGoogleSearch: Boolean
        get() = prefs.getBoolean("gemini_google_search", true)
        set(value) = prefs.edit().putBoolean("gemini_google_search", value).apply()

    /** Gemini Live API emotional tone-adaptive voice replies (auto-falls back if unsupported). */
    var geminiAffectiveDialog: Boolean
        get() = prefs.getBoolean("gemini_affective_dialog", true)
        set(value) = prefs.edit().putBoolean("gemini_affective_dialog", value).apply()

    /** Gemini Live API proactive audio: replies intelligently only when directly addressed. */
    var geminiProactiveAudio: Boolean
        get() = prefs.getBoolean("gemini_proactive_audio", false)
        set(value) = prefs.edit().putBoolean("gemini_proactive_audio", value).apply()

    /** Gemini Live API backend code execution for exact math and data calculations. */
    var geminiCodeExecution: Boolean
        get() = prefs.getBoolean("gemini_code_execution", false)
        set(value) = prefs.edit().putBoolean("gemini_code_execution", value).apply()

    /** Gemini Live extended reasoning depth (Off keeps lowest voice latency). */
    var geminiThinkingLevel: ThinkingLevel
        get() = ThinkingLevel.fromId(prefs.getString("gemini_thinking_level", null))
        set(value) = prefs.edit().putString("gemini_thinking_level", value.id).apply()

    /** Conversational attitude/personality style (Human default pushes back naturally instead of robotic apologies). */
    var personalityMode: PersonalityMode
        get() = PersonalityMode.fromId(prefs.getString("personality_mode", null))
        set(value) = prefs.edit().putString("personality_mode", value.id).apply()

    /** Calls [onChange] after any setting changes, from any screen or the notification. */
    fun watch(onChange: () -> Unit): SharedPreferences.OnSharedPreferenceChangeListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> onChange() }
            .also(prefs::registerOnSharedPreferenceChangeListener)

    fun unwatch(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.unregisterOnSharedPreferenceChangeListener(listener)

    val speechLanguages: List<String> = listOf("en-IN", "hi-IN")

    companion object {
        const val DEFAULT_MODEL = "gemini-3.1-flash-live-preview"
        const val DEFAULT_BUSY_REASON = "abhi busy hain"
    }
}

/** Visual style for the floating & in-app assistant animation. */
enum class AvatarStyle(val id: String, val label: String) {
    Orb("orb", "4:4 Animated Orb"),
    Anime("anime", "Anime Avatar");

    companion object {
        fun fromId(id: String?): AvatarStyle =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: Orb
    }
}

/** Comfortable portrait display size for the anime assistant overlay and Home stage. */
enum class AssistantAvatarSize(val id: String, val label: String, val scaleFactor: Float) {
    Compact("compact", "Small", 0.84f),
    Medium("medium", "Medium", 1.0f),
    Large("large", "Large", 1.18f);

    companion object {
        fun fromId(id: String?): AssistantAvatarSize =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: Medium
    }
}

/** Reasoning depth for Gemini Live extended-thinking models. */
enum class ThinkingLevel(val id: String, val label: String, val apiValue: String?) {
    Off("off", "Fast (Off)", null),
    Low("low", "Low", "LOW"),
    Medium("medium", "Medium", "MEDIUM"),
    High("high", "Deep", "HIGH");

    companion object {
        fun fromId(id: String?): ThinkingLevel =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: Off
    }
}

/** Conversational tone & attitude for Jarvis while keeping core safety boundaries intact. */
enum class PersonalityMode(val id: String, val label: String, val summary: String) {
    Human("human", "Human", "Natural & witty — pushes back playfully instead of robotic apologies."),
    Bold("bold", "Bold", "Extra attitude, sharp comebacks, cheeky banter & playful roasts."),
    Polite("polite", "Polite", "Calm, warm, and consistently gentle.");

    companion object {
        fun fromId(id: String?): PersonalityMode =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: Human
    }
}
