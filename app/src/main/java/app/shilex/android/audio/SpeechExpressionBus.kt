package app.shilex.android.audio

import android.media.AudioFormat
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Extracted real-time acoustic features from a 16-bit PCM speech chunk. */
data class AcousticMetrics(
    val amplitude: Float,
    val pitchNorm: Float,
    val syllableTransient: Float,
    val lowBandNorm: Float = 0.5f,
    val highBandNorm: Float = 0.5f,
    val visemeHint: String = "",
)

/** Single turn inside the rolling conversation memory shared with the anime decision engine. */
data class ConversationTurn(
    val fromUser: Boolean,
    val text: String,
    val serial: Int,
)

/**
 * Optional real-time AI animation cue emitted silently by Gemini Live (`avatar_express` tool)
 * when the conversation mood, stance, or gesture focus shifts meaningfully.
 */
data class AvatarAiIntent(
    val mood: String = "",
    val conversationMode: String = "",
    val stance: String = "",
    val gestureL: String = "",
    val gestureR: String = "",
    val energy: Float = -1f,
    val hop: Boolean = false,
    val serial: Int = 0,
    val issuedAtMs: Long = 0L,
)

/**
 * Real-time voice & audio expression state shared between audio pipelines ([Speaker],
 * [app.shilex.android.local.ReplyVoice], [app.shilex.android.assistant.VoiceSession]) and
 * [app.shilex.android.ui.AnimeTalkingAvatar] across Home, Assist dock, and Floating Orb.
 */
data class SpeechSignal(
    /** True when Gemini Live PCM or local Android TTS has active live telemetry. */
    val hasLiveAudio: Boolean = false,
    /** Normalized playback loudness in `[0f, 1f]`. Strictly zero when silent/paused/stopped. */
    val speakingEnvelope: Float = 0f,
    /** Normalized acoustic pitch/spectral brightness `[0f, 1f]` (0 = deep, 0.5 = mid, 1 = bright/high). */
    val speakingPitch: Float = 0.5f,
    /** Live speaking rate multiplier `[0.65f, 1.85f]` derived from syllable bursts / TTS rate. */
    val speakingRate: Float = 1.0f,
    /** Short phonetic onset pulse `[0f, 1f]` for sharp syllable opening/closing cadence. */
    val syllablePulse: Float = 0f,
    /** True during an active speaking turn when audio pauses cleanly between words/phrases. */
    val speakingPaused: Boolean = false,
    /** User microphone voice loudness `[0f, 1f]` while listening (never drives mouth opening). */
    val listeningEnvelope: Float = 0f,
    /** User microphone pitch proxy `[0f, 1f]`. */
    val listeningPitch: Float = 0.5f,
    /** User speaking pace `[0.65f, 1.85f]`. */
    val listeningRate: Float = 1.0f,
    /** Monotonic timestamp (ms) of the last real output audio update. */
    val lastAudioAtMs: Long = 0L,
    /** Increments whenever TTS or Gemini output is interrupted (barge-in / stop). */
    val interruptionSerial: Int = 0,
    /** Increments on each new assistant or user conversation turn so motion seeds evolve naturally. */
    val turnSerial: Int = 0,
    /** Latest spoken assistant text (including offline ReplyVoice text not in Gemini chat lines). */
    val spokenEmotionHintText: String = "",
    /** Latest spoken user text for context-aware expressions while listening. */
    val userEmotionHintText: String = "",
    /** Low-frequency vowel openness energy `[0f, 1f]` (strong on 'aa'/'oh'/'oo'). */
    val lowBandNorm: Float = 0.5f,
    /** High-frequency consonant/bright vowel energy `[0f, 1f]` (strong on 'ee'/'i'/'s'/'f'). */
    val highBandNorm: Float = 0.5f,
    /** Optional real-time phonetic viseme cue (`"AA"`, `"EE"`, `"OH"`, `"OO"`, `"MM"`, or `""`). */
    val visemeHint: String = "",
    /** Rolling recent conversation history (newest last, capped at 8 turns) for context-aware animation decisions. */
    val conversationHistory: List<ConversationTurn> = emptyList(),
    /** Optional live AI animation direction supplied by Gemini Live. */
    val avatarAiIntent: AvatarAiIntent? = null,
)

/** Fast allocation-free analyzer converting PCM audio chunks into normalized amplitude, pitch, and syllable onset. */
internal object PcmAcousticAnalyzer {
    private const val NOISE_FLOOR = 140f
    private const val SPEECH_PEAK_REF = 3_600f

    fun analyze16BitPcm(
        pcm: ByteArray,
        sampleRate: Int,
        prevAmplitude: Float = 0f,
    ): AcousticMetrics {
        val sampleCount = pcm.size / 2
        if (sampleCount <= 1 || sampleRate <= 0) {
            return AcousticMetrics(amplitude = 0f, pitchNorm = 0.5f, syllableTransient = 0f)
        }
        var sumSq = 0.0
        var sumLowSq = 0.0
        var sumHighSq = 0.0
        var zeroCrossings = 0
        var prevSample = (pcm[0].toInt() and 0xFF) or (pcm[1].toInt() shl 8)
        var lowFiltered = prevSample.toDouble()
        sumSq += prevSample.toDouble() * prevSample

        for (i in 1 until sampleCount) {
            val s = (pcm[2 * i].toInt() and 0xFF) or (pcm[2 * i + 1].toInt() shl 8)
            val sd = s.toDouble()
            sumSq += sd * sd
            // Lightweight 1-pole low-pass / high-pass split (~700 Hz crossover) for vowel formant cueing.
            lowFiltered += 0.22 * (sd - lowFiltered)
            val highPart = sd - lowFiltered
            sumLowSq += lowFiltered * lowFiltered
            sumHighSq += highPart * highPart
            if ((s >= 0 && prevSample < 0) || (s < 0 && prevSample >= 0)) {
                zeroCrossings++
            }
            prevSample = s
        }

        val rms = sqrt(sumSq / sampleCount).toFloat()
        val gated = ((rms - NOISE_FLOOR) / (SPEECH_PEAK_REF - NOISE_FLOOR)).coerceIn(0f, 1f)
        // Perceptual curve keeps soft speech readable without pinning moderate speech at 1.0.
        val perceptualAmp = if (gated <= 0f) 0f else sqrt(gated).coerceIn(0f, 1f)

        val zcrHz = (zeroCrossings.toFloat() * sampleRate) / (2f * sampleCount)
        // Typical voiced vowel pitch/brightness band spans ~120Hz (low resonance) .. ~2400Hz (bright sibilants/ee).
        val pitchNorm = if (perceptualAmp > 0.04f) {
            ((zcrHz - 140f) / 1_900f).coerceIn(0.08f, 0.96f)
        } else {
            0.5f
        }
        val totalBand = (sumLowSq + sumHighSq).coerceAtLeast(1.0)
        val lowBand = if (perceptualAmp > 0.04f) (sumLowSq / totalBand).toFloat().coerceIn(0f, 1f) else 0.5f
        val highBand = if (perceptualAmp > 0.04f) (sumHighSq / totalBand).toFloat().coerceIn(0f, 1f) else 0.5f
        val visemeHint = when {
            perceptualAmp < 0.06f -> "MM"
            highBand > 0.52f || pitchNorm > 0.66f -> "EE"
            lowBand > 0.78f && pitchNorm < 0.34f -> "OO"
            lowBand > 0.64f && pitchNorm < 0.48f -> "OH"
            perceptualAmp > 0.24f -> "AA"
            else -> "MM"
        }
        val transient = max(0f, (perceptualAmp - prevAmplitude) * 2.1f).coerceIn(0f, 1f)
        return AcousticMetrics(
            amplitude = perceptualAmp,
            pitchNorm = pitchNorm,
            syllableTransient = transient,
            lowBandNorm = lowBand,
            highBandNorm = highBand,
            visemeHint = visemeHint,
        )
    }

    /** Converts Android TextToSpeech `onAudioAvailable` byte payloads into normalized 16-bit LE PCM metrics. */
    fun analyzeTtsAudio(
        audio: ByteArray,
        sampleRate: Int,
        encoding: Int,
        prevAmplitude: Float,
    ): AcousticMetrics {
        if (audio.size < 2 || sampleRate <= 0) {
            return AcousticMetrics(amplitude = 0f, pitchNorm = 0.5f, syllableTransient = 0f)
        }
        return when (encoding) {
            AudioFormat.ENCODING_PCM_8BIT -> {
                val n = audio.size
                val pcm16 = ByteArray(n * 2)
                for (i in 0 until n) {
                    val centered = ((audio[i].toInt() and 0xFF) - 128) shl 8
                    pcm16[2 * i] = (centered and 0xFF).toByte()
                    pcm16[2 * i + 1] = ((centered ushr 8) and 0xFF).toByte()
                }
                analyze16BitPcm(pcm16, sampleRate, prevAmplitude)
            }
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val n = audio.size / 4
                if (n <= 1) return AcousticMetrics(0f, 0.5f, 0f)
                val buf = ByteBuffer.wrap(audio).order(ByteOrder.LITTLE_ENDIAN)
                val pcm16 = ByteArray(n * 2)
                for (i in 0 until n) {
                    val sample = (buf.float * 32767f).toInt().coerceIn(-32768, 32767)
                    pcm16[2 * i] = (sample and 0xFF).toByte()
                    pcm16[2 * i + 1] = ((sample ushr 8) and 0xFF).toByte()
                }
                analyze16BitPcm(pcm16, sampleRate, prevAmplitude)
            }
            else -> analyze16BitPcm(audio, sampleRate, prevAmplitude)
        }
    }
}

/**
 * Process-wide real-time speech expression bus driving lip-sync and dynamic expressions for all
 * anime characters everywhere JARVIS renders (Home screen, Default Assistant dock, Floating Orb).
 */
object SpeechExpressionBus {
    private data class TtsUtteranceMeta(
        val text: String,
        val speechRate: Float,
        var sampleRate: Int = 22_050,
        var encoding: Int = AudioFormat.ENCODING_PCM_16BIT,
        var avgEnvelope: Float = 0.55f,
        var avgPitch: Float = 0.48f,
        var chunkCount: Int = 0,
    )

    private val _signal = MutableStateFlow(SpeechSignal())
    val signal: StateFlow<SpeechSignal> = _signal.asStateFlow()

    private val ttsMeta = ConcurrentHashMap<String, TtsUtteranceMeta>()

    @Volatile private var lastSpeakerChunkAtMs = 0L
    @Volatile private var lastSyllableOnsetAtMs = 0L
    @Volatile private var estimatedGeminiRate = 1.0f
    @Volatile private var lastMicChunkAtMs = 0L
    @Volatile private var lastMicOnsetAtMs = 0L
    @Volatile private var estimatedMicRate = 1.0f

    private fun nowMs(): Long = runCatching { SystemClock.elapsedRealtime() }.getOrElse { System.currentTimeMillis() }

    /** Exposes the synchronized monotonic clock used for stage movement durations. */
    fun currentClockMs(): Long = nowMs()

    /** Called by [Speaker] right as a real 16-bit PCM batch writes to the output track. */
    fun onGeminiPcmPlayed(pcm: ByteArray, sampleRate: Int) {
        val t = nowMs()
        val cur = _signal.value
        val metrics = PcmAcousticAnalyzer.analyze16BitPcm(pcm, sampleRate, cur.speakingEnvelope)
        val dtSec = ((t - lastSpeakerChunkAtMs).coerceIn(15L, 250L)) / 1000f
        lastSpeakerChunkAtMs = t

        if (metrics.syllableTransient > 0.22f && t - lastSyllableOnsetAtMs in 65L..650L) {
            val instRate = (210f / (t - lastSyllableOnsetAtMs).toFloat()).coerceIn(0.70f, 1.75f)
            estimatedGeminiRate += (instRate - estimatedGeminiRate) * 0.25f
        }
        if (metrics.syllableTransient > 0.22f) {
            lastSyllableOnsetAtMs = t
        }

        val smoothedPitch = cur.speakingPitch + (metrics.pitchNorm - cur.speakingPitch) * (1f - exp(-9f * dtSec))
        val isPaused = metrics.amplitude < 0.055f
        _signal.update {
            it.copy(
                hasLiveAudio = true,
                speakingEnvelope = if (isPaused) 0f else metrics.amplitude,
                speakingPitch = smoothedPitch.coerceIn(0.08f, 0.96f),
                speakingRate = estimatedGeminiRate.coerceIn(0.70f, 1.75f),
                syllablePulse = if (isPaused) 0f else max(metrics.syllableTransient, metrics.amplitude * 0.7f),
                speakingPaused = isPaused,
                lastAudioAtMs = t,
                lowBandNorm = metrics.lowBandNorm,
                highBandNorm = metrics.highBandNorm,
                visemeHint = if (isPaused) "MM" else metrics.visemeHint,
            )
        }
    }

    /** Called on Gemini Live turn completion or AudioTrack drain. */
    fun onGeminiTurnEnded() {
        _signal.update {
            it.copy(
                hasLiveAudio = false,
                speakingEnvelope = 0f,
                syllablePulse = 0f,
                speakingPaused = false,
            )
        }
    }

    /** Called immediately on barge-in / wave-to-stop / tap interrupt. */
    fun onInterrupted() {
        _signal.update {
            it.copy(
                hasLiveAudio = false,
                speakingEnvelope = 0f,
                syllablePulse = 0f,
                speakingPaused = false,
                interruptionSerial = it.interruptionSerial + 1,
                turnSerial = it.turnSerial + 1,
            )
        }
    }

    /** Called during active listening mic capture (drives attentive gaze & nods, NEVER lip movement). */
    fun onListeningMicPcm(pcm: ByteArray, sampleRate: Int) {
        val t = nowMs()
        val cur = _signal.value
        val metrics = PcmAcousticAnalyzer.analyze16BitPcm(pcm, sampleRate, cur.listeningEnvelope)
        val dtSec = ((t - lastMicChunkAtMs).coerceIn(15L, 250L)) / 1000f
        lastMicChunkAtMs = t

        if (metrics.syllableTransient > 0.24f && t - lastMicOnsetAtMs in 70L..700L) {
            val instRate = (220f / (t - lastMicOnsetAtMs).toFloat()).coerceIn(0.70f, 1.70f)
            estimatedMicRate += (instRate - estimatedMicRate) * 0.22f
        }
        if (metrics.syllableTransient > 0.24f) {
            lastMicOnsetAtMs = t
        }

        val smoothedEnv = cur.listeningEnvelope + (metrics.amplitude - cur.listeningEnvelope) * (1f - exp(-10f * dtSec))
        val smoothedPitch = cur.listeningPitch + (metrics.pitchNorm - cur.listeningPitch) * (1f - exp(-8f * dtSec))
        _signal.update {
            it.copy(
                listeningEnvelope = smoothedEnv.coerceIn(0f, 1f),
                listeningPitch = smoothedPitch.coerceIn(0.08f, 0.96f),
                listeningRate = estimatedMicRate.coerceIn(0.70f, 1.70f),
            )
        }
    }

    private const val MAX_HISTORY_TURNS = 8
    @Volatile private var aiIntentSerial = 0
    @Volatile private var lastTextSpeakerFromUser: Boolean? = null

    private fun appendTurnHistory(
        current: List<ConversationTurn>,
        fromUser: Boolean,
        piece: String,
        serial: Int,
    ): List<ConversationTurn> {
        val last = current.lastOrNull()
        val sameTurn = last != null && lastTextSpeakerFromUser == fromUser && last.text.length < 220
        lastTextSpeakerFromUser = fromUser
        return if (sameTurn) {
            val sep = if (last.text.endsWith(" ") || piece.startsWith(" ")) "" else " "
            val merged = (last.text + sep + piece).takeLast(240).trim()
            current.dropLast(1) + last.copy(text = merged, serial = serial)
        } else {
            val added = current + ConversationTurn(fromUser = fromUser, text = piece.take(240), serial = serial)
            if (added.size > MAX_HISTORY_TURNS) added.takeLast(MAX_HISTORY_TURNS) else added
        }
    }

    fun onUserText(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        _signal.update { cur ->
            val nextSerial = cur.turnSerial + 1
            cur.copy(
                userEmotionHintText = clean,
                turnSerial = nextSerial,
                conversationHistory = appendTurnHistory(cur.conversationHistory, true, clean, nextSerial),
            )
        }
    }

    fun onAssistantText(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        _signal.update { cur ->
            val nextSerial = cur.turnSerial + 1
            cur.copy(
                spokenEmotionHintText = clean,
                turnSerial = nextSerial,
                conversationHistory = appendTurnHistory(cur.conversationHistory, false, clean, nextSerial),
            )
        }
    }

    /** Called silently by Gemini Live's `avatar_express` tool to steer live anime expression & pose. */
    fun onAvatarIntent(
        mood: String = "",
        conversationMode: String = "",
        stance: String = "",
        gestureL: String = "",
        gestureR: String = "",
        energy: Float = -1f,
        hop: Boolean = false,
    ) {
        val serial = ++aiIntentSerial
        val intent = AvatarAiIntent(
            mood = mood.trim(),
            conversationMode = conversationMode.trim(),
            stance = stance.trim(),
            gestureL = gestureL.trim(),
            gestureR = gestureR.trim(),
            energy = if (energy in 0f..1f) energy else -1f,
            hop = hop,
            serial = serial,
            issuedAtMs = nowMs(),
        )
        _signal.update { it.copy(avatarAiIntent = intent) }
    }

    fun clearAvatarIntent() {
        _signal.update { it.copy(avatarAiIntent = null) }
    }

    /** Android TextToSpeech synthesis format callback (API 26+). */
    fun onTtsSynthesisBegin(utteranceId: String?, sampleRateInHz: Int, audioFormat: Int) {
        val id = utteranceId ?: return
        val existing = ttsMeta[id]
        if (existing != null) {
            existing.sampleRate = sampleRateInHz.coerceAtLeast(8_000)
            existing.encoding = audioFormat
        } else {
            ttsMeta[id] = TtsUtteranceMeta(
                text = "",
                speechRate = 1.0f,
                sampleRate = sampleRateInHz.coerceAtLeast(8_000),
                encoding = audioFormat,
            )
        }
    }

    /** Queues expected utterance metadata before [android.speech.tts.TextToSpeech.speak]. */
    fun registerTtsUtterance(utteranceId: String, text: String, speechRate: Float) {
        ttsMeta[utteranceId] = TtsUtteranceMeta(
            text = text,
            speechRate = speechRate.coerceIn(0.75f, 1.5f),
        )
    }

    /** Android TextToSpeech playback started callback. */
    fun onTtsStarted(utteranceId: String?, fallbackText: String = "", speechRate: Float = 1.0f) {
        val t = nowMs()
        val meta = utteranceId?.let { ttsMeta[it] }
        val text = meta?.text?.ifBlank { fallbackText } ?: fallbackText
        val rate = (meta?.speechRate ?: speechRate).coerceIn(0.75f, 1.5f)
        _signal.update {
            it.copy(
                hasLiveAudio = true,
                speakingEnvelope = max(0.35f, meta?.avgEnvelope ?: 0.52f),
                speakingPitch = meta?.avgPitch ?: it.speakingPitch,
                speakingRate = rate,
                syllablePulse = 0.55f,
                speakingPaused = false,
                lastAudioAtMs = t,
                spokenEmotionHintText = if (text.isNotBlank()) text else it.spokenEmotionHintText,
                turnSerial = it.turnSerial + 1,
            )
        }
    }

    /** Android TextToSpeech synthesized audio chunk callback (real PCM bytes from TTS engine). */
    fun onTtsAudioChunk(utteranceId: String?, audio: ByteArray?) {
        if (audio == null || audio.isEmpty()) return
        val id = utteranceId ?: return
        val meta = ttsMeta[id] ?: TtsUtteranceMeta(text = "", speechRate = 1.0f).also { ttsMeta[id] = it }
        val prev = _signal.value.speakingEnvelope
        val metrics = PcmAcousticAnalyzer.analyzeTtsAudio(
            audio = audio,
            sampleRate = meta.sampleRate,
            encoding = meta.encoding,
            prevAmplitude = prev,
        )
        meta.chunkCount++
        if (metrics.amplitude > 0.04f) {
            meta.avgEnvelope = (meta.avgEnvelope * 0.72f + metrics.amplitude * 0.28f).coerceIn(0.18f, 1f)
            meta.avgPitch = (meta.avgPitch * 0.70f + metrics.pitchNorm * 0.30f).coerceIn(0.10f, 0.94f)
        }
        val t = nowMs()
        val pause = metrics.amplitude < 0.045f
        _signal.update {
            it.copy(
                hasLiveAudio = true,
                speakingEnvelope = if (pause) 0f else metrics.amplitude,
                speakingPitch = if (pause) it.speakingPitch else (it.speakingPitch * 0.55f + metrics.pitchNorm * 0.45f),
                speakingRate = meta.speechRate,
                syllablePulse = if (pause) 0f else max(metrics.syllableTransient, metrics.amplitude * 0.78f),
                speakingPaused = pause,
                lastAudioAtMs = t,
                lowBandNorm = metrics.lowBandNorm,
                highBandNorm = metrics.highBandNorm,
                visemeHint = if (pause) "MM" else metrics.visemeHint,
            )
        }
    }

    /** Android TextToSpeech real-time playback character-range callback (`onRangeStart`). */
    fun onTtsRangeStart(utteranceId: String?, start: Int, end: Int) {
        val id = utteranceId ?: return
        val meta = ttsMeta[id] ?: return
        val t = nowMs()
        val text = meta.text
        val slice = if (text.isNotEmpty() && start in 0 until text.length) {
            text.substring(start, min(end, text.length))
        } else {
            ""
        }
        val isPunctuationPause = slice.isNotBlank() && slice.all { !it.isLetterOrDigit() }
        val wordLenFactor = (slice.trim().length / 6f).coerceIn(0.45f, 1f)
        // Distinguish bright vowels ('i','e') vs open/rounded vowels ('a','o','u') in active spoken range.
        val lower = slice.lowercase()
        val brightVowels = lower.count { it == 'i' || it == 'e' || it == 'y' }
        val roundVowels = lower.count { it == 'o' || it == 'u' }
        val vowelPitchDelta = ((brightVowels - roundVowels) * 0.09f).coerceIn(-0.22f, 0.22f)
        val env = if (isPunctuationPause) {
            0f
        } else {
            (meta.avgEnvelope * (0.72f + 0.35f * wordLenFactor)).coerceIn(0.28f, 1.0f)
        }

        val visemeFromSlice = when {
            isPunctuationPause -> "MM"
            lower.any { it == 'o' || it == 'ओ' || it == 'ऑ' } -> "OH"
            lower.any { it == 'u' || it == 'w' || it == 'ऊ' || it == 'उ' } -> "OO"
            lower.any { it == 'e' || it == 'i' || it == 'y' || it == 'इ' || it == 'ई' || it == 'ए' } -> "EE"
            lower.any { it == 'a' || it == 'अ' || it == 'आ' } -> "AA"
            lower.any { it == 'm' || it == 'b' || it == 'p' || it == 'म' || it == 'ब' || it == 'प' } -> "MM"
            else -> "AA"
        }

        _signal.update {
            it.copy(
                hasLiveAudio = true,
                speakingEnvelope = env,
                speakingPitch = (meta.avgPitch + vowelPitchDelta).coerceIn(0.10f, 0.94f),
                speakingRate = meta.speechRate,
                syllablePulse = if (isPunctuationPause) 0f else (0.65f + 0.35f * wordLenFactor).coerceIn(0f, 1f),
                speakingPaused = isPunctuationPause,
                lastAudioAtMs = t,
                visemeHint = visemeFromSlice,
            )
        }
    }

    /** Android TextToSpeech ended or stopped callback. */
    fun onTtsEnded(utteranceId: String?, interrupted: Boolean = false) {
        if (utteranceId != null) ttsMeta.remove(utteranceId)
        _signal.update {
            it.copy(
                hasLiveAudio = false,
                speakingEnvelope = 0f,
                syllablePulse = 0f,
                speakingPaused = false,
                interruptionSerial = if (interrupted) it.interruptionSerial + 1 else it.interruptionSerial,
            )
        }
    }

    fun onSessionIdle() {
        ttsMeta.clear()
        lastTextSpeakerFromUser = null
        _signal.update {
            it.copy(
                hasLiveAudio = false,
                speakingEnvelope = 0f,
                syllablePulse = 0f,
                speakingPaused = false,
                listeningEnvelope = 0f,
                avatarAiIntent = null,
            )
        }
    }

    /** Pure test-only reset helper. */
    internal fun resetForTest() {
        ttsMeta.clear()
        lastSpeakerChunkAtMs = 0L
        lastSyllableOnsetAtMs = 0L
        estimatedGeminiRate = 1.0f
        lastMicChunkAtMs = 0L
        lastMicOnsetAtMs = 0L
        estimatedMicRate = 1.0f
        aiIntentSerial = 0
        lastTextSpeakerFromUser = null
        _signal.value = SpeechSignal()
    }
}
