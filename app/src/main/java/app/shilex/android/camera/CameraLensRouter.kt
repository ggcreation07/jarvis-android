package app.shilex.android.camera

import app.shilex.android.local.HindiWords

/** Which physical camera lens to capture silently in the backend. */
enum class CameraLens(val id: String, val label: String) {
    Back("back", "Back"),
    Front("front", "Front"),
}

/**
 * Pure Hindi + Hinglish + English classifier deciding whether the user wants the Back camera
 * (looking at what's in front of them / surroundings / objects / text) or Front camera
 * (looking at themselves / face / hair / outfit / appearance).
 *
 * Critical distinction:
 * - "mere samne kya hai" / "what's in front of me" -> BACK camera (never tricked by the word "samne"/"front"!)
 * - "main kaisa dikh raha hoon" / "how do I look" -> FRONT camera.
 */
object CameraLensRouter {
    private val EXPLICIT_FRONT_CAM = Regex(
        """\b(front\s*cam(era)?|selfie(\s*cam(era)?)?|aage\s+wala\s+camera)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val EXPLICIT_BACK_CAM = Regex(
        """\b(back\s*cam(era)?|rear\s*cam(era)?|main\s*camera|pich?h?la\s+camera|pich?he\s+wala\s+camera)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val FRONT_APPEARANCE_PHRASES = Regex(
        """\b((main|mai|me|hum)\s+(kaisa|kaisi|kaise)\s+(dikh|lag)\s*(raha|rahi|rahe)?|""" +
            """(kaisa|kaisi)\s+(dikh\s+raha|dikh\s+rahi|lag\s+raha|lag\s+rahi)|""" +
            """how\s+(do\s+i|am\s+i)\s+look(ing)?|do\s+i\s+look|""" +
            """(mera|meri|my)\s+(chehra|face|shakal|look|hair|baal|kapde|outfit|shirt|tshirt|t\s*shirt|dress|smile|glasses|beard|makeup)|""" +
            """(mujhe|mujhko|mere\s+ko|look\s+at\s+me|check\s+me\s+out|am\s+i\s+looking)\b)""",
        RegexOption.IGNORE_CASE,
    )
    private val BACK_SURROUNDING_PHRASES = Regex(
        """\b((mere|hamare|aage|idhar|udhar)\s+(samne|saamne|paas|aage)\s+(kya|kaun|kiska|dikhao|dekho)|""" +
            """dekho\s+(mere\s+)?(samne|saamne)|""" +
            """(in\s+front\s+of\s+me|around\s+me|what\s+is\s+(this|that|in\s+front)|what\s+am\s+i\s+holding)|""" +
            """(ye\s+kya\s+hai|yeh\s+kya\s+hai|wo\s+kya\s+hai|woh\s+kya\s+hai|isko\s+dekho|is\s+ko\s+dekho)|""" +
            """read\s+(this|that)\s+(page|book|label|paper|bottle|box|card|board|medicine))\b""",
        RegexOption.IGNORE_CASE,
    )

    fun inferLens(requestedLens: String?, userQuery: String): CameraLens {
        val cleanQuery = normalize(userQuery)
        val cleanReq = requestedLens?.trim()?.lowercase().orEmpty()

        // 1. Explicit camera hardware mentions in user speech win first.
        if (cleanQuery.isNotEmpty()) {
            if (EXPLICIT_FRONT_CAM.containsMatchIn(cleanQuery)) return CameraLens.Front
            if (EXPLICIT_BACK_CAM.containsMatchIn(cleanQuery)) return CameraLens.Back
            // 2. Semantic self-appearance ("main kaisa dikh raha hoon") -> Front; surroundings ("mere samne kya hai") -> Back.
            val wantsFrontAppearance = FRONT_APPEARANCE_PHRASES.containsMatchIn(cleanQuery)
            val wantsBackSurroundings = BACK_SURROUNDING_PHRASES.containsMatchIn(cleanQuery)
            if (wantsFrontAppearance && !wantsBackSurroundings) return CameraLens.Front
            if (wantsBackSurroundings && !wantsFrontAppearance) return CameraLens.Back
        }

        // 3. Respect explicit tool argument when speech wasn't conclusive.
        if (cleanReq == "front" || cleanReq == "selfie") return CameraLens.Front
        if (cleanReq == "back" || cleanReq == "rear") return CameraLens.Back
        return CameraLens.Back
    }

    private fun normalize(text: String): String =
        HindiWords.latin(text)
            .lowercase()
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
}
