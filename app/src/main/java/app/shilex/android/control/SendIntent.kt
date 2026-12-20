package app.shilex.android.control

import app.shilex.android.local.HindiWords

/**
 * Pure intent checks for user-initiated message sending (Instagram, WhatsApp, Telegram, SMS, etc.).
 * Only lets direct message send/reply taps skip repeated Allow cards when the user's own words
 * in the current turn explicitly asked to send a message. Money, destructive actions, passwords,
 * locks, ads, and blocked apps remain strictly enforced by [ActionGate].
 */
object SendIntent {
    private val SEND_WORDS = Regex(
        """\b(send|sent|message|massage|msg|text|dm|reply|bhejo|bhej|bhejna|bhejein|bhejdo|likho|likh|share|post)\b|भेज|मैसेज|रिप्लाई|लिख""",
        RegexOption.IGNORE_CASE,
    )
    private val NEGATION = Regex(
        """\b(don'?t send|do not send|mat bhejo|mat bhej|nahi bhejna|nahi bhejo|not send|cancel send|cancel)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val SEND_BUTTON_LABEL = Regex(
        """\b(send|send message|send dm|send reply|reply|bhejo|bhejein|post|share|submit)\b|भेज""",
        RegexOption.IGNORE_CASE,
    )
    private val SEND_VIEW_ID = Regex(
        """(send|send_button|row_thread_composer_button_send|row_thread_composer_send_button|direct_send|reply_button|btn_send|compose_send)""",
        RegexOption.IGNORE_CASE,
    )
    private val FORBIDDEN_LABEL = Regex(
        """\b(pay|buy|purchase|checkout|order|transfer|donate|subscribe|delete|remove|trash|erase|discard|uninstall|reset|clear|log ?out|sign out|block|report|call|dial|allow|grant|permit)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** True when the user's own words ask to send/reply/share a message and do not negate it. */
    fun userAskedToSend(userText: String): Boolean {
        val raw = HindiWords.latin(userText).trim()
        if (raw.isEmpty()) return false
        if (NEGATION.containsMatchIn(raw) || NEGATION.containsMatchIn(userText)) return false
        return SEND_WORDS.containsMatchIn(raw) || SEND_WORDS.containsMatchIn(userText)
    }

    /**
     * True only for composer Send / Reply / Share buttons whose [ControlRules.clickRisk] is
     * strictly [ControlRules.Risk.Outgoing] (never Money, Destructive, Call, or Permission Allow).
     */
    fun isMessageSendButton(label: String, viewId: String): Boolean {
        if (ControlRules.clickRisk(label, viewId) != ControlRules.Risk.Outgoing) return false
        val idTail = viewId.substringAfterLast('/').replace('_', ' ')
        if (FORBIDDEN_LABEL.containsMatchIn("$label $idTail")) return false
        return SEND_BUTTON_LABEL.containsMatchIn(label) || SEND_VIEW_ID.containsMatchIn(viewId)
    }

    /** Returns true when a message Send/Reply tap may auto-approve without an Allow overlay. */
    fun mayAutoSend(userText: String, label: String, viewId: String): Boolean =
        userAskedToSend(userText) && isMessageSendButton(label, viewId)
}
