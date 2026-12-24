package app.shilex.android.assistant

/**
 * Languages JARVIS can be asked to reply in: the Gemini Live API's 99 supported languages
 * (checked 2026-11-21, same list as desktop src/shilex/ai/languages.py). Native-audio models
 * choose the spoken language themselves, so this is an instruction hint, not an API setting.
 * "Supported by Gemini" is not "tested on this phone": see docs/LANGUAGES.md in the desktop repo.
 */
object Languages {
    data class Language(val code: String, val english: String, val native: String) {
        val label: String get() = if (native == english) english else "$native ($english)"
    }

    const val AUTO = "auto"
    const val HINGLISH = "hinglish"
    const val GAVTHI_MARATHI = "mr-gavthi"
    private val LEGACY = mapOf("english" to "en", "hindi" to "hi", "gavthi" to GAVTHI_MARATHI, "deshi marathi" to GAVTHI_MARATHI)

    val ALL: List<Language> = listOf(
        Language("en", "English", "English"),
        Language("hi", "Hindi", "हिन्दी"),
        Language("gu", "Gujarati", "ગુજરાતી"),
        Language("mr", "Marathi", "मराठी"),
        Language("bn", "Bengali", "বাংলা"),
        Language("ta", "Tamil", "தமிழ்"),
        Language("te", "Telugu", "తెలుగు"),
        Language("kn", "Kannada", "ಕನ್ನಡ"),
        Language("ml", "Malayalam", "മലയാളം"),
        Language("pa", "Punjabi", "ਪੰਜਾਬੀ"),
        Language("ur", "Urdu", "اردو"),
        Language("or", "Odia", "ଓଡ଼ିଆ"),
        Language("as", "Assamese", "অসমীয়া"),
        Language("ne", "Nepali", "नेपाली"),
        Language("sd", "Sindhi", "سنڌي"),
        Language("si", "Sinhala", "සිංහල"),
        Language("af", "Afrikaans", "Afrikaans"),
        Language("ak", "Akan", "Akan"),
        Language("sq", "Albanian", "Shqip"),
        Language("am", "Amharic", "አማርኛ"),
        Language("ar", "Arabic", "العربية"),
        Language("hy", "Armenian", "Հայերեն"),
        Language("az", "Azerbaijani", "Azərbaycanca"),
        Language("eu", "Basque", "Euskara"),
        Language("be", "Belarusian", "Беларуская"),
        Language("bs", "Bosnian", "Bosanski"),
        Language("bg", "Bulgarian", "Български"),
        Language("my", "Burmese", "မြန်မာ"),
        Language("ca", "Catalan", "Català"),
        Language("ceb", "Cebuano", "Cebuano"),
        Language("zh-Hans", "Chinese (Simplified)", "简体中文"),
        Language("zh-Hant", "Chinese (Traditional)", "繁體中文"),
        Language("hr", "Croatian", "Hrvatski"),
        Language("cs", "Czech", "Čeština"),
        Language("da", "Danish", "Dansk"),
        Language("nl", "Dutch", "Nederlands"),
        Language("et", "Estonian", "Eesti"),
        Language("fo", "Faroese", "Føroyskt"),
        Language("fil", "Filipino", "Filipino"),
        Language("fi", "Finnish", "Suomi"),
        Language("fr", "French", "Français"),
        Language("gl", "Galician", "Galego"),
        Language("ka", "Georgian", "ქართული"),
        Language("de", "German", "Deutsch"),
        Language("el", "Greek", "Ελληνικά"),
        Language("ha", "Hausa", "Hausa"),
        Language("he", "Hebrew", "עברית"),
        Language("hu", "Hungarian", "Magyar"),
        Language("is", "Icelandic", "Íslenska"),
        Language("id", "Indonesian", "Bahasa Indonesia"),
        Language("ga", "Irish", "Gaeilge"),
        Language("it", "Italian", "Italiano"),
        Language("ja", "Japanese", "日本語"),
        Language("kk", "Kazakh", "Қазақ тілі"),
        Language("km", "Khmer", "ខ្មែរ"),
        Language("rw", "Kinyarwanda", "Kinyarwanda"),
        Language("ko", "Korean", "한국어"),
        Language("ku", "Kurdish", "Kurdî"),
        Language("ky", "Kyrgyz", "Кыргызча"),
        Language("lo", "Lao", "ລາວ"),
        Language("lv", "Latvian", "Latviešu"),
        Language("lt", "Lithuanian", "Lietuvių"),
        Language("mk", "Macedonian", "Македонски"),
        Language("ms", "Malay", "Bahasa Melayu"),
        Language("mt", "Maltese", "Malti"),
        Language("mi", "Maori", "Māori"),
        Language("mn", "Mongolian", "Монгол"),
        Language("no", "Norwegian", "Norsk"),
        Language("om", "Oromo", "Oromoo"),
        Language("ps", "Pashto", "پښتو"),
        Language("fa", "Persian", "فارسی"),
        Language("pl", "Polish", "Polski"),
        Language("pt-BR", "Portuguese (Brazil)", "Português (Brasil)"),
        Language("pt-PT", "Portuguese (Portugal)", "Português (Portugal)"),
        Language("qu", "Quechua", "Runasimi"),
        Language("ro", "Romanian", "Română"),
        Language("rm", "Romansh", "Rumantsch"),
        Language("ru", "Russian", "Русский"),
        Language("sr", "Serbian", "Српски"),
        Language("sk", "Slovak", "Slovenčina"),
        Language("sl", "Slovenian", "Slovenščina"),
        Language("so", "Somali", "Soomaali"),
        Language("st", "Sesotho", "Sesotho"),
        Language("es", "Spanish", "Español"),
        Language("sw", "Swahili", "Kiswahili"),
        Language("sv", "Swedish", "Svenska"),
        Language("tg", "Tajik", "Тоҷикӣ"),
        Language("th", "Thai", "ไทย"),
        Language("tn", "Setswana", "Setswana"),
        Language("tr", "Turkish", "Türkçe"),
        Language("tk", "Turkmen", "Türkmençe"),
        Language("uk", "Ukrainian", "Українська"),
        Language("uz", "Uzbek", "Oʻzbekcha"),
        Language("vi", "Vietnamese", "Tiếng Việt"),
        Language("cy", "Welsh", "Cymraeg"),
        Language("fy", "Western Frisian", "Frysk"),
        Language("wo", "Wolof", "Wolof"),
        Language("yo", "Yoruba", "Yorùbá"),
        Language("zu", "Zulu", "isiZulu"),
    )
    private val BY_CODE = ALL.associateBy { it.code }

    /** A saved value as today's setting: auto, hinglish, mr-gavthi or a code. Unknown → auto. */
    fun normalize(value: String?): String {
        val text = value?.trim().orEmpty()
        val mapped = LEGACY[text.lowercase()] ?: text
        val lower = mapped.lowercase()
        if (lower == AUTO || lower == HINGLISH || lower == GAVTHI_MARATHI) return lower
        BY_CODE[mapped]?.let { return it.code }
        return ALL.firstOrNull { it.code.equals(mapped, ignoreCase = true) }?.code ?: AUTO
    }

    /** "Gujarati", "ગુજરાતી" or "gu" → "gu"; null when unknown. */
    fun find(name: String): String? {
        val wanted = name.trim().lowercase()
        if (wanted.isEmpty()) return null
        if (wanted == AUTO || wanted == "automatic") return AUTO
        if (wanted == HINGLISH) return HINGLISH
        if (wanted in listOf(GAVTHI_MARATHI, "gavthi marathi", "deshi marathi", "desi marathi", "gavthi", "गावरान मराठी", "देशी मराठी", "गावठी मराठी")) {
            return GAVTHI_MARATHI
        }
        ALL.firstOrNull {
            wanted == it.code.lowercase() || wanted == it.english.lowercase() ||
                wanted == it.native.lowercase() || wanted == it.english.substringBefore(" (").lowercase()
        }?.let { return it.code }
        return LEGACY[wanted]
    }

    fun label(value: String): String = when (value) {
        AUTO -> "Auto (same as you speak)"
        HINGLISH -> "Hinglish"
        GAVTHI_MARATHI -> "Deshi Marathi (Gavthi / गावठी मराठी)"
        else -> BY_CODE[value]?.label ?: "Auto (same as you speak)"
    }

    /** Choices for Settings, Auto, Hinglish and Deshi Marathi (Gavthi) first. */
    val choices: List<String> = listOf(AUTO, HINGLISH, GAVTHI_MARATHI) + ALL.map { it.code }

    fun replyInstruction(value: String): String {
        if (value == HINGLISH) return "Reply in natural Hinglish (Hindi-English mix, Roman script in text)."
        if (value == GAVTHI_MARATHI) {
            return "Reply by default in natural, warm, respectful Deshi Marathi / Gavthi Marathi (ग्रामीण/देशी मराठी बोली भाषा, e.g. \"राम राम\", \"काय चाललंय\", \"हो, सांगतो/सांगते\", \"मी करून टाकतो/टाकते\", \"काही काळजी नको\"). Keep it respectful and friendly, never rude. If the user speaks in Hindi, Hinglish, English, or any other language, switch naturally to match them and follow them back to Deshi/Gavthi Marathi whenever they speak Marathi."
        }
        val lang = BY_CODE[value]
            ?: return "Reply in the language the user is speaking, and follow them when they switch or mix languages (Hinglish, Deshi/Gavthi Marathi, Gujarati with English, and so on)."
        return "Reply in ${lang.english} (${lang.native}) unless the user asks for another language."
    }
}
