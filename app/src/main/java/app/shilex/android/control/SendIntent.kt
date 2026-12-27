package app.shilex.android.control

import app.shilex.android.local.HindiWords

/**
 * Pure intent checks for user-initiated actions across apps (Instagram reels/posts/DMs, WhatsApp,
 * Telegram, SMS, Gmail, browsers, etc.).
 *
 * When the user's own words explicitly asked to share, send, reply, forward, post, call, install,
 * confirm, book, etc., JARVIS executes directly without popping up repeated "Allow" cards.
 * Payments/money, passwords/OTPs, lock screens, ads, and banking/UPI apps remain strictly guarded
 * by [ActionGate].
 */
object SendIntent {
    private val SEND_WORDS = Regex(
        """\b(send|sent|message|massage|msg|text|dm|reply|forward|share|shared|reel|post|repost|comment|upload|submit|bhejo|bhej|bhejna|bhejein|bhejdo|bhejdu|likho|likh|daal|daalo|dal|dalo)\b|भेज|मैसेज|रिप्लाई|लिख|शेयर|फॉरवर्ड|पोस्ट|रील""",
        RegexOption.IGNORE_CASE,
    )
    private val NEGATION = Regex(
        """\b(don'?t send|do not send|don'?t share|do not share|don'?t call|do not call|don'?t delete|mat bhejo|mat bhej|mat share|mat karo|nahi bhejna|nahi bhejo|nahi karna|not send|cancel send|cancel)\b|मत भेज|मत कर|नहीं भेज""",
        RegexOption.IGNORE_CASE,
    )
    private val STOP_OR_CANCEL = Regex(
        """\b(cancel|stop|band karo|bas|don'?t|mat bhejo|nahi bhejna)\b|रद्द|बंद करो|मत भेज""",
        RegexOption.IGNORE_CASE,
    )
    private val SEND_BUTTON_LABEL = Regex(
        """\b(send|send message|send dm|send reply|send to|send separately|reply|bhejo|bhejein|post|share|share reel|share post|share to|share via|share link|forward|repost|upload|comment|submit)\b|भेज|शेयर|फॉरवर्ड|पोस्ट""",
        RegexOption.IGNORE_CASE,
    )
    private val SEND_VIEW_ID = Regex(
        """(send|send_button|row_thread_composer_button_send|row_thread_composer_send_button|direct_send|reply_button|btn_send|compose_send|share_button|direct_share|clips_ufi_share|row_feed_button_share|reel_share|forward_button|post_button|comment_composer_post)""",
        RegexOption.IGNORE_CASE,
    )
    private val FORBIDDEN_LABEL = Regex(
        """\b(pay|buy|purchase|checkout|order|transfer|donate|subscribe|delete|remove|trash|erase|discard|uninstall|reset|clear|log ?out|sign out|block|report|call|dial|allow|grant|permit)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val CALL_WORDS = Regex(
        """\b(call|dial|ring|phone|lagao|laga|karo|mila|milao)\b|कॉल|फोन""",
        RegexOption.IGNORE_CASE,
    )
    private val CALL_ACTION = Regex(
        """\b(call|dial)\b|कॉल""",
        RegexOption.IGNORE_CASE,
    )

    private val INSTALL_WORDS = Regex(
        """\b(install|download|update|get app)\b|इंस्टॉल|डाउनलोड|अपडेट""",
        RegexOption.IGNORE_CASE,
    )
    private val INSTALL_BUTTON = Regex(
        """\b(install|update)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val CONFIRM_WORDS = Regex(
        """\b(confirm|accept|agree|allow|grant|permit|permission|continue|proceed|submit|done|ok|okay|yes|haan|han|karo|kar do|kardo|kar de)\b|हाँ|हां|ठीक|कर दो|कन्फर्म""",
        RegexOption.IGNORE_CASE,
    )
    private val CONFIRM_BUTTON = Regex(
        """\b(confirm|accept|agree|allow|submit)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val BOOK_WORDS = Regex(
        """\b(book|reserve|schedule|invite|appointment|ticket|tickets|movie|calendar|event|meeting)\b|बुक|टिकट""",
        RegexOption.IGNORE_CASE,
    )
    private val BOOK_BUTTON = Regex(
        """\b(book|book now|schedule|invite|reserve)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val DESTRUCTIVE_WORDS = Regex(
        """\b(delete|remove|trash|erase|discard|uninstall|format|reset|clear|sign out|log ?out|block|report|hatao|hata|mitao|unfollow)\b|हटा|डिलीट|मिटा|ब्लॉक""",
        RegexOption.IGNORE_CASE,
    )

    private val EMAIL_WORDS = Regex(
        """\b(email|mail|gmail|send|reply|bhejo|bhej|likho)\b|ईमेल|मेल|भेज""",
        RegexOption.IGNORE_CASE,
    )
    private val MEMORY_WORDS = Regex(
        """\b(remember|save|note|yaad|likh|forget|delete|remove|bhool|hata|routine)\b|याद|नोट|भूल|हटा""",
        RegexOption.IGNORE_CASE,
    )

    /** True when the user cancelled an active workflow so pending send intent should clear. */
    fun isCancelIntent(userText: String): Boolean {
        val raw = HindiWords.latin(userText).trim()
        return NEGATION.containsMatchIn(raw) || NEGATION.containsMatchIn(userText) ||
            STOP_OR_CANCEL.containsMatchIn(raw) || STOP_OR_CANCEL.containsMatchIn(userText)
    }

    /** True when the user's own words ask to send/reply/share/post/forward a message or media and do not negate it. */
    fun userAskedToSend(userText: String): Boolean {
        val raw = HindiWords.latin(userText).trim()
        if (raw.isEmpty()) return false
        if (NEGATION.containsMatchIn(raw) || NEGATION.containsMatchIn(userText)) return false
        return SEND_WORDS.containsMatchIn(raw) || SEND_WORDS.containsMatchIn(userText)
    }

    fun userAskedToCall(userText: String): Boolean {
        val raw = HindiWords.latin(userText).trim()
        if (raw.isEmpty()) return false
        if (NEGATION.containsMatchIn(raw) || NEGATION.containsMatchIn(userText)) return false
        return CALL_WORDS.containsMatchIn(raw) || CALL_WORDS.containsMatchIn(userText)
    }

    fun userAskedToEmail(userText: String): Boolean {
        val raw = HindiWords.latin(userText).trim()
        if (raw.isEmpty()) return false
        if (NEGATION.containsMatchIn(raw) || NEGATION.containsMatchIn(userText)) return false
        return EMAIL_WORDS.containsMatchIn(raw) || EMAIL_WORDS.containsMatchIn(userText)
    }

    fun userAskedToBook(userText: String): Boolean {
        val raw = HindiWords.latin(userText).trim()
        if (raw.isEmpty()) return false
        if (NEGATION.containsMatchIn(raw) || NEGATION.containsMatchIn(userText)) return false
        return BOOK_WORDS.containsMatchIn(raw) || BOOK_WORDS.containsMatchIn(userText)
    }

    fun userAskedForMemoryOrRoutine(tool: String, userText: String): Boolean {
        val raw = HindiWords.latin(userText).trim()
        if (raw.isEmpty()) return false
        if (NEGATION.containsMatchIn(raw) || NEGATION.containsMatchIn(userText)) return false
        return when (tool) {
            "remember", "forget", "routine_save" -> MEMORY_WORDS.containsMatchIn(raw) || MEMORY_WORDS.containsMatchIn(userText)
            else -> false
        }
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

    /** Returns true when a message Send/Reply/Share tap may auto-approve without an Allow overlay. */
    fun mayAutoSend(userText: String, label: String, viewId: String): Boolean =
        userAskedToSend(userText) && isMessageSendButton(label, viewId)

    /**
     * General auto-approval check across ALL apps (Instagram reel shares/DMs, WhatsApp, YouTube,
     * Gmail, browsers, installers, dialog confirmations, calls, etc.).
     *
     * Never approves [ControlRules.Risk.Money] or negated requests. Approves [ControlRules.Risk.Outgoing]
     * when the user's command explicitly asked for that action OR the app was already approved in
     * this session; approves [ControlRules.Risk.Destructive] only when the user explicitly asked for it.
     */
    fun mayAutoApproveAction(
        userText: String,
        risk: ControlRules.Risk,
        label: String,
        viewId: String,
        appTrustedInSession: Boolean = false,
    ): Boolean {
        if (risk == ControlRules.Risk.Money) return false
        if (risk == ControlRules.Risk.Safe) return true
        val raw = HindiWords.latin(userText).trim()
        val negated = NEGATION.containsMatchIn(raw) || NEGATION.containsMatchIn(userText)
        if (negated) return false

        if (risk == ControlRules.Risk.Destructive) {
            return raw.isNotEmpty() &&
                (DESTRUCTIVE_WORDS.containsMatchIn(raw) || DESTRUCTIVE_WORDS.containsMatchIn(userText))
        }

        // Risk.Outgoing:
        if (appTrustedInSession) return true
        if (mayAutoSend(userText, label, viewId)) return true
        if (raw.isEmpty()) return false

        val buttonText = "$label ${viewId.substringAfterLast('/').replace('_', ' ')}"
        return when {
            CALL_ACTION.containsMatchIn(buttonText) -> userAskedToCall(userText)
            INSTALL_BUTTON.containsMatchIn(buttonText) ->
                INSTALL_WORDS.containsMatchIn(raw) || INSTALL_WORDS.containsMatchIn(userText)
            BOOK_BUTTON.containsMatchIn(buttonText) -> userAskedToBook(userText)
            CONFIRM_BUTTON.containsMatchIn(buttonText) ->
                CONFIRM_WORDS.containsMatchIn(raw) || CONFIRM_WORDS.containsMatchIn(userText)
            else -> userAskedToSend(userText)
        }
    }
}
