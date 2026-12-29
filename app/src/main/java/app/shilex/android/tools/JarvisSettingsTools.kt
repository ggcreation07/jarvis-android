package app.shilex.android.tools

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import app.shilex.android.Diag
import app.shilex.android.MainActivity
import app.shilex.android.assistant.Languages
import app.shilex.android.assistant.VoiceService
import app.shilex.android.assistant.VoiceSession
import app.shilex.android.control.ControlService
import app.shilex.android.data.AssistantCatalog
import app.shilex.android.data.AssistantCategory
import app.shilex.android.data.AvatarStyle
import app.shilex.android.data.Settings
import app.shilex.android.local.ListenWindow
import app.shilex.android.notify.NotificationWatch
import app.shilex.android.orb.FloatingOrb
import app.shilex.android.permissions.PermissionManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** One-shot in-app navigation signal so voice commands can open Jarvis's Settings tab immediately. */
object JarvisSettingsNavigator {
    private val _openRequests = MutableStateFlow(0)
    val openRequests: StateFlow<Int> = _openRequests.asStateFlow()

    fun requestOpenSettings() {
        _openRequests.value += 1
    }
}

/**
 * Pure JVM-testable resolver & normalizer for Jarvis's own voice-controlled settings.
 * Supports natural English, Hindi, Hinglish, and Marathi aliases without any Android dependency.
 */
object JarvisSettingsResolver {
    data class CharacterEntry(val id: String, val name: String, val category: AssistantCategory, val style: String)

    /** Mirrors all 12 built-in anime avatars in [app.shilex.android.ui.AnimeCharacterCatalog]. */
    val CHARACTERS: List<CharacterEntry> = listOf(
        CharacterEntry("f_cyber", "Nova", AssistantCategory.Female, "Cyber"),
        CharacterEntry("f_sakura", "Sakura", AssistantCategory.Female, "Classic"),
        CharacterEntry("f_cloud", "Mina", AssistantCategory.Female, "Street"),
        CharacterEntry("f_star", "Astra", AssistantCategory.Female, "Celestial"),
        CharacterEntry("f_diya", "Diya", AssistantCategory.Female, "Desi"),
        CharacterEntry("f_yuki", "Yuki", AssistantCategory.Female, "Hoodie"),
        CharacterEntry("m_cyber", "Kai", AssistantCategory.Male, "Cyber"),
        CharacterEntry("m_kaze", "Kaze", AssistantCategory.Male, "Street"),
        CharacterEntry("m_haru", "Haru", AssistantCategory.Male, "Academy"),
        CharacterEntry("m_ren", "Ren", AssistantCategory.Male, "Fantasy"),
        CharacterEntry("m_aarav", "Aarav", AssistantCategory.Male, "Desi"),
        CharacterEntry("m_dev", "Dev", AssistantCategory.Male, "Varsity"),
    )

    fun parseCategory(raw: String): AssistantCategory? = when (raw.trim().lowercase()) {
        "male", "boy", "man", "ladka", "purush", "m" -> AssistantCategory.Male
        "female", "girl", "woman", "ladki", "mahila", "f" -> AssistantCategory.Female
        else -> null
    }

    fun parseAvatarStyle(raw: String): AvatarStyle? = when (raw.trim().lowercase()) {
        "orb", "ball", "circle", "sphere", "gola", "4:4", "4x4" -> AvatarStyle.Orb
        "anime", "avatar", "character", "3d", "cartoon", "anime_avatar" -> AvatarStyle.Anime
        else -> null
    }

    /** Matches a voice ID across both Male and Female catalogs (e.g. "Aoede", "fenrir", "puck"). */
    fun resolveVoice(raw: String): Pair<AssistantCategory, String>? {
        val wanted = raw.trim()
        if (wanted.isEmpty()) return null
        val allVoices = AssistantCatalog.maleVoices + AssistantCatalog.femaleVoices
        val match = allVoices.firstOrNull {
            it.id.equals(wanted, ignoreCase = true) || it.label.equals(wanted, ignoreCase = true)
        } ?: return null
        return match.category to match.id
    }

    /** Matches any of the 12 built-in anime avatars by ID (f_sakura) or friendly name (Sakura, Kai). */
    fun resolveCharacter(raw: String): CharacterEntry? {
        val wanted = raw.trim().lowercase()
        if (wanted.isEmpty()) return null
        return CHARACTERS.firstOrNull {
            it.id.lowercase() == wanted || it.name.lowercase() == wanted
        }
    }

    /** Matches 99+ Gemini Live languages plus natural Hindi/Hinglish/Gavthi aliases. */
    fun resolveLanguage(raw: String): String? {
        val wanted = raw.trim().lowercase()
        if (wanted.isEmpty()) return null
        return when (wanted) {
            "auto", "automatic", "same", "detect" -> Languages.AUTO
            "hinglish", "hindi english", "hindi-english" -> Languages.HINGLISH
            "gavthi", "deshi", "desi", "gavthi marathi", "deshi marathi", "desi marathi", "gavran", "gavran marathi", "mr-gavthi" ->
                Languages.GAVTHI_MARATHI
            "english", "eng", "en" -> "en"
            "hindi", "hi", "hin" -> "hi"
            "marathi", "mr", "mar" -> "mr"
            "gujarati", "gu", "guj" -> "gu"
            "punjabi", "pa" -> "pa"
            "bengali", "bangla", "bn" -> "bn"
            "tamil", "ta" -> "ta"
            "telugu", "te" -> "te"
            "kannada", "kn" -> "kn"
            "malayalam", "ml" -> "ml"
            "urdu", "ur" -> "ur"
            else -> Languages.find(wanted)
        }
    }

    /** Normalizes listen-window duration to the closest supported [ListenWindow.CHOICES] value. */
    fun normalizeListenSeconds(seconds: Int): Int {
        if (seconds <= 0) return 0
        return ListenWindow.CHOICES.filter { it > 0 }.minByOrNull { kotlin.math.abs(it - seconds) }
            ?: ListenWindow.DEFAULT_SECONDS
    }

    /** Canonical screen key for opening Jarvis Settings or exact Android permission pages. */
    fun normalizeOpenScreen(raw: String): String? = when (raw.trim().lowercase().replace('-', '_').replace(' ', '_')) {
        "jarvis_settings", "settings", "app_settings", "own_settings" -> "jarvis_settings"
        "accessibility", "accessibility_permission", "accessibility_settings" -> "accessibility"
        "default_assistant", "assistant", "set_default", "digital_assistant" -> "default_assistant"
        "overlay", "display_over_other_apps", "floating_overlay", "draw_over_apps" -> "overlay"
        "notification_access", "notifications_access", "notification_listener" -> "notification_access"
        "battery", "battery_optimization", "unrestricted_battery" -> "battery"
        "auto_revoke", "unused_app", "pause_app_activity" -> "auto_revoke"
        "app_info", "permissions", "app_permissions" -> "app_info"
        else -> null
    }
}

/**
 * Gemini Live tools allowing users to inspect and change Jarvis's own settings purely by talking
 * — ideal when a user doesn't know where a setting or permission lives in the app.
 */
object JarvisSettingsTools {
    fun all(): List<PhoneTool> = listOf(GetSettings, SetSettings)

    private object GetSettings : PhoneTool {
        override val name = "jarvis_settings_get"

        override fun declaration() = Schema.function(
            name,
            "Reads all of Jarvis's current settings, voice/persona/avatar choices, and Android permission statuses (Accessibility, Default Assistant, Overlay, Notification Access, Battery Unrestricted). Call this whenever the user asks what their current Jarvis settings are or before suggesting options.",
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val ctx = host.context
            val s = Settings(ctx)
            val cat = s.assistantCategory
            val pm = ctx.getSystemService(PowerManager::class.java)
            val batteryUnrestricted = pm?.isIgnoringBatteryOptimizations(ctx.packageName) == true
            val activeCharId = s.activeAvatarCharacterId(cat)
            val activeChar = JarvisSettingsResolver.CHARACTERS.firstOrNull { it.id == activeCharId }

            val out = JSONObject()
                .put("status", "done")
                .put("assistant_category", cat.id)
                .put("assistant_name", s.assistantName)
                .put("voice", s.voice)
                .put("available_voices", JSONArray(AssistantCatalog.voicesFor(cat).map { "${it.id} (${it.style})" }))
                .put("avatar_style", s.avatarStyle.id)
                .put("avatar_character", activeChar?.let { "${it.name} (${it.id}, ${it.style})" } ?: activeCharId)
                .put("available_characters", JSONArray(JarvisSettingsResolver.CHARACTERS.filter { it.category == cat }.map { "${it.name} (${it.style})" }))
                .put("reply_language", s.replyLanguage)
                .put("reply_language_label", Languages.label(s.replyLanguage))
                .put("user_name", s.userName)
                .put("wake_word", s.wakeWord)
                .put("hands_free", s.handsFree)
                .put("listen_seconds", s.listenSeconds)
                .put("talk_over", s.talkOver)
                .put("wave_to_stop", s.waveToStop)
                .put("noise_cancellation", s.noiseCancellation)
                .put("half_duplex", s.halfDuplex)
                .put("lock_screen_use", s.lockScreenUse)
                .put("local_commands", s.localCommands)
                .put("network_speech", s.networkSpeech)
                .put("learning", s.learning)
                .put("routines_on", s.routinesOn)
                .put("routines_learning", s.routinesLearning)
                .put("briefing_on", s.briefingOn)
                .put("busy_call_mode", s.busyCallMode)
                .put("busy_auto_answer", s.busyAutoAnswer)
                .put("busy_call_reason", s.busyCallReason)
                .put("busy_aec_safe_mode", s.busyAecSafeMode)
                .put("floating_orb", s.floatingOrb)
                .put("permissions", JSONObject()
                    .put("accessibility_on", ControlService.instance != null)
                    .put("default_assistant_on", PermissionManager.isDefaultAssistant(ctx))
                    .put("overlay_allowed", FloatingOrb.allowed(ctx))
                    .put("notification_access_on", NotificationWatch.allowed(ctx))
                    .put("battery_unrestricted", batteryUnrestricted)
                    .put("auto_revoke_exempt", PermissionManager.isAutoRevokeExempt(ctx)),
                )
            return out
        }
    }

    private object SetSettings : PhoneTool {
        override val name = "jarvis_settings_set"

        override fun declaration() = Schema.function(
            name,
            "Changes one or more of Jarvis's own settings directly by voice/chat, or opens Jarvis's Settings tab / exact Android permission screen when the user doesn't know where to find it. Supports persona (male/female), name, voice, avatar style (orb/anime), anime character (Nova, Sakura, Mina, Astra, Diya, Yuki, Kai, Kaze, Haru, Ren, Aarav, Dev), reply language (auto, hinglish, mr-gavthi/deshi marathi, en, hi, mr, gu, etc.), user name, wake word, hands-free mode, listen timeout seconds (15/20/30/60/0=never), talk over, wave to stop, noise cancellation, half duplex, lock screen use, local commands, network speech, learning, routines, notification briefing, busy call mode/auto-answer/reason/AEC-safe mode, and floating orb. Never ask the user to manually navigate menus when you can apply the setting directly here.",
            Schema.string("assistant_category", "Persona gender: male or female.", required = false, choices = listOf("male", "female")),
            Schema.string("assistant_name", "New name for the assistant (e.g. JARVIS, FRIDAY, Buddy).", required = false),
            Schema.string("voice", "Voice ID (Male: Puck, Achird, Sadachbia, Zubenelgenubi, Enceladus, Charon, Fenrir, Orus. Female: Aoede, Leda, Zephyr, Autonoe, Callirrhoe, Laomedeia, Achernar, Kore).", required = false),
            Schema.string("avatar_style", "Avatar style: orb or anime.", required = false, choices = listOf("orb", "anime")),
            Schema.string("avatar_character", "Anime character name or ID (Female: Nova, Sakura, Mina, Astra, Diya, Yuki. Male: Kai, Kaze, Haru, Ren, Aarav, Dev).", required = false),
            Schema.string("reply_language", "Language code or name: auto, hinglish, mr-gavthi (Deshi/Gavthi Marathi), en, hi, mr, gu, pa, bn, ta, te, kn, ml, ur, etc.", required = false),
            Schema.string("user_name", "User's own name to remember and greet by (pass empty string only if user explicitly wants it cleared).", required = false),
            Schema.boolean("wake_word", "Turn 'Hey Jarvis' wake word listening on or off."),
            Schema.boolean("hands_free", "Turn Hands-free mode on or off (turning on also enables wake_word)."),
            Schema.integer("listen_seconds", "Seconds to wait for next command after wake word: 15, 20, 30, 60, or 0 for Never."),
            Schema.boolean("talk_over", "Allow interrupting replies by speaking over them."),
            Schema.boolean("wave_to_stop", "Wave hand over proximity sensor to stop a reply."),
            Schema.boolean("noise_cancellation", "Dual-mic / DSP noise cancellation during voice chat."),
            Schema.boolean("half_duplex", "Mute mic while speaking when not using headphones."),
            Schema.boolean("lock_screen_use", "Allow safe 'Hey Jarvis' commands while the phone is locked."),
            Schema.boolean("local_commands", "Run simple commands locally on the phone."),
            Schema.boolean("network_speech", "Allow network speech fallback for local commands."),
            Schema.boolean("learning", "Learn user habits on this phone."),
            Schema.boolean("routines_on", "Use approved routines and taught phrases."),
            Schema.boolean("routines_learning", "Learn candidate routines from repeated commands."),
            Schema.boolean("briefing_on", "Turn spoken notification briefings on or off."),
            Schema.boolean("busy_call_mode", "Turn Busy Call Assistant mode on or off."),
            Schema.boolean("busy_auto_answer", "Auto-answer incoming calls when Busy Call mode is on."),
            Schema.string("busy_call_reason", "Custom reason spoken to callers when user is busy (e.g. 'meeting mein hain', 'driving kar rahe hain').", required = false),
            Schema.boolean("busy_aec_safe_mode", "Guarded speakerphone volume for echo-safe busy calls."),
            Schema.boolean("floating_orb", "Enable or disable the floating orb overlay preference."),
            Schema.string(
                "open_screen",
                "Optional: open Jarvis's Settings screen or a specific Android permission screen that Android requires the user to toggle manually.",
                required = false,
                choices = listOf("jarvis_settings", "accessibility", "default_assistant", "overlay", "notification_access", "battery", "auto_revoke", "app_info"),
            ),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val ctx = host.context
            val app = ctx.applicationContext
            val s = Settings(ctx)
            val changes = mutableListOf<String>()
            val notes = mutableListOf<String>()

            val oldCategory = s.assistantCategory
            val oldVoice = s.voice
            val oldName = s.assistantName
            var personaDirty = false
            var targetCategory = oldCategory

            // 1. Persona category (male / female)
            if (args.has("assistant_category") && !args.isNull("assistant_category")) {
                val raw = args.text("assistant_category")
                val parsed = JarvisSettingsResolver.parseCategory(raw)
                if (parsed == null) {
                    return Results.failed("invalid_category", "Unknown category '$raw'. Choose male or female.")
                }
                if (parsed != oldCategory) {
                    val wasDefaultName = oldName.equals(AssistantCategory.Male.defaultName, ignoreCase = true) ||
                        oldName.equals(AssistantCategory.Female.defaultName, ignoreCase = true)
                    targetCategory = parsed
                    s.assistantCategory = parsed
                    if (wasDefaultName && !args.has("assistant_name")) {
                        s.assistantName = parsed.defaultName
                    }
                    if (!args.has("voice")) {
                        s.voice = parsed.defaultVoice
                    }
                    personaDirty = true
                    changes += "category set to ${parsed.label}"
                }
            }

            // 2. Anime character (auto-switches category & sets avatar_style = Anime)
            if (args.has("avatar_character") && !args.isNull("avatar_character")) {
                val raw = args.text("avatar_character")
                val entry = JarvisSettingsResolver.resolveCharacter(raw)
                if (entry == null) {
                    val choices = JarvisSettingsResolver.CHARACTERS.joinToString { "${it.name} (${it.category.label})" }
                    return Results.failed("invalid_character", "Unknown character '$raw'. Available characters: $choices.")
                }
                if (entry.category != targetCategory) {
                    targetCategory = entry.category
                    s.assistantCategory = entry.category
                    if (!args.has("voice")) s.voice = entry.category.defaultVoice
                    val wasDefaultName = s.assistantName.equals(AssistantCategory.Male.defaultName, ignoreCase = true) ||
                        s.assistantName.equals(AssistantCategory.Female.defaultName, ignoreCase = true)
                    if (wasDefaultName && !args.has("assistant_name")) s.assistantName = entry.category.defaultName
                    personaDirty = true
                }
                s.setActiveAvatarCharacterId(entry.id, entry.category)
                s.avatarStyle = AvatarStyle.Anime
                changes += "avatar character set to ${entry.name} (${entry.style}, Anime mode)"
            }

            // 3. Avatar style (orb / anime)
            if (args.has("avatar_style") && !args.isNull("avatar_style")) {
                val raw = args.text("avatar_style")
                val parsed = JarvisSettingsResolver.parseAvatarStyle(raw)
                if (parsed == null) {
                    return Results.failed("invalid_avatar_style", "Unknown avatar style '$raw'. Choose orb or anime.")
                }
                s.avatarStyle = parsed
                changes += "avatar style set to ${parsed.label}"
            }

            // 4. Voice (auto-matches category if user asked for an opposite-gender voice)
            if (args.has("voice") && !args.isNull("voice")) {
                val raw = args.text("voice")
                val resolved = JarvisSettingsResolver.resolveVoice(raw)
                if (resolved == null) {
                    val maleList = AssistantCatalog.maleVoices.joinToString { it.id }
                    val femaleList = AssistantCatalog.femaleVoices.joinToString { it.id }
                    return Results.failed("invalid_voice", "Unknown voice '$raw'. Male voices: $maleList. Female voices: $femaleList.")
                }
                val (voiceCat, voiceId) = resolved
                if (voiceCat != s.assistantCategory) {
                    targetCategory = voiceCat
                    s.assistantCategory = voiceCat
                    val wasDefaultName = s.assistantName.equals(AssistantCategory.Male.defaultName, ignoreCase = true) ||
                        s.assistantName.equals(AssistantCategory.Female.defaultName, ignoreCase = true)
                    if (wasDefaultName && !args.has("assistant_name")) s.assistantName = voiceCat.defaultName
                    notes += "Switched persona to ${voiceCat.label} to match voice $voiceId."
                }
                s.voice = voiceId
                personaDirty = true
                changes += "voice set to $voiceId"
            }

            // 5. Assistant name
            if (args.has("assistant_name") && !args.isNull("assistant_name")) {
                val newName = AssistantCatalog.normalizeName(args.text("assistant_name"), s.assistantCategory)
                s.assistantName = newName
                personaDirty = true
                changes += "assistant name set to $newName"
            }

            // 6. Reply language
            var newLanguage: String? = null
            if (args.has("reply_language") && !args.isNull("reply_language")) {
                val raw = args.text("reply_language")
                val resolved = JarvisSettingsResolver.resolveLanguage(raw)
                if (resolved == null) {
                    return Results.failed("invalid_language", "Language '$raw' is not recognized. Try auto, hinglish, mr-gavthi, en, hi, mr, gu, etc.")
                }
                s.replyLanguage = resolved
                newLanguage = resolved
                changes += "reply language set to ${Languages.label(resolved)}"
            }

            // 7. User name
            var userNameChanged: String? = null
            if (args.has("user_name") && !args.isNull("user_name")) {
                val cleaned = args.text("user_name").take(60)
                s.userName = cleaned
                userNameChanged = cleaned
                changes += if (cleaned.isEmpty()) "user name cleared" else "user name set to $cleaned"
            }

            // 8. Wake word & Hands-free (start/stop VoiceService cleanly on main thread)
            var wakeChanged = false
            if (args.has("hands_free") && !args.isNull("hands_free")) {
                val on = args.optBoolean("hands_free")
                s.handsFree = on
                if (on) s.wakeWord = true
                wakeChanged = true
                changes += "hands-free mode turned ${if (on) "ON" else "OFF"}"
            }
            if (args.has("wake_word") && !args.isNull("wake_word")) {
                val on = args.optBoolean("wake_word")
                s.wakeWord = on
                if (!on) s.handsFree = false
                wakeChanged = true
                changes += "wake word ('Hey Jarvis') turned ${if (on) "ON" else "OFF"}"
            }

            // 9. Listen window seconds
            if (args.has("listen_seconds") && !args.isNull("listen_seconds")) {
                val normalized = JarvisSettingsResolver.normalizeListenSeconds(args.optInt("listen_seconds", ListenWindow.DEFAULT_SECONDS))
                s.listenSeconds = normalized
                changes += if (normalized == 0) "listen timeout set to Never (stays active until stopped)" else "listen timeout set to $normalized seconds"
            }

            // 10. Boolean voice/behaviour toggles
            fun toggle(key: String, label: String, write: (Boolean) -> Unit) {
                if (args.has(key) && !args.isNull(key)) {
                    val v = args.optBoolean(key)
                    write(v)
                    changes += "$label turned ${if (v) "ON" else "OFF"}"
                }
            }
            toggle("talk_over", "talk-over interrupt") { s.talkOver = it }
            toggle("wave_to_stop", "wave-to-stop") { s.waveToStop = it }
            toggle("noise_cancellation", "noise cancellation") { s.noiseCancellation = it }
            toggle("half_duplex", "half-duplex mic mute") { s.halfDuplex = it }
            toggle("lock_screen_use", "lock screen use") { s.lockScreenUse = it }
            toggle("local_commands", "local commands") { s.localCommands = it }
            toggle("network_speech", "network speech fallback") { s.networkSpeech = it }
            toggle("learning", "habit learning") { s.learning = it }
            toggle("routines_on", "routines") { s.routinesOn = it }
            toggle("routines_learning", "routine learning") { s.routinesLearning = it }
            toggle("busy_call_mode", "busy call assistant mode") { s.busyCallMode = it }
            toggle("busy_auto_answer", "busy call auto-answer") { s.busyAutoAnswer = it }
            toggle("busy_aec_safe_mode", "busy call echo-safe mode") { s.busyAecSafeMode = it }

            if (args.has("briefing_on") && !args.isNull("briefing_on")) {
                val on = args.optBoolean("briefing_on")
                s.briefingOn = on
                changes += "notification briefing turned ${if (on) "ON" else "OFF"}"
                if (on && !NotificationWatch.allowed(ctx)) {
                    notes += "Notification Access permission is still off — tell the user to turn it on (you can open it with open_screen='notification_access')."
                }
            }

            if (args.has("busy_call_reason") && !args.isNull("busy_call_reason")) {
                val reason = args.text("busy_call_reason").take(100)
                s.busyCallReason = reason
                changes += "busy call reason set to \"${s.busyCallReason}\""
            }

            if (args.has("floating_orb") && !args.isNull("floating_orb")) {
                val on = args.optBoolean("floating_orb")
                s.floatingOrb = on
                changes += "floating orb turned ${if (on) "ON" else "OFF"}"
                if (on && !FloatingOrb.allowed(ctx)) {
                    notes += "Display over other apps permission is not granted yet — offer to open it with open_screen='overlay'."
                }
            }

            // 11. Optional navigation to Jarvis Settings or Android permission page
            val openRaw = if (args.has("open_screen") && !args.isNull("open_screen")) args.text("open_screen") else ""
            val openScreen = if (openRaw.isNotEmpty()) JarvisSettingsResolver.normalizeOpenScreen(openRaw) else null
            if (openRaw.isNotEmpty() && openScreen == null) {
                return Results.failed("invalid_screen", "Unknown screen '$openRaw'.")
            }

            // Apply live side-effects on Main thread cleanly.
            val main = Handler(Looper.getMainLooper())
            if (wakeChanged) {
                main.post {
                    if (!s.wakeWord && !s.handsFree) {
                        app.stopService(Intent(app, VoiceService::class.java))
                    } else {
                        VoiceService.start(app)
                    }
                }
            }
            if (userNameChanged != null) {
                main.post { VoiceSession.get(app).notifyUserNameChanged(userNameChanged) }
            }
            if (newLanguage != null) {
                main.post { VoiceSession.get(app).notifyLanguageChanged(newLanguage) }
            }
            if (personaDirty) {
                val voiceChanged = !oldVoice.equals(s.voice, ignoreCase = true)
                val cat = s.assistantCategory
                val name = s.assistantName
                val voice = s.voice
                main.post {
                    VoiceSession.get(app).notifyPersonaChanged(cat, name, voice, voiceChanged)
                }
            }
            if (openScreen != null) {
                main.post {
                    when (openScreen) {
                        "jarvis_settings" -> {
                            JarvisSettingsNavigator.requestOpenSettings()
                            app.startActivity(
                                Intent(app, MainActivity::class.java)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                            )
                        }
                        "accessibility" -> PermissionManager.openAccessibilitySettings(app)
                        "default_assistant" -> PermissionManager.openDefaultAssistantFallback(app, showGuidanceToast = true)
                        "overlay" -> PermissionManager.openOverlaySettings(app)
                        "notification_access" -> PermissionManager.openNotificationListenerSettings(app)
                        "battery" -> PermissionManager.openBatteryOptimizationSettings(app)
                        "auto_revoke" -> PermissionManager.openAutoRevokeSettings(app)
                        "app_info" -> PermissionManager.openAppInfo(app)
                    }
                }
                changes += "opened ${openScreen.replace('_', ' ')} screen"
            }

            if (changes.isEmpty()) {
                return Results.failed("no_changes", "No setting values were provided. Call jarvis_settings_get or specify which setting to change.")
            }

            Diag.i("settings_tool: ${changes.joinToString("; ")}")
            val summary = buildString {
                append("Updated: ")
                append(changes.joinToString(", "))
                append('.')
                if (notes.isNotEmpty()) {
                    append(' ')
                    append(notes.joinToString(" "))
                }
            }
            return Results.done(summary)
        }
    }
}
