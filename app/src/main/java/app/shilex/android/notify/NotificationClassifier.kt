package app.shilex.android.notify

import java.text.Normalizer

/**
 * Semantic classification for notifications across **all apps** (Instagram, Facebook, Threads,
 * YouTube, X, LinkedIn, Snapchat, Reddit, Discord, WhatsApp, Telegram, Gmail, etc.), supporting
 * English, Hindi, and Hinglish notification phrasing. Pure Kotlin for fast offline unit testing.
 */
enum class NotificationEventType(
    val shortLabel: String,
    val isSocialActivity: Boolean = false,
) {
    SECURITY_CODE("security code"),
    SUSPICIOUS_LINK("suspicious link"),
    VIDEO_CALL("video call"),
    VOICE_CALL("voice call"),
    LIVE("live video", isSocialActivity = true),
    COLLABORATION("collaboration invite", isSocialActivity = true),
    FOLLOW_REQUEST_ACCEPT("follow request accepted", isSocialActivity = true),
    FOLLOW_REQUEST("follow request", isSocialActivity = true),
    NEW_FOLLOWER("new follower", isSocialActivity = true),
    FRIEND_REQUEST_ACCEPT("friend request accepted", isSocialActivity = true),
    FRIEND_REQUEST("friend request", isSocialActivity = true),
    MENTION("mention", isSocialActivity = true),
    TAG("tag", isSocialActivity = true),
    STORY_REPLY("story reply", isSocialActivity = true),
    COMMENT_REPLY("comment reply", isSocialActivity = true),
    COMMENT("comment", isSocialActivity = true),
    STORY_LIKE("story like", isSocialActivity = true),
    REEL_LIKE("reel like", isSocialActivity = true),
    COMMENT_LIKE("comment like", isSocialActivity = true),
    POST_LIKE("like", isSocialActivity = true),
    REPOST_SHARE("share", isSocialActivity = true),
    GROUP_INVITE("group invite", isSocialActivity = true),
    NEW_POST_UPLOAD("new post", isSocialActivity = true),
    EMAIL("email"),
    REMINDER("reminder"),
    MESSAGE("message"),
    GENERAL("notification"),
}

data class ClassifiedNotification(
    val type: NotificationEventType,
    val actor: String,
    val app: String,
    val summaryText: String,
)

object NotificationClassifier {
    /** Pure messaging/chat apps where unlabelled plain text notifications are typically messages. */
    private val PURE_CHAT_APPS = setOf(
        "com.whatsapp",
        "com.whatsapp.w4b",
        "org.telegram.messenger",
        "com.google.android.apps.messaging",
        "com.samsung.android.messaging",
        "com.facebook.orca",
        "com.Slack",
        "com.discord",
    )

    private val SOCIAL_APPS = setOf(
        "com.instagram.android",
        "com.instagram.barcelona", // Threads
        "com.facebook.katana",
        "com.facebook.lite",
        "com.twitter.android",
        "com.google.android.youtube",
        "com.snapchat.android",
        "com.linkedin.android",
        "com.reddit.frontpage",
        "com.pinterest",
        "com.zhiliaoapp.musically",
    )

    private val MAIL_APPS = setOf(
        "com.google.android.gm",
        "com.microsoft.office.outlook",
        "com.samsung.android.email.provider",
        "com.yahoo.mobile.client.android.mail",
    )

    private val CALL_APPS = setOf(
        "com.android.phone",
        "com.google.android.dialer",
        "com.samsung.android.dialer",
        "com.android.server.telecom",
    )

    private val CODE = Regex(
        """\b(otp|one[- ]time|verification|passcode|security code|login code|code is|mpin|tpin|cvv|atm\s*pin|upi\s*pin|pin is)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val BANKING = Regex(
        """\b(debited|credited|a/c|acct|account\s*(?:no|number|ending|xx|\*\*)|upi\s*(?:ref|txn|id)|ifsc|avl\.?\s*bal|available\s*balance|withdrawn|bank\s*alert)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val DIGITS = Regex("""\b\d{4,8}\b""")
    private val LINK = Regex("""https?://|www\.|\b[a-z0-9-]+\.(ly|link|xyz|top|click|in|com)/""", RegexOption.IGNORE_CASE)
    private val PHONE_NUMBER = Regex("""^[+\d][\d\s()-]{6,}$""")

    // Specific action patterns (ordered from most specific to more general when matched).
    private val VIDEO_CALL = Regex("""\b(?:missed video call|incoming video call|video call)\b|वीडियो कॉल""", RegexOption.IGNORE_CASE)
    private val VOICE_CALL = Regex("""\b(?:missed call|missed voice call|incoming call|voice call)\b|मिस्ड कॉल""", RegexOption.IGNORE_CASE)

    private val LIVE = Regex(
        """\b(?:started a live|went live|is live|going live|live now|live video|live stream|streaming live|joined live|live on|is streaming)\b|लाइव वीडियो|लाइव शुरू|लाइव है""",
        RegexOption.IGNORE_CASE,
    )

    private val COLLABORATION = Regex(
        """\b(?:collaborat(?:e|ion|or|ed)|collab\s+(?:invite|request|post|reel)|co-?author|invited you to (?:collaborate|be a collaborator|co-?author))\b|कोलैब""",
        RegexOption.IGNORE_CASE,
    )

    private val FOLLOW_REQUEST_ACCEPT = Regex(
        """\b(?:accepted your follow request|approved your follow request|follow request accepted|accepted your request to follow)\b|फॉलो रिक्वेस्ट स्वीकार""",
        RegexOption.IGNORE_CASE,
    )
    private val FOLLOW_REQUEST = Regex(
        """\b(?:requested to follow you|wants to follow you|sent (?:you )?a follow request|follow request|pending follow request)\b|फॉलो रिक्वेस्ट""",
        RegexOption.IGNORE_CASE,
    )
    private val FRIEND_REQUEST_ACCEPT = Regex(
        """\b(?:accepted your friend request|friend request accepted|you are now friends|now connected with)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val FRIEND_REQUEST = Regex(
        """\b(?:sent you a friend request|friend request|wants to connect|invitation to connect|connection request)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val NEW_FOLLOWER = Regex(
        """\b(?:started following you|is now following you|now following you|new follower|followed you|also started following|subscribed to you|new subscriber)\b|फॉलो किया|फॉलो करने लगे""",
        RegexOption.IGNORE_CASE,
    )

    private val MENTION = Regex(
        """\b(?:mentioned you|mentioned your|mention in)\b|मेंशन किया""",
        RegexOption.IGNORE_CASE,
    )
    private val TAG = Regex(
        """\b(?:tagged you|tagged your|tag in)\b|टैग किया""",
        RegexOption.IGNORE_CASE,
    )

    private val STORY_REPLY = Regex(
        """\b(?:replied to your story|responded to your story|story reply)\b|स्टोरी पर रिप्लाई""",
        RegexOption.IGNORE_CASE,
    )
    private val COMMENT_REPLY = Regex(
        """\b(?:replied to your comment|replied to a comment|also commented|comment reply)\b|कमेंट पर रिप्लाई""",
        RegexOption.IGNORE_CASE,
    )
    private val COMMENT = Regex(
        """\b(?:commented on|left a comment|new comment|comment on your|posted a comment|added a comment)\b|\bcommented\s*:|कमेंट किया""",
        RegexOption.IGNORE_CASE,
    )

    private val STORY_LIKE = Regex(
        """\b(?:liked your story|loved your story|reacted to your story|story like)\b|स्टोरी लाइक""",
        RegexOption.IGNORE_CASE,
    )
    private val REEL_LIKE = Regex(
        """\b(?:liked your reel|loved your reel|reacted to your reel|reel like|liked your short|loved your short)\b|रील लाइक""",
        RegexOption.IGNORE_CASE,
    )
    private val COMMENT_LIKE = Regex(
        """\b(?:liked your comment|loved your comment|reacted to your comment|liked a comment)\b|कमेंट लाइक""",
        RegexOption.IGNORE_CASE,
    )
    private val POST_LIKE = Regex(
        """\b(?:liked your (?:post|photo|video|message|tweet|status|reply|update|note|thread|pic|picture|snap)|liked a (?:post|photo|video|message)|loved your|reacted (?:to |with )|upvoted your|starred your|like[ds]? your)\b|लाइक किया""",
        RegexOption.IGNORE_CASE,
    )

    private val REPOST_SHARE = Regex(
        """\b(?:shared your|reposted|retweeted|re-?shared|sent (?:you )?a reel|sent your reel|sent (?:you )?a post|shared a (?:reel|post|video|story)|quoted your)\b|शेयर किया""",
        RegexOption.IGNORE_CASE,
    )

    private val GROUP_INVITE = Regex(
        """\b(?:invited you to join|added you to|group invite|channel invite|server invite|community invite)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val NEW_POST_UPLOAD = Regex(
        """\b(?:posted a new|uploaded a new|added to (?:their|a) story|published a new|shared a new (?:photo|video|reel|post)|new (?:video|reel|post|short|episode|story) (?:from|by))\b|\buploaded\s*:""",
        RegexOption.IGNORE_CASE,
    )

    private val EXPLICIT_MESSAGE = Regex(
        """\b(sent you a message|sent a message|sent you a voice message|sent a voice message|sent a photo|sent a video|sent an? (?:audio|attachment|sticker|gif|image|snap)|messaged you|direct message|dm(?:ed|s)? you)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val ACTOR_PREFIX = Regex(
        """^(.{1,60}?)\s+(?:started a live|went live|is live|going live|invited you|accepted your|approved your|requested to follow|wants to follow|sent you|sent a|started following|is now following|now following|followed you|subscribed to|mentioned you|tagged you|replied to|also commented|commented|left a comment|posted a|uploaded|added to|shared|reposted|retweeted|liked|loved|reacted|upvoted|starred|quoted|messaged you)""",
        RegexOption.IGNORE_CASE,
    )

    private val PHONE_LIKE = Regex("""^[+\d][\d\s()-]{6,}$""")
    private val CAMEL_BOUNDARY = Regex("""([a-z])([A-Z])""")
    private val COMBINING_DIACRITIC = Regex("""[\u0300-\u036F]""")
    private val SEPARATOR_CHARS = setOf('_', '-', '–', '—', '―', '.', '·', '•', '/', '\\', '|', '~', '*', '@', '#', ',', ':', ';', '!', '?', '(', ')', '[', ']', '{', '}', '"', '\'', '`', '^', '=', '+', '<', '>')
    private val SMALL_CAPS_MAP = mapOf(
        'ᴀ' to 'a', 'ʙ' to 'b', 'ᴄ' to 'c', 'ᴅ' to 'd', 'ᴇ' to 'e', 'ғ' to 'f', 'ɢ' to 'g',
        'ʜ' to 'h', 'ɪ' to 'i', 'ᴊ' to 'j', 'ᴋ' to 'k', 'ʟ' to 'l', 'ᴍ' to 'm', 'ɴ' to 'n',
        'ᴏ' to 'o', 'ᴘ' to 'p', 'ǫ' to 'q', 'ʀ' to 'r', 'ꜱ' to 's', 'ᴛ' to 't', 'ᴜ' to 'u',
        'ᴠ' to 'v', 'ᴡ' to 'w', 'ʏ' to 'y', 'ᴢ' to 'z',
    )

    /**
     * Converts stylized social media usernames/handles (emojis, underscores `___`, dashes `---`,
     * decorative symbols, fancy Unicode fonts, numeric handle suffixes, ALL-CAPS) into a clean,
     * natural spoken display name so TTS/Gemini reads the name instead of spelling characters.
     */
    fun cleanDisplayName(raw: String, fallback: String = ""): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return fallback
        // Preserve phone numbers verbatim so caller announcements stay accurate.
        if (PHONE_LIKE.matches(trimmed)) return trimmed

        // 1. Normalize fancy Unicode mathematical/styled fonts (e.g. 𝓡𝓪𝓱𝓾𝓵 -> Rahul, 𝗥𝗮𝗵𝘂𝗹 -> Rahul).
        val nfkc = Normalizer.normalize(trimmed, Normalizer.Form.NFKC)
        val sb = StringBuilder(nfkc.length)
        var i = 0
        while (i < nfkc.length) {
            val cp = nfkc.codePointAt(i)
            i += Character.charCount(cp)
            val ch = if (cp <= 0xFFFF) cp.toChar() else null
            val mappedSmallCap = if (ch != null) SMALL_CAPS_MAP[ch] else null
            val type = Character.getType(cp)
            when {
                mappedSmallCap != null -> sb.append(mappedSmallCap)
                Character.isLetter(cp) -> sb.appendCodePoint(cp)
                Character.isDigit(cp) -> sb.appendCodePoint(cp)
                // Preserve Indic/Devanagari matras & vowel marks so Hindi/Marathi names stay intact.
                (type == Character.NON_SPACING_MARK.toInt() ||
                    type == Character.COMBINING_SPACING_MARK.toInt() ||
                    type == Character.ENCLOSING_MARK.toInt()) &&
                    cp !in 0xFE00..0xFE0F && // variation selectors
                    cp !in 0x20D0..0x20FF && // combining enclosing symbols
                    !COMBINING_DIACRITIC.matches(String(Character.toChars(cp))) -> sb.appendCodePoint(cp)
                Character.isWhitespace(cp) || (ch != null && ch in SEPARATOR_CHARS) -> sb.append(' ')
                else -> sb.append(' ') // Drop emojis, hearts, stars, ZWJ, box-drawing, decorative symbols.
            }
        }

        // 2. Tokenize and drop purely numeric handle suffixes when letter tokens exist (e.g. "rahul_1234" -> "rahul").
        val rawTokens = sb.toString()
            .trim()
            .split(Regex("""\s+"""))
            .filter { it.isNotEmpty() }
        if (rawTokens.isEmpty()) return fallback

        val strippedTokens = rawTokens.flatMap { token ->
            // Strip leading/trailing digits glued onto a word (e.g. "priya99" -> "priya", "007rahul" -> "rahul").
            val noEdgeDigits = token.trim { it.isDigit() }
            if (noEdgeDigits.any { it.isLetter() }) {
                CAMEL_BOUNDARY.replace(noEdgeDigits, "$1 $2").split(' ').filter { it.isNotEmpty() }
            } else {
                listOf(token)
            }
        }
        val letterTokens = strippedTokens.filter { tok -> tok.any { it.isLetter() } }
        val chosen = if (letterTokens.isNotEmpty()) letterTokens else return fallback

        // 3. Humanize casing so TTS reads names instead of spelling "R-A-H-U-L" letter-by-letter.
        val formatted = chosen.joinToString(" ") { word ->
            val hasAscii = word.any { it in 'A'..'Z' || it in 'a'..'z' }
            val allAsciiUpper = hasAscii && word.none { it in 'a'..'z' }
            val allAsciiLower = hasAscii && word.none { it in 'A'..'Z' }
            when {
                allAsciiUpper && word.length >= 5 ->
                    word.lowercase().replaceFirstChar { it.uppercaseChar() }
                allAsciiLower ->
                    word.replaceFirstChar { it.uppercaseChar() }
                else -> word
            }
        }
        return formatted.ifBlank { fallback }
    }

    fun classify(n: Seen): ClassifiedNotification {
        val body = "${n.title} ${n.text}".trim()
        val type = detectType(n, body)
        val actor = extractActor(n)
        return ClassifiedNotification(
            type = type,
            actor = actor,
            app = n.app,
            summaryText = n.text.trim().ifBlank { n.title.trim() },
        )
    }

    fun detectType(n: Seen, body: String = "${n.title} ${n.text}".trim()): NotificationEventType = when {
        (CODE.containsMatchIn(body) && DIGITS.containsMatchIn(body)) || BANKING.containsMatchIn(body) ->
            NotificationEventType.SECURITY_CODE
        LINK.containsMatchIn(n.text) && unknownSender(n) ->
            NotificationEventType.SUSPICIOUS_LINK
        VIDEO_CALL.containsMatchIn(body) ->
            NotificationEventType.VIDEO_CALL
        n.category == "missed_call" || n.packageName in CALL_APPS || VOICE_CALL.containsMatchIn(body) ->
            NotificationEventType.VOICE_CALL
        LIVE.containsMatchIn(body) ->
            NotificationEventType.LIVE
        COLLABORATION.containsMatchIn(body) ->
            NotificationEventType.COLLABORATION
        FOLLOW_REQUEST_ACCEPT.containsMatchIn(body) ->
            NotificationEventType.FOLLOW_REQUEST_ACCEPT
        FOLLOW_REQUEST.containsMatchIn(body) ->
            NotificationEventType.FOLLOW_REQUEST
        FRIEND_REQUEST_ACCEPT.containsMatchIn(body) ->
            NotificationEventType.FRIEND_REQUEST_ACCEPT
        FRIEND_REQUEST.containsMatchIn(body) ->
            NotificationEventType.FRIEND_REQUEST
        NEW_FOLLOWER.containsMatchIn(body) ->
            NotificationEventType.NEW_FOLLOWER
        MENTION.containsMatchIn(body) ->
            NotificationEventType.MENTION
        TAG.containsMatchIn(body) ->
            NotificationEventType.TAG
        STORY_REPLY.containsMatchIn(body) ->
            NotificationEventType.STORY_REPLY
        COMMENT_REPLY.containsMatchIn(body) ->
            NotificationEventType.COMMENT_REPLY
        COMMENT.containsMatchIn(body) ->
            NotificationEventType.COMMENT
        STORY_LIKE.containsMatchIn(body) ->
            NotificationEventType.STORY_LIKE
        REEL_LIKE.containsMatchIn(body) ->
            NotificationEventType.REEL_LIKE
        COMMENT_LIKE.containsMatchIn(body) ->
            NotificationEventType.COMMENT_LIKE
        POST_LIKE.containsMatchIn(body) ->
            NotificationEventType.POST_LIKE
        REPOST_SHARE.containsMatchIn(body) ->
            NotificationEventType.REPOST_SHARE
        GROUP_INVITE.containsMatchIn(body) ->
            NotificationEventType.GROUP_INVITE
        NEW_POST_UPLOAD.containsMatchIn(body) ->
            NotificationEventType.NEW_POST_UPLOAD
        n.packageName in MAIL_APPS || n.category == "email" ->
            NotificationEventType.EMAIL
        n.category == "reminder" || n.category == "event" || n.category == "alarm" ->
            NotificationEventType.REMINDER
        n.hasMessagingStyle || EXPLICIT_MESSAGE.containsMatchIn(body) || n.category == "msg" ->
            NotificationEventType.MESSAGE
        n.packageName in PURE_CHAT_APPS ->
            NotificationEventType.MESSAGE
        n.packageName in SOCIAL_APPS ->
            NotificationEventType.GENERAL
        else ->
            NotificationEventType.GENERAL
    }

    /** Extracts the real, clean spoken name even when apps put their name in title or use stylized handles. */
    fun extractActor(n: Seen): String {
        val cleanTitle = n.title.trim()
        val cleanApp = n.app.trim()
        val titleIsAppName = cleanTitle.isEmpty() ||
            cleanTitle.equals(cleanApp, ignoreCase = true) ||
            cleanTitle.equals("notification", ignoreCase = true)
        if (!titleIsAppName) {
            return cleanDisplayName(cleanTitle, fallback = cleanApp)
        }
        val match = ACTOR_PREFIX.find(n.text.trim())?.groupValues?.getOrNull(1)?.trim()
        if (!match.isNullOrEmpty()) {
            return cleanDisplayName(match, fallback = cleanApp)
        }
        return cleanDisplayName(cleanTitle, fallback = cleanApp)
    }

    /** Short natural Hinglish spoken announcement matching the real notification type. */
    fun announcement(
        type: NotificationEventType,
        actor: String,
        app: String,
    ): String {
        val who = cleanDisplayName(actor, fallback = app)
        return when (type) {
            NotificationEventType.SECURITY_CODE -> "$app par $who se verification code ya banking alert aaya hai."
            NotificationEventType.SUSPICIOUS_LINK -> "$app par $who se ek suspicious link aaya hai, dhyan rakhein."
            NotificationEventType.VIDEO_CALL -> "$app par $who ka video call aaya hai."
            NotificationEventType.VOICE_CALL -> "$app par $who ka call aaya hai."
            NotificationEventType.LIVE -> "$app par $who live aa gaya hai."
            NotificationEventType.COLLABORATION -> "$app par $who ne collaboration invite bheja hai."
            NotificationEventType.FOLLOW_REQUEST_ACCEPT -> "$app par $who ne aapki follow request accept kar li hai."
            NotificationEventType.FOLLOW_REQUEST -> "$app par $who ki follow request aayi hai."
            NotificationEventType.FRIEND_REQUEST_ACCEPT -> "$app par $who ne aapki friend request accept kar li hai."
            NotificationEventType.FRIEND_REQUEST -> "$app par $who ki friend request aayi hai."
            NotificationEventType.NEW_FOLLOWER -> "$app par $who ne aapko follow kiya hai."
            NotificationEventType.MENTION -> "$app par $who ne aapko mention kiya hai."
            NotificationEventType.TAG -> "$app par $who ne aapko tag kiya hai."
            NotificationEventType.STORY_REPLY -> "$app par $who ne aapki story par reply kiya hai."
            NotificationEventType.COMMENT_REPLY -> "$app par $who ne aapke comment par reply kiya hai."
            NotificationEventType.COMMENT -> "$app par $who ne comment kiya hai."
            NotificationEventType.STORY_LIKE -> "$app par $who ne aapki story like ki hai."
            NotificationEventType.REEL_LIKE -> "$app par $who ne aapki reel like ki hai."
            NotificationEventType.COMMENT_LIKE -> "$app par $who ne aapka comment like kiya hai."
            NotificationEventType.POST_LIKE -> "$app par $who ne aapki post like ki hai."
            NotificationEventType.REPOST_SHARE -> "$app par $who ne aapki post ya reel share ki hai."
            NotificationEventType.GROUP_INVITE -> "$app par $who se group invite aaya hai."
            NotificationEventType.NEW_POST_UPLOAD -> "$app par $who ne naya post ya video dala hai."
            NotificationEventType.EMAIL -> "$app par $who ka email aaya hai."
            NotificationEventType.REMINDER -> "$app par reminder aaya hai."
            NotificationEventType.MESSAGE -> "$app par $who ka message aaya hai."
            NotificationEventType.GENERAL -> "$app par $who ka notification aaya hai."
        }
    }

    /** Natural Hinglish full read-aloud line without falsely calling non-messages "ne likha hai". */
    fun readAloud(
        type: NotificationEventType,
        actor: String,
        app: String,
        text: String,
        isCode: Boolean = false,
    ): String {
        val who = cleanDisplayName(actor, fallback = app)
        val cleanText = text.trim()
        val mask = isCode || type == NotificationEventType.SECURITY_CODE || IncomingFormatter.isSensitiveOtpOrBank(who, cleanText)
        if (mask) {
            return "$app par $who se ek security code ya banking alert aaya hai, safety ke liye digits nahi padh raha hoon."
        }
        return when (type) {
            NotificationEventType.MESSAGE ->
                if (cleanText.isNotEmpty()) "$who ne $app par likha hai: $cleanText" else "$app par $who ka message aaya hai."
            NotificationEventType.COMMENT,
            NotificationEventType.COMMENT_REPLY,
            NotificationEventType.STORY_REPLY,
            NotificationEventType.MENTION,
            NotificationEventType.EMAIL,
            NotificationEventType.REMINDER,
            NotificationEventType.GENERAL ->
                if (cleanText.isNotEmpty()) {
                    "${announcement(type, who, app)} Details: $cleanText"
                } else {
                    announcement(type, who, app)
                }
            else -> announcement(type, who, app)
        }
    }

    private fun unknownSender(n: Seen) = PHONE_NUMBER.matches(n.title.trim()) || n.title.isBlank()
}
