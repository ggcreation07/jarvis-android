package app.shilex.android.speaker

import kotlin.math.sqrt

/**
 * Matches an extracted voice embedding against enrolled profiles.
 * Strict confidence and inter-speaker separation rules ensure unknown or ambiguous
 * speakers are NEVER guessed (false match protection).
 */
class SpeakerMatcher(
    private val acceptThreshold: Float = DEFAULT_ACCEPT_THRESHOLD,
    private val lowConfidenceFloor: Float = DEFAULT_LOW_CONFIDENCE_FLOOR,
    private val minMarginOverRunnerUp: Float = DEFAULT_MIN_MARGIN,
) {
    fun match(
        extraction: ExtractionResult,
        profiles: List<SpeakerProfile>,
        enabled: Boolean = true,
        previousSpeakerId: String? = null,
        atMillis: Long = System.currentTimeMillis(),
    ): SpeakerMatchResult {
        if (!enabled) {
            return SpeakerMatchResult(
                status = RecognitionStatus.DISABLED,
                quality = extraction.quality,
                processingTimeMs = extraction.processingTimeMs,
                atMillis = atMillis,
            )
        }
        if (profiles.isEmpty()) {
            return SpeakerMatchResult(
                status = RecognitionStatus.NO_PROFILES,
                quality = extraction.quality,
                processingTimeMs = extraction.processingTimeMs,
                atMillis = atMillis,
            )
        }
        when (extraction.quality) {
            UtteranceQuality.NOISE_DOMINATED -> return SpeakerMatchResult(
                status = RecognitionStatus.UNCERTAIN_NOISE,
                quality = extraction.quality,
                shouldAskWho = false,
                previousSpeakerId = previousSpeakerId,
                processingTimeMs = extraction.processingTimeMs,
                atMillis = atMillis,
            )
            UtteranceQuality.OVERLAPPING_SPEECH -> return SpeakerMatchResult(
                status = RecognitionStatus.UNCERTAIN_OVERLAP,
                quality = extraction.quality,
                shouldAskWho = false,
                previousSpeakerId = previousSpeakerId,
                processingTimeMs = extraction.processingTimeMs,
                atMillis = atMillis,
            )
            UtteranceQuality.TOO_SHORT, UtteranceQuality.TOO_QUIET -> return SpeakerMatchResult(
                status = RecognitionStatus.LOW_CONFIDENCE,
                quality = extraction.quality,
                shouldAskWho = false,
                previousSpeakerId = previousSpeakerId,
                processingTimeMs = extraction.processingTimeMs,
                atMillis = atMillis,
            )
            UtteranceQuality.CLEAR -> Unit
        }

        val probe = extraction.embedding ?: return SpeakerMatchResult(
            status = RecognitionStatus.LOW_CONFIDENCE,
            quality = extraction.quality,
            previousSpeakerId = previousSpeakerId,
            processingTimeMs = extraction.processingTimeMs,
            atMillis = atMillis,
        )

        val probePitch = extraction.pitchHzMedian
        val scored = profiles
            .filter {
                it.consentGranted &&
                    it.centroid.size == probe.size &&
                    it.featureVersion == SpeakerEmbeddingExtractor.FEATURE_VERSION
            }
            .map { profile ->
                val centroidScore = SpeakerEmbeddingExtractor.cosineSimilarity(probe, profile.centroid)
                val bestSampleScore = if (profile.embeddings.isNotEmpty()) {
                    profile.embeddings.maxOf { SpeakerEmbeddingExtractor.cosineSimilarity(probe, it) }
                } else {
                    centroidScore
                }
                val baseBlended = CENTROID_WEIGHT * centroidScore + SAMPLE_WEIGHT * bestSampleScore
                val timbreSim = SpeakerEmbeddingExtractor.cosineSimilarityRange(probe, profile.centroid, 0, TIMBRE_SLICE_END)
                val formantSim = SpeakerEmbeddingExtractor.cosineSimilarityRange(probe, profile.centroid, FORMANT_SLICE_START, TIMBRE_SLICE_END)
                val semitoneGap = SpeakerEmbeddingExtractor.semitoneDifference(probePitch, profile.pitchHzMedian)
                val pitchAdjusted = when {
                    semitoneGap >= PITCH_HARD_REJECT_SEMITONES -> minOf(baseBlended, lowConfidenceFloor - 0.12f)
                    semitoneGap > PITCH_SOFT_PENALTY_START ->
                        baseBlended - ((semitoneGap - PITCH_SOFT_PENALTY_START) * PITCH_PENALTY_PER_SEMITONE)
                    else -> baseBlended
                }
                val finalScore = if (timbreSim < MIN_TIMBRE_COSINE || formantSim < MIN_FORMANT_COSINE) {
                    minOf(pitchAdjusted, acceptThreshold - 0.12f)
                } else {
                    pitchAdjusted
                }
                profile to finalScore.coerceIn(-1f, 1f)
            }
            .sortedByDescending { it.second }

        if (scored.isEmpty()) {
            return SpeakerMatchResult(
                status = RecognitionStatus.NO_PROFILES,
                quality = extraction.quality,
                previousSpeakerId = previousSpeakerId,
                processingTimeMs = extraction.processingTimeMs,
                atMillis = atMillis,
            )
        }

        val best = scored[0]
        val second = scored.getOrNull(1)
        val margin = if (second != null) best.second - second.second else 1.0f
        val crowdDetected = extraction.overlapScore >= SpeakerEmbeddingExtractor.DOMINANT_FOCUS_OVERLAP_THRESHOLD

        return when {
            // High confidence AND clear separation from next closest speaker
            best.second >= acceptThreshold && (second == null || margin >= minMarginOverRunnerUp) -> {
                val switched = previousSpeakerId != null && previousSpeakerId != best.first.id
                SpeakerMatchResult(
                    status = RecognitionStatus.IDENTIFIED,
                    speaker = best.first,
                    confidence = best.second,
                    runnerUpSpeakerId = second?.first?.id,
                    runnerUpConfidence = second?.second ?: 0f,
                    quality = extraction.quality,
                    shouldAskWho = false,
                    speakerSwitched = switched,
                    previousSpeakerId = previousSpeakerId,
                    backgroundVoicesPresent = crowdDetected,
                    processingTimeMs = extraction.processingTimeMs,
                    atMillis = atMillis,
                )
            }
            // Too close between two speakers or weak similarity -> never guess!
            best.second >= lowConfidenceFloor -> {
                SpeakerMatchResult(
                    status = RecognitionStatus.LOW_CONFIDENCE,
                    speaker = null,
                    confidence = best.second,
                    runnerUpSpeakerId = second?.first?.id,
                    runnerUpConfidence = second?.second ?: 0f,
                    quality = extraction.quality,
                    shouldAskWho = true,
                    speakerSwitched = previousSpeakerId != null,
                    previousSpeakerId = previousSpeakerId,
                    backgroundVoicesPresent = crowdDetected,
                    processingTimeMs = extraction.processingTimeMs,
                    atMillis = atMillis,
                )
            }
            // Clearly far from every enrolled speaker -> UNKNOWN_SPEAKER
            else -> {
                SpeakerMatchResult(
                    status = RecognitionStatus.UNKNOWN_SPEAKER,
                    speaker = null,
                    confidence = best.second,
                    runnerUpSpeakerId = second?.first?.id,
                    runnerUpConfidence = second?.second ?: 0f,
                    quality = extraction.quality,
                    shouldAskWho = true,
                    speakerSwitched = previousSpeakerId != null,
                    previousSpeakerId = previousSpeakerId,
                    backgroundVoicesPresent = crowdDetected,
                    processingTimeMs = extraction.processingTimeMs,
                    atMillis = atMillis,
                )
            }
        }
    }

    /** Identifies directly from raw 16kHz PCM audio (works 100% offline). */
    fun identifyAudio(
        pcm16kMono: ShortArray,
        profiles: List<SpeakerProfile>,
        enabled: Boolean = true,
        previousSpeakerId: String? = null,
        atMillis: Long = System.currentTimeMillis(),
    ): SpeakerMatchResult {
        val extracted = SpeakerEmbeddingExtractor.extract(pcm16kMono)
        return match(
            extraction = extracted,
            profiles = profiles,
            enabled = enabled,
            previousSpeakerId = previousSpeakerId,
            atMillis = atMillis,
        )
    }

    companion object {
        const val DEFAULT_ACCEPT_THRESHOLD = 0.90f
        const val DEFAULT_LOW_CONFIDENCE_FLOOR = 0.78f
        const val DEFAULT_MIN_MARGIN = 0.055f
        private const val CENTROID_WEIGHT = 0.65f
        private const val SAMPLE_WEIGHT = 0.35f
        private const val FORMANT_SLICE_START = 1
        private const val TIMBRE_SLICE_END = 19
        private const val MIN_TIMBRE_COSINE = 0.89f
        private const val MIN_FORMANT_COSINE = 0.84f
        private const val PITCH_SOFT_PENALTY_START = 2.2f
        private const val PITCH_HARD_REJECT_SEMITONES = 3.8f
        private const val PITCH_PENALTY_PER_SEMITONE = 0.055f
    }
}

/**
 * Streaming turn-level speaker tracker for multi-speaker conversations.
 * Buffers voiced PCM chunks from [MicRecorder] or [OfflineSpeech], detects pauses/turns,
 * periodically updates the active speaker, and fires when speakers switch or an unknown voice joins.
 */
class SpeakerSessionTracker(
    private val embedder: SpeakerEmbedder = SpeakerEmbeddingExtractor,
    private val matcher: SpeakerMatcher = SpeakerMatcher(),
) {
    private val lock = Any()
    private val buffer = ShortArray(MAX_WINDOW_SAMPLES)
    private var bufferedCount = 0
    private var silentChunks = 0
    private var activeChunksSinceEval = 0
    private var totalSamplesSeen = 0L
    private var noiseRms = 120.0
    private var lastIdentifiedSpeakerId: String? = null
    private var lastResult: SpeakerMatchResult? = null
    private val recentEmbeddings = ArrayDeque<FloatArray>()
    private val recentPitches = ArrayDeque<Float>()
    private var lastQuality = UtteranceQuality.TOO_SHORT

    fun reset() = synchronized(lock) {
        bufferedCount = 0
        silentChunks = 0
        activeChunksSinceEval = 0
        noiseRms = 120.0
        lastIdentifiedSpeakerId = null
        lastResult = null
        recentEmbeddings.clear()
        recentPitches.clear()
        lastQuality = UtteranceQuality.TOO_SHORT
    }

    fun markIdentified(speakerId: String, result: SpeakerMatchResult) = synchronized(lock) {
        lastIdentifiedSpeakerId = speakerId
        lastResult = result
    }

    /** Returns median pitch (Hz) across the most recent clear speech samples captured in RAM. */
    fun recentPitchHz(): Float = synchronized(lock) {
        if (recentPitches.isEmpty()) return 0f
        val sorted = recentPitches.sorted()
        sorted[sorted.size / 2]
    }

    /**
     * Returns up to 3 clear 64-D embeddings captured from the active/recent speech turn in RAM
     * (zero raw audio persisted), allowing pure backend/voice enrollment when consented.
     */
    fun captureRecentEmbeddings(): Pair<UtteranceQuality, List<FloatArray>> = synchronized(lock) {
        if (bufferedCount >= MIN_EVAL_SAMPLES) {
            val snapshot = buffer.copyOf(bufferedCount)
            val ext = embedder.extract(snapshot)
            lastQuality = ext.quality
            if (ext.quality == UtteranceQuality.CLEAR && ext.embedding != null) {
                rememberEmbeddingLocked(ext.embedding, ext.pitchHzMedian)
            }
        }
        lastQuality to recentEmbeddings.toList()
    }

    private fun rememberEmbeddingLocked(vec: FloatArray, pitchHz: Float) {
        if (recentEmbeddings.size >= MAX_RECENT_EMBEDDINGS) {
            recentEmbeddings.removeFirst()
        }
        recentEmbeddings.addLast(vec)
        if (pitchHz > 0f) {
            if (recentPitches.size >= MAX_RECENT_EMBEDDINGS) {
                recentPitches.removeFirst()
            }
            recentPitches.addLast(pitchHz)
        }
    }

    fun currentResult(): SpeakerMatchResult? = synchronized(lock) { lastResult }

    /**
     * Feeds a 16 kHz mono PCM chunk (typically 100 ms = 1600 samples).
     * Returns a fresh [SpeakerMatchResult] when an evaluation boundary triggers, or null between evaluations.
     */
    fun feedChunk(
        chunk: ShortArray,
        profiles: List<SpeakerProfile>,
        enabled: Boolean = true,
        atMillis: Long = System.currentTimeMillis(),
    ): SpeakerMatchResult? = synchronized(lock) {
        if (!enabled) {
            val disabled = SpeakerMatchResult(RecognitionStatus.DISABLED, atMillis = atMillis)
            lastResult = disabled
            return disabled
        }
        if (chunk.isEmpty()) return null

        val rms = chunkRms(chunk)
        totalSamplesSeen += chunk.size
        // Track room noise slowly during quieter frames
        if (rms < noiseRms * 1.8) {
            noiseRms = noiseRms * 0.92 + rms * 0.08
        }
        val isSpeech = rms >= maxOf(MIN_SPEECH_RMS, noiseRms * 2.1)

        if (isSpeech) {
            if (silentChunks >= PAUSE_CHUNKS_TO_RESET_TURN && bufferedCount > 0) {
                // Pause between speakers ended -> start a clean window for the new utterance
                bufferedCount = 0
                activeChunksSinceEval = 0
            }
            silentChunks = 0
            appendToWindow(chunk)
            activeChunksSinceEval++
        } else {
            silentChunks++
            // Append short intra-word dip if already inside a turn so prosody remains natural
            if (bufferedCount > 0 && silentChunks <= 2) {
                appendToWindow(chunk)
            }
        }

        val readyByPause = !isSpeech && silentChunks == PAUSE_CHUNKS_TO_EVAL && bufferedCount >= MIN_EVAL_SAMPLES
        val readyMidUtterance = isSpeech && activeChunksSinceEval >= REEVAL_ACTIVE_CHUNKS && bufferedCount >= MIN_EVAL_SAMPLES

        if (!readyByPause && !readyMidUtterance) return null

        activeChunksSinceEval = 0
        val snapshot = buffer.copyOf(bufferedCount)
        if (readyByPause) {
            // Keep turn clean after evaluating on pause boundary
            bufferedCount = 0
        }

        val extracted = embedder.extract(snapshot)
        // Skip silently if buffer ended up simply too short while waiting for speech
        if (extracted.quality == UtteranceQuality.TOO_SHORT && readyMidUtterance) return null
        lastQuality = extracted.quality
        if (extracted.quality == UtteranceQuality.CLEAR && extracted.embedding != null) {
            rememberEmbeddingLocked(extracted.embedding, extracted.pitchHzMedian)
        }
        if (profiles.isEmpty()) {
            return null
        }

        val result = matcher.match(
            extraction = extracted,
            profiles = profiles,
            enabled = true,
            previousSpeakerId = lastIdentifiedSpeakerId,
            atMillis = atMillis,
        )
        if (result.status == RecognitionStatus.IDENTIFIED) {
            lastIdentifiedSpeakerId = result.speaker?.id
        } else if (result.status == RecognitionStatus.UNKNOWN_SPEAKER) {
            // Clear active identified speaker when a distinct unknown person starts speaking
            lastIdentifiedSpeakerId = null
        }
        lastResult = result
        return result
    }

    /** Evaluates whatever buffered speech exists at end-of-utterance (e.g. OfflineSpeech stop). */
    fun flushUtterance(
        profiles: List<SpeakerProfile>,
        enabled: Boolean = true,
        atMillis: Long = System.currentTimeMillis(),
    ): SpeakerMatchResult? = synchronized(lock) {
        if (!enabled) return SpeakerMatchResult(RecognitionStatus.DISABLED, atMillis = atMillis)
        if (bufferedCount < MIN_EVAL_SAMPLES) return lastResult
        val snapshot = buffer.copyOf(bufferedCount)
        bufferedCount = 0
        activeChunksSinceEval = 0
        silentChunks = 0
        val extracted = embedder.extract(snapshot)
        lastQuality = extracted.quality
        if (extracted.quality == UtteranceQuality.CLEAR && extracted.embedding != null) {
            rememberEmbeddingLocked(extracted.embedding, extracted.pitchHzMedian)
        }
        if (profiles.isEmpty()) return null
        val result = matcher.match(
            extraction = extracted,
            profiles = profiles,
            enabled = true,
            previousSpeakerId = lastIdentifiedSpeakerId,
            atMillis = atMillis,
        )
        if (result.status == RecognitionStatus.IDENTIFIED) {
            lastIdentifiedSpeakerId = result.speaker?.id
        } else if (result.status == RecognitionStatus.UNKNOWN_SPEAKER) {
            lastIdentifiedSpeakerId = null
        }
        lastResult = result
        return result
    }

    private fun appendToWindow(chunk: ShortArray) {
        if (chunk.size >= buffer.size) {
            chunk.copyInto(buffer, 0, chunk.size - buffer.size, chunk.size)
            bufferedCount = buffer.size
            return
        }
        val overflow = bufferedCount + chunk.size - buffer.size
        if (overflow > 0) {
            buffer.copyInto(buffer, 0, overflow, bufferedCount)
            bufferedCount -= overflow
        }
        chunk.copyInto(buffer, bufferedCount)
        bufferedCount += chunk.size
    }

    private fun chunkRms(chunk: ShortArray): Double {
        var sq = 0.0
        for (s in chunk) sq += s * s
        return sqrt(sq / chunk.size)
    }

    companion object {
        private const val MAX_WINDOW_SAMPLES = SpeakerEmbeddingExtractor.SAMPLE_RATE * 2 // 2.0 s sliding window
        private const val MIN_EVAL_SAMPLES = SpeakerEmbeddingExtractor.SAMPLE_RATE * 9 / 10 // 0.9 s
        private const val PAUSE_CHUNKS_TO_EVAL = 3 // ~300 ms silence
        private const val PAUSE_CHUNKS_TO_RESET_TURN = 4 // ~400 ms pause splits speaker turns
        private const val REEVAL_ACTIVE_CHUNKS = 9 // ~900 ms continuous speech re-check
        private const val MIN_SPEECH_RMS = 260.0
        private const val MAX_RECENT_EMBEDDINGS = 4
    }
}
