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
    /** Continuous non-preset 3/4 torso/shoulder turn illusion (`-1f..1f`). */
    val bodyTurnYaw: Float = 0f,
    /** Voice- and mood-reactive dynamic knee bounce groove (`0f..1f`). */
    val bounceEnergy: Float = 0f,
    /** Dynamic improvisational left forearm/wrist gesture lift (`-0.25f..1f`). */
    val handLiftL: Float = 0f,
    /** Dynamic improvisational right forearm/wrist gesture lift (`-0.25f..1f`). */
    val handLiftR: Float = 0f,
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

    // Live unscripted phrase improvisation state (never loops a fixed dance sequence!).
    private var improvTimer = 0.6f + (initialSeed.phaseA % 1.4f)
    private var improvCounter = 0
    private var targetImprovYaw = 0f
    private var targetImprovHandL = 0f
    private var targetImprovHandR = 0f
    private var targetImprovBounce = 0f
    private var smoothBodyYaw = 0f
    private var smoothBounceEnergy = 0f
    private var smoothHandLiftL = 0f
    private var smoothHandLiftR = 0f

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
                // Force fresh gesture phrase right as a new turn begins so replies feel spontaneous.
                improvTimer = 0.05f
            }
            lastTurnSerial = signal.turnSerial
        }

        // Attentive reaction impulse when user interrupts / barges in.
        if (signal.interruptionSerial != lastInterruptionSerial) {
            if (lastInterruptionSerial >= 0) {
                interruptPulse = 1.0f
                momentum *= 0.45f
                improvTimer = 0.05f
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
        val activePitch = when {
            isSpeaking && signal.hasLiveAudio -> signal.speakingPitch
            isListening -> signal.listeningPitch
            else -> 0.5f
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
            idleBeatTimer = 2.1f + h * 2.9f
            idleBeatPulse = 1.0f
            idleWeightDir = if (h2 > 0.5f) 1f else -1f
            idleEnergyBoost = 0.36f + h2 * 0.38f
        }
        idleBeatPulse = (idleBeatPulse - dt * 0.46f).coerceAtLeast(0f)
        val idleWave = sin(idleBeatPulse * PI.toFloat()).coerceIn(0f, 1f)

        // Dynamic improvisational phrase composer: re-rolls asymmetric arms, 3/4 pivot & bounce groove irregularly!
        improvTimer -= dt
        if (improvTimer <= 0f) {
            improvCounter++
            val u1 = ((improvCounter * 0.61803399f + seed.phaseB) % 1f)
            val u2 = ((improvCounter * 0.75487767f + seed.phaseC) % 1f) // plastic constant low-discrepancy
            val u3 = ((improvCounter * 0.56984029f + seed.phaseD) % 1f)
            improvTimer = when {
                isSpeaking && !signal.speakingPaused -> (0.95f + u1 * 1.45f) / activeRate.coerceIn(0.75f, 1.5f)
                isListening -> 1.8f + u1 * 2.0f
                else -> 2.3f + u1 * 2.8f
            }

            val isFemale = category == AssistantCategory.Female
            val moodEnergy = when (emotion) {
                AnimeEmotion.Excited, AnimeEmotion.Funny -> 0.92f
                AnimeEmotion.Happy, AnimeEmotion.Playful -> 0.76f
                AnimeEmotion.Surprised -> 0.68f
                AnimeEmotion.Curiosity, AnimeEmotion.Confusion -> 0.52f
                AnimeEmotion.Thinking -> 0.36f
                AnimeEmotion.Sad, AnimeEmotion.Crying, AnimeEmotion.Serious -> 0.14f
                else -> 0.48f
            }

            // Pick a fresh non-preset upper-body gesture posture adapted to mood, gender & voice level.
            if (isSpeaking && !signal.speakingPaused) {
                val speakBoost = (0.35f + voiceLevel * 0.45f + pulse * 0.20f) * moodEnergy
                targetImprovYaw = (u2 - 0.5f) * 2f * (if (isFemale) 0.78f else 0.58f)
                when {
                    emotion == AnimeEmotion.Sad || emotion == AnimeEmotion.Crying -> {
                        targetImprovHandL = 0.04f
                        targetImprovHandR = 0.04f
                        targetImprovBounce = 0.06f
                    }
                    emotion == AnimeEmotion.Thinking || emotion == AnimeEmotion.Confusion -> {
                        // One arm slightly raised toward chin/chest, other relaxed.
                        if (u3 > 0.5f) {
                            targetImprovHandL = 0.58f * speakBoost
                            targetImprovHandR = 0.08f
                        } else {
                            targetImprovHandL = 0.08f
                            targetImprovHandR = 0.58f * speakBoost
                        }
                        targetImprovBounce = 0.18f
                    }
                    emotion == AnimeEmotion.Happy || emotion == AnimeEmotion.Excited || emotion == AnimeEmotion.Funny || emotion == AnimeEmotion.Playful -> {
                        // Lively expressive alternating or dual playful wrist/forearm lifts & bouncy groove!
                        when ((u3 * 4f).toInt()) {
                            0 -> { // Dual playful cheek/chest lift (like reference anime video)
                                targetImprovHandL = (if (isFemale) 0.86f else 0.56f) * speakBoost
                                targetImprovHandR = (if (isFemale) 0.80f else 0.52f) * speakBoost
                            }
                            1 -> { // Left hand leads bright point/gesture
                                targetImprovHandL = 0.90f * speakBoost
                                targetImprovHandR = 0.22f * speakBoost
                            }
                            2 -> { // Right hand leads bright point/gesture
                                targetImprovHandL = 0.22f * speakBoost
                                targetImprovHandR = 0.90f * speakBoost
                            }
                            else -> { // Open rhythmic swing
                                targetImprovHandL = 0.62f * speakBoost
                                targetImprovHandR = 0.68f * speakBoost
                            }
                        }
                        targetImprovBounce = ((0.52f + activePitch * 0.28f + pulse * 0.25f) * moodEnergy).coerceIn(0.25f, 1.0f)
                    }
                    else -> {
                        // Conversational asymmetric hand explanation.
                        if (u3 > 0.5f) {
                            targetImprovHandL = (0.48f + 0.35f * u1) * speakBoost
                            targetImprovHandR = 0.14f * speakBoost
                        } else {
                            targetImprovHandL = 0.14f * speakBoost
                            targetImprovHandR = (0.48f + 0.35f * u1) * speakBoost
                        }
                        targetImprovBounce = (0.28f + voiceLevel * 0.42f + pulse * 0.18f).coerceIn(0.15f, 0.78f)
                    }
                }
            } else if (isListening) {
                targetImprovYaw = (u2 - 0.5f) * 2f * (if (isFemale) 0.48f else 0.34f)
                val listenPep = 0.22f + voiceLevel * 0.30f
                targetImprovHandL = if (u3 > 0.68f) 0.32f * listenPep else 0.06f
                targetImprovHandR = if (u3 < 0.32f) 0.32f * listenPep else 0.06f
                targetImprovBounce = (0.14f + voiceLevel * 0.24f) * moodEnergy
            } else {
                // Idle waiting: natural relaxed weight-shift, casual 3/4 turn & gentle arm breathing (never frozen straight!).
                targetImprovYaw = (u2 - 0.5f) * 2f * (if (isFemale) 0.44f else 0.30f)
                targetImprovHandL = if (u3 > 0.62f) 0.24f else 0.05f
                targetImprovHandR = if (u3 < 0.38f) 0.24f else 0.05f
                targetImprovBounce = (0.14f + u1 * 0.18f) * moodEnergy
            }
        }

        val targetMomentum = when {
            activeChatAction != null -> 0.88f
            isSpeaking && !signal.speakingPaused -> {
                (0.52f + voiceLevel * 0.30f + pulse * 0.16f).coerceIn(0.42f, 0.94f)
            }
            isListening -> (0.26f + voiceLevel * 0.22f + idleWave * 0.18f).coerceIn(0.22f, 0.60f)
            else -> (0.20f + idleWave * idleEnergyBoost).coerceIn(0.18f, 0.54f)
        }
        val momRate = if (targetMomentum > momentum) 3.8f else 1.9f
        momentum += (targetMomentum - momentum) * (1f - exp(-momRate * dt))

        val motionSuppress = if (activeChatAction != null) 1f else (1f - interruptPulse * 0.55f)
        val energyMix = (momentum * motionSuppress).coerceIn(0f, 1f)

        val motionStyle = activeChatAction?.let { StageActionContext.enforceGenderPolicy(it, category) }
            ?: if (isSpeaking && energyMix >= 0.14f) {
                StageMotionStyle.Poise
            } else {
                StageMotionStyle.Calm
            }

        val paceBoost = 0.82f + activeRate * 0.28f + voiceLevel * 0.20f
        val gaitRate = when (motionStyle) {
            StageMotionStyle.Walk -> 3.8f
            StageMotionStyle.Catwalk -> 3.1f
            StageMotionStyle.HipHop -> 5.4f
            StageMotionStyle.NodYes -> 4.6f
            StageMotionStyle.ShakeNo -> 5.2f
            StageMotionStyle.Wave -> 4.8f
            StageMotionStyle.BendBow -> (PI.toFloat() / actionTotalDuration.coerceAtLeast(1.8f))
            StageMotionStyle.Sit -> 1.8f
            StageMotionStyle.Poise -> (2.05f + smoothBounceEnergy * 1.35f) * paceBoost
            else -> 1.05f + idleWave * 0.45f
        }
        val driftRate = when (motionStyle) {
            StageMotionStyle.Walk, StageMotionStyle.Catwalk -> 1.05f
            StageMotionStyle.HipHop -> 1.4f
            StageMotionStyle.Poise -> 0.46f * paceBoost
            else -> 0.28f
        }
        accBreath = (accBreath + dt * (1.28f + voiceLevel * 0.22f)) % 628.318f
        accDrift = (accDrift + dt * driftRate) % 628.318f
        accGait = (accGait + dt * gaitRate) % 628.318f
        accLean = (accLean + dt * (0.74f + energyMix * 0.42f)) % 628.318f
        accIdle = (accIdle + dt * (0.58f + 0.22f * sin(accDrift * 0.618f))) % 628.318f

        val swayWave = sin(accDrift) * 0.58f + sin(accDrift * 1.618f + seed.phaseC) * 0.28f + cos(accDrift * 2.732f + seed.phaseB) * 0.14f

        // Smooth stage horizontal travel during Walk / Catwalk; firmly grounded elsewhere.
        val targetTravelAmp = when (motionStyle) {
            StageMotionStyle.Walk -> 0.055f
            StageMotionStyle.Catwalk -> 0.068f
            StageMotionStyle.HipHop -> if (category == AssistantCategory.Female) 0.018f else 0.010f
            StageMotionStyle.Poise -> 0.004f + 0.007f * energyMix
            StageMotionStyle.Calm -> 0.003f * idleWave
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
                (0.30f * voiceLevel + 0.58f * energyMix * max(voiceLevel, 0.42f)).coerceIn(0.28f, 0.84f)
            else ->
                (0.16f + 0.32f * idleWave * (0.5f + 0.5f * abs(sin(accIdle * 1.31f)))).coerceIn(0.14f, 0.48f)
        }

        val rawYaw = when (motionStyle) {
            StageMotionStyle.TurnAround -> sin(accGait * 0.85f) * actionEnvelope
            StageMotionStyle.Catwalk, StageMotionStyle.Walk -> sin(accGait) * 0.42f * actionEnvelope
            StageMotionStyle.HipHop -> sin(accGait * 0.5f) * 0.65f * actionEnvelope
            else -> (targetImprovYaw + sin(accDrift * 0.9f) * 0.16f).coerceIn(-1f, 1f)
        }
        val rawBounce = when (motionStyle) {
            StageMotionStyle.HipHop -> 0.88f * actionEnvelope
            StageMotionStyle.Catwalk, StageMotionStyle.Walk -> 0.45f * actionEnvelope
            StageMotionStyle.Sit, StageMotionStyle.BendBow -> 0f
            else -> (targetImprovBounce + pulse * 0.25f).coerceIn(0f, 1f)
        }
        val rawHandL = when (motionStyle) {
            StageMotionStyle.HipHop -> (0.45f + 0.40f * sin(accGait).coerceAtLeast(0f)) * actionEnvelope
            StageMotionStyle.Wave -> 0.15f * actionEnvelope
            else -> (targetImprovHandL + pulse * 0.14f * max(0f, sin(accGait))).coerceIn(-0.25f, 1f)
        }
        val rawHandR = when (motionStyle) {
            StageMotionStyle.Wave -> 0.92f * actionEnvelope
            StageMotionStyle.HipHop -> (0.45f + 0.40f * (-sin(accGait)).coerceAtLeast(0f)) * actionEnvelope
            else -> (targetImprovHandR + pulse * 0.14f * max(0f, -sin(accGait))).coerceIn(-0.25f, 1f)
        }

        val shadowScale = when (motionStyle) {
            StageMotionStyle.Sit -> 1.0f + 0.14f * actionEnvelope
            StageMotionStyle.BendBow -> 1.0f + 0.06f * actionEnvelope
            StageMotionStyle.Walk, StageMotionStyle.Catwalk -> 0.96f + 0.05f * abs(sin(accGait))
            StageMotionStyle.HipHop -> 0.98f + 0.04f * abs(sin(accGait))
            else -> (0.980f + 0.030f * abs(sin(accGait)) * max(energyMix, smoothBounceEnergy)).coerceIn(0.95f, 1.04f)
        }

        val driftBlend = 1f - exp(-5.6f * dt)
        val improvBlend = 1f - exp(-6.8f * dt)
        panX += (rawTargetPanX - panX) * driftBlend
        bgParallaxX += (-rawTargetPanX * 0.32f - bgParallaxX) * (1f - exp(-3.0f * dt))
        intensity += (targetIntensity - intensity) * driftBlend
        smoothBodyYaw += (rawYaw - smoothBodyYaw) * improvBlend
        smoothBounceEnergy += (rawBounce - smoothBounceEnergy) * improvBlend
        smoothHandLiftL += (rawHandL - smoothHandLiftL) * improvBlend
        smoothHandLiftR += (rawHandR - smoothHandLiftR) * improvBlend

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
            bodyTurnYaw = smoothBodyYaw.coerceIn(-1f, 1f),
            bounceEnergy = smoothBounceEnergy.coerceIn(0f, 1f),
            handLiftL = smoothHandLiftL.coerceIn(-0.25f, 1f),
            handLiftR = smoothHandLiftR.coerceIn(-0.25f, 1f),
        )
    }
}
