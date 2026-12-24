package app.shilex.android.ui

import androidx.compose.ui.graphics.Color
import app.shilex.android.assistant.Phase
import app.shilex.android.data.AssistantCategory
import kotlin.math.abs
import kotlin.math.sin

/** Live anime emotion inferred from conversation turns (user + assistant) and active voice phase. */
enum class AnimeEmotion(val label: String) {
    Neutral("Normal"),
    Listening("Listening"),
    Happy("Happy"),
    Funny("Funny"),
    Sad("Sad"),
    Crying("Crying"),
    Surprised("Wow"),
    Thinking("Thinking"),
}

/**
 * Pure Hinglish + Hindi + English classifier mapping active chat context and session phase to
 * expressive realistic anime moods automatically (no manual Settings toggle needed).
 */
internal object AnimeEmotionDetector {
    private val cryingWords = listOf(
        "crying", "cry", "ro rahi", "ro raha", "rona", "aansu", "tears", "sobbing", "रडू", "रडायला", "अश्रू", "😭", "😿",
    )
    private val sadWords = listOf(
        "sorry", "maaf", "sad", "dukhi", "upset", "hurt", "bura laga", "afsos", "unfortunate",
        "couldn't", "could not", "miss you", "yaad aa", "alone", "akela", "akeli", "वाईट", "दुःख", "माफ करा", "😔", "😢", "😞", "💔", "🥺",
    )
    private val funnyWords = listOf(
        "haha", "hehe", "hihi", "lol", "lmao", "joke", "mazak", "funny", "hasna", "hasi",
        "comedy", "pagal", "chutkula", "हसू", "गमती", "मस्करी", "😂", "🤣", "😆", "😜",
    )
    private val surprisedWords = listOf(
        "wow", "omg", "oh!", "arrey", "arre ", "sach me", "really?", "kya baat", "amazing",
        "unbelievable", "अरे बापरे", "खरंच", "भारी", "😮", "😲", "🤩", "😱", "🔥",
    )
    private val happyWords = listOf(
        "happy", "khush", "awesome", "great", "yay", "congrats", "badhai", "shabash",
        "love", "welcome", "shukriya", "thank", "maza", "nice", "perfect", "good morning",
        "namaste", "hello", "hi ", "राम राम", "मस्त", "छान", "खूप छान", "धन्यवाद", "😊", "😄", "😁", "🎉", "❤️",
    )

    fun detect(
        latestReply: String,
        phase: Phase,
        latestUserMessage: String = "",
    ): AnimeEmotion {
        if (phase == Phase.Connecting) return AnimeEmotion.Thinking
        if (phase == Phase.Listening) {
            // While actively listening, show attentive Listening posture unless recent chat carries strong emotion.
            val userMood = classifyText(latestUserMessage)
            return if (userMood != AnimeEmotion.Neutral) userMood else AnimeEmotion.Listening
        }
        val replyMood = classifyText(latestReply)
        if (replyMood != AnimeEmotion.Neutral) return replyMood
        val userMood = classifyText(latestUserMessage)
        if (userMood != AnimeEmotion.Neutral && phase == Phase.Speaking) return userMood
        return AnimeEmotion.Neutral
    }

    private fun classifyText(raw: String): AnimeEmotion {
        val text = raw.trim().lowercase()
        if (text.isEmpty()) return AnimeEmotion.Neutral
        return when {
            cryingWords.any { it in text } -> AnimeEmotion.Crying
            sadWords.any { it in text } -> AnimeEmotion.Sad
            funnyWords.any { it in text } -> AnimeEmotion.Funny
            surprisedWords.any { it in text } -> AnimeEmotion.Surprised
            happyWords.any { it in text } -> AnimeEmotion.Happy
            else -> AnimeEmotion.Neutral
        }
    }
}

/** Pure pose, blink, hair-wind, facial expression, and lightweight side-glow engine. */
internal object AnimeMotionEngine {
    /**
     * Partitioned split-rig pose (ZERO duplicate overlapping body copies):
     * - [torsoShiftY], [torsoBreathScale]: subtle chest breathing anchored at the collar/bottom
     * - [leftShoulderShiftY], [rightShoulderShiftY]: independent subtle left/right shoulder breathing & reaction
     * - [headTiltDegrees], [headNodY], [headShiftX]: independent head articulation around the neck joint
     * - [browLift], [blushAlpha], [eyeSquint]: realistic facial expression drivers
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
        AnimeEmotion.Funny -> GlowPalette(Color(0xFFFF9AD5), Color(0xFFFACC15))
        AnimeEmotion.Happy -> GlowPalette(Color(0xFFFF8EC7), Color(0xFFFB923C))
        AnimeEmotion.Sad -> GlowPalette(Color(0xFF60A5FA), Color(0xFF64748B))
        AnimeEmotion.Crying -> GlowPalette(Color(0xFF38BDF8), Color(0xFF4F46E5))
        AnimeEmotion.Surprised -> GlowPalette(Color(0xFFFBBF24), Color(0xFFEC4899))
        AnimeEmotion.Thinking -> GlowPalette(Color(0xFF22D3EE), Color(0xFF818CF8))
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
     * Female blinks slightly softer/more often; Listening maintains slightly longer attentive gaze; Sad/Crying slows into emotional soft blinks.
     */
    fun blinkAmount(
        clockSeconds: Float,
        category: AssistantCategory,
        emotion: AnimeEmotion,
        mouthOpen: Float,
    ): Float {
        if (emotion == AnimeEmotion.Crying) {
            val cycle = clockSeconds % 2.1f
            return if (cycle < 0.24f) sin((cycle / 0.24f) * Math.PI).toFloat() else 0.16f
        }
        val period = when {
            emotion == AnimeEmotion.Sad -> 3.0f
            emotion == AnimeEmotion.Funny -> 2.3f
            emotion == AnimeEmotion.Listening -> 4.3f
            category == AssistantCategory.Female -> 3.4f
            else -> 4.1f
        }
        val phaseInCycle = clockSeconds % period
        val blinkDuration = if (emotion == AnimeEmotion.Sad) 0.24f else 0.16f
        if (phaseInCycle < blinkDuration) {
            val suppress = if (mouthOpen > 0.65f) 0.72f else 1f
            return sin((phaseInCycle / blinkDuration) * Math.PI).toFloat() * suppress
        }
        if (category == AssistantCategory.Female && phaseInCycle in 0.28f..0.44f && ((clockSeconds / period).toInt() % 3 == 1)) {
            return sin(((phaseInCycle - 0.28f) / 0.16f) * Math.PI).toFloat()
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

    /**
     * Realistic split-rig articulation:
     * - Torso/shoulders stay anchored on screen with only gentle breathing (`torsoBreathScale`, `torsoShiftY`).
     * - Head + neck articulate independently around the collar pivot for realistic nodding, attentive
     *   listening tilt, joyful bounce, and emotional posture — never wobbling the entire body as one block.
     */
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

        // Anchored torso & shoulders: tiny lifelike chest breathing ONLY, zero horizontal slide or body rock!
        val torsoShiftY = breathe * (if (category == AssistantCategory.Female) 0.50f else 0.36f)
        val torsoBreathScale = 1f + (breathe * 0.5f + 0.5f) * 0.012f

        // Independent left & right shoulder articulation (subtle phase-offset breathing + reaction lift/drop).
        val leftBreath = sin(clockSeconds * (if (category == AssistantCategory.Female) 1.85f else 1.45f) + 0.35f)
        val rightBreath = sin(clockSeconds * (if (category == AssistantCategory.Female) 1.85f else 1.45f) - 0.35f)
        var leftShoulderShiftY = leftBreath * (if (category == AssistantCategory.Female) 0.85f else 0.65f)
        var rightShoulderShiftY = rightBreath * (if (category == AssistantCategory.Female) 0.85f else 0.65f)
        var shoulderTiltDeg = slowSway * 0.35f

        // Independent head + neck articulation.
        var headShiftX = 0f
        var headNodY = breathe * (if (category == AssistantCategory.Female) 1.4f else 1.0f)
        var headTilt = if (category == AssistantCategory.Female) {
            slowSway * 1.8f + sin(clockSeconds * 1.8f) * 0.55f
        } else {
            slowSway * 0.9f
        }
        var browLift = 0f
        var blushAlpha = 0f
        var eyeSquint = 0f

        if (isListening) {
            // Attentive listener behavior: gentle inquisitive head tilt + responsive micro-nods when user speaks!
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

        when (emotion) {
            AnimeEmotion.Funny -> {
                headNodY += -abs(sin(clockSeconds * 7.6f)) * 2.3f
                headTilt += sin(clockSeconds * 5.8f) * (if (category == AssistantCategory.Female) 3.1f else 2.0f)
                leftShoulderShiftY += -abs(sin(clockSeconds * 6.8f)) * 1.1f
                rightShoulderShiftY += -abs(sin(clockSeconds * 6.8f + 0.8f)) * 1.1f
                shoulderTiltDeg += sin(clockSeconds * 4.4f) * 0.65f
                browLift += 0.55f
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
                blushAlpha = 0.22f
                eyeSquint = 0.22f
            }
            AnimeEmotion.Sad -> {
                headNodY += 2.6f + sin(clockSeconds * 0.9f) * 0.6f
                headTilt += (if (category == AssistantCategory.Female) -3.2f else -2.1f) + sin(clockSeconds * 0.9f) * 0.8f
                leftShoulderShiftY += 1.2f
                rightShoulderShiftY += 1.2f
                shoulderTiltDeg -= 0.4f
                browLift = -0.75f
            }
            AnimeEmotion.Crying -> {
                headShiftX += sin(clockSeconds * 20f) * 0.65f
                headNodY += 3.2f + sin(clockSeconds * 5.8f) * 1.0f
                headTilt += (if (category == AssistantCategory.Female) -3.6f else -2.4f) + sin(clockSeconds * 2.5f) * 0.9f
                leftShoulderShiftY += 1.5f + sin(clockSeconds * 11f) * 0.4f
                rightShoulderShiftY += 1.5f + sin(clockSeconds * 11f + 0.5f) * 0.4f
                shoulderTiltDeg -= 0.45f
                browLift = -0.95f
                blushAlpha = 0.14f
            }
            AnimeEmotion.Surprised -> {
                headNodY += -1.9f + sin(clockSeconds * 8.5f) * 0.8f
                headTilt += sin(clockSeconds * 4.4f) * 1.3f
                leftShoulderShiftY -= 1.35f
                rightShoulderShiftY -= 1.35f
                browLift = 0.95f
            }
            AnimeEmotion.Thinking -> {
                headNodY += -0.6f
                headTilt += if (category == AssistantCategory.Female) 3.6f else 2.4f
                leftShoulderShiftY -= 0.7f
                rightShoulderShiftY += 0.35f
                shoulderTiltDeg += 0.5f
                browLift = 0.25f
            }
            AnimeEmotion.Listening, AnimeEmotion.Neutral -> Unit
        }

        val windStrength = if (category == AssistantCategory.Female) 1f else 0.45f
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
        )
    }
}
