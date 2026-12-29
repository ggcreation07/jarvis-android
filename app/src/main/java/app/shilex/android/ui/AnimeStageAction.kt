package app.shilex.android.ui

import app.shilex.android.assistant.Phase
import app.shilex.android.audio.SpeechSignal
import app.shilex.android.data.AssistantCategory
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin

/** Dynamic full-body human action / posture chosen dynamically from live chat context, voice & gender. */
enum class StageMotionStyle {
    Calm,
    Poise,
    Walk,
    Catwalk,
    NodYes,
    ShakeNo,
    Wave,
    BendBow,
    Sit,
    HipHop,
    TurnAround,
    Groove,
    Hop,
}

/** Frame-by-frame full-body stage motion state driven by chat intent, live voice energy & emotion (always constant 1.0x full-body framing). */
internal data class StageCameraState(
    /** Always `1.0f` on Full-Screen stage — full head-to-toe anime visible with zero zoom in/out. */
    val zoom: Float = FULL_BODY_ZOOM,
    /** Constant `0f` vertical framing offset (no dolly pan zooming). */
    val panYNorm: Float = 0f,
    /** Subtle horizontal stage travel during Walk/Catwalk or gentle sway (`~0f` when Calm). */
    val panXNorm: Float = 0f,
    /** Constant `1.0f` gradient backdrop scale (no dolly zoom). */
    val bgScale: Float = 1.0f,
    /** Subtle light-wash horizontal drift opposing character motion. */
    val bgParallaxXNorm: Float = 0f,
    /** Character vertical bounce offset in normalized viewport height (`0f` when grounded). */
    val characterBobYNorm: Float = 0f,
    /** Whole-body dynamic lean angle in degrees (`0f` keeps frame upright). */
    val characterLeanDeg: Float = 0f,
    /** Continuous phase passed to [AnimeMeshDeformer] & [AnimeFullBodyRig]. */
    val actionPhase: Float = 0f,
    /** Normalized `[0f..1f]` intensity for connected mesh kinematics & expressions. */
    val actionIntensity: Float = 0f,
    /** Active dynamically selected motion style ([StageMotionStyle]). */
    val motionStyle: StageMotionStyle = StageMotionStyle.Calm,
    /** Normalized airborne lift `[0f..0.16f]` during buoyant [StageMotionStyle.Hop] moments. */
    val jumpArcNorm: Float = 0f,
    /** Perspective floor shadow visibility `[0f..1f]` resting beneath both shoes. */
    val shadowAlpha: Float = FULL_BODY_SHADOW_ALPHA,
    /** Perspective floor shadow horizontal scale factor. */
    val shadowScale: Float = 1f,
) {
    companion object {
        const val FULL_BODY_ZOOM = 1.0f
        const val FULL_BODY_SHADOW_ALPHA = 0.86f
        const val DEFAULT_CLOSE_UP_ZOOM = 1.0f
        const val DEFAULT_CLOSE_UP_PAN_Y = 0.0f
        const val MAX_ZOOM_OUT = 1.0f
        const val DEFAULT_BG_CLOSE_SCALE = 1.0f
        const val BG_ZOOM_OUT_SCALE = 1.0f
    }
}

/** Pure JVM-testable gender-aware action resolver driven dynamically by Hindi/Hinglish/Marathi/English chat text. */
internal object StageActionContext {
    private val CATWALK_PHRASES = listOf(
        "catwalk", "cat walk", "cat wak", "catwak", "runway", "ramp walk", "rampwalk",
        "model walk", "fashion walk", "modal walk", "walk like a model", "runway walk",
    )
    private val HIP_HOP_PHRASES = listOf(
        "hip hop", "hiphop", "hip-hop", "kamar hila", "kamar matka", "waist move",
        "kamar", "thumka", "dance", "dancing", "naach", "naacho", "nacho", "nach ",
        "nachke", "nach kar", "groove", "vibe", "party", "bhangra", "boogie", "breakdance",
    )
    private val SIT_PHRASES = listOf(
        "sit down", "neeche baith", "niche baith", "niche beth", "neeche beth",
        "baith ja", "baith jao", "beth ja", "beth jao", "baitho", "betho",
        "take a seat", "squat", "rest karo", "aaram karo", "aram karo",
    )
    private val BOW_PHRASES = listOf(
        "bend down", "niche jhuk", "niche zuk", "neeche jhuk", "neeche zuk",
        "jhuk ja", "jhuk jao", "zuk ja", "zuk jao", "jhuko", "zuko", "jhuk ke",
        "zuk ke", "pranam", "pranaam", "charan sparsh", "thank you", "shukriya",
        "dhanyawad", "maaf karo", "maaf kijiye", "i am sorry", "take a bow",
    )
    private val WAVE_PHRASES = listOf(
        "say hi", "say hello", "wave", "haath hila", "hath hila", "haath se hii",
        "hath se hii", "hath se hi", "haath se hi", "bye bye", "good morning",
        "good evening", "good afternoon", "good night", "namaste", "namaskar",
        "see you", "tata", "kaise ho", "kaisi ho",
    )
    private val WALK_PHRASES = listOf(
        "chal kar", "chalkar", "chal ke", "walk", "walking", "step forward",
        "tahal", "chalo ", "chalte", "aage aao", "idhar aao", "come here",
        "move forward", "insan ki tarah chal",
    )
    private val SHAKE_NO_PHRASES = listOf(
        "shake head", "na bolo", "nahi bolo", "gardan hila ke na", "sar hila ke na",
        "no way", "not possible", "can't do", "cannot do", "nahi kar sakta",
        "nahi kar sakti", "nahi ho sakta", "bilkul nahi", "kabhi nahi", "mana kar",
    )
    private val NOD_YES_PHRASES = listOf(
        "nod yes", "nod head", "ha bolo", "haan bolo", "gardan hila ke ha",
        "sar hila ke ha", "gardan hila", "sar hila", "of course", "theek hai",
        "thik hai", "sahi hai", "pakka", "zaroor", "jarur", "bilkul",
    )
    private val TURN_PHRASES = listOf(
        "turn around", "show back", "peeche ghumo", "piche ghumo", "peeche se dikhao",
        "piche se dikhao", "back dikhao", "back side", "ghum jao", "ghoom jao",
        "360", "spin around", "front back", "poora ghumo",
    )

    private val CATWALK_WORDS = setOf("catwalk", "runway", "rampwalk")
    private val HIP_HOP_WORDS = setOf("hiphop", "dance", "dancing", "naach", "nacho", "naacho", "nach", "groove", "kamar", "thumka", "bhangra")
    private val SIT_WORDS = setOf("sit", "sitting", "baith", "beth", "baitho", "betho", "squat", "seated")
    private val BOW_WORDS = setOf("bow", "bowing", "bend", "bending", "jhuk", "zuk", "jhuko", "zuko", "pranam", "pranaam", "shukriya", "dhanyawad")
    private val WAVE_WORDS = setOf("hi", "hii", "hiii", "hello", "hey", "heyy", "wave", "waving", "bye", "goodbye", "namaste", "namaskar", "tata")
    private val WALK_WORDS = setOf("walk", "walking", "stroll", "chal", "chalo", "tahal")
    private val NO_WORDS = setOf("no", "nope", "nahi", "nai", "never", "galat", "wrong", "disagree")
    private val YES_WORDS = setOf("yes", "yeah", "yup", "haan", "han", "ha", "sure", "ok", "okay", "nod", "agree", "bilkul", "zaroor", "jarur")
    private val TURN_WORDS = setOf("spin", "twirl", "ghumo", "ghoom", "360")

    /**
     * Enforces strict gender separation: female-exclusive actions (such as [StageMotionStyle.Catwalk])
     * NEVER execute on [AssistantCategory.Male] avatars.
     */
    fun enforceGenderPolicy(style: StageMotionStyle, category: AssistantCategory): StageMotionStyle =
        if (category == AssistantCategory.Male && style == StageMotionStyle.Catwalk) {
            StageMotionStyle.Walk
        } else {
            style
        }

    /** Detects a live conversational action from user message + assistant reply with strict gender gating. */
    fun detect(
        latestUserMessage: String,
        latestReply: String = "",
        emotion: AnimeEmotion = AnimeEmotion.Neutral,
        category: AssistantCategory = AssistantCategory.Female,
    ): StageMotionStyle? {
        val userLow = latestUserMessage.trim().lowercase()
        val replyLow = latestReply.trim().lowercase()
        if (userLow.isEmpty() && replyLow.isEmpty()) return null

        // Prioritize explicit user command first, then assistant's live reply cue.
        detectFromText(userLow, category)?.let { return enforceGenderPolicy(it, category) }
        detectFromText(replyLow, category)?.let { return enforceGenderPolicy(it, category) }
        return null
    }

    private fun detectFromText(text: String, category: AssistantCategory): StageMotionStyle? {
        if (text.isBlank()) return null
        val tokens = text.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.toSet()

        if (CATWALK_PHRASES.any { it in text } || tokens.any { it in CATWALK_WORDS }) {
            return if (category == AssistantCategory.Female) StageMotionStyle.Catwalk else StageMotionStyle.Walk
        }
        if (TURN_PHRASES.any { it in text } || tokens.any { it in TURN_WORDS }) {
            return StageMotionStyle.TurnAround
        }
        if (HIP_HOP_PHRASES.any { it in text } || tokens.any { it in HIP_HOP_WORDS }) {
            return StageMotionStyle.HipHop
        }
        if (SIT_PHRASES.any { it in text } || tokens.any { it in SIT_WORDS }) {
            return StageMotionStyle.Sit
        }
        if (BOW_PHRASES.any { it in text } || tokens.any { it in BOW_WORDS }) {
            return StageMotionStyle.BendBow
        }
        if (WALK_PHRASES.any { it in text } || tokens.any { it in WALK_WORDS }) {
            return StageMotionStyle.Walk
        }
        if (WAVE_PHRASES.any { it in text } || tokens.any { it in WAVE_WORDS }) {
            return StageMotionStyle.Wave
        }
        if (SHAKE_NO_PHRASES.any { it in text } || (tokens.size <= 6 && tokens.any { it in NO_WORDS })) {
            return StageMotionStyle.ShakeNo
        }
        if (NOD_YES_PHRASES.any { it in text } || (tokens.size <= 6 && tokens.any { it in YES_WORDS })) {
            return StageMotionStyle.NodYes
        }
        return null
    }

    /** Natural organic hold duration in seconds before crossfading back to alive idle/poise. */
    fun durationFor(style: StageMotionStyle): Float = when (style) {
        StageMotionStyle.TurnAround -> 4.8f
        StageMotionStyle.Catwalk -> 5.0f
        StageMotionStyle.Walk -> 4.4f
        StageMotionStyle.HipHop -> 5.2f
        StageMotionStyle.Sit -> 4.8f
        StageMotionStyle.BendBow -> 3.0f
        StageMotionStyle.Wave -> 3.2f
        StageMotionStyle.NodYes -> 2.4f
        StageMotionStyle.ShakeNo -> 2.4f
        else -> 0f
    }
}

/** Pure JVM-testable context detector retained for compatibility. */
internal object StageZoomContext {
    fun requestsFullBody(
        latestUserMessage: String,
        latestReply: String = "",
        emotion: AnimeEmotion = AnimeEmotion.Neutral,
    ): Boolean = StageActionContext.detect(latestUserMessage, latestReply, emotion) != null
}

/**
 * Dynamic full-screen stage choreographer driving human-like chat-triggered actions and continuous
 * unscripted living micro-motion (never frozen like a statue, never stuck looping a preset dance).
 */
internal class DynamicStageChoreographer(
    initialSeed: MotionSeed = MotionSeed.fromEntropy(System.nanoTime()),
) {
    private var seed: MotionSeed = initialSeed
    private var lastTurnSerial = -1
    private var lastInterruptionSerial = -1
    private var lastUserMsgKey = ""
    private var lastReplyMsgKey = ""
    private var directionSign = initialSeed.tiltSideBias

    private var accBreath = initialSeed.phaseA
    private var accDrift = initialSeed.phaseB
    private var accGait = initialSeed.phaseC
    private var accLean = initialSeed.phaseD
    private var accIdle = initialSeed.phaseB * 0.73f + 1.1f

    // Chat-driven action window: triggers smoothly on new text/intent and settles back to alive Calm/Poise.
    private var activeChatAction: StageMotionStyle? = null
    private var actionTimeRemaining = 0f
    private var actionTotalDuration = 1f
    private var actionElapsed = 0f

    // Unscripted idle micro-shift beats so the character never stands frozen straight while waiting.
    private var idleBeatTimer = 2.0f + (initialSeed.blinkBias - 0.85f) * 3.5f
    private var idleBeatCounter = 0
    private var idleBeatPulse = 0f
    private var idleWeightDir = initialSeed.tiltSideBias
    private var idleEnergyBoost = 0f

    private var momentum = 0f
    private var panX = 0f
    private var bgParallaxX = 0f
    private var intensity = 0f
    private var interruptPulse = 0f
    private var smoothTravelAmp = 0f

    fun step(
        dtSeconds: Float,
        phase: Phase,
        signal: SpeechSignal,
        emotion: AnimeEmotion = AnimeEmotion.Neutral,
        fallbackLevel: Float = 0f,
        fullBodyRequested: Boolean = false,
        category: AssistantCategory = AssistantCategory.Female,
        userMessage: String = "",
        reply: String = "",
    ): StageCameraState {
        val dt = dtSeconds.coerceIn(0.001f, 0.05f)

        // Evolve non-repeating motion phases organically on every new turn.
        if (signal.turnSerial != lastTurnSerial) {
            if (lastTurnSerial >= 0) {
                seed = MotionSeed.fromEntropy(
                    (seed.phaseA * 10_000f).toLong() xor (signal.turnSerial.toLong() * 2654435761L),
                )
                directionSign = if (signal.turnSerial % 2 == 0) -directionSign else seed.tiltSideBias
            }
            lastTurnSerial = signal.turnSerial
        }

        // Attentive reaction impulse when user interrupts / barges in.
        if (signal.interruptionSerial != lastInterruptionSerial) {
            if (lastInterruptionSerial >= 0) {
                interruptPulse = 1.0f
                momentum *= 0.45f
            }
            lastInterruptionSerial = signal.interruptionSerial
        }
        interruptPulse = (interruptPulse - dt * 2.2f).coerceAtLeast(0f)

        // Trigger dynamic chat-based action whenever a new user message or reply arrives.
        val resolvedUser = userMessage.ifBlank { signal.userEmotionHintText }
        val resolvedReply = reply.ifBlank { signal.spokenEmotionHintText }
        val userKey = resolvedUser.trim().lowercase()
        val replyKey = resolvedReply.trim().lowercase()
        if (userKey != lastUserMsgKey || replyKey != lastReplyMsgKey) {
            lastUserMsgKey = userKey
            lastReplyMsgKey = replyKey
            val detected = StageActionContext.detect(
                latestUserMessage = resolvedUser,
                latestReply = resolvedReply,
                emotion = emotion,
                category = category,
            )
            if (detected != null) {
                val gated = StageActionContext.enforceGenderPolicy(detected, category)
                activeChatAction = gated
                actionTotalDuration = StageActionContext.durationFor(gated).coerceAtLeast(2.2f)
                actionTimeRemaining = actionTotalDuration
                actionElapsed = 0f
                // Reset gait smoothly for clean action onset (e.g. wave or bow starts from upright rest).
                accGait = 0f
            }
        }

        if (activeChatAction != null) {
            actionTimeRemaining -= dt
            actionElapsed += dt
            if (actionTimeRemaining <= 0f) {
                activeChatAction = null
                actionTimeRemaining = 0f
                actionElapsed = 0f
            }
        }

        val isSpeaking = phase == Phase.Speaking
        val isListening = phase == Phase.Listening

        val voiceLevel = when {
            isSpeaking && signal.hasLiveAudio -> if (signal.speakingPaused) 0.04f else signal.speakingEnvelope
            isSpeaking -> fallbackLevel.coerceIn(0f, 1f)
            isListening -> max(signal.listeningEnvelope, fallbackLevel * 0.7f).coerceIn(0f, 1f)
            else -> 0f
        }.coerceIn(0f, 1f)

        val activeRate = when {
            isSpeaking && signal.hasLiveAudio -> signal.speakingRate
            isListening -> signal.listeningRate
            else -> 1.0f
        }
        val pulse = if (isSpeaking && !signal.speakingPaused) {
            max(signal.syllablePulse, voiceLevel * 0.55f)
        } else {
            0f
        }

        // Occasional unscripted grounded micro-shift beat while idle/listening (never frozen like a statue!).
        idleBeatTimer -= dt
        if (idleBeatTimer <= 0f) {
            idleBeatCounter++
            val h = ((idleBeatCounter * 0.61803399f + seed.phaseC) % 1f)
            val h2 = ((idleBeatCounter * 0.38196601f + seed.phaseD) % 1f)
            idleBeatTimer = 2.4f + h * 3.4f
            idleBeatPulse = 1.0f
            idleWeightDir = if (h2 > 0.5f) 1f else -1f
            idleEnergyBoost = 0.32f + h2 * 0.34f
        }
        idleBeatPulse = (idleBeatPulse - dt * 0.44f).coerceAtLeast(0f)
        val idleWave = sin(idleBeatPulse * PI.toFloat()).coerceIn(0f, 1f)

        val targetMomentum = when {
            activeChatAction != null -> 0.88f
            isSpeaking && !signal.speakingPaused -> {
                (0.46f + voiceLevel * 0.28f + pulse * 0.14f).coerceIn(0.36f, 0.88f)
            }
            isListening -> (0.22f + voiceLevel * 0.18f + idleWave * 0.16f).coerceIn(0.20f, 0.54f)
            else -> (0.16f + idleWave * idleEnergyBoost).coerceIn(0.14f, 0.48f)
        }
        val momRate = if (targetMomentum > momentum) 3.6f else 1.8f
        momentum += (targetMomentum - momentum) * (1f - exp(-momRate * dt))

        val motionSuppress = if (activeChatAction != null) 1f else (1f - interruptPulse * 0.55f)
        val energyMix = (momentum * motionSuppress).coerceIn(0f, 1f)

        val motionStyle = activeChatAction?.let { StageActionContext.enforceGenderPolicy(it, category) }
            ?: if (isSpeaking && energyMix >= 0.14f) {
                StageMotionStyle.Poise
            } else {
                StageMotionStyle.Calm
            }

        val paceBoost = 0.78f + activeRate * 0.26f + voiceLevel * 0.18f
        val gaitRate = when (motionStyle) {
            StageMotionStyle.Walk -> 3.8f
            StageMotionStyle.Catwalk -> 3.1f
            StageMotionStyle.HipHop -> 5.4f
            StageMotionStyle.NodYes -> 4.6f
            StageMotionStyle.ShakeNo -> 5.2f
            StageMotionStyle.Wave -> 4.8f
            StageMotionStyle.BendBow -> (PI.toFloat() / actionTotalDuration.coerceAtLeast(1.8f))
            StageMotionStyle.Sit -> 1.8f
            StageMotionStyle.Poise -> 1.65f * paceBoost
            else -> 0.92f + idleWave * 0.38f
        }
        val driftRate = when (motionStyle) {
            StageMotionStyle.Walk, StageMotionStyle.Catwalk -> 1.05f
            StageMotionStyle.HipHop -> 1.4f
            StageMotionStyle.Poise -> 0.38f * paceBoost
            else -> 0.24f
        }
        accBreath = (accBreath + dt * (1.28f + voiceLevel * 0.22f)) % 628.318f
        accDrift = (accDrift + dt * driftRate) % 628.318f
        accGait = (accGait + dt * gaitRate) % 628.318f
        accLean = (accLean + dt * (0.74f + energyMix * 0.42f)) % 628.318f
        accIdle = (accIdle + dt * (0.55f + 0.18f * sin(accDrift * 0.618f))) % 628.318f

        val swayWave = sin(accDrift) * 0.58f + sin(accDrift * 1.618f + seed.phaseC) * 0.28f + cos(accDrift * 2.732f + seed.phaseB) * 0.14f

        // Smooth stage horizontal travel during Walk / Catwalk; firmly grounded elsewhere.
        val targetTravelAmp = when (motionStyle) {
            StageMotionStyle.Walk -> 0.055f
            StageMotionStyle.Catwalk -> 0.068f
            StageMotionStyle.HipHop -> if (category == AssistantCategory.Female) 0.018f else 0.010f
            StageMotionStyle.Poise -> 0.003f + 0.006f * energyMix
            StageMotionStyle.Calm -> 0.0025f * idleWave
            else -> 0.0f
        }
        val styleBlend = 1f - exp(-3.8f * dt)
        smoothTravelAmp += (targetTravelAmp - smoothTravelAmp) * styleBlend

        val rawTargetPanX = when (motionStyle) {
            StageMotionStyle.Walk, StageMotionStyle.Catwalk -> directionSign * sin(accDrift * 0.85f) * smoothTravelAmp
            StageMotionStyle.HipHop -> sin(accGait * 0.5f) * smoothTravelAmp
            StageMotionStyle.Poise -> directionSign * swayWave * smoothTravelAmp
            StageMotionStyle.Calm -> idleWeightDir * sin(accIdle) * smoothTravelAmp
            else -> 0f
        }

        // Smooth envelope for chat-triggered actions (fast organic ease-in, graceful ease-out).
        val actionEnvelope = if (activeChatAction != null) {
            val fadeIn = (actionElapsed / 0.35f).coerceIn(0f, 1f)
            val fadeOut = (actionTimeRemaining / 0.55f).coerceIn(0f, 1f)
            val eIn = fadeIn * fadeIn * (3f - 2f * fadeIn)
            val eOut = fadeOut * fadeOut * (3f - 2f * fadeOut)
            minOf(eIn, eOut)
        } else {
            0f
        }

        val targetIntensity = when {
            activeChatAction != null -> (0.20f + 0.78f * actionEnvelope).coerceIn(0.20f, 1.0f)
            motionStyle == StageMotionStyle.Poise ->
                (0.26f * voiceLevel + 0.54f * energyMix * max(voiceLevel, 0.36f)).coerceIn(0.24f, 0.74f)
            else ->
                (0.14f + 0.28f * idleWave * (0.5f + 0.5f * abs(sin(accIdle * 1.31f)))).coerceIn(0.12f, 0.42f)
        }

        val shadowScale = when (motionStyle) {
            StageMotionStyle.Sit -> 1.0f + 0.14f * actionEnvelope
            StageMotionStyle.BendBow -> 1.0f + 0.06f * actionEnvelope
            StageMotionStyle.Walk, StageMotionStyle.Catwalk -> 0.96f + 0.05f * abs(sin(accGait))
            StageMotionStyle.HipHop -> 0.98f + 0.04f * abs(sin(accGait))
            else -> (0.985f + 0.025f * abs(sin(accGait)) * energyMix).coerceIn(0.95f, 1.03f)
        }

        val driftBlend = 1f - exp(-5.6f * dt)
        panX += (rawTargetPanX - panX) * driftBlend
        bgParallaxX += (-rawTargetPanX * 0.32f - bgParallaxX) * (1f - exp(-3.0f * dt))
        intensity += (targetIntensity - intensity) * driftBlend

        return StageCameraState(
            zoom = StageCameraState.FULL_BODY_ZOOM,
            panYNorm = 0f,
            panXNorm = panX,
            bgScale = 1.0f,
            bgParallaxXNorm = bgParallaxX,
            characterBobYNorm = 0f,
            characterLeanDeg = 0f,
            actionPhase = accGait,
            actionIntensity = intensity,
            motionStyle = motionStyle,
            jumpArcNorm = 0f,
            shadowAlpha = StageCameraState.FULL_BODY_SHADOW_ALPHA,
            shadowScale = shadowScale,
        )
    }
}
