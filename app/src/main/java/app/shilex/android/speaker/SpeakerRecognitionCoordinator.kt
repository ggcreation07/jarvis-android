package app.shilex.android.speaker

import android.content.Context
import app.shilex.android.Diag
import app.shilex.android.data.Settings
import app.shilex.android.memory.MemoryStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * Pure backend state machine governing automatic primary-owner voice anchoring,
 * unexpected other-speaker detection (asking name once cleanly), dynamic conversational
 * handoffs (without Boss/owner bleed), dominant-voice crowd priority, and voice switches.
 * Testable directly on JVM without Android stubs.
 */
class SpeakerAutoEngine(
    private val tracker: SpeakerSessionTracker = SpeakerSessionTracker(),
    private val matcher: SpeakerMatcher = SpeakerMatcher(),
) {
    private var pendingHandoff: PendingSpeakerHandoff? = null
    private var askedNameForCurrentUnknown = false
    private var lastNonPrimaryEmbeddings: List<FloatArray> = emptyList()

    fun reset() {
        tracker.reset()
        pendingHandoff = null
        askedNameForCurrentUnknown = false
        lastNonPrimaryEmbeddings = emptyList()
    }

    fun armHandoff(handoff: PendingSpeakerHandoff) {
        pendingHandoff = handoff
        askedNameForCurrentUnknown = false
    }

    fun clearHandoff() {
        pendingHandoff = null
    }

    fun currentHandoff(): PendingSpeakerHandoff? {
        val h = pendingHandoff ?: return null
        if (System.currentTimeMillis() - h.createdAtMillis > HANDOFF_TTL_MS) {
            pendingHandoff = null
            return null
        }
        return h
    }

    fun captureRecentEmbeddings(): Pair<UtteranceQuality, List<FloatArray>> = tracker.captureRecentEmbeddings()

    fun recentPitchHz(): Float = tracker.recentPitchHz()

    fun recentOtherSpeakerEmbeddings(): List<FloatArray> = lastNonPrimaryEmbeddings

    fun markIdentified(profile: SpeakerProfile, prevId: String?): SpeakerMatchResult {
        askedNameForCurrentUnknown = false
        val res = SpeakerMatchResult(
            status = RecognitionStatus.IDENTIFIED,
            speaker = profile,
            confidence = 1.0f,
            quality = UtteranceQuality.CLEAR,
            speakerSwitched = prevId != profile.id,
            previousSpeakerId = prevId,
        )
        tracker.markIdentified(profile.id, res)
        return res
    }

    fun processAudioChunk(
        chunk: ShortArray,
        profiles: List<SpeakerProfile>,
        primaryDisplayName: String,
        enabled: Boolean,
        previousResult: SpeakerMatchResult?,
        onCreatePrimary: (FloatArray, String) -> SpeakerProfile,
        onReinforcePrimary: (SpeakerProfile, FloatArray) -> SpeakerProfile,
        onBindHandoffProfile: (PendingSpeakerHandoff, List<FloatArray>, SpeakerProfile?) -> SpeakerProfile,
        atMillis: Long = System.currentTimeMillis(),
    ): SpeakerMatchResult? {
        if (!enabled) return null
        val prevId = previousResult?.activeSpeakerId
        val raw = tracker.feedChunk(chunk, profiles, enabled = true, atMillis = atMillis)
        return resolveTurnEvent(
            rawResult = raw,
            profiles = profiles,
            primaryDisplayName = primaryDisplayName,
            previousResult = previousResult,
            prevId = prevId,
            onCreatePrimary = onCreatePrimary,
            onReinforcePrimary = onReinforcePrimary,
            onBindHandoffProfile = onBindHandoffProfile,
            atMillis = atMillis,
        )
    }

    fun flushAudio(
        profiles: List<SpeakerProfile>,
        primaryDisplayName: String,
        enabled: Boolean,
        previousResult: SpeakerMatchResult?,
        onCreatePrimary: (FloatArray, String) -> SpeakerProfile,
        onReinforcePrimary: (SpeakerProfile, FloatArray) -> SpeakerProfile,
        onBindHandoffProfile: (PendingSpeakerHandoff, List<FloatArray>, SpeakerProfile?) -> SpeakerProfile,
        atMillis: Long = System.currentTimeMillis(),
    ): SpeakerMatchResult? {
        if (!enabled) return null
        val prevId = previousResult?.activeSpeakerId
        val raw = tracker.flushUtterance(profiles, enabled = true, atMillis = atMillis)
        return resolveTurnEvent(
            rawResult = raw,
            profiles = profiles,
            primaryDisplayName = primaryDisplayName,
            previousResult = previousResult,
            prevId = prevId,
            onCreatePrimary = onCreatePrimary,
            onReinforcePrimary = onReinforcePrimary,
            onBindHandoffProfile = onBindHandoffProfile,
            atMillis = atMillis,
        )
    }

    private fun resolveTurnEvent(
        rawResult: SpeakerMatchResult?,
        profiles: List<SpeakerProfile>,
        primaryDisplayName: String,
        previousResult: SpeakerMatchResult?,
        prevId: String?,
        onCreatePrimary: (FloatArray, String) -> SpeakerProfile,
        onReinforcePrimary: (SpeakerProfile, FloatArray) -> SpeakerProfile,
        onBindHandoffProfile: (PendingSpeakerHandoff, List<FloatArray>, SpeakerProfile?) -> SpeakerProfile,
        atMillis: Long,
    ): SpeakerMatchResult? {
        val handoff = currentHandoff()
        val hasPrimary = profiles.any { it.isPrimary }

        // 1. Silent automatic primary-owner voice anchoring (zero "save my voice" friction)
        if (!hasPrimary && profiles.isEmpty() && handoff == null) {
            val (quality, recent) = tracker.captureRecentEmbeddings()
            if (quality == UtteranceQuality.CLEAR && recent.isNotEmpty()) {
                val createdPrimary = onCreatePrimary(recent.last(), primaryDisplayName)
                askedNameForCurrentUnknown = false
                val res = SpeakerMatchResult(
                    status = RecognitionStatus.IDENTIFIED,
                    speaker = createdPrimary,
                    confidence = 1.0f,
                    quality = UtteranceQuality.CLEAR,
                    shouldAskWho = false,
                    speakerSwitched = false,
                    previousSpeakerId = prevId,
                    atMillis = atMillis,
                )
                tracker.markIdentified(createdPrimary.id, res)
                return res
            }
            return null
        }

        val result = rawResult ?: return null

        // 2. If a conversational handoff was armed, bind the moment a non-primary speaker talks!
        if (handoff != null) {
            val isStillPrimary = result.status == RecognitionStatus.IDENTIFIED && result.speaker?.isPrimary == true
            val (_, recent) = tracker.captureRecentEmbeddings()
            val candidateEmbeddings = if (recent.isNotEmpty()) recent else lastNonPrimaryEmbeddings

            if (!isStillPrimary && candidateEmbeddings.isNotEmpty()) {
                val existingMatched = if (result.status == RecognitionStatus.IDENTIFIED && result.speaker?.isPrimary == false) {
                    result.speaker
                } else {
                    null
                }
                val bound = onBindHandoffProfile(handoff, candidateEmbeddings, existingMatched)
                pendingHandoff = null
                askedNameForCurrentUnknown = false
                val switchedRes = SpeakerMatchResult(
                    status = RecognitionStatus.IDENTIFIED,
                    speaker = bound,
                    confidence = if (result.confidence > 0f) maxOf(result.confidence, 0.92f) else 1.0f,
                    quality = result.quality,
                    shouldAskWho = false,
                    speakerSwitched = true,
                    previousSpeakerId = prevId,
                    backgroundVoicesPresent = result.backgroundVoicesPresent,
                    processingTimeMs = result.processingTimeMs,
                    atMillis = atMillis,
                )
                tracker.markIdentified(bound.id, switchedRes)
                return switchedRes
            }
        }

        // 3. Normal identification flow
        return when (result.status) {
            RecognitionStatus.IDENTIFIED -> {
                askedNameForCurrentUnknown = false
                val spk = result.speaker
                val latestPitch = tracker.recentPitchHz()
                val pitchConsistent = spk?.pitchHzMedian?.let { base ->
                    base <= 0f || latestPitch <= 0f || SpeakerEmbeddingExtractor.semitoneDifference(base, latestPitch) <= MAX_REINFORCE_SEMITONE_GAP
                } ?: false
                val finalProfile = if (
                    spk != null &&
                    spk.isPrimary &&
                    spk.embeddings.size < 6 &&
                    result.quality == UtteranceQuality.CLEAR &&
                    result.confidence >= PRIMARY_REINFORCE_FLOOR &&
                    pitchConsistent
                ) {
                    val (_, recent) = tracker.captureRecentEmbeddings()
                    recent.lastOrNull()?.let { onReinforcePrimary(spk, it) } ?: spk
                } else {
                    spk
                }
                val switched = previousResult?.status != RecognitionStatus.IDENTIFIED ||
                    (prevId != null && prevId != finalProfile?.id)
                result.copy(speaker = finalProfile, speakerSwitched = switched, shouldAskWho = false)
            }
            RecognitionStatus.UNKNOWN_SPEAKER, RecognitionStatus.LOW_CONFIDENCE -> {
                val (_, recent) = tracker.captureRecentEmbeddings()
                if (recent.isNotEmpty()) lastNonPrimaryEmbeddings = recent
                val askNow = !askedNameForCurrentUnknown
                askedNameForCurrentUnknown = true
                result.copy(shouldAskWho = askNow)
            }
            else -> result
        }
    }

    companion object {
        private const val HANDOFF_TTL_MS = 5 * 60 * 1000L
        private const val PRIMARY_REINFORCE_FLOOR = 0.945f
        private const val MAX_REINFORCE_SEMITONE_GAP = 1.8f
    }
}

/**
 * Pure-backend coordinator for automatic on-device speaker detection, dynamic handoffs,
 * crowd dominant-voice isolation, and per-speaker memory/persona adaptation. Runs 100% locally
 * offline and when Gemini quota is exhausted, with zero UI.
 */
class SpeakerRecognitionCoordinator private constructor(private val context: Context) {
    private val store = SpeakerProfileStore.get(context)
    private val settings = Settings(context)
    private val tracker = SpeakerSessionTracker()
    private val matcher = SpeakerMatcher()
    private val engine = SpeakerAutoEngine(tracker, matcher)

    private val _activeMatch = MutableStateFlow<SpeakerMatchResult?>(null)
    val activeMatch: StateFlow<SpeakerMatchResult?> = _activeMatch.asStateFlow()

    val profiles: StateFlow<List<SpeakerProfile>> = store.profiles

    val modelInfo: SpeakerModelInfo = SpeakerEmbeddingExtractor.info

    sealed class EnrollOutcome {
        data class Saved(val profile: SpeakerProfile, val appendedSample: Boolean) : EnrollOutcome()
        data class Failed(val code: String, val message: String) : EnrollOutcome()
    }

    fun isEnabled(): Boolean = settings.speakerRecognitionEnabled

    fun setEnabled(enabled: Boolean) {
        settings.speakerRecognitionEnabled = enabled
        if (!enabled) {
            resetSession()
            _activeMatch.value = SpeakerMatchResult(RecognitionStatus.DISABLED)
        } else {
            refreshIdleStatus()
        }
    }

    fun resetSession() {
        engine.reset()
        refreshIdleStatus()
    }

    fun refreshIdleStatus() {
        val enabled = isEnabled()
        val list = store.all()
        _activeMatch.value = when {
            !enabled -> SpeakerMatchResult(RecognitionStatus.DISABLED)
            list.isEmpty() -> SpeakerMatchResult(RecognitionStatus.NO_PROFILES)
            else -> null
        }
    }

    /** Feeds streaming 16 kHz PCM byte chunks (e.g. from VoiceSession MicRecorder). */
    fun processPcmBytes(pcmBytes: ByteArray): SpeakerMatchResult? {
        if (!isEnabled() || pcmBytes.isEmpty()) return null
        val shorts = SpeakerEmbeddingExtractor.pcmBytesToShorts(pcmBytes)
        return processShorts(shorts)
    }

    /** Feeds streaming 16 kHz PCM ShortArray chunks (e.g. from OfflineSpeech). */
    fun processPcmShorts(samples: ShortArray, count: Int = samples.size): SpeakerMatchResult? {
        if (!isEnabled() || count <= 0) return null
        val slice = if (count == samples.size) samples else samples.copyOf(count)
        return processShorts(slice)
    }

    private fun processShorts(slice: ShortArray): SpeakerMatchResult? {
        val prev = _activeMatch.value
        val result = engine.processAudioChunk(
            chunk = slice,
            profiles = store.all(),
            primaryDisplayName = settings.userName.ifBlank { "Primary User" },
            enabled = true,
            previousResult = prev,
            onCreatePrimary = ::createPrimaryAnchor,
            onReinforcePrimary = ::reinforcePrimaryAnchor,
            onBindHandoffProfile = ::bindHandoffProfile,
        ) ?: return null

        if (shouldEmit(prev, result)) {
            _activeMatch.value = result
            Diag.i(
                "speaker: ${result.status} name=${result.speaker?.displayName ?: "-"} " +
                    "primary=${result.isPrimarySpeaker} crowd=${result.backgroundVoicesPresent} " +
                    "conf=${"%.2f".format(result.confidence)} switched=${result.speakerSwitched} " +
                    "(${"%.1f".format(result.processingTimeMs)} ms)",
            )
            return result
        }
        return null
    }

    /** Flushes buffered offline utterance audio at end of command capture. */
    fun finishOfflineUtterance(): SpeakerMatchResult? {
        if (!isEnabled()) return null
        val prev = _activeMatch.value
        val result = engine.flushAudio(
            profiles = store.all(),
            primaryDisplayName = settings.userName.ifBlank { "Primary User" },
            enabled = true,
            previousResult = prev,
            onCreatePrimary = ::createPrimaryAnchor,
            onReinforcePrimary = ::reinforcePrimaryAnchor,
            onBindHandoffProfile = ::bindHandoffProfile,
        ) ?: return prev
        if (shouldEmit(prev, result) || result.status != prev?.status) {
            _activeMatch.value = result
        }
        return result
    }

    /** Arms a conversational handoff so the next non-primary speaker is automatically bound to this persona. */
    fun prepareHandoff(
        handoff: PendingSpeakerHandoff,
        bindCurrentNonPrimaryImmediately: Boolean = false,
    ): SpeakerProfile? {
        engine.armHandoff(handoff)
        val cur = _activeMatch.value
        val nonPrimaryActive = cur != null && !cur.isPrimarySpeaker && cur.status != RecognitionStatus.NO_PROFILES
        if (bindCurrentNonPrimaryImmediately && nonPrimaryActive) {
            val recent = engine.captureRecentEmbeddings().second.ifEmpty { engine.recentOtherSpeakerEmbeddings() }
            if (recent.isNotEmpty()) {
                val existing = cur?.speaker?.takeIf { !it.isPrimary }
                val bound = bindHandoffProfile(handoff, recent, existing)
                engine.clearHandoff()
                val updatedMatch = engine.markIdentified(bound, cur?.activeSpeakerId)
                _activeMatch.value = updatedMatch
                Diag.i("speaker: immediately bound active other voice to '${bound.displayName}'")
                return bound
            }
        }
        Diag.i("speaker: armed handoff for '${handoff.displayName.ifBlank { handoff.relationshipLabel.ifBlank { "guest" } }}'")
        return null
    }

    private fun createPrimaryAnchor(embedding: FloatArray, displayName: String): SpeakerProfile {
        val created = store.addProfile(
            displayName = displayName,
            relationshipLabel = "Primary Owner",
            addressStyle = settings.userName,
            tonePersonality = "",
            customInstructions = "",
            memoryScope = SpeakerMemoryScope.PERSONAL_AND_SHARED,
            consentGranted = true,
            sampleEmbeddings = listOf(embedding),
            isPrimary = true,
            pitchHzMedian = engine.recentPitchHz(),
        )
        Diag.i("speaker: silently anchored primary voice '${created.displayName}' (f0=${"%.0f".format(created.pitchHzMedian)}Hz)")
        return created
    }

    private fun reinforcePrimaryAnchor(existing: SpeakerProfile, embedding: FloatArray): SpeakerProfile =
        store.appendVoiceSamples(
            existing.id,
            consentGranted = true,
            newEmbeddings = listOf(embedding),
            pitchHzMedian = engine.recentPitchHz(),
        ) ?: existing

    private fun bindHandoffProfile(
        handoff: PendingSpeakerHandoff,
        embeddings: List<FloatArray>,
        existingMatched: SpeakerProfile?,
    ): SpeakerProfile {
        val name = handoff.displayName.trim()
            .ifBlank { existingMatched?.displayName.orEmpty() }
            .ifBlank { handoff.relationshipLabel.trim() }
            .ifBlank { "Guest ${UUID.randomUUID().toString().take(4)}" }
        val pitch = engine.recentPitchHz()

        val target = existingMatched ?: store.findByIdOrName(name)?.takeIf { !it.isPrimary }
        return if (target != null) {
            val withSamples = store.appendVoiceSamples(target.id, consentGranted = true, newEmbeddings = embeddings, pitchHzMedian = pitch) ?: target
            store.editProfile(
                id = withSamples.id,
                displayName = name,
                relationshipLabel = handoff.relationshipLabel.ifBlank { withSamples.relationshipLabel },
                addressStyle = handoff.addressStyle.ifBlank { name },
                tonePersonality = handoff.tonePersonality.ifBlank { withSamples.tonePersonality },
                customInstructions = handoff.customInstructions.ifBlank { withSamples.customInstructions },
                memoryScope = handoff.memoryScope,
            ) ?: withSamples
        } else {
            store.addProfile(
                displayName = name,
                relationshipLabel = handoff.relationshipLabel,
                addressStyle = handoff.addressStyle.ifBlank { name },
                tonePersonality = handoff.tonePersonality,
                customInstructions = handoff.customInstructions,
                memoryScope = handoff.memoryScope,
                consentGranted = true,
                sampleEmbeddings = embeddings,
                isPrimary = false,
                pitchHzMedian = pitch,
            )
        }
    }

    /**
     * Enrolls or updates a speaker from the current voice stream embeddings in RAM.
     */
    fun enrollCurrentVoice(
        displayName: String,
        consentGranted: Boolean,
        relationshipLabel: String = "",
        addressStyle: String = "",
        tonePersonality: String = "",
        customInstructions: String = "",
        memoryScope: SpeakerMemoryScope = SpeakerMemoryScope.PERSONAL_AND_SHARED,
        overrideEmbeddings: List<FloatArray>? = null,
    ): EnrollOutcome {
        if (!consentGranted) {
            return EnrollOutcome.Failed(
                "consent_required",
                "Permission/introduction is required before associating a voice profile.",
            )
        }
        val cleanName = displayName.trim().take(48)
        if (cleanName.isEmpty()) {
            return EnrollOutcome.Failed("empty_name", "Ask what name to use for this speaker.")
        }
        val embeddings = overrideEmbeddings ?: run {
            val (quality, recent) = engine.captureRecentEmbeddings()
            recent.ifEmpty { engine.recentOtherSpeakerEmbeddings() }.also {
                if (it.isEmpty()) {
                    val reason = when (quality) {
                        UtteranceQuality.NOISE_DOMINATED -> "Background noise is too heavy to capture a clean voiceprint."
                        else -> "Need a short clear spoken sentence first to bind the voice."
                    }
                    return EnrollOutcome.Failed("no_clear_audio", reason)
                }
            }
        }

        val pitch = engine.recentPitchHz()
        val existing = store.findByIdOrName(cleanName)
        val saved = if (existing != null) {
            val withSamples = store.appendVoiceSamples(existing.id, consentGranted = true, newEmbeddings = embeddings, pitchHzMedian = pitch) ?: existing
            store.editProfile(
                id = withSamples.id,
                displayName = cleanName,
                relationshipLabel = relationshipLabel.ifBlank { withSamples.relationshipLabel },
                addressStyle = addressStyle.ifBlank { withSamples.addressStyle },
                tonePersonality = tonePersonality.ifBlank { withSamples.tonePersonality },
                customInstructions = customInstructions.ifBlank { withSamples.customInstructions },
                memoryScope = memoryScope,
            ) ?: withSamples
        } else {
            store.addProfile(
                displayName = cleanName,
                relationshipLabel = relationshipLabel,
                addressStyle = addressStyle.ifBlank { cleanName },
                tonePersonality = tonePersonality,
                customInstructions = customInstructions,
                memoryScope = memoryScope,
                consentGranted = true,
                sampleEmbeddings = embeddings,
                isPrimary = store.primaryProfile() == null,
                pitchHzMedian = pitch,
            )
        }

        val activeResult = engine.markIdentified(saved, _activeMatch.value?.activeSpeakerId)
        _activeMatch.value = activeResult
        Diag.i("speaker: saved backend profile '${saved.displayName}' (samples=${saved.embeddings.size})")
        return EnrollOutcome.Saved(saved, appendedSample = existing != null)
    }

    fun updateSpeaker(
        targetQuery: String,
        newName: String? = null,
        relationshipLabel: String? = null,
        addressStyle: String? = null,
        tonePersonality: String? = null,
        customInstructions: String? = null,
        memoryScope: SpeakerMemoryScope? = null,
    ): SpeakerProfile? {
        val target = store.findByIdOrName(targetQuery) ?: return null
        val updated = store.editProfile(
            id = target.id,
            displayName = newName?.trim()?.takeIf { it.isNotEmpty() } ?: target.displayName,
            relationshipLabel = relationshipLabel?.trim() ?: target.relationshipLabel,
            addressStyle = addressStyle?.trim() ?: target.addressStyle,
            tonePersonality = tonePersonality?.trim() ?: target.tonePersonality,
            customInstructions = customInstructions?.trim() ?: target.customInstructions,
            memoryScope = memoryScope ?: target.memoryScope,
        ) ?: return null
        if (_activeMatch.value?.activeSpeakerId == updated.id) {
            _activeMatch.value = _activeMatch.value?.copy(speaker = updated)
        }
        return updated
    }

    fun deleteSpeaker(targetQuery: String, alsoDeletePersonalMemory: Boolean = true): SpeakerProfile? {
        val target = store.findByIdOrName(targetQuery) ?: return null
        val deleted = store.deleteProfile(target.id)
        if (!deleted) return null
        if (alsoDeletePersonalMemory) {
            MemoryStore(context).deleteSpeakerMemory(target.id)
        }
        if (_activeMatch.value?.activeSpeakerId == target.id || store.all().isEmpty()) {
            resetSession()
        }
        Diag.i("speaker: deleted backend profile '${target.displayName}'")
        return target
    }

    /** Directly identifies a pre-extracted voice embedding offline. */
    fun identifyEmbedding(embedding: FloatArray, snrDb: Float = 18f, pitchHz: Float = 140f, processingMs: Double = 0.0): SpeakerMatchResult {
        val extraction = ExtractionResult(
            embedding = embedding,
            quality = UtteranceQuality.CLEAR,
            voicedFrames = 60,
            speechRatio = 0.8f,
            estimatedSnrDb = snrDb,
            pitchHzMedian = pitchHz,
            overlapScore = 0f,
            processingTimeMs = processingMs,
        )
        val prevId = _activeMatch.value?.activeSpeakerId
        val result = matcher.match(
            extraction = extraction,
            profiles = store.all(),
            enabled = isEnabled(),
            previousSpeakerId = prevId,
        )
        _activeMatch.value = result
        return result
    }

    private fun shouldEmit(prev: SpeakerMatchResult?, next: SpeakerMatchResult): Boolean {
        if (prev == null) return true
        if (next.status != prev.status) return true
        if (next.status == RecognitionStatus.IDENTIFIED && next.activeSpeakerId != prev.activeSpeakerId) return true
        if (next.backgroundVoicesPresent && !prev.backgroundVoicesPresent) return true
        if ((next.status == RecognitionStatus.UNKNOWN_SPEAKER || next.status == RecognitionStatus.LOW_CONFIDENCE) && next.shouldAskWho) {
            return true
        }
        return false
    }

    companion object {
        @Volatile private var instance: SpeakerRecognitionCoordinator? = null

        fun get(context: Context): SpeakerRecognitionCoordinator = instance ?: synchronized(this) {
            instance ?: SpeakerRecognitionCoordinator(context.applicationContext).also { instance = it }
        }
    }
}
