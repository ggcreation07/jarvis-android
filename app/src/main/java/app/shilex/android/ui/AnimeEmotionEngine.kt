package app.shilex.android.ui

import androidx.compose.ui.graphics.Color
import app.shilex.android.assistant.Phase
import app.shilex.android.data.AssistantCategory
import kotlin.math.cos
import kotlin.math.sin

/** Live anime emotion inferred from Jarvis's active voice/text response and session phase. */
enum class AnimeEmotion(val label: String) {
    Neutral("Normal"),
    Happy("Happy"),
    Funny("Funny"),
    Sad("Sad"),
    Crying("Crying"),
    Surprised("Wow"),
    Thinking("Thinking"),
}

/** Pure Hinglish + Hindi + English classifier mapping assistant replies to expressive anime moods. */
internal object AnimeEmotionDetector {
    private val cryingWords = listOf(
        "crying", "cry", "ro rahi", "ro raha", "rona", "aansu", "tears", "sobbing", "😭", "😿",
    )
    private val sadWords = listOf(
        "sorry", "maaf", "sad", "dukhi", "upset", "hurt", "bura laga", "afsos", "unfortunate",
        "couldn't", "could not", "miss you", "yaad aa", "😔", "😢", "😞", "💔", "🥺",
    )
    private val funnyWords = listOf(
        "haha", "hehe", "hihi", "lol", "lmao", "joke", "mazak", "funny", "hasna", "hasi",
        "comedy", "pagal", "😂", "🤣", "😆", "😜",
    )
    private val surprisedWords = listOf(
        "wow", "omg", "oh!", "arrey", "arre ", "sach me", "really?", "kya baat", "amazing",
        "unbelievable", "😮", "😲", "🤩", "😱", "🔥",
    )
    private val happyWords = listOf(
        "happy", "khush", "awesome", "great", "yay", "congrats", "badhai", "shabash",
        "love", "welcome", "shukriya", "thank", "maza", "nice", "perfect", "😊", "😄", "😁", "🎉", "❤️",
    )

    fun detect(latestReply: String, phase: Phase): AnimeEmotion {
        if (phase == Phase.Connecting) return AnimeEmotion.Thinking
        val text = latestReply.trim().lowercase()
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

/** Pure pose, blink, hair-wind, and side-glow palette engine with distinct Female & Male motions. */
internal object AnimeMotionEngine {
    data class Pose(
        val shiftX: Float,
        val shiftY: Float,
        val scale: Float,
        val tiltDegrees: Float,
        val hairWindStrength: Float,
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
     * Female blinks slightly softer/more often; Sad/Crying slows into emotional soft blinks.
     */
    fun blinkAmount(
        clockSeconds: Float,
        category: AssistantCategory,
        emotion: AnimeEmotion,
        mouthOpen: Float,
    ): Float {
        if (emotion == AnimeEmotion.Crying) {
            // Frequent soft emotional eyelid flutter while crying.
            val cycle = clockSeconds % 2.1f
            return if (cycle < 0.24f) sin((cycle / 0.24f) * Math.PI).toFloat() else 0.15f
        }
        val period = when {
            emotion == AnimeEmotion.Sad -> 3.0f
            emotion == AnimeEmotion.Funny -> 2.4f
            category == AssistantCategory.Female -> 3.4f
            else -> 4.1f
        }
        val phaseInCycle = clockSeconds % period
        val blinkDuration = if (emotion == AnimeEmotion.Sad) 0.24f else 0.16f
        if (phaseInCycle < blinkDuration) {
            // Slightly suppress extreme mid-syllable blink peak for cleaner lip-sync readability.
            val suppress = if (mouthOpen > 0.65f) 0.72f else 1f
            return sin((phaseInCycle / blinkDuration) * Math.PI).toFloat() * suppress
        }
        // Occasional natural double-blink on every second long cycle for lively realism.
        if (category == AssistantCategory.Female && phaseInCycle in 0.28f..0.44f && ((clockSeconds / period).toInt() % 3 == 1)) {
            return sin(((phaseInCycle - 0.28f) / 0.16f) * Math.PI).toFloat()
        }
        return 0f
    }

    /**
     * Horizontal hair-breeze pixel offset for a slice at vertical fraction [rowFraction] in `[0f, 1f]`.
     * Female long flowing hair billows noticeably near the mid-to-lower side strands; Male hair
     * gets a much subtler crisp breeze across the upper tufts.
     */
    fun hairWaveOffsetDp(
        rowFraction: Float,
        clockSeconds: Float,
        category: AssistantCategory,
        emotion: AnimeEmotion,
        voice: Float,
    ): Float {
        val speedBoost = when (emotion) {
            AnimeEmotion.Funny, AnimeEmotion.Surprised -> 1.45f
            AnimeEmotion.Sad, AnimeEmotion.Crying -> 0.55f
            else -> 1f
        }
        if (category == AssistantCategory.Female) {
            // Keep face/eyes centered (minimal shift around 0.20..0.44), billow lower hair strands smoothly.
            val weight = when {
                rowFraction < 0.22f -> 0.18f + (0.22f - rowFraction) * 0.9f
                rowFraction < 0.45f -> 0.12f
                else -> ((rowFraction - 0.42f) / 0.58f).coerceIn(0f, 1f) * 1.1f
            }
            val wave = sin(clockSeconds * 2.15f * speedBoost - rowFraction * 4.4f) * 0.7f +
                sin(clockSeconds * 3.7f * speedBoost - rowFraction * 7.1f + 0.8f) * 0.3f
            val amp = (3.4f + 1.8f * voice) * (if (emotion == AnimeEmotion.Funny) 1.35f else 1f)
            return wave * weight * amp
        } else {
            // Male: crisp subtle breeze near hair tips, steady head/shoulders.
            val weight = if (rowFraction < 0.32f) (1f - rowFraction / 0.32f) * 0.7f else 0.08f
            val wave = sin(clockSeconds * 1.8f * speedBoost - rowFraction * 3.2f)
            return wave * weight * (1.5f + 0.7f * voice)
        }
    }

    /** Distinct Male vs Female head/neck tilt, subtle breathing, and emotion-driven body language (grounded torso). */
    fun pose(
        phase: Phase,
        category: AssistantCategory,
        emotion: AnimeEmotion,
        clockSeconds: Float,
        voice: Float,
        mouthOpen: Float,
    ): Pose {
        val breathe = sin(clockSeconds * if (category == AssistantCategory.Female) 1.85f else 1.45f)
        val slowSway = sin(clockSeconds * 1.0f + 0.5f)
        val isSpeaking = phase == Phase.Speaking

        // Anchor body firmly at bottom center (no floating left-right drift!).
        var shiftX = 0f
        var shiftY = breathe * (if (category == AssistantCategory.Female) 1.6f else 1.2f)
        var scale = 1f + (breathe * 0.5f + 0.5f) * 0.015f
        var tilt = if (category == AssistantCategory.Female) {
            // Subtle graceful neck tilt (gardan hilana).
            slowSway * 1.9f + sin(clockSeconds * 1.9f) * 0.6f
        } else {
            // Calm confident male poise.
            slowSway * 0.9f
        }

        if (isSpeaking) {
            if (category == AssistantCategory.Female) {
                shiftY += sin(clockSeconds * 4.8f) * (1.0f + 1.4f * voice)
                tilt += sin(clockSeconds * 3.3f) * (1.3f + 1.2f * voice)
                scale += 0.010f * mouthOpen + 0.016f * voice
            } else {
                // Confident rhythmic male head nod while talking.
                val nod = (sin(clockSeconds * 4.2f) * 0.5f + 0.5f)
                shiftY += nod * (1.6f + 1.5f * voice)
                tilt += sin(clockSeconds * 2.2f) * (0.8f + 0.7f * voice)
                scale += 0.008f * mouthOpen + 0.012f * voice
            }
        }

        when (emotion) {
            AnimeEmotion.Funny -> {
                shiftY += -kotlin.math.abs(sin(clockSeconds * 7.8f)) * 2.6f
                tilt += sin(clockSeconds * 6.2f) * (if (category == AssistantCategory.Female) 3.2f else 2.0f)
                scale += 0.020f
            }
            AnimeEmotion.Happy -> {
                shiftY += -kotlin.math.abs(sin(clockSeconds * 4.2f)) * 1.8f
                tilt += sin(clockSeconds * 3.0f) * (if (category == AssistantCategory.Female) 2.0f else 1.2f)
                scale += 0.012f
            }
            AnimeEmotion.Sad -> {
                shiftY += 2.8f + sin(clockSeconds * 0.9f) * 0.8f
                tilt += (if (category == AssistantCategory.Female) -3.4f else -2.2f) + sin(clockSeconds * 0.9f) * 0.9f
                scale -= 0.012f
            }
            AnimeEmotion.Crying -> {
                // Subtle crying sniffle tremble + bowed posture while still grounded.
                shiftX += sin(clockSeconds * 21f) * 0.7f
                shiftY += 3.6f + sin(clockSeconds * 6.2f) * 1.1f
                tilt += (if (category == AssistantCategory.Female) -3.9f else -2.6f) + sin(clockSeconds * 2.6f) * 1.1f
                scale -= 0.016f
            }
            AnimeEmotion.Surprised -> {
                shiftY += -2.0f + sin(clockSeconds * 9.0f) * 1.0f
                scale += 0.028f
                tilt += sin(clockSeconds * 4.6f) * 1.4f
            }
            AnimeEmotion.Thinking -> {
                shiftY += -0.8f
                tilt += if (category == AssistantCategory.Female) 3.8f else 2.4f
            }
            AnimeEmotion.Neutral -> Unit
        }

        val windStrength = if (category == AssistantCategory.Female) 1f else 0.45f
        return Pose(shiftX = shiftX, shiftY = shiftY, scale = scale, tiltDegrees = tilt, hairWindStrength = windStrength)
    }
}
