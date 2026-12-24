package app.shilex.android.data

import app.shilex.android.Branding

/** Voice & persona category chosen by the user in Settings → Jarvis modifications. */
enum class AssistantCategory(
    val id: String,
    val label: String,
    val defaultName: String,
    val defaultVoice: String,
    val behaviourSummary: String,
) {
    Male(
        id = "male",
        label = "Male",
        defaultName = Branding.ASSISTANT_NAME,
        defaultVoice = "Puck",
        behaviourSummary = "Male voice & crisp masculine tone",
    ),
    Female(
        id = "female",
        label = "Female",
        defaultName = "FRIDAY",
        defaultVoice = "Aoede",
        behaviourSummary = "Female voice & warm feminine tone",
    );

    companion object {
        fun fromId(raw: String?): AssistantCategory =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: Male
    }
}

/** A Gemini Live prebuilt voice option matched to an [AssistantCategory]. */
data class AssistantVoice(
    val id: String,
    val category: AssistantCategory,
    val label: String,
    val style: String,
)

object AssistantCatalog {
    val maleVoices: List<AssistantVoice> = listOf(
        AssistantVoice("Puck", AssistantCategory.Male, "Puck", "Boy (20) · Energetic & bright"),
        AssistantVoice("Achird", AssistantCategory.Male, "Achird", "Boy (20) · Friendly & chill"),
        AssistantVoice("Sadachbia", AssistantCategory.Male, "Sadachbia", "Boy (20) · Lively & upbeat"),
        AssistantVoice("Zubenelgenubi", AssistantCategory.Male, "Zubenelgenubi", "Boy (20) · Casual & natural"),
        AssistantVoice("Enceladus", AssistantCategory.Male, "Enceladus", "Boy (20) · Soft & relaxed"),
        AssistantVoice("Charon", AssistantCategory.Male, "Charon", "Calm & steady"),
        AssistantVoice("Fenrir", AssistantCategory.Male, "Fenrir", "Deep & confident"),
        AssistantVoice("Orus", AssistantCategory.Male, "Orus", "Crisp & clear"),
    )

    val femaleVoices: List<AssistantVoice> = listOf(
        AssistantVoice("Aoede", AssistantCategory.Female, "Aoede", "Warm & expressive"),
        AssistantVoice("Leda", AssistantCategory.Female, "Leda", "Girl (20) · Soft & youthful"),
        AssistantVoice("Zephyr", AssistantCategory.Female, "Zephyr", "Girl (20) · Bright & friendly"),
        AssistantVoice("Autonoe", AssistantCategory.Female, "Autonoe", "Girl (20) · Bright & playful"),
        AssistantVoice("Callirrhoe", AssistantCategory.Female, "Callirrhoe", "Girl (20) · Easy-going & sweet"),
        AssistantVoice("Laomedeia", AssistantCategory.Female, "Laomedeia", "Girl (20) · Upbeat & bubbly"),
        AssistantVoice("Achernar", AssistantCategory.Female, "Achernar", "Girl (20) · Soft & airy"),
        AssistantVoice("Kore", AssistantCategory.Female, "Kore", "Clear & composed"),
    )

    fun voicesFor(category: AssistantCategory): List<AssistantVoice> = when (category) {
        AssistantCategory.Male -> maleVoices
        AssistantCategory.Female -> femaleVoices
    }

    fun validVoiceFor(category: AssistantCategory, requested: String?): String {
        val list = voicesFor(category)
        return list.firstOrNull { it.id.equals(requested?.trim(), ignoreCase = true) }?.id
            ?: category.defaultVoice
    }

    fun normalizeName(name: String, category: AssistantCategory): String =
        name.trim().take(MAX_NAME_LENGTH).ifEmpty { category.defaultName }

    fun describeVoice(voiceId: String): String =
        (maleVoices + femaleVoices).firstOrNull { it.id.equals(voiceId, ignoreCase = true) }
            ?.let { "${it.label} (${it.style})" }
            ?: voiceId

    const val MAX_NAME_LENGTH = 40
}
