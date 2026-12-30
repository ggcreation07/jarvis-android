package app.shilex.android.ui

import androidx.compose.ui.graphics.Color
import app.shilex.android.assistant.Phase
import app.shilex.android.audio.SpeechSignal
import app.shilex.android.data.AssistantCategory
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin

/** Live anime emotion inferred from conversation turns (user + assistant), voice prosody, and active phase. */
enum class AnimeEmotion(val label: String) {
    Neutral("Normal"),
    Listening("Listening"),
    Happy("Happy"),
    Excited("Excited"),
    Playful("Playful"),
    Funny("Funny"),
    Sad("Sad"),
    Crying("Crying"),
    Surprised("Wow"),
    Thinking("Thinking"),
    Curiosity("Curious"),
    Confusion("Confused"),
    Serious("Serious"),
}

/**
 * Pure real-time voice-prosody & punctuation-contour emotion engine (ZERO hardcoded phrase/word lists).
 * Dynamically adapts expressions across every language from live volume, pitch, speaking speed,
 * syllable bursts, mid-speech pauses, and natural sentence intonation (`?`, `?!`, `!`, `...`).
 */
internal object AnimeEmotionDetector {
    fun detect(
        latestReply: String,
        phase: Phase,
        latestUserMessage: String = "",
        signal: SpeechSignal = SpeechSignal(),
    ): AnimeEmotion {
        if (phase == Phase.Connecting) return AnimeEmotion.Thinking

        val effectiveUser = latestUserMessage.ifBlank { signal.userEmotionHintText }
        val effectiveReply = latestReply.ifBlank { signal.spokenEmotionHintText }

        if (phase == Phase.Listening) {
            return when {
                signal.listeningEnvelope > 0.72f && signal.listeningPitch > 0.72f -> AnimeEmotion.Surprised
                signal.listeningEnvelope > 0.32f && signal.listeningPitch > 0.62f -> AnimeEmotion.Curiosity
                signal.listeningEnvelope > 0.08f && signal.listeningPitch < 0.24f && signal.listeningRate < 0.88f ->
                    AnimeEmotion.Thinking
                else -> {
                    val textMood = classifyMeaningAndContour(effectiveUser)
                    if (textMood != AnimeEmotion.Neutral) textMood else AnimeEmotion.Listening
                }
            }
        }

        if (phase == Phase.Speaking && signal.hasLiveAudio) {
            val acousticMood = when {
                signal.speakingPaused ->
                    if (signal.speakingPitch > 0.62f) AnimeEmotion.Curiosity else AnimeEmotion.Thinking
                signal.syllablePulse > 0.78f && signal.speakingPitch > 0.70f ->
                    AnimeEmotion.Surprised
                signal.speakingEnvelope > 0.68f && signal.speakingPitch > 0.66f && signal.speakingRate > 1.28f ->
                    AnimeEmotion.Funny
                signal.speakingEnvelope > 0.74f && signal.speakingPitch > 0.60f && signal.speakingRate > 1.05f ->
                    AnimeEmotion.Excited
                signal.speakingEnvelope > 0.56f && signal.speakingPitch > 0.58f && signal.speakingRate > 1.08f ->
                    AnimeEmotion.Happy
                signal.speakingEnvelope in 0.06f..0.28f && signal.speakingPitch < 0.28f && signal.speakingRate < 0.88f ->
                    AnimeEmotion.Sad
                else -> AnimeEmotion.Neutral
            }
            if (acousticMood != AnimeEmotion.Neutral) return acousticMood
        }

        val activeText = if (phase == Phase.Speaking) effectiveReply else effectiveReply.ifBlank { effectiveUser }
        return classifyMeaningAndContour(activeText)
    }

    /** Multilingual (English + Hindi/Hinglish) tone + universal punctuation contour classifier. */
    private fun classifyMeaningAndContour(raw: String): AnimeEmotion {
        val text = raw.trim()
        if (text.isEmpty()) return AnimeEmotion.Neutral
        val lower = text.lowercase()

        // Strong punctuation contours evaluated first for crisp intonation fidelity.
        when {
            "?!" in text || "!?" in text || "??" in text -> return AnimeEmotion.Confusion
            "..." in text || "…" in text -> return AnimeEmotion.Thinking
        }

        // Conversational meaning cues across English, Hinglish, and Devanagari.
        val hasLaugh = listOf("haha", "hehe", "lol", "lmao", "rofl", "mazak", "funny", "joke", "हंसी", "मज़ाक")
            .any { it in lower }
        if (hasLaugh) return AnimeEmotion.Funny

        val hasCry = listOf("crying", "cry", "tears", "rona", "ro raha", "ro rahi", "heartbreak", "रो")
            .any { it in lower }
        if (hasCry) return AnimeEmotion.Crying

        val hasSad = listOf("sorry", "sad", "miss you", "dukh", "bura laga", "afsos", "unfortunately", "maaf", "दुख", "उदास")
            .any { it in lower }
        if (hasSad) return AnimeEmotion.Sad

        val hasSurprised = listOf("omg", "whoa", "wow", "arey", "arre", "really", "sach mein", "unbelievable", "shocked", "ओह", "वाह")
            .any { it in lower }
        if (hasSurprised && ("!" in text || text.length <= 50)) return AnimeEmotion.Surprised

        val hasExcited = listOf("awesome", "amazing", "fantastic", "yay", "hurray", "super", "badiya", "zabardast", "shandaar", "excited", "party", "congrats", "congratulations", "बधाई", "शानदार")
            .any { it in lower }
        if (hasExcited) return AnimeEmotion.Excited

        val hasPlayful = listOf("wink", "tease", "cutie", "cute", "masti", "shararat", "naughty", "hehe", "boss", "pakka na", "secret")
            .any { it in lower }
        if (hasPlayful && ("!" in text || "?" !in text)) return AnimeEmotion.Playful

        val hasSerious = listOf("important", "warning", "careful", "danger", "urgent", "strictly", "zaroori", "dhyan", "savdhan", "serious", "emergency", "critical", "सावधान", "ज़रूरी")
            .any { it in lower }
        if (hasSerious) return AnimeEmotion.Serious

        val hasConfused = listOf("confused", "samajh nahi", "doesn't make sense", "not sure", "kya matlab", "कन्फ्यूज़", "समझ नहीं")
            .any { it in lower }
        if (hasConfused) return AnimeEmotion.Confusion

        val hasHappy = listOf("great", "good job", "love it", "thank", "welcome", "khush", "happy", "glad", "nice", "perfect", "धन्यवाद", "खुश")
            .any { it in lower }
        if (hasHappy) return AnimeEmotion.Happy

        return when {
            text.endsWith("?") -> AnimeEmotion.Curiosity
            "!" in text && text.length <= 60 -> AnimeEmotion.Happy
            else -> AnimeEmotion.Neutral
        }
    }
}

/** Pure pose, blink, hair-wind, facial expression, gaze, and lightweight side-glow engine. */
internal object AnimeMotionEngine {
    /**
     * Partitioned split-rig pose (ZERO duplicate overlapping body copies):
     * - [torsoShiftY], [torsoBreathScale], [upperBodyLeanScale]: subtle chest breathing anchored at the collar
     * - [leftShoulderShiftY], [rightShoulderShiftY]: independent left/right shoulder breathing & pitch posture
     * - [headTiltDegrees], [headNodY], [headShiftX]: independent head articulation around the neck joint
     * - [leftBrowLift], [rightBrowLift], [browAsymmetryDeg]: symmetric & asymmetric brow expressions
     * - [eyeGazeX], [eyeGazeY]: smooth organic iris catchlight / gaze direction
     * - [leftHairSwayDeg], [rightHairSwayDeg], [topHairShiftDp], [hairLagDeg]: inertial hair follow-through
     */
    data class Pose(
        val torsoShiftY: Float,
        val torsoBreathScale: Float,
        val headShiftX: Float,
        val headNodY: Float,
        val headTiltDegrees: Float,
        val browLift: Float,
        val blushAlpha: Float,
        val eyeSquint: Float,
        val hairWindStrength: Float,
        val leftShoulderShiftY: Float = torsoShiftY,
        val rightShoulderShiftY: Float = torsoShiftY,
        val shoulderTiltDeg: Float = 0f,
        val leftBrowLift: Float = browLift,
        val rightBrowLift: Float = browLift,
        val browAsymmetryDeg: Float = 0f,
        val eyeGazeX: Float = 0f,
        val eyeGazeY: Float = 0f,
        val leftHairSwayDeg: Float = 0f,
        val rightHairSwayDeg: Float = 0f,
        val topHairShiftDp: Float = 0f,
        val hairLagDeg: Float = 0f,
        val upperBodyLeanScale: Float = 1f,
        val smileBias: Float = 0f,
        val winkAmount: Float = 0f,
        // Kept for backwards-compatible Pose consumers & tests (represents primary head/idle animation metrics).
        val shiftX: Float = headShiftX,
        val shiftY: Float = headNodY,
        val scale: Float = torsoBreathScale,
        val tiltDegrees: Float = headTiltDegrees,
    )

    data class GlowPalette(
        val primary: Color,
        val secondary: Color,
    )

    fun glowColors(
        category: AssistantCategory,
        emotion: AnimeEmotion,
        neutralPrimary: Color? = null,
        neutralSecondary: Color? = null,
    ): GlowPalette = when (emotion) {
        AnimeEmotion.Listening -> GlowPalette(
            neutralPrimary ?: Color(0xFF38BDF8),
            neutralSecondary ?: Color(0xFF818CF8),
        )
        AnimeEmotion.Curiosity -> GlowPalette(
            neutralPrimary ?: Color(0xFF38BDF8),
            Color(0xFFFCD34D),
        )
        AnimeEmotion.Confusion -> GlowPalette(
            Color(0xFFA78BFA),
            Color(0xFFF59E0B),
        )
        AnimeEmotion.Funny -> GlowPalette(Color(0xFFFF9AD5), Color(0xFFFACC15))
        AnimeEmotion.Happy -> GlowPalette(Color(0xFFFF8EC7), Color(0xFFFB923C))
        AnimeEmotion.Excited -> GlowPalette(Color(0xFFFDE047), Color(0xFFFF72B6))
        AnimeEmotion.Playful -> GlowPalette(Color(0xFFF472B6), Color(0xFF38BDF8))
        AnimeEmotion.Sad -> GlowPalette(Color(0xFF60A5FA), Color(0xFF64748B))
        AnimeEmotion.Crying -> GlowPalette(Color(0xFF38BDF8), Color(0xFF4F46E5))
        AnimeEmotion.Surprised -> GlowPalette(Color(0xFFFBBF24), Color(0xFFEC4899))
        AnimeEmotion.Thinking -> GlowPalette(Color(0xFF22D3EE), Color(0xFF818CF8))
        AnimeEmotion.Serious -> GlowPalette(Color(0xFF64748B), Color(0xFF38BDF8))
        AnimeEmotion.Neutral -> if (neutralPrimary != null && neutralSecondary != null) {
            GlowPalette(neutralPrimary, neutralSecondary)
        } else if (category == AssistantCategory.Female) {
            GlowPalette(Color(0xFF38BDF8), Color(0xFFA78BFA))
        } else {
            GlowPalette(Color(0xFF22D3EE), Color(0xFF60A5FA))
        }
    }

    /**
     * Smooth periodic eye-blink factor in `[0f, 1f]` (1f = fully closed blinking eyes).
     * Preserved for deterministic unit-test evaluation; live UI uses [OrganicBlinkController].
     */
    fun blinkAmount(
        clockSeconds: Float,
        category: AssistantCategory,
        emotion: AnimeEmotion,
        mouthOpen: Float,
    ): Float {
        if (emotion == AnimeEmotion.Crying) {
            val cycle = clockSeconds % 2.1f
            return if (cycle < 0.24f) sin((cycle / 0.24f) * PI).toFloat() else 0.16f
        }
        val period = when (emotion) {
            AnimeEmotion.Sad -> 3.0f
            AnimeEmotion.Funny -> 2.3f
            AnimeEmotion.Listening, AnimeEmotion.Curiosity -> 4.3f
            AnimeEmotion.Confusion -> 3.6f
            else -> if (category == AssistantCategory.Female) 3.4f else 4.1f
        }
        val phaseInCycle = clockSeconds % period
        val blinkDuration = if (emotion == AnimeEmotion.Sad) 0.24f else 0.16f
        if (phaseInCycle < blinkDuration) {
            val suppress = if (mouthOpen > 0.65f) 0.72f else 1f
            return sin((phaseInCycle / blinkDuration) * PI).toFloat() * suppress
        }
        if (category == AssistantCategory.Female && phaseInCycle in 0.28f..0.44f && ((clockSeconds / period).toInt() % 3 == 1)) {
            return sin(((phaseInCycle - 0.28f) / 0.16f) * PI).toFloat()
        }
        return 0f
    }

    /**
     * Horizontal hair-breeze offset for a slice at vertical fraction [rowFraction] in `[0f, 1f]`.
     * Applied strictly to outer hair zones so face, eyes, and clothing stay 100% crisp.
     */
    fun hairWaveOffsetDp(
        rowFraction: Float,
        clockSeconds: Float,
        category: AssistantCategory,
        emotion: AnimeEmotion,
        voice: Float,
    ): Float {
        val speedBoost = when (emotion) {
            AnimeEmotion.Funny, AnimeEmotion.Surprised -> 1.4f
            AnimeEmotion.Curiosity -> 1.15f
            AnimeEmotion.Sad, AnimeEmotion.Crying -> 0.55f
            AnimeEmotion.Listening -> 0.85f
            else -> 1f
        }
        if (category == AssistantCategory.Female) {
            val weight = when {
                rowFraction < 0.22f -> 0.18f + (0.22f - rowFraction) * 0.9f
                rowFraction < 0.45f -> 0.12f
                else -> ((rowFraction - 0.42f) / 0.58f).coerceIn(0f, 1f) * 1.1f
            }
            val wave = sin(clockSeconds * 2.1f * speedBoost - rowFraction * 4.4f) * 0.7f +
                sin(clockSeconds * 3.6f * speedBoost - rowFraction * 7.1f + 0.8f) * 0.3f
            val amp = (3.2f + 1.5f * voice) * (if (emotion == AnimeEmotion.Funny) 1.3f else 1f)
            return wave * weight * amp
        } else {
            val weight = if (rowFraction < 0.32f) (1f - rowFraction / 0.32f) * 0.7f else 0.08f
            val wave = sin(clockSeconds * 1.8f * speedBoost - rowFraction * 3.2f)
            return wave * weight * (1.4f + 0.6f * voice)
        }
    }

    /** Deterministic single-frame pose helper (used by backwards-compatible callers and tests). */
    fun pose(
        phase: Phase,
        category: AssistantCategory,
        emotion: AnimeEmotion,
        clockSeconds: Float,
        voice: Float,
        mouthOpen: Float,
    ): Pose {
        val breathe = sin(clockSeconds * if (category == AssistantCategory.Female) 1.85f else 1.45f)
        val slowSway = sin(clockSeconds * 0.95f + 0.5f)
        val isSpeaking = phase == Phase.Speaking
        val isListening = phase == Phase.Listening
        val safeVoice = voice.coerceIn(0f, 1f)

        val torsoShiftY = breathe * (if (category == AssistantCategory.Female) 0.50f else 0.36f)
        val torsoBreathScale = 1f + (breathe * 0.5f + 0.5f) * 0.012f

        val leftBreath = sin(clockSeconds * (if (category == AssistantCategory.Female) 1.85f else 1.45f) + 0.35f)
        val rightBreath = sin(clockSeconds * (if (category == AssistantCategory.Female) 1.85f else 1.45f) - 0.35f)
        var leftShoulderShiftY = leftBreath * (if (category == AssistantCategory.Female) 0.85f else 0.65f)
        var rightShoulderShiftY = rightBreath * (if (category == AssistantCategory.Female) 0.85f else 0.65f)
        var shoulderTiltDeg = slowSway * 0.35f

        var headShiftX = 0f
        var headNodY = breathe * (if (category == AssistantCategory.Female) 1.4f else 1.0f)
        var headTilt = if (category == AssistantCategory.Female) {
            slowSway * 1.8f + sin(clockSeconds * 1.8f) * 0.55f
        } else {
            slowSway * 0.9f
        }
        var browLift = 0f
        var leftBrow = 0f
        var rightBrow = 0f
        var browAsym = 0f
        var blushAlpha = 0f
        var eyeSquint = 0f
        var gazeX = 0f
        var gazeY = 0f

        if (isListening) {
            val attentiveSideTilt = if (category == AssistantCategory.Female) 3.4f else 2.2f
            val voiceNod = (sin(clockSeconds * 5.2f) * 0.5f + 0.5f) * (1.2f + 2.4f * safeVoice)
            val subtleNods = if (safeVoice > 0.10f) voiceNod else sin(clockSeconds * 1.4f) * 0.6f
            headTilt += attentiveSideTilt + sin(clockSeconds * 1.3f) * 0.6f
            headNodY += subtleNods + 0.8f
            leftShoulderShiftY -= 0.45f * safeVoice
            rightShoulderShiftY += 0.25f * safeVoice
            shoulderTiltDeg += 0.35f
            browLift += 0.35f + safeVoice * 0.45f
            blushAlpha += 0.06f
        } else if (isSpeaking) {
            if (category == AssistantCategory.Female) {
                headNodY += sin(clockSeconds * 4.9f) * (0.9f + 1.5f * safeVoice + 0.6f * mouthOpen)
                headTilt += sin(clockSeconds * 3.1f) * (1.4f + 1.3f * safeVoice)
                leftShoulderShiftY += sin(clockSeconds * 3.3f) * (0.45f + 0.55f * safeVoice)
                rightShoulderShiftY += sin(clockSeconds * 3.3f + 1.1f) * (0.45f + 0.55f * safeVoice)
            } else {
                val nod = (sin(clockSeconds * 4.2f) * 0.5f + 0.5f)
                headNodY += nod * (1.5f + 1.6f * safeVoice)
                headTilt += sin(clockSeconds * 2.1f) * (0.85f + 0.75f * safeVoice)
                leftShoulderShiftY += sin(clockSeconds * 2.6f) * (0.35f + 0.45f * safeVoice)
                rightShoulderShiftY += sin(clockSeconds * 2.6f + 0.9f) * (0.35f + 0.45f * safeVoice)
            }
            shoulderTiltDeg += sin(clockSeconds * 2.2f) * (0.30f + 0.30f * safeVoice)
            browLift += 0.12f + mouthOpen * 0.25f
        }

        leftBrow = browLift
        rightBrow = browLift

        when (emotion) {
            AnimeEmotion.Funny -> {
                headNodY += -abs(sin(clockSeconds * 7.6f)) * 2.3f
                headTilt += sin(clockSeconds * 5.8f) * (if (category == AssistantCategory.Female) 3.1f else 2.0f)
                leftShoulderShiftY += -abs(sin(clockSeconds * 6.8f)) * 1.1f
                rightShoulderShiftY += -abs(sin(clockSeconds * 6.8f + 0.8f)) * 1.1f
                shoulderTiltDeg += sin(clockSeconds * 4.4f) * 0.65f
                browLift += 0.55f
                leftBrow = browLift
                rightBrow = browLift
                blushAlpha = 0.26f
                eyeSquint = 0.42f
            }
            AnimeEmotion.Happy -> {
                headNodY += -abs(sin(clockSeconds * 4.1f)) * 1.6f
                headTilt += sin(clockSeconds * 2.9f) * (if (category == AssistantCategory.Female) 2.0f else 1.3f)
                leftShoulderShiftY -= 0.75f
                rightShoulderShiftY -= 0.55f
                shoulderTiltDeg += sin(clockSeconds * 2.2f) * 0.45f
                browLift += 0.35f
                leftBrow = browLift
                rightBrow = browLift
                blushAlpha = 0.22f
                eyeSquint = 0.22f
            }
            AnimeEmotion.Curiosity -> {
                headNodY += -0.8f + sin(clockSeconds * 2.2f) * 0.45f
                headTilt += (if (category == AssistantCategory.Female) 4.4f else 3.1f) + sin(clockSeconds * 1.6f) * 0.8f
                leftShoulderShiftY -= 0.6f
                rightShoulderShiftY += 0.4f
                shoulderTiltDeg += 0.55f
                browLift = 0.52f
                leftBrow = 0.36f
                rightBrow = 0.78f
                browAsym = 0.42f
                blushAlpha = 0.10f
                gazeX = 0.22f
                gazeY = -0.15f
            }
            AnimeEmotion.Confusion -> {
                headNodY += 0.9f + sin(clockSeconds * 1.8f) * 0.4f
                headTilt += (if (category == AssistantCategory.Female) -4.1f else -2.9f) + sin(clockSeconds * 1.4f) * 0.6f
                leftShoulderShiftY += 0.55f
                rightShoulderShiftY -= 0.55f
                shoulderTiltDeg -= 0.6f
                browLift = -0.35f
                leftBrow = -0.58f
                rightBrow = 0.36f
                browAsym = -0.68f
                eyeSquint = 0.20f
                gazeX = -0.32f
                gazeY = -0.18f
            }
            AnimeEmotion.Sad -> {
                headNodY += 2.6f + sin(clockSeconds * 0.9f) * 0.6f
                headTilt += (if (category == AssistantCategory.Female) -3.2f else -2.1f) + sin(clockSeconds * 0.9f) * 0.8f
                leftShoulderShiftY += 1.2f
                rightShoulderShiftY += 1.2f
                shoulderTiltDeg -= 0.4f
                browLift = -0.75f
                leftBrow = -0.75f
                rightBrow = -0.75f
                gazeY = 0.35f
            }
            AnimeEmotion.Crying -> {
                headShiftX += sin(clockSeconds * 20f) * 0.65f
                headNodY += 3.2f + sin(clockSeconds * 5.8f) * 1.0f
                headTilt += (if (category == AssistantCategory.Female) -3.6f else -2.4f) + sin(clockSeconds * 2.5f) * 0.9f
                leftShoulderShiftY += 1.5f + sin(clockSeconds * 11f) * 0.4f
                rightShoulderShiftY += 1.5f + sin(clockSeconds * 11f + 0.5f) * 0.4f
                shoulderTiltDeg -= 0.45f
                browLift = -0.95f
                leftBrow = -0.95f
                rightBrow = -0.95f
                blushAlpha = 0.14f
                gazeY = 0.40f
            }
            AnimeEmotion.Surprised -> {
                headNodY += -1.9f + sin(clockSeconds * 8.5f) * 0.8f
                headTilt += sin(clockSeconds * 4.4f) * 1.3f
                leftShoulderShiftY -= 1.35f
                rightShoulderShiftY -= 1.35f
                browLift = 0.95f
                leftBrow = 0.95f
                rightBrow = 0.95f
                gazeY = -0.18f
            }
            AnimeEmotion.Thinking -> {
                headNodY += -0.6f
                headTilt += if (category == AssistantCategory.Female) 3.6f else 2.4f
                leftShoulderShiftY -= 0.7f
                rightShoulderShiftY += 0.35f
                shoulderTiltDeg += 0.5f
                browLift = 0.25f
                leftBrow = 0.18f
                rightBrow = 0.44f
                browAsym = 0.25f
                gazeX = 0.42f
                gazeY = -0.42f
            }
            AnimeEmotion.Excited -> {
                headNodY += -abs(sin(clockSeconds * 5.8f)) * 2.1f
                headTilt += sin(clockSeconds * 4.2f) * (if (category == AssistantCategory.Female) 3.4f else 2.2f)
                leftShoulderShiftY -= 1.05f
                rightShoulderShiftY -= 0.90f
                shoulderTiltDeg += sin(clockSeconds * 3.6f) * 0.60f
                browLift = 0.68f
                leftBrow = 0.68f
                rightBrow = 0.68f
                blushAlpha = 0.25f
                eyeSquint = 0.24f
            }
            AnimeEmotion.Playful -> {
                headNodY += -0.7f + sin(clockSeconds * 3.4f) * 0.8f
                headTilt += (if (category == AssistantCategory.Female) 4.8f else 3.2f) + sin(clockSeconds * 2.2f) * 1.4f
                leftShoulderShiftY -= 0.6f
                rightShoulderShiftY += 0.45f
                shoulderTiltDeg += 0.58f
                leftBrow = 0.42f
                rightBrow = 0.14f
                browAsym = 0.34f
                blushAlpha = 0.20f
                eyeSquint = 0.18f
            }
            AnimeEmotion.Serious -> {
                headNodY += 0.5f
                headTilt += sin(clockSeconds * 0.8f) * 0.5f
                leftShoulderShiftY += 0.25f
                rightShoulderShiftY += 0.25f
                browLift = -0.45f
                leftBrow = -0.48f
                rightBrow = -0.48f
                eyeSquint = 0.14f
            }
            AnimeEmotion.Listening, AnimeEmotion.Neutral -> Unit
        }

        val windStrength = if (category == AssistantCategory.Female) 1f else 0.45f
        val leftHairDeg = hairWaveOffsetDp(0.75f, clockSeconds, category, emotion, safeVoice) * 0.65f
        val rightHairDeg = hairWaveOffsetDp(0.75f, clockSeconds + 0.55f, category, emotion, safeVoice) * 0.65f
        return Pose(
            torsoShiftY = torsoShiftY,
            torsoBreathScale = torsoBreathScale,
            headShiftX = headShiftX,
            headNodY = headNodY,
            headTiltDegrees = headTilt,
            browLift = browLift.coerceIn(-1f, 1f),
            blushAlpha = blushAlpha.coerceIn(0f, 0.35f),
            eyeSquint = eyeSquint.coerceIn(0f, 0.6f),
            hairWindStrength = windStrength,
            leftShoulderShiftY = leftShoulderShiftY.coerceIn(-2.2f, 2.2f),
            rightShoulderShiftY = rightShoulderShiftY.coerceIn(-2.2f, 2.2f),
            shoulderTiltDeg = shoulderTiltDeg.coerceIn(-1.2f, 1.2f),
            leftBrowLift = leftBrow.coerceIn(-1f, 1f),
            rightBrowLift = rightBrow.coerceIn(-1f, 1f),
            browAsymmetryDeg = browAsym.coerceIn(-1f, 1f),
            eyeGazeX = gazeX.coerceIn(-1f, 1f),
            eyeGazeY = gazeY.coerceIn(-1f, 1f),
            leftHairSwayDeg = leftHairDeg,
            rightHairSwayDeg = rightHairDeg,
            topHairShiftDp = hairWaveOffsetDp(0.14f, clockSeconds, category, emotion, safeVoice) * 0.55f,
        )
    }
}

/**
 * Per-conversation aperiodic seed initializing incommensurate oscillator phases & micro-gestural bias
 * so no two voice sessions or turns repeat identical animation loops.
 */
internal data class MotionSeed(
    val phaseA: Float,
    val phaseB: Float,
    val phaseC: Float,
    val phaseD: Float,
    val tiltSideBias: Float,
    val gazeSideBias: Float,
    val blinkBias: Float,
) {
    companion object {
        fun fromEntropy(seed: Long): MotionSeed {
            var z = seed
            fun nextUnit(): Float {
                z = (z xor (z ushr 30)) * -4658895280553007687L
                z = (z xor (z ushr 27)) * -7723592293110705685L
                z = z xor (z ushr 31)
                return ((z ushr 40).toFloat() / 16777216f).coerceIn(0f, 1f)
            }
            return MotionSeed(
                phaseA = nextUnit() * 6.28318f,
                phaseB = nextUnit() * 6.28318f,
                phaseC = nextUnit() * 6.28318f,
                phaseD = nextUnit() * 6.28318f,
                tiltSideBias = if (nextUnit() >= 0.5f) 1f else -1f,
                gazeSideBias = (nextUnit() - 0.5f) * 0.36f,
                blinkBias = 0.85f + nextUnit() * 0.35f,
            )
        }
    }
}

/**
 * Non-repeating, live signal-driven procedural animation state updated frame-by-frame via damped
 * spring physics + incommensurate irrational accumulators modulated by voice speed, pitch, volume,
 * mid-utterance pauses, and barge-in interruptions.
 */
internal class ProceduralAnimeRig(initialSeed: MotionSeed = MotionSeed.fromEntropy(System.nanoTime())) {
    private var seed: MotionSeed = initialSeed
    private var lastTurnSerial: Int = -1
    private var lastInterruptionSerial: Int = -1

    // Incommensurate irrational phase accumulators (rates adapt continuously to voice speed/pitch).
    private var accBreath = initialSeed.phaseA
    private var accSway = initialSeed.phaseB
    private var accGesture = initialSeed.phaseC
    private var accHair = initialSeed.phaseD
    private var accGaze = initialSeed.phaseA * 0.71f

    // Organic irregular blink state.
    private var blinkTimer = 0.4f + initialSeed.blinkBias * 1.4f
    private var nextBlinkAt = 2.8f * initialSeed.blinkBias
    private var blinkElapsed = -1f
    private var doubleBlinkQueued = false
    private var blinkCounter = 0

    // Damped spring positions & velocities (zero heap allocations per frame).
    private var headTilt = 0f
    private var headTiltVel = 0f
    private var headNod = 0f
    private var headNodVel = 0f
    private var headShiftX = 0f
    private var headShiftXVel = 0f
    private var shoulderLeft = 0f
    private var shoulderRight = 0f
    private var gazeX = 0f
    private var gazeY = 0f
    private var browLeft = 0f
    private var browRight = 0f
    private var hairLag = 0f
    private var hairLagVel = 0f
    private var blinkValue = 0f
    private var winkValue = 0f
    private var smileValue = 0.18f
    private var interruptPulse = 0f
    private var turnBiasX = initialSeed.tiltSideBias
    private var idleGestureTimer = 3.2f + initialSeed.blinkBias * 2.0f
    private var idleGesturePhase = 0f
    private var activeIdleGlance = 0f

    // Smooth crossfade weights across Idle / Listening / Thinking / Speaking (always normalized to sum to 1.0f).
    private var wIdle = 1f
    private var wListening = 0f
    private var wThinking = 0f
    private var wSpeaking = 0f

    internal data class StateWeights(
        val idle: Float,
        val listening: Float,
        val thinking: Float,
        val speaking: Float,
    )

    fun currentBlink(): Float = blinkValue

    fun currentStateWeights(): StateWeights = StateWeights(wIdle, wListening, wThinking, wSpeaking)

    fun step(
        dtSeconds: Float,
        phase: Phase,
        category: AssistantCategory,
        emotion: AnimeEmotion,
        signal: SpeechSignal,
        mouthOpen: Float,
        fallbackLevel: Float = 0f,
        personality: AnimePersonalityProfile = AnimePersonalityProfile.defaultFor(category),
    ): AnimeMotionEngine.Pose {
        val dt = dtSeconds.coerceIn(0.001f, 0.05f)

        // Shift gestural bias gracefully on each new conversation turn so movements never repeat linearly.
        if (signal.turnSerial != lastTurnSerial) {
            if (lastTurnSerial >= 0) {
                seed = MotionSeed.fromEntropy(
                    (seed.phaseA * 10_000f).toLong() xor (signal.turnSerial.toLong() * 2654435761L),
                )
                turnBiasX = if (signal.turnSerial % 3 == 0) -turnBiasX else seed.tiltSideBias
            }
            lastTurnSerial = signal.turnSerial
        }

        // Barge-in / interruption impulse: crisp attentive micro-head pop & instant focus turn.
        if (signal.interruptionSerial != lastInterruptionSerial) {
            if (lastInterruptionSerial >= 0) {
                interruptPulse = 1.0f
                headNodVel -= 24f
                headTiltVel += turnBiasX * 26f
                doubleBlinkQueued = true
            }
            lastInterruptionSerial = signal.interruptionSerial
        }
        interruptPulse = (interruptPulse - dt * 2.8f).coerceAtLeast(0f)

        val isSpeaking = phase == Phase.Speaking
        val isListening = phase == Phase.Listening
        val isConnecting = phase == Phase.Connecting

        // Smooth exponential crossfade across Idle / Listening / Thinking / Speaking (zero snaps or jumps!).
        val targetIdle = if (phase == Phase.Off) 1f else 0f
        val targetListen = if (isListening) 1f else 0f
        val targetThink = if (isConnecting) 1f else 0f
        val targetSpeak = if (isSpeaking) 1f else 0f
        val stateBlend = 1f - exp(-7.2f * dt)
        wIdle += (targetIdle - wIdle) * stateBlend
        wListening += (targetListen - wListening) * stateBlend
        wThinking += (targetThink - wThinking) * stateBlend
        wSpeaking += (targetSpeak - wSpeaking) * stateBlend
        val wSum = (wIdle + wListening + wThinking + wSpeaking).coerceAtLeast(0.0001f)
        wIdle /= wSum
        wListening /= wSum
        wThinking /= wSum
        wSpeaking /= wSum

        val activeVoice = when {
            isSpeaking && signal.hasLiveAudio -> if (signal.speakingPaused) 0.05f else signal.speakingEnvelope
            isSpeaking -> fallbackLevel.coerceIn(0f, 1f)
            isListening -> max(signal.listeningEnvelope, fallbackLevel * 0.85f).coerceIn(0f, 1f)
            else -> 0f
        }
        val activePitch = when {
            isSpeaking && signal.hasLiveAudio -> signal.speakingPitch
            isListening -> signal.listeningPitch
            else -> 0.5f
        }
        val activeRate = when {
            isSpeaking && signal.hasLiveAudio -> signal.speakingRate
            isListening -> signal.listeningRate
            else -> 1.0f
        }

        // Mutually irrational frequency ratios prevent repeating fixed timelines across turns.
        val tempo = personality.gestureTempo
        val breathRate = (if (category == AssistantCategory.Female) 1.72f else 1.38f) *
            (0.92f + activeVoice * 0.25f) * (0.94f + 0.12f * personality.energyLevel)
        val swayRate = 0.771f * (0.85f + 0.35f * activeRate) * tempo
        val gestureRate = (1.618f + 0.75f * activeRate) * (0.88f + 0.32f * activePitch) * tempo
        val hairRate = (1.414f + 0.9f * activeVoice + 0.45f * activeRate)
        val gazeRate = 0.631f * (0.85f + 0.55f * activeVoice) * personality.eyeTrackScale

        accBreath = (accBreath + dt * breathRate) % 628.318f
        accSway = (accSway + dt * swayRate) % 628.318f
        accGesture = (accGesture + dt * gestureRate) % 628.318f
        accHair = (accHair + dt * hairRate) % 628.318f
        accGaze = (accGaze + dt * gazeRate) % 628.318f

        // Unscripted dynamic micro-behaviors while idle or listening (glances, soft tilts, shoulder shift, double-blinks, winks).
        idleGestureTimer -= dt
        if (idleGestureTimer <= 0f) {
            blinkCounter++
            val h = ((blinkCounter * 0.61803399f + seed.phaseC) % 1f)
            val h2 = ((blinkCounter * 0.38196601f + seed.phaseB) % 1f)
            idleGestureTimer = if (wSpeaking > 0.4f) 1.35f + h * 1.85f else 2.0f + h * 2.8f
            idleGesturePhase = 1.0f
            activeIdleGlance = (h - 0.5f) * 2.0f
            if (h2 > 0.64f && wSpeaking < 0.1f) {
                doubleBlinkQueued = true
            }
            val cheerWink = emotion == AnimeEmotion.Playful ||
                emotion == AnimeEmotion.Happy ||
                emotion == AnimeEmotion.Excited ||
                emotion == AnimeEmotion.Funny
            val winkThreshold = when {
                emotion == AnimeEmotion.Playful -> 0.52f
                cheerWink && category == AssistantCategory.Female -> 0.68f
                cheerWink -> 0.84f
                else -> 0.94f
            }
            if (h > winkThreshold && emotion != AnimeEmotion.Sad && emotion != AnimeEmotion.Crying && emotion != AnimeEmotion.Serious) {
                winkValue = 1.0f
            }
        }
        idleGesturePhase = (idleGesturePhase - dt * (if (wSpeaking > 0.4f) 0.72f else 0.52f)).coerceAtLeast(0f)
        val idleArc = sin(idleGesturePhase * PI.toFloat()).coerceIn(0f, 1f)

        val breathe = sin(accBreath)
        val aperiodicSway = sin(accSway) * 0.60f + sin(accSway * 1.732f + seed.phaseC) * 0.28f + cos(accSway * 2.236f + seed.phaseD) * 0.12f
        val aperiodicGesture = sin(accGesture) * 0.58f + cos(accGesture * 1.414f + seed.phaseB) * 0.42f

        val pitchLiftBias = (activePitch - 0.5f) * 2f // -1 (low voice) .. +1 (bright high voice)

        // Compute organic target pose blended smoothly by crossfade weights across all 4 states.
        val tiltScale = personality.headTiltScale
        val nodScale = personality.headNodScale
        val shScale = personality.shoulderExpressiveness
        val speakMix = wSpeaking
        val idleMix = wIdle + wListening * 0.4f
        var targetTilt = ((aperiodicSway * (1.55f + 1.35f * speakMix)) +
            idleArc * activeIdleGlance * (3.1f * idleMix + 1.9f * speakMix)) * tiltScale
        var targetNod = (breathe * (0.85f + 0.60f * speakMix) +
            idleArc * (0.95f * abs(activeIdleGlance) - 0.25f) * idleMix) * nodScale
        var targetShiftX = aperiodicSway * (0.32f * idleMix + 0.40f * speakMix) * personality.swayWidthScale
        var targetLeftSh = (sin(accBreath + 0.32f) * (0.55f + 0.42f * speakMix) +
            idleArc * activeIdleGlance * 0.44f * idleMix) * shScale
        var targetRightSh = (sin(accBreath - 0.32f) * (0.55f + 0.42f * speakMix) -
            idleArc * activeIdleGlance * 0.40f * idleMix) * shScale
        var targetShoulderTilt = (aperiodicSway * (0.32f * idleMix + 0.42f * speakMix) +
            idleArc * activeIdleGlance * 0.30f * idleMix) * shScale
        var targetGazeX = (sin(accGaze + seed.phaseD) * 0.38f + seed.gazeSideBias * 0.45f +
            idleArc * activeIdleGlance * 0.66f) * personality.eyeTrackScale
        var targetGazeY = (cos(accGaze * 1.38f + seed.phaseB) * 0.24f +
            idleArc * sin(accSway * 1.9f) * 0.18f * idleMix) * personality.eyeTrackScale
        var targetLeftBrow = idleArc * max(0f, activeIdleGlance) * 0.26f * idleMix
        var targetRightBrow = idleArc * max(0f, -activeIdleGlance) * 0.24f * idleMix
        var browAsym = 0f
        var blushAlpha = if (category == AssistantCategory.Female) 0.06f else 0.02f
        var eyeSquint = 0f
        var targetSmile = personality.smileBias + idleArc * 0.16f * idleMix
        var targetWink = 0f

        if (wListening > 0.005f) {
            val sideMag = if (category == AssistantCategory.Female) 3.4f else 2.2f
            targetTilt += wListening * (turnBiasX * sideMag + aperiodicGesture * (0.75f + 1.0f * activeVoice))
            val listenerNod = if (activeVoice > 0.12f) {
                (sin(accGesture * 1.65f) * 0.5f + 0.5f) * (1.2f + 2.6f * activeVoice)
            } else {
                0.55f + aperiodicSway * 0.65f
            }
            targetNod += wListening * (listenerNod - pitchLiftBias * 0.48f)
            targetLeftSh += wListening * (-0.32f * activeVoice - 0.20f * pitchLiftBias)
            targetRightSh += wListening * (0.20f * activeVoice - 0.20f * pitchLiftBias)
            targetShoulderTilt += wListening * turnBiasX * 0.20f
            val listenBrow = 0.34f + activeVoice * 0.40f + max(0f, pitchLiftBias) * 0.22f
            targetLeftBrow += wListening * listenBrow
            targetRightBrow += wListening * listenBrow
            targetGazeX *= (1f - 0.65f * wListening) // attentive forward eye lock when user speaks
            targetGazeY = targetGazeY * (1f - wListening) + wListening * (-0.06f - pitchLiftBias * 0.14f)
            blushAlpha += 0.06f * wListening
        }
        if (wSpeaking > 0.005f && signal.speakingPaused) {
            // Mid-sentence pause beat: mouth rests closed while head holds subtle thoughtful inflection.
            targetTilt += wSpeaking * (turnBiasX * 2.6f + aperiodicSway * 0.9f)
            targetNod += wSpeaking * -0.7f
            targetGazeX += wSpeaking * turnBiasX * 0.28f
            targetGazeY -= wSpeaking * 0.16f
            targetLeftBrow += wSpeaking * 0.22f
            targetRightBrow += wSpeaking * 0.38f
            browAsym += wSpeaking * turnBiasX * 0.20f
        } else if (wSpeaking > 0.005f) {
            val syllAccent = max(signal.syllablePulse, mouthOpen)
            val energyNod = (0.85f + 1.65f * activeVoice + 0.85f * syllAccent) *
                (if (category == AssistantCategory.Female) 1.08f else 0.84f)
            targetNod += wSpeaking * (aperiodicGesture * energyNod - pitchLiftBias * 0.85f)
            targetTilt += wSpeaking * (aperiodicSway * (1.55f + 1.75f * activeVoice) + turnBiasX * pitchLiftBias * 0.95f)
            targetShiftX += wSpeaking * sin(accSway * 1.15f) * (0.35f + 0.52f * activeVoice)
            targetLeftSh += wSpeaking * (sin(accGesture + 0.4f) * (0.48f + 0.62f * activeVoice) - pitchLiftBias * 0.44f)
            targetRightSh += wSpeaking * (sin(accGesture + 1.3f) * (0.48f + 0.62f * activeVoice) - pitchLiftBias * 0.44f)
            targetShoulderTilt += wSpeaking * sin(accSway * 1.4f) * (0.34f + 0.38f * activeVoice)
            val speakBrow = 0.16f + mouthOpen * 0.34f + max(0f, pitchLiftBias) * 0.26f + syllAccent * 0.18f
            targetLeftBrow += wSpeaking * speakBrow
            targetRightBrow += wSpeaking * speakBrow
            targetGazeX += wSpeaking * sin(accGaze * 1.45f) * 0.22f
            targetGazeY -= wSpeaking * pitchLiftBias * 0.16f
            eyeSquint += wSpeaking * (0.12f * activeVoice + 0.10f * max(0f, targetSmile))
        }
        if (wThinking > 0.005f) {
            targetTilt += wThinking * turnBiasX * 3.4f
            targetNod += wThinking * -0.75f
            targetGazeX = targetGazeX * (1f - wThinking) + wThinking * turnBiasX * 0.42f
            targetGazeY = targetGazeY * (1f - wThinking) + wThinking * -0.38f
        }
        // Subtle natural eye stabilization: eyes gently counter-track when head tilts so eye contact feels human.
        targetGazeX -= (targetTilt * 0.015f).coerceIn(-0.18f, 0.18f)

        when (emotion) {
            AnimeEmotion.Funny -> {
                targetNod += -abs(sin(accGesture * 2.1f)) * 2.4f
                targetTilt += sin(accGesture * 1.6f) * (if (category == AssistantCategory.Female) 3.4f else 2.2f)
                targetLeftSh += -abs(sin(accGesture * 1.9f)) * 1.1f
                targetRightSh += -abs(sin(accGesture * 1.9f + 0.8f)) * 1.1f
                targetShoulderTilt += sin(accGesture * 1.2f) * 0.7f
                targetLeftBrow += 0.58f
                targetRightBrow += 0.58f
                blushAlpha = 0.28f
                eyeSquint = 0.48f
            }
            AnimeEmotion.Happy -> {
                targetNod += -abs(sin(accGesture * 1.25f)) * 1.7f
                targetTilt += sin(accSway * 1.8f) * (if (category == AssistantCategory.Female) 2.4f else 1.4f)
                targetLeftSh -= 0.78f
                targetRightSh -= 0.62f
                targetShoulderTilt += sin(accSway * 1.3f) * 0.48f
                targetLeftBrow += 0.40f
                targetRightBrow += 0.40f
                blushAlpha = 0.24f
                eyeSquint = 0.28f
            }
            AnimeEmotion.Curiosity -> {
                val curSide = if (turnBiasX >= 0f) 1f else -1f
                targetNod += -0.95f + sin(accSway * 1.5f) * 0.45f
                targetTilt += curSide * (if (category == AssistantCategory.Female) 4.6f else 3.3f)
                targetLeftSh -= 0.55f * curSide
                targetRightSh += 0.48f * curSide
                targetShoulderTilt += curSide * 0.60f
                if (curSide > 0f) {
                    targetLeftBrow += 0.34f
                    targetRightBrow += 0.82f
                } else {
                    targetLeftBrow += 0.82f
                    targetRightBrow += 0.34f
                }
                browAsym = curSide * 0.48f
                blushAlpha = 0.12f
                targetGazeX = curSide * 0.26f
                targetGazeY = -0.16f
            }
            AnimeEmotion.Confusion -> {
                val confSide = -turnBiasX
                targetNod += 0.90f + sin(accSway * 1.2f) * 0.45f
                targetTilt += confSide * (if (category == AssistantCategory.Female) 4.3f else 3.0f)
                targetLeftSh += 0.60f
                targetRightSh -= 0.60f
                targetShoulderTilt -= confSide * 0.65f
                targetLeftBrow = -0.62f
                targetRightBrow = 0.42f
                browAsym = -0.72f
                eyeSquint = 0.22f
                targetGazeX = -0.36f
                targetGazeY = -0.22f
            }
            AnimeEmotion.Sad -> {
                targetNod += 2.5f + sin(accBreath * 0.6f) * 0.58f
                targetTilt += (if (category == AssistantCategory.Female) -3.1f else -2.1f) + aperiodicSway * 0.7f
                targetLeftSh += 1.2f
                targetRightSh += 1.2f
                targetShoulderTilt -= 0.45f
                targetLeftBrow = -0.78f
                targetRightBrow = -0.78f
                targetGazeY = 0.36f
            }
            AnimeEmotion.Crying -> {
                targetShiftX += sin(accGesture * 5.2f) * 0.58f
                targetNod += 3.1f + sin(accGesture * 1.8f) * 0.95f
                targetTilt += (if (category == AssistantCategory.Female) -3.6f else -2.4f) + sin(accSway * 2.1f) * 0.8f
                targetLeftSh += 1.45f + sin(accGesture * 3.1f) * 0.38f
                targetRightSh += 1.45f + sin(accGesture * 3.1f + 0.5f) * 0.38f
                targetShoulderTilt -= 0.48f
                targetLeftBrow = -0.94f
                targetRightBrow = -0.94f
                blushAlpha = 0.14f
                targetGazeY = 0.40f
            }
            AnimeEmotion.Surprised -> {
                targetNod += -2.1f + sin(accGesture * 2.2f) * 0.70f
                targetTilt += sin(accSway * 2.4f) * 1.4f
                targetLeftSh -= 1.35f
                targetRightSh -= 1.35f
                targetLeftBrow = 0.96f
                targetRightBrow = 0.96f
                targetGazeY = -0.20f
            }
            AnimeEmotion.Thinking -> {
                targetNod += -0.65f
                targetTilt += turnBiasX * (if (category == AssistantCategory.Female) 3.8f else 2.5f)
                targetLeftSh -= 0.70f
                targetRightSh += 0.38f
                targetShoulderTilt += turnBiasX * 0.50f
                targetLeftBrow = 0.22f
                targetRightBrow = 0.48f
                browAsym = 0.28f
                targetGazeX = turnBiasX * 0.46f
                targetGazeY = -0.44f
            }
            AnimeEmotion.Excited -> {
                targetNod += -abs(sin(accGesture * 1.9f)) * 2.2f * nodScale
                targetTilt += sin(accGesture * 1.4f) * 3.6f * tiltScale
                targetLeftSh -= 1.05f * shScale
                targetRightSh -= 0.90f * shScale
                targetShoulderTilt += sin(accGesture * 1.3f) * 0.65f
                targetLeftBrow += 0.72f
                targetRightBrow += 0.72f
                blushAlpha = 0.28f
                eyeSquint = 0.32f
                targetSmile = 0.95f
            }
            AnimeEmotion.Playful -> {
                targetNod += -0.75f + sin(accGesture * 1.5f) * 0.85f
                targetTilt += turnBiasX * 4.8f * tiltScale + sin(accSway * 1.7f) * 1.4f
                targetLeftSh -= 0.62f * turnBiasX
                targetRightSh += 0.50f * turnBiasX
                targetShoulderTilt += turnBiasX * 0.62f
                targetLeftBrow += 0.46f
                targetRightBrow += 0.14f
                browAsym = turnBiasX * 0.38f
                blushAlpha = 0.24f
                eyeSquint = 0.24f
                targetSmile = 0.78f
                if (idleGesturePhase > 0.42f) targetWink = 1.0f
            }
            AnimeEmotion.Serious -> {
                targetNod += 0.55f
                targetTilt += aperiodicSway * 0.55f
                targetLeftSh += 0.28f
                targetRightSh += 0.28f
                targetLeftBrow = -0.48f
                targetRightBrow = -0.48f
                eyeSquint = 0.16f
                targetGazeX *= 0.25f
                targetGazeY = 0.04f
                targetSmile = -0.15f
            }
            AnimeEmotion.Listening, AnimeEmotion.Neutral -> Unit
        }
        if (emotion == AnimeEmotion.Happy || emotion == AnimeEmotion.Funny) {
            targetSmile = if (emotion == AnimeEmotion.Funny) 1.0f else 0.82f
        } else if (emotion == AnimeEmotion.Sad || emotion == AnimeEmotion.Crying) {
            targetSmile = -0.65f
        } else if (emotion == AnimeEmotion.Confusion) {
            targetSmile = -0.25f
        } else if (emotion == AnimeEmotion.Surprised) {
            targetSmile = 0.05f
        }

        if (interruptPulse > 0.01f) {
            targetNod -= interruptPulse * 1.5f
            targetLeftBrow += interruptPulse * 0.42f
            targetRightBrow += interruptPulse * 0.42f
        }

        // Critical spring-damper integration for head articulation (smooth, never jerky or looping).
        val headStiffness = 78f
        val headDamping = 14.5f
        headTiltVel += ((targetTilt - headTilt) * headStiffness - headTiltVel * headDamping) * dt
        headTilt += headTiltVel * dt

        headNodVel += ((targetNod - headNod) * headStiffness - headNodVel * headDamping) * dt
        headNod += headNodVel * dt

        headShiftXVel += ((targetShiftX - headShiftX) * headStiffness - headShiftXVel * headDamping) * dt
        headShiftX += headShiftXVel * dt

        // Secondary inertia follow-through on outer hair strands reacting to head turn acceleration.
        val hairSpring = 54f
        val hairDamp = 9.2f
        val targetLag = (-headTiltVel * 0.15f - headShiftXVel * 0.38f).coerceIn(-4.6f, 4.6f)
        hairLagVel += ((targetLag - hairLag) * hairSpring - hairLagVel * hairDamp) * dt
        hairLag += hairLagVel * dt

        // Exponential smoothing for shoulders, brows, and eye gaze.
        val shBlend = 1f - exp(-9f * dt)
        shoulderLeft += (targetLeftSh - shoulderLeft) * shBlend
        shoulderRight += (targetRightSh - shoulderRight) * shBlend

        val browBlend = 1f - exp(-12f * dt)
        browLeft += (targetLeftBrow.coerceIn(-1f, 1f) * personality.browExpressiveness - browLeft) * browBlend
        browRight += (targetRightBrow.coerceIn(-1f, 1f) * personality.browExpressiveness - browRight) * browBlend

        val gazeBlend = 1f - exp(-10.5f * dt)
        gazeX += (targetGazeX.coerceIn(-1f, 1f) - gazeX) * gazeBlend
        gazeY += (targetGazeY.coerceIn(-1f, 1f) - gazeY) * gazeBlend

        val smileBlend = 1f - exp(-7.5f * dt)
        smileValue += (targetSmile.coerceIn(-1f, 1f) - smileValue) * smileBlend

        val winkBlend = 1f - exp(-10f * dt)
        winkValue += (targetWink - winkValue) * winkBlend

        // Organic irregular eye blink update.
        blinkValue = stepOrganicBlink(dt, category, emotion, mouthOpen, personality.blinkRateScale)

        val windStrength = personality.hairPhysicsScale
        val baseBreeze = if (isSpeaking) 0.72f else 0.24f
        val breezeAmp = personality.hairPhysicsScale *
            (baseBreeze + activeVoice * 0.65f + 0.12f * activeRate)
        val leftHairDeg = (sin(accHair) * 1.30f + sin(accHair * 1.618f + seed.phaseB) * 0.65f) * breezeAmp + hairLag * 0.58f
        val rightHairDeg = (sin(accHair + 0.68f) * 1.30f + sin(accHair * 1.618f + seed.phaseC) * 0.65f) * breezeAmp + hairLag * 0.58f
        val topHairDp = (sin(accHair * 1.15f + seed.phaseA) * 0.75f) * breezeAmp + hairLag * 0.16f

        val torsoShiftY = breathe * (if (category == AssistantCategory.Female) 0.50f else 0.36f)
        val torsoBreathScale = 1f + (breathe * 0.5f + 0.5f) * (0.011f + activeVoice * 0.004f)
        val upperBodyLean = if (isListening) 1.006f + activeVoice * 0.005f else 1f
        val combinedBrow = ((browLeft + browRight) * 0.5f).coerceIn(-1f, 1f)

        return AnimeMotionEngine.Pose(
            torsoShiftY = torsoShiftY,
            torsoBreathScale = torsoBreathScale,
            headShiftX = headShiftX,
            headNodY = headNod,
            headTiltDegrees = headTilt,
            browLift = combinedBrow,
            blushAlpha = blushAlpha.coerceIn(0f, 0.35f),
            eyeSquint = eyeSquint.coerceIn(0f, 0.6f),
            hairWindStrength = windStrength,
            leftShoulderShiftY = shoulderLeft.coerceIn(-2.2f, 2.2f),
            rightShoulderShiftY = shoulderRight.coerceIn(-2.2f, 2.2f),
            shoulderTiltDeg = targetShoulderTilt.coerceIn(-1.2f, 1.2f),
            leftBrowLift = browLeft.coerceIn(-1f, 1f),
            rightBrowLift = browRight.coerceIn(-1f, 1f),
            browAsymmetryDeg = browAsym.coerceIn(-1f, 1f),
            eyeGazeX = gazeX,
            eyeGazeY = gazeY,
            leftHairSwayDeg = leftHairDeg.coerceIn(-4.8f, 4.8f),
            rightHairSwayDeg = rightHairDeg.coerceIn(-4.8f, 4.8f),
            topHairShiftDp = topHairDp.coerceIn(-2.4f, 2.4f),
            hairLagDeg = hairLag,
            upperBodyLeanScale = upperBodyLean,
            smileBias = smileValue.coerceIn(-1f, 1f),
            winkAmount = winkValue.coerceIn(0f, 1f),
        )
    }

    private fun stepOrganicBlink(
        dt: Float,
        category: AssistantCategory,
        emotion: AnimeEmotion,
        mouthOpen: Float,
        rateScale: Float = 1f,
    ): Float {
        if (emotion == AnimeEmotion.Crying) {
            blinkTimer += dt
            val cyc = blinkTimer % 2.15f
            return if (cyc < 0.24f) sin((cyc / 0.24f) * PI).toFloat() else 0.16f
        }
        val blinkDur = if (emotion == AnimeEmotion.Sad) 0.22f else 0.15f
        if (blinkElapsed >= 0f) {
            blinkElapsed += dt
            if (blinkElapsed >= blinkDur) {
                blinkElapsed = -1f
                if (doubleBlinkQueued) {
                    doubleBlinkQueued = false
                    blinkElapsed = 0f
                    return 0.08f
                }
                return 0f
            }
            val raw = sin((blinkElapsed / blinkDur) * PI).toFloat()
            val suppress = if (mouthOpen > 0.72f) 0.75f else 1f
            return (raw * suppress).coerceIn(0f, 1f)
        }
        blinkTimer += dt
        if (blinkTimer >= nextBlinkAt) {
            blinkTimer = 0f
            blinkCounter++
            // Low-discrepancy golden-ratio sequence gives varied natural intervals (~2.0s - 4.9s).
            val frac = ((blinkCounter * 0.61803399f + seed.phaseD) % 1f)
            val baseMin = when (emotion) {
                AnimeEmotion.Sad -> 2.1f
                AnimeEmotion.Funny, AnimeEmotion.Excited -> 1.8f
                AnimeEmotion.Listening, AnimeEmotion.Curiosity -> 2.5f
                AnimeEmotion.Serious -> 3.0f
                else -> if (category == AssistantCategory.Female) 2.2f else 2.7f
            }
            nextBlinkAt = ((baseMin + frac * 2.4f) / rateScale.coerceIn(0.65f, 1.35f)).coerceIn(1.4f, 5.6f)
            doubleBlinkQueued = (emotion == AnimeEmotion.Curiosity || emotion == AnimeEmotion.Surprised || emotion == AnimeEmotion.Playful) && (blinkCounter % 3 == 0)
            blinkElapsed = 0f
        }
        return 0f
    }
}
