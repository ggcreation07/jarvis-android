package app.shilex.android.speaker

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Contract so a neural ONNX speaker encoder can drop in later without changing callers. */
interface SpeakerEmbedder {
    val info: SpeakerModelInfo
    fun extract(pcm16kMono: ShortArray): ExtractionResult
}

data class ExtractionResult(
    val embedding: FloatArray?,
    val quality: UtteranceQuality,
    val voicedFrames: Int,
    val speechRatio: Float,
    val estimatedSnrDb: Float,
    val pitchHzMedian: Float,
    val overlapScore: Float,
    val processingTimeMs: Double,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ExtractionResult) return false
        return quality == other.quality &&
            voicedFrames == other.voicedFrames &&
            ((embedding == null && other.embedding == null) ||
                (embedding != null && other.embedding != null && embedding.contentEquals(other.embedding)))
    }

    override fun hashCode(): Int {
        var result = embedding?.contentHashCode() ?: 0
        result = 31 * result + quality.hashCode()
        result = 31 * result + voicedFrames
        return result
    }
}

/**
 * Pure-Kotlin 64-D on-device acoustic voiceprint extractor (`Shilex-Acoustic-MFCC64-VAD`).
 *
 * Extracts language-agnostic vocal physiology (spectral envelope / formants via 40-band Mel MFCCs,
 * articulatory delta-MFCCs, autocorrelation F0 pitch median & spread, harmonic clarity, spectral
 * tilt, centroid, and rolloff) while skipping c0 loudness so speaking distance or volume does not
 * break identification across Hindi, Marathi, English, or Hinglish.
 */
object SpeakerEmbeddingExtractor : SpeakerEmbedder {
    const val SAMPLE_RATE = 16_000
    const val EMBEDDING_DIM = 64
    const val FEATURE_VERSION = 2
    private const val FRAME_LEN = 400 // 25 ms
    private const val HOP_LEN = 160   // 10 ms
    private const val N_FFT = 512
    private const val SPEC_BINS = N_FFT / 2 + 1 // 257
    private const val NUM_MEL = 40
    private const val NUM_MFCC = 20 // c0..c19
    private const val PRE_EMPHASIS = 0.97f
    private const val MIN_ACTIVE_FRAMES = 18 // ~180 ms voiced/speech frames
    private const val NOISE_PERCENTILE = 0.15f

    override val info: SpeakerModelInfo = SpeakerModelInfo()

    private val hannWindow = FloatArray(FRAME_LEN) { i ->
        (0.5 - 0.5 * cos(2.0 * PI * i / (FRAME_LEN - 1))).toFloat()
    }

    // 40 triangular Mel filters spanning 60 Hz .. 7600 Hz over 512-point FFT @ 16 kHz.
    private val melFilterBank: Array<FloatArray> by lazy { buildMelFilterBank() }

    // DCT-II orthogonal-like projection matrix [NUM_MFCC x NUM_MEL].
    private val dctMatrix: Array<FloatArray> by lazy { buildDctMatrix() }

    private fun hzToMel(hz: Double): Double = 2595.0 * log10(1.0 + hz / 700.0)
    private fun melToHz(mel: Double): Double = 700.0 * (Math.pow(10.0, mel / 2595.0) - 1.0)

    private fun buildMelFilterBank(): Array<FloatArray> {
        val lowMel = hzToMel(60.0)
        val highMel = hzToMel(7600.0)
        val points = DoubleArray(NUM_MEL + 2) { m ->
            val mel = lowMel + (highMel - lowMel) * m / (NUM_MEL + 1)
            melToHz(mel)
        }
        val bins = IntArray(NUM_MEL + 2) { m ->
            ((N_FFT + 1) * points[m] / SAMPLE_RATE).toInt().coerceIn(0, SPEC_BINS - 1)
        }
        return Array(NUM_MEL) { m ->
            val filter = FloatArray(SPEC_BINS)
            val left = bins[m]
            val center = bins[m + 1].coerceAtLeast(left + 1)
            val right = bins[m + 2].coerceAtLeast(center + 1)
            for (k in left until center) {
                filter[k] = (k - left).toFloat() / (center - left)
            }
            for (k in center until right) {
                filter[k] = (right - k).toFloat() / (right - center)
            }
            filter
        }
    }

    private fun buildDctMatrix(): Array<FloatArray> {
        val scale = sqrt(2.0 / NUM_MEL)
        return Array(NUM_MFCC) { n ->
            FloatArray(NUM_MEL) { m ->
                (scale * cos(PI * n * (m + 0.5) / NUM_MEL)).toFloat()
            }
        }
    }

    fun pcmBytesToShorts(pcmBytes: ByteArray): ShortArray {
        val count = pcmBytes.size / 2
        val out = ShortArray(count)
        for (i in 0 until count) {
            val lo = pcmBytes[i * 2].toInt() and 0xFF
            val hi = pcmBytes[i * 2 + 1].toInt()
            out[i] = ((hi shl 8) or lo).toShort()
        }
        return out
    }

    fun extract(pcm16kMonoBytes: ByteArray): ExtractionResult =
        extract(pcmBytesToShorts(pcm16kMonoBytes))

    override fun extract(pcm16kMono: ShortArray): ExtractionResult {
        val startNs = System.nanoTime()
        if (pcm16kMono.size < FRAME_LEN + HOP_LEN * MIN_ACTIVE_FRAMES) {
            return ExtractionResult(
                embedding = null,
                quality = UtteranceQuality.TOO_SHORT,
                voicedFrames = 0,
                speechRatio = 0f,
                estimatedSnrDb = 0f,
                pitchHzMedian = 0f,
                overlapScore = 0f,
                processingTimeMs = elapsedMs(startNs),
            )
        }

        val numFrames = (pcm16kMono.size - FRAME_LEN) / HOP_LEN + 1
        val rawNorm = FloatArray(pcm16kMono.size) { pcm16kMono[it] / 32768f }
        // Remove DC offset so low-end mic drift doesn't skew autocorrelation or energy.
        var meanDc = 0.0
        for (v in rawNorm) meanDc += v
        meanDc /= rawNorm.size
        val signal = FloatArray(rawNorm.size) { (rawNorm[it] - meanDc).toFloat() }

        val frameEnergy = FloatArray(numFrames)
        val frameFlatness = FloatArray(numFrames)
        val frameZcr = FloatArray(numFrames)
        val frameVoicing = FloatArray(numFrames)
        val framePitchHz = FloatArray(numFrames)
        val frameCentroid = FloatArray(numFrames)
        val frameRolloff = FloatArray(numFrames)
        val frameTilt = FloatArray(numFrames)
        val frameSubBands = Array(numFrames) { FloatArray(4) }
        val frameMfccs = Array(numFrames) { FloatArray(NUM_MFCC) }

        val re = FloatArray(N_FFT)
        val im = FloatArray(N_FFT)
        val power = FloatArray(SPEC_BINS)
        val logMel = FloatArray(NUM_MEL)

        for (f in 0 until numFrames) {
            val offset = f * HOP_LEN
            var energySum = 0.0
            var zcrCount = 0
            for (i in 0 until FRAME_LEN) {
                val cur = signal[offset + i]
                energySum += cur * cur
                if (i > 0) {
                    val prev = signal[offset + i - 1]
                    if ((cur >= 0f && prev < 0f) || (cur < 0f && prev >= 0f)) zcrCount++
                }
                val pre = if (i == 0) cur else cur - PRE_EMPHASIS * signal[offset + i - 1]
                re[i] = pre * hannWindow[i]
                im[i] = 0f
            }
            for (i in FRAME_LEN until N_FFT) {
                re[i] = 0f
                im[i] = 0f
            }
            frameEnergy[f] = (energySum / FRAME_LEN).toFloat()
            frameZcr[f] = zcrCount.toFloat() / FRAME_LEN

            val pitchInfo = estimatePitchAndVoicing(signal, offset)
            framePitchHz[f] = pitchInfo.first
            frameVoicing[f] = pitchInfo.second

            fftInPlace(re, im)
            power[0] = re[0] * re[0] + im[0] * im[0]
            for (k in 1 until SPEC_BINS) {
                power[k] = re[k] * re[k] + im[k] * im[k]
            }

            // Spectral flatness in vocal band (bins 4..128 ~ 125 Hz .. 4000 Hz)
            var logSum = 0.0
            var linSum = 0.0
            val bandStart = 4
            val bandEnd = 128
            for (k in bandStart..bandEnd) {
                val p = max(power[k].toDouble(), 1e-12)
                logSum += ln(p)
                linSum += p
            }
            val nBand = (bandEnd - bandStart + 1).toDouble()
            val geom = kotlin.math.exp(logSum / nBand)
            val arith = linSum / nBand
            frameFlatness[f] = if (arith > 1e-12) (geom / arith).toFloat().coerceIn(0f, 1f) else 1f

            // Centroid, rolloff, subbands, tilt
            var totalSpec = 0.0
            var weightedFreq = 0.0
            var b0 = 0.0 // 60-300 Hz -> bins 2..10
            var b1 = 0.0 // 300-1000 Hz -> bins 11..32
            var b2 = 0.0 // 1000-2800 Hz -> bins 33..90
            var b3 = 0.0 // 2800-7600 Hz -> bins 91..243
            val binHz = SAMPLE_RATE.toDouble() / N_FFT
            for (k in 2 until SPEC_BINS) {
                val p = power[k].toDouble()
                val hz = k * binHz
                totalSpec += p
                weightedFreq += p * hz
                when (k) {
                    in 2..10 -> b0 += p
                    in 11..32 -> b1 += p
                    in 33..90 -> b2 += p
                    else -> b3 += p
                }
            }
            val safeSpec = max(totalSpec, 1e-10)
            frameCentroid[f] = ((weightedFreq / safeSpec) / 4000.0).toFloat().coerceIn(0f, 1.5f)
            var cum = 0.0
            var rollBin = SPEC_BINS - 1
            val targetRoll = safeSpec * 0.85
            for (k in 2 until SPEC_BINS) {
                cum += power[k]
                if (cum >= targetRoll) {
                    rollBin = k
                    break
                }
            }
            frameRolloff[f] = ((rollBin * binHz) / 7600.0).toFloat().coerceIn(0f, 1.2f)
            frameSubBands[f][0] = (b0 / safeSpec).toFloat()
            frameSubBands[f][1] = (b1 / safeSpec).toFloat()
            frameSubBands[f][2] = (b2 / safeSpec).toFloat()
            frameSubBands[f][3] = (b3 / safeSpec).toFloat()
            frameTilt[f] = ((b0 + b1) - (b2 + b3)).toFloat() / safeSpec.toFloat()

            // Mel filterbank + DCT -> MFCCs
            for (m in 0 until NUM_MEL) {
                val weights = melFilterBank[m]
                var melE = 0.0
                for (k in 0 until SPEC_BINS) {
                    val w = weights[k]
                    if (w > 0f) melE += power[k] * w
                }
                logMel[m] = ln(max(melE, 1e-9)).toFloat()
            }
            val mfcc = frameMfccs[f]
            for (c in 0 until NUM_MFCC) {
                val dct = dctMatrix[c]
                var sum = 0f
                for (m in 0 until NUM_MEL) sum += logMel[m] * dct[m]
                mfcc[c] = sum
            }
        }

        // Estimate noise floor from quiet/non-tonal frames when present, otherwise lowest-energy percentile
        val quietOrFlat = (0 until numFrames)
            .filter { frameVoicing[it] < 0.40f || frameFlatness[it] > 0.45f }
            .map { frameEnergy[it] }
            .sorted()
        val sortedEnergy = frameEnergy.copyOf().also { it.sort() }
        val noiseIdx = (numFrames * NOISE_PERCENTILE).toInt().coerceIn(0, numFrames - 1)
        val rawPercentileFloor = max(sortedEnergy[noiseIdx], 1e-8f)
        val noiseFloor = if (quietOrFlat.size >= 4) {
            max(quietOrFlat[(quietOrFlat.size * 0.25).toInt()], 1e-8f)
        } else {
            // Almost every frame in the window is continuous harmonic speech; estimate noise floor from quietest energy
            min(rawPercentileFloor * 0.15f, sortedEnergy.first().coerceAtLeast(1e-8f))
        }
        val peakEnergy = sortedEnergy.lastOrNull() ?: 0f
        if (peakEnergy < 1.8e-5f) {
            return ExtractionResult(
                embedding = null,
                quality = UtteranceQuality.TOO_QUIET,
                voicedFrames = 0,
                speechRatio = 0f,
                estimatedSnrDb = 0f,
                pitchHzMedian = 0f,
                overlapScore = 0f,
                processingTimeMs = elapsedMs(startNs),
            )
        }

        // Select speech frames: strong energy over noise floor, OR clearly harmonic voiced speech above silence
        val energyFloorGate = max(noiseFloor * 2.6f, peakEnergy * 0.04f)
        val harmonicFloorGate = max(peakEnergy * 0.04f, 1.8e-5f)
        val activeIndices = ArrayList<Int>(numFrames)
        var speechEnergySum = 0.0
        for (f in 0 until numFrames) {
            val e = frameEnergy[f]
            val strongHarmonic = frameVoicing[f] >= 0.48f && frameFlatness[f] <= 0.35f && e >= harmonicFloorGate
            val aboveNoiseSpeech = e >= energyFloorGate && (frameVoicing[f] >= 0.36f || frameFlatness[f] <= 0.42f)
            if ((strongHarmonic || aboveNoiseSpeech) && frameFlatness[f] <= 0.68f) {
                activeIndices += f
                speechEnergySum += e
            }
        }

        val speechRatio = activeIndices.size.toFloat() / numFrames
        val meanSpeechEnergy = if (activeIndices.isNotEmpty()) (speechEnergySum / activeIndices.size).toFloat() else noiseFloor
        val snrDb = if (quietOrFlat.size >= 4) {
            (10.0 * log10(max(meanSpeechEnergy / noiseFloor, 1f).toDouble())).toFloat()
        } else {
            // Pure voiced window with clean harmonic structure: compute effective HNR-based SNR estimate
            val meanFlat = activeIndices.takeIf { it.isNotEmpty() }?.map { frameFlatness[it] }?.average()?.toFloat() ?: 0.5f
            ((1f - meanFlat).coerceIn(0f, 1f) * 28f)
        }

        if (activeIndices.size < MIN_ACTIVE_FRAMES) {
            val quality = if (snrDb < 5.5f && peakEnergy > 2e-4f) {
                UtteranceQuality.NOISE_DOMINATED
            } else {
                UtteranceQuality.TOO_SHORT
            }
            return ExtractionResult(
                embedding = null,
                quality = quality,
                voicedFrames = activeIndices.size,
                speechRatio = speechRatio,
                estimatedSnrDb = snrDb,
                pitchHzMedian = 0f,
                overlapScore = 0f,
                processingTimeMs = elapsedMs(startNs),
            )
        }

        // Reject noise-dominated clips even if random spikes pass threshold
        val voicedActive = activeIndices.filter { frameVoicing[it] >= 0.45f && framePitchHz[it] in 65f..410f }
        if (snrDb < 6.0f && voicedActive.size < 10) {
            return ExtractionResult(
                embedding = null,
                quality = UtteranceQuality.NOISE_DOMINATED,
                voicedFrames = activeIndices.size,
                speechRatio = speechRatio,
                estimatedSnrDb = snrDb,
                pitchHzMedian = 0f,
                overlapScore = 0f,
                processingTimeMs = elapsedMs(startNs),
            )
        }

        // Multiple-voice detection: when background voices chatter alongside the user, focus ONLY
        // on the loudest dominant foreground frames so JARVIS locks onto whoever is loudest.
        val overlapScore = computeOverlapScore(
            activeIndices = activeIndices,
            frameVoicing = frameVoicing,
            framePitchHz = framePitchHz,
            frameMfccs = frameMfccs,
            frameFlatness = frameFlatness,
        )
        val (selectedActive, selectedVoiced) = if (overlapScore >= DOMINANT_FOCUS_OVERLAP_THRESHOLD && activeIndices.size > MIN_ACTIVE_FRAMES) {
            val targetCount = maxOf(MIN_ACTIVE_FRAMES, (activeIndices.size * 0.52f).toInt())
            val topFrames = activeIndices
                .sortedByDescending { frameEnergy[it] }
                .take(targetCount)
                .sorted()
            val topVoiced = topFrames.filter { frameVoicing[it] >= 0.42f && framePitchHz[it] in 65f..410f }
            topFrames to (if (topVoiced.size >= 8) topVoiced else voicedActive)
        } else {
            activeIndices to voicedActive
        }

        val vec = build64DEmbedding(
            activeIndices = selectedActive,
            voicedIndices = selectedVoiced,
            frameMfccs = frameMfccs,
            framePitchHz = framePitchHz,
            frameVoicing = frameVoicing,
            frameCentroid = frameCentroid,
            frameRolloff = frameRolloff,
            frameSubBands = frameSubBands,
            frameTilt = frameTilt,
            frameZcr = frameZcr,
            speechRatio = speechRatio,
        )

        val pitchMedian = medianOf(selectedVoiced.map { framePitchHz[it] })
        return ExtractionResult(
            embedding = vec,
            quality = UtteranceQuality.CLEAR,
            voicedFrames = selectedActive.size,
            speechRatio = speechRatio,
            estimatedSnrDb = snrDb,
            pitchHzMedian = pitchMedian,
            overlapScore = overlapScore,
            processingTimeMs = elapsedMs(startNs),
        )
    }

    private fun computeOverlapScore(
        activeIndices: List<Int>,
        frameVoicing: FloatArray,
        framePitchHz: FloatArray,
        frameMfccs: Array<FloatArray>,
        frameFlatness: FloatArray,
    ): Float {
        if (activeIndices.size < 28) return 0f
        var sumVoicing = 0f
        var sumFlat = 0f
        val pitches = ArrayList<Float>(activeIndices.size)
        for (idx in activeIndices) {
            sumVoicing += frameVoicing[idx]
            sumFlat += frameFlatness[idx]
            if (frameVoicing[idx] >= 0.35f && framePitchHz[idx] > 0f) {
                pitches += framePitchHz[idx]
            }
        }
        val meanVoicing = sumVoicing / activeIndices.size
        val meanFlat = sumFlat / activeIndices.size

        // Count sudden large pitch jumps (> 35% octave-jump frame-to-frame) typical when 2 F0 tracks interfere
        var jumpCount = 0
        for (i in 1 until pitches.size) {
            val prev = pitches[i - 1]
            val cur = pitches[i]
            val relDiff = abs(cur - prev) / max(min(cur, prev), 1f)
            if (relDiff > 0.32f) jumpCount++
        }
        val pitchJumpRate = if (pitches.size > 4) jumpCount.toFloat() / (pitches.size - 1) else 0f

        // Compare MFCC timbre drift between first half and second half
        val mid = activeIndices.size / 2
        var mfccDiffSq = 0f
        for (c in 1..12) {
            var m1 = 0f
            var m2 = 0f
            for (i in 0 until mid) m1 += frameMfccs[activeIndices[i]][c]
            for (i in mid until activeIndices.size) m2 += frameMfccs[activeIndices[i]][c]
            m1 /= mid
            m2 /= (activeIndices.size - mid)
            val d = m1 - m2
            mfccDiffSq += d * d
        }
        val timbreDrift = sqrt(mfccDiffSq / 12f)

        // Two-person overlap smears harmonic peaks -> low voicing + high jump rate + moderate-high flatness
        val flatnessPenalty = ((meanFlat - 0.16f) / 0.25f).coerceIn(0f, 1f)
        val unvoicedPenalty = ((0.52f - meanVoicing) / 0.30f).coerceIn(0f, 1f)
        val jumpPenalty = (pitchJumpRate / 0.28f).coerceIn(0f, 1f)
        val driftPenalty = ((timbreDrift - 1.6f) / 2.2f).coerceIn(0f, 1f)
        return (0.36f * jumpPenalty + 0.28f * unvoicedPenalty + 0.20f * flatnessPenalty + 0.16f * driftPenalty)
            .coerceIn(0f, 1f)
    }

    private fun build64DEmbedding(
        activeIndices: List<Int>,
        voicedIndices: List<Int>,
        frameMfccs: Array<FloatArray>,
        framePitchHz: FloatArray,
        frameVoicing: FloatArray,
        frameCentroid: FloatArray,
        frameRolloff: FloatArray,
        frameSubBands: Array<FloatArray>,
        frameTilt: FloatArray,
        frameZcr: FloatArray,
        speechRatio: Float,
    ): FloatArray {
        val out = FloatArray(EMBEDDING_DIM)
        val n = activeIndices.size.toFloat()

        // [0..18]: mean MFCC c1..c19 (vocal tract resonance shape; skip c0 loudness and center c1 spectral tilt bias)
        for (c in 1..19) {
            var sum = 0f
            for (idx in activeIndices) sum += frameMfccs[idx][c]
            val meanC = sum / n
            val bias = if (c == 1) -4.2f else 0f
            val weight = if (c <= 6) 0.34f else 0.28f
            out[c - 1] = (meanC - bias) * weight
        }

        // [19..31]: centered std MFCC c1..c13 (eliminates positive shared-speech bias inflating cosine similarity)
        for (c in 1..13) {
            var sum = 0f
            for (idx in activeIndices) sum += frameMfccs[idx][c]
            val mean = sum / n
            var varSum = 0f
            for (idx in activeIndices) {
                val d = frameMfccs[idx][c] - mean
                varSum += d * d
            }
            val stdVal = sqrt(varSum / n)
            out[19 + (c - 1)] = (stdVal - 2.2f) * 0.12f
        }

        // Compute temporal delta MFCCs over consecutive active frames for c1..c8
        val deltas = Array(activeIndices.size) { FloatArray(8) }
        for (i in activeIndices.indices) {
            val prevIdx = activeIndices[max(0, i - 1)]
            val nextIdx = activeIndices[min(activeIndices.lastIndex, i + 1)]
            for (c in 1..8) {
                deltas[i][c - 1] = (frameMfccs[nextIdx][c] - frameMfccs[prevIdx][c]) * 0.5f
            }
        }
        // [32..39]: delta mean, [40..47]: centered delta std
        for (dIdx in 0 until 8) {
            var sum = 0f
            for (i in deltas.indices) sum += deltas[i][dIdx]
            val mean = sum / n
            var varSum = 0f
            for (i in deltas.indices) {
                val diff = deltas[i][dIdx] - mean
                varSum += diff * diff
            }
            out[32 + dIdx] = mean * 0.14f
            out[40 + dIdx] = (sqrt(varSum / n) - 0.60f) * 0.13f
        }

        // Pitch statistics (strongly weights vocal cord fundamental frequency)
        val sortedPitches = voicedIndices.map { framePitchHz[it] }.sorted()
        val f0Med = if (sortedPitches.isNotEmpty()) sortedPitches[sortedPitches.size / 2] else 145f
        val f0P10 = if (sortedPitches.isNotEmpty()) sortedPitches[(sortedPitches.size * 0.10).toInt()] else f0Med
        val f0P90 = if (sortedPitches.isNotEmpty()) sortedPitches[((sortedPitches.size - 1) * 0.90).toInt()] else f0Med
        val f0Q25 = if (sortedPitches.isNotEmpty()) sortedPitches[(sortedPitches.size * 0.25).toInt()] else f0Med
        val f0Q75 = if (sortedPitches.isNotEmpty()) sortedPitches[((sortedPitches.size - 1) * 0.75).toInt()] else f0Med

        // [48]: log F0 relative to 150 Hz (heavily distinguishes pitch registers across male/female/different voices)
        out[48] = ((ln(f0Med.toDouble()) - ln(150.0)) / 0.30).toFloat() * 2.55f
        // [49]: centered normalized F0 IQR
        out[49] = (((f0Q75 - f0Q25) / max(f0Med, 60f)) - 0.06f) * 0.55f

        // [50]: mean voicing clarity, [51]: voiced fraction (centered around speech baseline)
        var voicingSum = 0f
        var centroidSum = 0f
        var rolloffSum = 0f
        var tiltSum = 0f
        var zcrSum = 0f
        val bandMean = FloatArray(4)
        for (idx in activeIndices) {
            voicingSum += frameVoicing[idx]
            centroidSum += frameCentroid[idx]
            rolloffSum += frameRolloff[idx]
            tiltSum += frameTilt[idx]
            zcrSum += frameZcr[idx]
            for (b in 0..3) bandMean[b] += frameSubBands[idx][b]
        }
        val zcrMean = zcrSum / n
        var zcrVar = 0f
        var fluxSum = 0f
        for (i in activeIndices.indices) {
            val idx = activeIndices[i]
            val dz = frameZcr[idx] - zcrMean
            zcrVar += dz * dz
            if (i > 0) {
                val prev = activeIndices[i - 1]
                var sDiff = 0f
                for (b in 0..3) {
                    val d = frameSubBands[idx][b] - frameSubBands[prev][b]
                    sDiff += d * d
                }
                fluxSum += sqrt(sDiff)
            }
        }

        out[50] = ((voicingSum / n) - 0.70f) * 0.45f
        out[51] = ((voicedIndices.size / n) - 0.75f) * 0.35f
        out[52] = ((centroidSum / n) - 0.28f) * 1.10f
        out[53] = ((rolloffSum / n) - 0.30f) * 0.95f
        out[54] = ((bandMean[0] / n) - 0.20f) * 1.25f
        out[55] = ((bandMean[1] / n) - 0.45f) * 1.25f
        out[56] = ((bandMean[2] / n) - 0.25f) * 1.25f
        out[57] = ((bandMean[3] / n) - 0.10f) * 1.25f
        out[58] = (zcrMean - 0.08f) * 0.65f
        out[59] = (sqrt(zcrVar / n) - 0.03f) * 0.38f
        out[60] = ((fluxSum / max(1f, n - 1f)) - 0.08f) * 0.38f
        out[61] = (tiltSum / n) * 1.10f
        out[62] = (((f0P90 - f0P10) / max(f0Med, 60f)) - 0.12f) * 0.50f
        out[63] = (speechRatio - 0.70f) * 0.15f

        return l2Normalize(out)
    }

    /** Normalized autocorrelation pitch estimator over 70 Hz .. 400 Hz (lags 40..228 @ 16kHz). */
    private fun estimatePitchAndVoicing(signal: FloatArray, offset: Int): Pair<Float, Float> {
        val minLag = 40  // 400 Hz
        val maxLag = 228 // ~70 Hz
        if (offset + FRAME_LEN + maxLag >= signal.size) {
            // Fall back inside frame using smaller window
            val win = FRAME_LEN - maxLag
            if (win < 120) return 0f to 0f
            var r0 = 0.0
            for (i in 0 until win) {
                val v = signal[offset + i]
                r0 += v * v
            }
            if (r0 < 1e-8) return 0f to 0f
            var bestLag = -1
            var bestCorr = 0.0
            for (lag in minLag..min(maxLag, FRAME_LEN - win)) {
                var num = 0.0
                var eShift = 0.0
                for (i in 0 until win) {
                    val a = signal[offset + i]
                    val b = signal[offset + i + lag]
                    num += a * b
                    eShift += b * b
                }
                val denom = sqrt(r0 * max(eShift, 1e-10))
                val corr = num / denom
                if (corr > bestCorr) {
                    bestCorr = corr
                    bestLag = lag
                }
            }
            val hz = if (bestLag > 0) SAMPLE_RATE.toFloat() / bestLag else 0f
            return hz to bestCorr.toFloat().coerceIn(0f, 1f)
        }

        val win = FRAME_LEN
        var r0 = 0.0
        for (i in 0 until win) {
            val v = signal[offset + i]
            r0 += v * v
        }
        if (r0 < 1e-8) return 0f to 0f
        var bestLag = -1
        var bestCorr = 0.0
        for (lag in minLag..maxLag) {
            var num = 0.0
            var eShift = 0.0
            for (i in 0 until win) {
                val a = signal[offset + i]
                val b = signal[offset + i + lag]
                num += a * b
                eShift += b * b
            }
            val denom = sqrt(r0 * max(eShift, 1e-10))
            val corr = num / denom
            if (corr > bestCorr) {
                bestCorr = corr
                bestLag = lag
            }
        }
        val hz = if (bestLag > 0) SAMPLE_RATE.toFloat() / bestLag else 0f
        return hz to bestCorr.toFloat().coerceIn(0f, 1f)
    }

    private fun fftInPlace(re: FloatArray, im: FloatArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val half = len shr 1
            val ang = -2.0 * PI / len
            val wLenRe = cos(ang).toFloat()
            val wLenIm = sin(ang).toFloat()
            var start = 0
            while (start < n) {
                var wRe = 1f
                var wIm = 0f
                for (k in 0 until half) {
                    val idx1 = start + k
                    val idx2 = idx1 + half
                    val tRe = re[idx2] * wRe - im[idx2] * wIm
                    val tIm = re[idx2] * wIm + im[idx2] * wRe
                    re[idx2] = re[idx1] - tRe
                    im[idx2] = im[idx1] - tIm
                    re[idx1] += tRe
                    im[idx1] += tIm
                    val nextWRe = wRe * wLenRe - wIm * wLenIm
                    wIm = wRe * wLenIm + wIm * wLenRe
                    wRe = nextWRe
                }
                start += len
            }
            len = len shl 1
        }
    }

    fun averageAndNormalize(embeddings: List<FloatArray>): FloatArray {
        require(embeddings.isNotEmpty()) { "At least one embedding is required" }
        val dim = embeddings.first().size
        val sum = FloatArray(dim)
        for (emb in embeddings) {
            for (i in 0 until dim) sum[i] += emb[i]
        }
        return l2Normalize(sum)
    }

    fun l2Normalize(v: FloatArray): FloatArray {
        var sq = 0.0
        for (x in v) sq += x * x
        val norm = sqrt(sq).toFloat().coerceAtLeast(1e-7f)
        return FloatArray(v.size) { v[it] / norm }
    }

    fun cosineSimilarity(a: FloatArray, b: FloatArray): Float =
        cosineSimilarityRange(a, b, 0, min(a.size, b.size))

    fun cosineSimilarityRange(a: FloatArray, b: FloatArray, start: Int, endExclusive: Int): Float {
        val hi = min(endExclusive, min(a.size, b.size))
        if (a.size != b.size || start >= hi) return 0f
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in start until hi) {
            dot += a[i] * b[i]
            normA += a[i] * a[i]
            normB += b[i] * b[i]
        }
        val denom = sqrt(normA * normB)
        return if (denom > 1e-12) (dot / denom).toFloat().coerceIn(-1f, 1f) else 0f
    }

    /** Pitch gap in musical semitones (12 semitones = 1 octave); 0 if either pitch is unavailable. */
    fun semitoneDifference(pitchA: Float, pitchB: Float): Float {
        if (pitchA <= 0f || pitchB <= 0f) return 0f
        return abs(12.0 * (ln(pitchA.toDouble() / pitchB.toDouble()) / ln(2.0))).toFloat()
    }

    private fun medianOf(values: List<Float>): Float {
        if (values.isEmpty()) return 0f
        val s = values.sorted()
        return s[s.size / 2]
    }

    private fun elapsedMs(startNs: Long): Double = (System.nanoTime() - startNs) / 1_000_000.0

    const val DOMINANT_FOCUS_OVERLAP_THRESHOLD = 0.36f
}
