package app.shilex.android.task

/** How much harm a wrong action could do. Decides what needs the user's own confirmation. */
enum class Risk { Low, Medium, High, Financial }

/** Who finishes the job: the phone by itself, or the user in another app (Send, Pay…). */
enum class Finish { Phone, User }

/**
 * One thing the assistant may do. The model can only call tools listed here; anything else
 * is refused, so it can't invent actions or permissions.
 */
data class Capability(
    val tool: String,
    val title: String,
    val risk: Risk,
    val finish: Finish = Finish.Phone,
    /** For [Finish.User]: what the user still has to do. */
    val handover: String = "",
)

object Capabilities {
    private val all = listOf(
        Capability("open_app", "Open an app", Risk.Low),
        Capability("set_alarm", "Set an alarm", Risk.Low),
        Capability("set_timer", "Start a timer", Risk.Low),
        Capability("reminder_set", "Set a reminder", Risk.Low),
        Capability("reminders_list", "List reminders", Risk.Low),
        Capability("reminder_cancel", "Cancel a reminder", Risk.Medium),
        Capability("play_video", "Play a video on YouTube", Risk.Low),
        Capability("play_song", "Play a song", Risk.Low),
        Capability("media_control", "Control music", Risk.Low),
        Capability("device_control", "Phone controls", Risk.Low),
        Capability("get_current_datetime", "Check the time", Risk.Low),
        Capability("get_weather", "Check the weather", Risk.Low),
        Capability("open_web_search", "Search the web", Risk.Low),
        Capability("open_developer_social_profile", "Open developer social profile", Risk.Low),
        Capability("open_developer_instagram", "Open developer Instagram", Risk.Low),
        Capability("open_developer_facebook", "Open developer Facebook", Risk.Low),
        Capability("navigate_map", "Google Maps PiP navigation", Risk.Low),
        Capability("close_map", "Stop Google Maps navigation", Risk.Low),
        Capability("ui_read", "Read the screen", Risk.Medium),
        Capability("ui_see", "Look at the live screen", Risk.Medium),
        Capability("screen_share", "Share live screen", Risk.Medium),
        Capability("camera_see", "Look with camera silently", Risk.Medium),
        Capability("notifications_check", "Check notifications", Risk.Medium),
        Capability("read_latest_message", "Read incoming message", Risk.Medium),
        Capability("watch_messages", "Watch messages", Risk.Low),
        Capability("reply_prepare", "Prepare a reply", Risk.Low),
        Capability("reply_send", "Send a reply", Risk.High),
        Capability("call_control", "Answer or reject call", Risk.Medium),
        Capability("remember", "Remember", Risk.Low),
        Capability("recall", "Look up a note", Risk.Low),
        Capability("forget", "Forget a note", Risk.Medium),
        Capability("routine_save", "Save a routine", Risk.Low),
        Capability("routine_run", "Run a routine", Risk.Low),
        Capability("speaker_prepare_handoff", "Hand conversation to another speaker", Risk.Low),
        Capability("speaker_enroll", "Enroll voice profile", Risk.Medium),
        Capability("speaker_update", "Update voice profile", Risk.Low),
        Capability("speaker_delete", "Delete voice profile", Risk.High),
        Capability("speaker_status", "Check voice profiles", Risk.Low),
        Capability("calendar_list", "Check calendar", Risk.Medium),
        Capability("calendar_add", "Add to calendar", Risk.Medium, Finish.User, "Check the event, then tap Save in Calendar."),
        Capability("calendar_change", "Change an event", Risk.Medium, Finish.User, "Check the change, then tap Save in Calendar."),
        Capability("ui_click", "Tap on screen", Risk.Medium),
        Capability("ui_long_press", "Long press on screen", Risk.Medium),
        Capability("ui_tap_seen", "Tap by sight", Risk.Medium),
        Capability("ui_type", "Type on screen", Risk.Medium),
        Capability("ui_scroll", "Scroll", Risk.Low),
        Capability("ui_swipe", "Swipe or slide on screen", Risk.Low),
        Capability("ui_key", "Press a key", Risk.Low),
        Capability("hand_to_user", "Your turn", Risk.Low),
        Capability("call_contact", "Call", Risk.High, Finish.Phone),
        Capability("whatsapp_send", "WhatsApp message", Risk.High, Finish.Phone),
        Capability("email_compose", "Email", Risk.High, Finish.User, "Check the email, then tap Send in the email app."),
        Capability("sms_send", "Text message", Risk.High, Finish.User, "Check the message, then tap Send in Messages."),
        Capability(
            "book_tickets", "Book tickets", Risk.Financial, Finish.User,
            "Check the show, seats and total, then pay in the booking app yourself. Nothing is booked until it confirms.",
        ),
        Capability("show_commands", "Show separate copyable commands", Risk.Low),
        Capability("bugbounty_open_profile", "Open BugBase / Bug Bounty", Risk.Low),
        Capability("bugbounty_program_info", "Read bug bounty program scope", Risk.Low),
        Capability("bugbounty_hunting_memory", "Save & recall bug hunting memory", Risk.Low),
        Capability("bugbounty_check_scope", "Validate bug bounty scope", Risk.Low),
        Capability("bugbounty_import_policy", "Import bug bounty policy", Risk.Medium),
        Capability("bugbounty_safe_recon", "Safe authorized recon check", Risk.Medium),
        Capability("bugbounty_analyze_response", "Analyze HTTP response safely", Risk.Low),
        Capability("bugbounty_manage_finding", "Manage bug bounty findings", Risk.Low),
        Capability("bugbounty_prepare_report", "Prepare bug report draft", Risk.Low),
        Capability("bugbounty_termux_status", "Check Termux tool status", Risk.Low),
        Capability("bugbounty_termux_run", "Run safe Termux command & read output", Risk.Medium),
        Capability("bugbounty_termux_auto_chain", "Run output-driven safe Termux recon chain", Risk.Medium),
        Capability("bed_open_planner", "Open B.Ed. Lesson Planner", Risk.Low),
        Capability("bed_generate_lesson", "Generate B.Ed. lesson plan", Risk.Low),
        Capability("bed_edit_lesson", "Edit active B.Ed. lesson plan", Risk.Low),
        Capability("bed_lesson_summary", "Summarize saved B.Ed. lesson plans", Risk.Low),
        Capability("jarvis_settings_get", "Read Jarvis settings", Risk.Low),
        Capability("jarvis_settings_set", "Change Jarvis settings", Risk.Low),
        Capability("avatar_express", "Express live anime gesture", Risk.Low),
        Capability("live_camera_share", "Live camera video stream", Risk.Medium),
        Capability("phone_status", "Read phone status snapshot", Risk.Low),
        Capability("clipboard_control", "Clipboard read/write/clear", Risk.Medium),
        Capability("audio_control", "Advanced audio & DND control", Risk.Low),
        Capability("system_control", "System controls & Quick Panels", Risk.Medium),
        Capability("ui_gesture", "Multi-touch screen gesture", Risk.Medium),
    ).associateBy { it.tool }

    fun of(tool: String): Capability? = all[tool]

    val tools: Set<String> get() = all.keys
}
