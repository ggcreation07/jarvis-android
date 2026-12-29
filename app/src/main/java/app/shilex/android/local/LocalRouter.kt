package app.shilex.android.local

/** A request the phone handles by itself, without Gemini. */
sealed interface LocalCommand {
    data class SetVolume(val percent: Int) : LocalCommand
    data class StepVolume(val up: Boolean) : LocalCommand
    data class SetBrightness(val percent: Int) : LocalCommand
    data class StepBrightness(val up: Boolean) : LocalCommand
    data class Mute(val on: Boolean) : LocalCommand
    data class Media(val key: MediaKey) : LocalCommand
    data class Torch(val on: Boolean) : LocalCommand
    data object Battery : LocalCommand
    data object Time : LocalCommand
    data object Date : LocalCommand
    data class Timer(val seconds: Int) : LocalCommand
    /** [hour] as said (1-12 with a [period], or 0-23); null period means "the next one". */
    data class Alarm(val hour: Int, val minute: Int, val period: Period?) : LocalCommand
    data class OpenApp(val name: String) : LocalCommand
    data object Stop : LocalCommand

    // Hands-free navigation (NavRouter), carried out through phone control.
    data object Back : LocalCommand
    data object Home : LocalCommand
    data class Scroll(val down: Boolean) : LocalCommand
    data object ShowNumbers : LocalCommand
    data object ShowGrid : LocalCommand
    data object HideNumbers : LocalCommand
    data class TapNumber(val number: Int) : LocalCommand
    /** [query] empty: play whatever YouTube shows first. */
    data class PlayVideo(val query: String) : LocalCommand
    data object HandsFreeOff : LocalCommand
    /** Presses YouTube's "Skip ad"; with no ad on screen it acts as Next. */
    data object SkipAd : LocalCommand
    /** "Tap Subscribe": the visible control with that label (asks for a number if several). */
    data class TapLabel(val label: String) : LocalCommand
    /** What can be said, briefly. */
    data object Help : LocalCommand
    /** Ends this turn; the wake word keeps listening ("Hey Jarvis" starts again). */
    data object StopListening : LocalCommand
    /** "Turn off Jarvis": the control session ends (display timeout back to normal); standby stays if on. */
    data object TurnOff : LocalCommand
    /** Specific developer fact or opening the developer's Instagram profile. */
    data class Developer(val field: DeveloperField) : LocalCommand
    /** Dynamically check and open the developer's profile on ANY requested social media platform. */
    data class OpenDeveloperSocial(val platform: String) : LocalCommand
    /** Set directions to [destination] in the floating mini-map window. */
    data class NavigateMap(val destination: String, val mode: String = "driving") : LocalCommand
    /** Close the floating mini-map window. */
    data object CloseMap : LocalCommand
    /** Answer (accept=true) or reject/end (accept=false) an incoming or active call. */
    data class CallControl(val accept: Boolean) : LocalCommand
    /** Read the latest incoming message aloud. */
    data object ReadMessage : LocalCommand
    /** Reply to the latest incoming message with [text]. */
    data class ReplyMessage(val text: String) : LocalCommand
    /** Answer "who am I?" / "what's my name?" using the saved user name. */
    data object WhoAmI : LocalCommand
    /** Answer "what's your name?" / "who are you?" using the configured assistant name & category. */
    data object WhoAreYou : LocalCommand
    /** Toggle Busy Call Assistant mode on/off by voice. */
    data class SetBusyCallMode(val on: Boolean) : LocalCommand
    /** Answer/attend the active or ringing call and talk to the caller on speakerphone. */
    data object HandleBusyCall : LocalCommand
    /** Open the Authorized Bug Bounty Assistant dashboard inside JARVIS. */
    data object OpenBugBounty : LocalCommand
    /** Open BugBase / selected bug bounty program in the user's browser. */
    data object OpenBugBase : LocalCommand
}

enum class DeveloperField {
    Name,
    Nickname,
    SocialName,
    InstagramId,
    OpenInstagram,
    SecondInstagramId,
    OpenSecondInstagram,
    Facebook,
    OpenFacebook,
    Editing,
    Skills,
}

enum class MediaKey { Play, Pause, Next, Previous }

enum class Period { Am, Pm }

/**
 * Matches short English and Hinglish requests ("YouTube kholo", "volume 30 percent kar do")
 * to [LocalCommand]s. Pure and deterministic, so it is unit-tested. Anything it isn't sure
 * about returns null and goes to Gemini instead: a wrong local guess is worse than a slower
 * right answer.
 */
object LocalRouter {
    /**
     * True when the recogniser's guesses disagree about a number ("3" vs "13"): then the user is
     * asked again rather than JARVIS picking one.
     */
    fun unsureNumber(alternatives: List<String>): Boolean =
        alternatives.take(3).mapNotNull { (NavRouter.match(it) as? LocalCommand.TapNumber)?.number }.distinct().size > 1

    /** The first recogniser alternative that matches wins. */
    fun match(alternatives: List<String>, assistantName: String = ""): LocalCommand? = alternatives.withIndex().firstNotNullOfOrNull { (i, text) ->
        match(text, assistantName)?.also { if (i > 0) app.shilex.android.Diag.i("local: matched guess ${i + 1} of ${alternatives.size}") }
    }

    fun match(text: String, assistantName: String = ""): LocalCommand? {
        val rawLatin = HindiWords.latin(text)
        val s = normalize(rawLatin, assistantName)
        if (s.isNotEmpty() && !has(s, "play", "chalao", "bajao", "laga")) {
            developer(s)?.let { return it }
        }
        NavRouter.match(text)?.let { return it }
        if (s.isEmpty()) return null
        callCommand(s)?.let { return it }
        messageCommand(s, rawLatin)?.let { return it }
        if (MORE.containsMatchIn(s)) return null // several requests or a message: Gemini's job
        return stop(s) ?: timer(s) ?: alarm(s) ?: torch(s) ?: brightness(s) ?: volume(s) ?: mute(s) ?: media(s) ?: battery(s) ?: time(s)
            ?: busyModeCommand(s) ?: bugBountyCommand(s) ?: whoAreYou(rawLatin, s) ?: whoAmI(rawLatin, s) ?: developer(s) ?: mapCommand(s) ?: openApp(s)
    }

    private fun bugBountyCommand(s: String): LocalCommand? = when {
        s in BUG_BOUNTY_OPEN -> LocalCommand.OpenBugBounty
        s in BUGBASE_OPEN -> LocalCommand.OpenBugBase
        else -> null
    }

    fun normalize(text: String, assistantName: String = ""): String {
        val words = text.lowercase()
            .replace("%", " percent ")
            .replace(Regex("\\ba\\.?\\s?m\\b\\.?"), "am")
            .replace(Regex("\\bp\\.?\\s?m\\b\\.?"), "pm")
            .replace(Regex("[^a-z0-9: ]"), " ")
            .trim()
            .replace(Regex("\\s+"), " ")
        var s = " ${numbers(words)} "
        // The offline recogniser only knows English words; Hinglish comes out as sound-alikes.
        for ((heard, meant) in SOUNDS) s = s.replace(" $heard ", " $meant ")
        val customLead = assistantName.lowercase().replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()
        if (customLead.isNotEmpty()) {
            for (prefix in listOf("hey $customLead", "hi $customLead", "ok $customLead", "okay $customLead", customLead)) {
                if (s.startsWith(" $prefix ")) {
                    s = s.removePrefix(" $prefix")
                    break
                }
            }
        }
        for (lead in LEADS) if (s.startsWith(" $lead ")) s = s.removePrefix(" $lead")
        for (filler in FILLERS) s = s.replace(" $filler ", " ")
        for (tail in TAILS) if (s.endsWith(" $tail ")) s = s.removeSuffix("$tail ")
        return s.replace(Regex("\\s+"), " ").trim()
    }

    /** "thirty five" → "35", "one hundred" → "100"; recognisers spell numbers out. */
    fun numbers(text: String): String {
        val out = mutableListOf<String>()
        for (word in text.split(" ")) {
            val n = ONES.indexOf(word).takeIf { it >= 0 } ?: TENS.indexOf(word).takeIf { it >= 2 }?.times(10)
            val last = out.lastOrNull()?.toIntOrNull()
            when {
                word == "hundred" && last != null && last < 10 -> out[out.size - 1] = (last * 100).toString()
                word == "hundred" -> out += "100"
                n == null -> out += word
                n in 1..9 && last != null && last >= 20 && last % 10 == 0 && last < 100 -> out[out.size - 1] = (last + n).toString()
                else -> out += n.toString()
            }
        }
        return out.joinToString(" ")
    }

    private fun has(s: String, vararg words: String) = words.any { Regex("\\b$it\\b").containsMatchIn(s) }

    private fun stop(s: String) = if (s in STOPS) LocalCommand.Stop else null

    private fun timer(s: String): LocalCommand? {
        if (!has(s, "timer")) return null
        var seconds = 0
        Regex("(\\d+)\\s*(seconds?|secs?|minutes?|mins?|minat|hours?|hrs?|ghanta|ghante)\\b").findAll(s).forEach {
            val n = it.groupValues[1].toInt()
            val unit = it.groupValues[2]
            seconds += when {
                unit.startsWith("s") -> n
                unit.startsWith("m") -> n * 60
                else -> n * 3600
            }
        }
        return if (seconds in 1..86_400) LocalCommand.Timer(seconds) else null
    }

    private fun alarm(s: String): LocalCommand? {
        if (!has(s, "alarm") || has(s, "cancel", "delete", "hatao", "off", "band")) return null
        val time = Regex("\\b(\\d{1,2})(?:[: ](\\d{2}))?\\b").find(s) ?: return null
        val hour = time.groupValues[1].toInt()
        val minute = time.groupValues[2].ifEmpty { "0" }.toInt()
        if (hour > 23 || minute > 59) return null
        val night = has(s, "raat", "night")
        val period = when {
            hour > 12 || hour == 0 -> null
            has(s, "am", "subah", "morning", "savere") -> Period.Am
            night && hour in 1..4 -> Period.Am
            night || has(s, "pm", "shaam", "sham", "evening", "dopahar", "afternoon") -> Period.Pm
            else -> null
        }
        return LocalCommand.Alarm(hour, minute, period)
    }

    private fun torch(s: String): LocalCommand? {
        if (!has(s, "torch", "flashlight", "flash light", "flash")) return null
        return when {
            has(s, "off", "of", "band", "bujha", "bujhao", "bujha do") -> LocalCommand.Torch(false)
            has(s, "on", "jala", "jalao", "chalu", "start") -> LocalCommand.Torch(true)
            else -> null
        }
    }

    private fun brightness(s: String): LocalCommand? {
        val mentionsBrightness = has(s, "brightness", "briteness", "brightnes", "bright") ||
            Regex("\\b(screen|display)\\s+(light|roshni|ujala)\\b").containsMatchIn(s)
        if (!mentionsBrightness) return null
        Regex("\\b(\\d{1,3})\\b").find(s)?.let {
            return LocalCommand.SetBrightness(it.groupValues[1].toInt().coerceIn(1, 100))
        }
        return when {
            has(s, "max", "maximum", "full", "poori", "pura", "poora", "tez", "zyada se zyada") -> LocalCommand.SetBrightness(100)
            has(s, "half", "aadha", "aadhi", "mid", "medium") -> LocalCommand.SetBrightness(50)
            has(s, "zero", "min", "minimum", "lowest", "sabse kam") -> LocalCommand.SetBrightness(5)
            has(s, "up", "badha", "badhao", "increase", "zyada", "jyada", "high", "raise") -> LocalCommand.StepBrightness(true)
            has(s, "down", "kam", "ghata", "ghatao", "decrease", "lower", "dheere", "dheema", "low", "reduce", "dim") -> LocalCommand.StepBrightness(false)
            else -> null
        }
    }

    private fun volume(s: String): LocalCommand? {
        if (!has(s, "volume", "awaaz", "aawaz", "awaz", "sound")) return null
        Regex("\\b(\\d{1,3})\\b").find(s)?.let { return LocalCommand.SetVolume(it.groupValues[1].toInt().coerceIn(0, 100)) }
        return when {
            has(s, "max", "maximum", "full", "poori", "pura", "poora") -> LocalCommand.SetVolume(100)
            has(s, "unmute", "wapas") -> LocalCommand.Mute(false)
            has(s, "mute", "band", "zero") -> LocalCommand.Mute(true)
            has(s, "up", "badha", "badhao", "increase", "louder", "tez", "zyada", "high", "raise") -> LocalCommand.StepVolume(true)
            has(s, "down", "kam", "ghata", "ghatao", "decrease", "lower", "dheere", "dheema", "low", "reduce") -> LocalCommand.StepVolume(false)
            else -> null
        }
    }

    private fun mute(s: String): LocalCommand? = when {
        Regex("^(phone |mobile )?unmute( phone| mobile)?$").matches(s) -> LocalCommand.Mute(false)
        Regex("^(phone |mobile )?(mute|silent)( phone| mobile| mode)?( pe| par| on)?$").matches(s) -> LocalCommand.Mute(true)
        else -> null
    }

    private fun media(s: String): LocalCommand? {
        val music = has(s, "music", "gaana", "gana", "song", "gaane", "track")
        return when {
            has(s, "pause") || (music && has(s, "band", "stop", "roko", "rok")) -> LocalCommand.Media(MediaKey.Pause)
            s in PLAYS -> LocalCommand.Media(MediaKey.Play)
            s in setOf("next", "skip") || (music && has(s, "next", "agla", "skip")) -> LocalCommand.Media(MediaKey.Next)
            s == "previous" || (music && has(s, "previous", "pichla", "pichhla")) ->
                LocalCommand.Media(MediaKey.Previous)
            else -> null
        }
    }

    private fun battery(s: String): LocalCommand? =
        if (has(s, "battery", "charge", "charging") && !has(s, "saver", "save", "mode")) LocalCommand.Battery else null

    private fun time(s: String): LocalCommand? = when {
        Regex("\\btime in \\w+").containsMatchIn(s) -> null // another city: Gemini knows
        has(s, "time", "samay", "kitne baje", "baj rahe", "kitna baja", "baje hai") -> LocalCommand.Time
        has(s, "date", "tarikh", "tareekh", "what day", "which day", "kaun sa din", "kya din") -> LocalCommand.Date
        else -> null
    }

    private fun whoAmI(rawLatin: String, s: String): LocalCommand? {
        val rawNorm = rawLatin.lowercase()
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (WHO_AM_I.containsMatchIn(rawNorm) || WHO_AM_I.containsMatchIn(s)) {
            LocalCommand.WhoAmI
        } else {
            null
        }
    }

    private fun whoAreYou(rawLatin: String, s: String): LocalCommand? {
        val rawNorm = rawLatin.lowercase()
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (has(rawNorm, "developer", "creator", "maker", "author", "owner", "founder", "user")) return null
        return if (WHO_ARE_YOU.containsMatchIn(rawNorm) || WHO_ARE_YOU.containsMatchIn(s)) {
            LocalCommand.WhoAreYou
        } else {
            null
        }
    }

    private fun developer(s: String): LocalCommand? {
        val devHint = has(s, "developer", "dev", "creator", "maker", "author", "owner", "founder", "banaya", "developed", "ghansham", "ganesh", "love hacker", "jarvis", "lhvisuals", "lhvisualsofficial")
        val appSubject = has(s, "app", "jarvis", "love hacker", "shilex", "you", "tumhe", "tujhe", "isko", "this")
        val insta = has(s, "instagram", "insta", "ig")
        val secondHint = has(s, "second", "2nd", "doosra", "dusra", "other", "lhvisuals", "lhvisualsofficial")
        val facebook = has(s, "facebook", "fb")
        val followOrOpen = has(s, "follow", "open", "kholo", "khol", "launch", "start", "visit", "dikhao", "profile")
        val askMeta = has(s, "id", "handle", "username", "user", "link", "account", "name", "naam", "kya", "what", "batao", "bata", "tell")
        if (has(s, "lhvisuals", "lhvisualsofficial") && followOrOpen && !askMeta) {
            return LocalCommand.Developer(DeveloperField.OpenSecondInstagram)
        }
        if (has(s, "lhvisuals", "lhvisualsofficial")) {
            return LocalCommand.Developer(DeveloperField.SecondInstagramId)
        }
        val devRef = devHint || has(s, "unka", "unki", "unke", "his")
        if (insta && secondHint && (has(s, "follow") || (devRef && followOrOpen && !askMeta))) {
            return LocalCommand.Developer(DeveloperField.OpenSecondInstagram)
        }
        if (insta && secondHint && devRef) {
            return LocalCommand.Developer(DeveloperField.SecondInstagramId)
        }
        // Any social platform (YouTube, GitHub, X/Twitter, Threads, Telegram, Snapchat, LinkedIn, Reddit, Facebook, Instagram, etc.)
        val detectedSocial = app.shilex.android.tools.DeveloperSocialProfiles.detectPlatformInText(s)
        if (detectedSocial != null) {
            val isIgOrFb = detectedSocial.key == "facebook" || detectedSocial.key == "instagram"
            val wantsOpen = (isIgOrFb && has(s, "follow")) || (devRef && (has(s, "follow") || (followOrOpen && !askMeta)))
            if (wantsOpen) {
                return when (detectedSocial.key) {
                    "facebook" -> LocalCommand.Developer(DeveloperField.OpenFacebook)
                    "instagram" -> LocalCommand.Developer(DeveloperField.OpenInstagram)
                    else -> LocalCommand.OpenDeveloperSocial(detectedSocial.key)
                }
            }
        }
        if (facebook && devRef) {
            return LocalCommand.Developer(DeveloperField.Facebook)
        }
        if (insta && devRef) {
            return LocalCommand.Developer(DeveloperField.InstagramId)
        }
        if (devHint && has(s, "video editor", "editing", "editor", "lyrics", "typography", "animation", "aesthetic")) {
            return LocalCommand.Developer(DeveloperField.Editing)
        }
        if (devHint && has(s, "hacking", "ethical hacker", "cyber", "cybersecurity", "security", "trojan", "rat", "phishing", "session hijacking", "network scanning", "skills", "bio", "about", "kya karta", "kaam")) {
            return LocalCommand.Developer(DeveloperField.Skills)
        }
        if (has(s, "nickname", "nick name") && (devHint || has(s, "kya", "what", "batao", "bata", "tell", "his", "iska", "unka"))) {
            return LocalCommand.Developer(DeveloperField.Nickname)
        }
        if ((has(s, "social media", "social name", "social handle") || (has(s, "social") && has(s, "name", "naam"))) &&
            (devHint || has(s, "kya", "what", "batao", "bata", "tell", "name", "naam"))
        ) {
            return LocalCommand.Developer(DeveloperField.SocialName)
        }
        if (((has(s, "developer", "creator", "maker", "author", "owner", "founder")) ||
                (appSubject && has(s, "banaya", "made", "created", "developed"))) &&
            has(s, "who", "kaun", "kisne", "name", "naam", "kya", "batao", "bata", "tell")
        ) {
            return LocalCommand.Developer(DeveloperField.Name)
        }
        return null
    }

    private fun mapCommand(s: String): LocalCommand? {
        if (s in MAP_CLOSES) return LocalCommand.CloseMap
        val mode = when {
            has(s, "walking", "walk", "paidal") -> "walking"
            has(s, "bike", "scooter", "two wheeler") -> "two_wheeler"
            has(s, "bus", "train", "metro", "transit") -> "transit"
            else -> "driving"
        }
        val raw = MAP_NAV_PREFIX.matchEntire(s)?.groupValues?.get(2)
            ?: MAP_JANA.matchEntire(s)?.groupValues?.get(1)
            ?: MAP_RASTA.matchEntire(s)?.groupValues?.get(1)
            ?: return null
        val place = raw
            .replace(Regex("\\b(by|on|se)\\s+(car|bike|scooter|walk|walking|bus|train|metro|foot|paidal)\\b"), "")
            .replace(Regex("\\b((google\\s+)?maps?\\s+(me|mein|par|pe)|direction\\s+set|directions\\s+set|location\\s+(set|laga\\s+do|lagao|laga)|rasta|route|dikhao|dikha|batao|set|laga\\s+do|lagao|laga|open|kholo)\\b"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (place.isEmpty()) return null
        return LocalCommand.NavigateMap(place, mode)
    }

    private fun callCommand(s: String): LocalCommand? {
        val hasCallWord = has(s, "call", "phone", "incoming")
        val hasNegation = has(s, "nahi", "nhi", "nai", "not", "mat", "never", "didnt", "havent", "wasnt", "na", "uchalla", "ghetla") &&
            has(s, "nahi", "nhi", "nai", "not", "mat", "never", "didnt", "havent", "wasnt", "na")
        if (hasNegation && hasCallWord && has(s, "utha", "uthai", "uthaya", "uthao", "uthalo", "answer", "pick", "receive", "connect", "uchalla", "ghetla")) {
            return null
        }
        val hasTalkIntent = has(s, "baat", "bat", "talk", "speak", "bol", "bolo", "bolna", "handle", "attend")
        if (hasTalkIntent && !hasNegation && (hasCallWord || has(s, "busy", "bussy", "utha", "uthao", "uthalo", "answer", "pick", "caller"))) {
            return LocalCommand.HandleBusyCall
        }
        if (!hasCallWord && s !in setOf("pick up", "hang up", "hangup", "uthao", "utha lo")) return null
        if (hasCallWord && has(s, "busy", "bussy") && !hasNegation) {
            return LocalCommand.HandleBusyCall
        }
        if (!hasNegation && has(s, "uthao", "utha", "uthalo", "answer", "pick", "receive", "accept")) {
            return LocalCommand.CallControl(accept = true)
        }
        if (has(s, "reject", "decline", "cut", "kaat", "kat", "kato", "end", "hang", "hangup", "band", "dismiss", "disconnect")) {
            return LocalCommand.CallControl(accept = false)
        }
        return null
    }

    private fun busyModeCommand(s: String): LocalCommand? = when {
        s in BUSY_MODE_ON -> LocalCommand.SetBusyCallMode(true)
        s in BUSY_MODE_OFF -> LocalCommand.SetBusyCallMode(false)
        else -> null
    }

    private fun messageCommand(s: String, rawLatin: String): LocalCommand? {
        val replyMatch = REPLY_PREFIX.matchEntire(s)
        if (replyMatch != null) {
            // Preserve the user's words after "reply (karo)" without filler-stripping from normalize().
            val body = rawReplyBody(rawLatin) ?: replyMatch.groupValues[1]
            val clean = body.trim()
            if (clean.isNotEmpty()) return LocalCommand.ReplyMessage(clean)
        }
        if (has(s, "send", "bhejo", "and", "aur", "then", "whatsapp", "open", "kholo")) return null
        val isRead = s in READ_MESSAGE_EXACT ||
            (has(s, "message", "msg", "notification", "notifications") &&
                has(s, "read", "padho", "padh", "sunao", "batao", "kya", "kiska", "kisne", "aaya", "aya", "latest", "last", "naya", "new", "check"))
        return if (isRead) LocalCommand.ReadMessage else null
    }

    private fun rawReplyBody(rawLatin: String): String? {
        val trimmed = rawLatin.trim()
            .replace(Regex("^(hey|hi|ok|okay)?\\s*jarvis[,\\s]*", RegexOption.IGNORE_CASE), "")
            .trim()
        return RAW_REPLY_PREFIX.matchEntire(trimmed)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun openApp(s: String): LocalCommand? {
        val name = OPEN_FIRST.matchEntire(s)?.groupValues?.get(2) ?: OPEN_LAST.matchEntire(s)?.groupValues?.get(1) ?: return null
        val clean = name.split(" ").filterNot { it in setOf("app", "the", "my", "mera", "meri", "application") }.joinToString(" ")
        if (clean.isEmpty() || clean.split(" ").size > 3 || clean in NOT_APPS) return null
        if (clean.contains("chatgpt") && has(s, "voice")) return null
        return LocalCommand.OpenApp(clean)
    }

    private val ONES = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
        "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
    )
    private val TENS = listOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
    private val SOUNDS = listOf(
        "car do" to "kar do", "car the" to "kar do", "car or" to "karo", "car oh" to "karo", "caro" to "karo", "cairo" to "karo", "kairo" to "karo",
        "carro" to "karo", "kero" to "karo",
        "call or" to "kholo", "call oh" to "kholo", "colo" to "kholo", "kolo" to "kholo", "cool oh" to "kholo", "collar" to "kholo",
        "color" to "kholo", "caller" to "kholo", "kollo" to "kholo",
        "what s up" to "whatsapp", "whats up" to "whatsapp", "whats app" to "whatsapp", "what s app" to "whatsapp",
        "you tube" to "youtube", "kidney" to "kitni", "ghana" to "gaana", "garner" to "gaana", "flash light" to "flashlight",
        "bund" to "band", "bond" to "band", "jello" to "jalao", "chalo" to "chalao",
        "briteness" to "brightness", "brightnes" to "brightness",
    )
    private val LEADS = listOf("hey jarvis", "hi jarvis", "ok jarvis", "okay jarvis", "jarvis", "hey shilex", "shilex")
    private val FILLERS = listOf("please", "plz", "zara", "jara", "ji", "na", "can you", "could you", "mera", "meri", "the")
    private val TAILS = listOf("kar do", "kardo", "kar dijiye", "kar dena", "karo", "kijiye", "kariye", "do", "de", "please")
    private val STOPS = setOf(
        "stop", "cancel", "bas", "ruko", "ruk jao", "chup", "never mind", "nevermind", "kuch nahi", "rehne",
        "go to sleep", "so jao", "standby", "that s all", "thats all", "bye",
    )
    private val PLAYS = setOf(
        "play", "resume", "play music", "resume music", "music play", "music resume", "music on", "music chalu",
        "music chalao", "gaana chalao", "gana chalao", "gaane chalao", "continue music", "play song",
    )
    private val MORE = Regex("\\b(and|aur|then|phir|message|msg|call|bhejo|send|search|whatsapp pe|on whatsapp)\\b.*\\b\\w+")
    private val NOT_APPS = setOf("timer", "alarm", "music", "torch", "flashlight", "song", "gaana")
    private val MAP_CLOSES = setOf(
        "close map", "close mini map", "hide map", "map band", "mini map band", "map close", "map hatao",
        "google map band", "google maps band", "navigation band", "navigation close", "stop navigation", "exit navigation",
    )
    private val MAP_NAV_PREFIX = Regex("^(navigate to|directions? to|show directions? to|route to|show route to|take me to|go to|walk to|drive to|map for|map me|map mein|google maps? me|google maps? mein|location for|location laga do|location lagao|location laga|location set)\\s+(.+)$")
    private val MAP_JANA = Regex("^(?:mujhe|muje|humko|hamko|i want to go to)?\\s*(.+?)\\s+(?:jana hai|jaana hai|jana he|jaana he|le chalao)$")
    private val MAP_RASTA = Regex("^(.+?)\\s+(?:ka rasta|ke liye rasta|ki direction|ka direction|ke liye direction|ka route|ke liye route|ki location|ka location|ke liye location|ka map|ki navigation|ka navigation)(?:\\s+.*)?$")
    private val READ_MESSAGE_EXACT = setOf(
        "read message", "read the message", "read latest message", "read my message", "read it",
        "read notification", "read the notification", "read notifications", "read latest notification",
        "message padho", "message padh ke sunao", "message sunao", "message batao",
        "notification padho", "notification padh ke sunao", "notification sunao", "notification batao",
        "kya message aaya", "kya message aaya hai", "kiska message aaya", "kiska message aaya hai",
        "kya notification aaya", "kya notification aaya hai", "kya notification aya", "kya notification aya hai",
        "kiska notification aaya", "kiska notification aaya hai", "latest notification", "last notification",
    )
    private val REPLY_PREFIX = Regex("^(?:message\\s+)?reply(?:\\s+(?:to\\s+(?:the\\s+)?message|karo|kar\\s+do|kardo|kar|bolo|saying|that))?\\s+(.+)$")
    private val RAW_REPLY_PREFIX = Regex("^(?:please\\s+|zara\\s+|jara\\s+)?(?:message\\s+)?reply(?:\\s+(?:to\\s+(?:the\\s+)?message|karo|kar\\s+do|kardo|kar|bolo|saying|that))?\\s+(.+)$", RegexOption.IGNORE_CASE)
    private val OPEN_FIRST = Regex("^(open|launch|start|kholo|khol)\\s+(.+)$")
    private val OPEN_LAST = Regex("^(.+?)\\s+(kholo|khol|kholiye|open|chalu|chalao|start|launch)$")
    private val WHO_AM_I = Regex(
        "^.*\\b(" +
            "(?:what\\s+is|what\\s+s|whats|tell\\s+me)?\\s*my\\s+name" +
            "|who\\s+am\\s+i" +
            "|do\\s+you\\s+(?:know|remember)\\s+(?:my\\s+name|who\\s+i\\s+am)" +
            "|(?:mera|hamara|apna)\\s+(?:naam|name)\\s+(?:kya|batao|bata|pata)" +
            "|(?:main|mai|mein|hum)\\s+(?:kaun|kon)\\s+(?:hoon|hu|hun)" +
            "|mujhe\\s+(?:pehchante|pahchante|pahchante|jaante|jante)" +
            ")\\b.*$",
    )
    private val WHO_ARE_YOU = Regex(
        "^.*\\b(" +
            "(?:what\\s+is|what\\s+s|whats|tell\\s+me)?\\s*your\\s+name" +
            "|who\\s+are\\s+you" +
            "|(?:tumhara|tumara|tera|aapka|apka)\\s+(?:naam|name)\\s+(?:kya|batao|bata)" +
            "|(?:tum|tu|aap)\\s+(?:kaun|kon)\\s+(?:ho|hain|hai)" +
            ")\\b.*$",
    )
    private val BUSY_MODE_ON = setOf(
        "busy mode on", "busy call mode on", "busy call on", "turn on busy mode", "enable busy mode",
        "busy mode chalu", "main busy hoon", "main bussy hoon", "mai busy hoon", "mein busy hoon",
        "abhi busy hoon", "abhi bussy hoon", "i am busy", "im busy",
    )
    private val BUSY_MODE_OFF = setOf(
        "busy mode off", "busy call mode off", "busy call off", "turn off busy mode", "disable busy mode",
        "busy mode band", "main free hoon", "mai free hoon", "mein free hoon", "ab main free hoon",
        "i am free", "im free",
    )
    private val BUG_BOUNTY_OPEN = setOf(
        "bug bounty", "bug bounty dashboard", "open bug bounty", "open bug bounty dashboard",
        "bug bounty kholo", "bug bounty dashboard kholo", "bug bounty assistant",
    )
    private val BUGBASE_OPEN = setOf(
        "open bugbase", "bugbase kholo", "open bugbase profile", "selected bug bounty program kholo",
        "bug bounty program kholo", "open selected program",
    )
}
