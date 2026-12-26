package app.shilex.android.speaker

/**
 * Controls what persisted memory an identified speaker can read or write.
 * Unknown or uncertain speakers NEVER read private memory regardless of configuration.
 */
enum class SpeakerMemoryScope(
    val id: String,
    val label: String,
    val description: String,
) {
    PERSONAL_ONLY(
        id = "personal_only",
        label = "Personal only",
        description = "Only this speaker's own saved notes and chat highlights.",
    ),
    PERSONAL_AND_SHARED(
        id = "personal_and_shared",
        label = "Personal + shared",
        description = "This speaker's own notes plus shared household/general notes.",
    ),
    NONE(
        id = "none",
        label = "No memory",
        description = "Stateless mode: never read or save notes/highlights for this speaker.",
    );

    companion object {
        fun fromId(id: String?): SpeakerMemoryScope =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: PERSONAL_AND_SHARED
    }
}

/** Voice quality assessment produced on every extracted utterance window. */
enum class UtteranceQuality {
    CLEAR,
    TOO_SHORT,
    TOO_QUIET,
    NOISE_DOMINATED,
    OVERLAPPING_SPEECH,
}

/**
 * On-device speaker profile stored strictly in backend local storage.
 * Relationship/address labels, tone, memory scope, and instructions are 100% dynamic
 * (zero hardcoded Boss / GF / family rules).
 */
data class SpeakerProfile(
    val id: String,
    val displayName: String,
    val relationshipLabel: String = "",
    val addressStyle: String = "",
    val tonePersonality: String = "",
    val customInstructions: String = "",
    val memoryScope: SpeakerMemoryScope = SpeakerMemoryScope.PERSONAL_AND_SHARED,
    val consentGranted: Boolean,
    val consentAtMillis: Long,
    val embeddings: List<FloatArray>,
    val centroid: FloatArray,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
    val isPrimary: Boolean = false,
    val pitchHzMedian: Float = 0f,
    val featureVersion: Int = SpeakerEmbeddingExtractor.FEATURE_VERSION,
) {
    val sampleCount: Int get() = embeddings.size

    fun effectiveAddress(): String =
        addressStyle.trim().ifEmpty { displayName.trim() }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SpeakerProfile) return false
        return id == other.id &&
            displayName == other.displayName &&
            relationshipLabel == other.relationshipLabel &&
            addressStyle == other.addressStyle &&
            tonePersonality == other.tonePersonality &&
            customInstructions == other.customInstructions &&
            memoryScope == other.memoryScope &&
            consentGranted == other.consentGranted &&
            consentAtMillis == other.consentAtMillis &&
            isPrimary == other.isPrimary &&
            embeddings.size == other.embeddings.size &&
            centroid.contentEquals(other.centroid) &&
            createdAtMillis == other.createdAtMillis &&
            updatedAtMillis == other.updatedAtMillis
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + displayName.hashCode()
        result = 31 * result + relationshipLabel.hashCode()
        result = 31 * result + addressStyle.hashCode()
        result = 31 * result + tonePersonality.hashCode()
        result = 31 * result + customInstructions.hashCode()
        result = 31 * result + memoryScope.hashCode()
        result = 31 * result + consentGranted.hashCode()
        result = 31 * result + isPrimary.hashCode()
        result = 31 * result + centroid.contentHashCode()
        return result
    }
}

/** Pending conversational handoff armed by the primary user before another person starts speaking. */
data class PendingSpeakerHandoff(
    val displayName: String = "",
    val relationshipLabel: String = "",
    val addressStyle: String = "",
    val tonePersonality: String = "",
    val customInstructions: String = "",
    val memoryScope: SpeakerMemoryScope = SpeakerMemoryScope.NONE,
    val createdAtMillis: Long = System.currentTimeMillis(),
)

enum class RecognitionStatus {
    DISABLED,
    NO_PROFILES,
    IDENTIFIED,
    UNKNOWN_SPEAKER,
    LOW_CONFIDENCE,
    UNCERTAIN_NOISE,
    UNCERTAIN_OVERLAP,
}

/** Result of matching an utterance against locally stored speaker voiceprints. */
data class SpeakerMatchResult(
    val status: RecognitionStatus,
    val speaker: SpeakerProfile? = null,
    val confidence: Float = 0f,
    val runnerUpSpeakerId: String? = null,
    val runnerUpConfidence: Float = 0f,
    val quality: UtteranceQuality = UtteranceQuality.CLEAR,
    val shouldAskWho: Boolean = false,
    val speakerSwitched: Boolean = false,
    val previousSpeakerId: String? = null,
    val backgroundVoicesPresent: Boolean = false,
    val processingTimeMs: Double = 0.0,
    val atMillis: Long = System.currentTimeMillis(),
) {
    val activeSpeakerId: String?
        get() = if (status == RecognitionStatus.IDENTIFIED) speaker?.id else null

    val isPrimarySpeaker: Boolean
        get() = status == RecognitionStatus.IDENTIFIED && speaker?.isPrimary == true

    val tagLabel: String
        get() = when (status) {
            RecognitionStatus.IDENTIFIED -> speaker?.displayName ?: "Unknown Speaker"
            RecognitionStatus.UNKNOWN_SPEAKER, RecognitionStatus.LOW_CONFIDENCE -> "Unknown Speaker"
            RecognitionStatus.UNCERTAIN_NOISE -> "Noisy / Unclear Voice"
            RecognitionStatus.UNCERTAIN_OVERLAP -> "Multiple Voices"
            RecognitionStatus.NO_PROFILES -> "Default"
            RecognitionStatus.DISABLED -> "Speaker ID Off"
        }

    val isPrivacyLocked: Boolean
        get() = status != RecognitionStatus.IDENTIFIED
}

/** Diagnostic summary for the acoustic voiceprint model. */
data class SpeakerModelInfo(
    val modelName: String = "Shilex-Acoustic-MFCC64-VAD",
    val architecture: String = "64-D Language-Agnostic MFCC + Delta + Autocorrelation F0 + Spectral Tilt + Dominant-Voice VAD",
    val embeddingDim: Int = 64,
    val bundledExtraAssetBytes: Long = 0L,
)
