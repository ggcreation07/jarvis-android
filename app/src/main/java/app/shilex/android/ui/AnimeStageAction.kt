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
    /** Left arm inward cheek/chest pull (`+`) vs wide open spread (`-`). */
    val armInwardL: Float = 0f,
    /** Right arm inward cheek/chest pull (`+`) vs wide open spread (`-`). */
    val armInwardR: Float = 0f,
    /** Outer hand/cuff wrist & finger micro-articulation flutter (`0f..1f`). */
    val fingerFlutter: Float = 0f,
    /** Playful side lean / weight transfer (`-1f..1f`). */
    val bodyLeanX: Float = 0f,
    /** Forward attentive lean/dip (`+`) vs excited chest lift (`-`). */
    val bodyLeanY: Float = 0f,
    /** Asymmetric left shoulder pop (`-1f..1f`). */
    val shoulderPopL: Float = 0f,
    /** Asymmetric right shoulder pop (`-1f..1f`). */
    val shoulderPopR: Float = 0f,
    /** Smooth seated rest blend (`0f..1f`). */
    val sitBlend: Float = 0f,
    /** Live inferred conversational tone. */
    val conversationMode: ConversationMode = ConversationMode.Casual,
    /** Active left arm gesture family. */
    val armGestureL: ArmGesture = ArmGesture.Relaxed,
    /** Active right arm gesture family. */
    val armGestureR: ArmGesture = ArmGesture.Relaxed,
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
    private val HOP_PHRASES = listOf(
        "jump up", "jump karo", "kood jao", "koodo", "uchhal", "uchal", "hop around", "do a hop",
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
    private val HOP_WORDS = setOf("jump", "jumping", "hop", "hopping", "kood", "uchhal", "uchal")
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
        if (HOP_PHRASES.any { it in text } || tokens.any { it in HOP_WORDS }) {
            return StageMotionStyle.Hop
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
        StageMotionStyle.Groove -> 3.6f
        StageMotionStyle.Hop -> 1.15f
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
 * Dynamic full-screen stage choreographer driving human-like conversation-context actions and
 * continuous unscripted living full-body motion via [AnimeDecisionEngine] (never frozen like a
 * statue, never stuck looping a preset dance, tailored individually per character).
 */
internal class DynamicStageChoreographer(
    initialSeed: MotionSeed = MotionSeed.fromEntropy(System.nanoTime()),
) {
    private val decisionEngine = AnimeDecisionEngine(initialSeed)
    private var seed: MotionSeed = initialSeed
    private var lastTurnSerial = -1
    private var lastInterruptionSerial = -1
    private var lastAiIntentSerial = -1
    private var lastUserMsgKey = ""
    private var lastReplyMsgKey = ""
    private var directionSign = initialSeed.tiltSideBias

    private var accBreath = initialSeed.phaseA
    private var accDrift = initialSeed.phaseB
    private var accGait = initialSeed.phaseC
    private var accLean = initialSeed.phaseD
    private var accIdle = initialSeed.phaseB * 0.73f + 1.1f

    // Chat-driven / AI-suggested action window: eases in smoothly and settles gracefully back to alive Calm/Poise.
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

    // Live AI/conversation-driven full-body phrase state (critically smoothed, never loops!).
    private var decisionTimer = 0.25f
    private var decisionTurnStep = 0
    private var activeDecision: AnimationDecision? = null

    private var smoothBodyYaw = 0f
    private var smoothBounceEnergy = 0f
    private var smoothHandLiftL = 0f
    private var smoothHandLiftR = 0f
    private var smoothArmInL = 0f
    private var smoothArmInR = 0f
    private var smoothFlutter = 0f
    private var smoothLeanX = 0f
    private var smoothLeanY = 0f
    private var smoothPopL = 0f
    private var smoothPopR = 0f
    private var smoothSitBlend = 0f
    private var smoothJumpArc = 0f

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
        spec: AnimeCharacterSpec? = null,
    ): StageCameraState {
        val dt = dtSeconds.coerceIn(0.001f, 0.05f)
        val resolvedSpec = spec ?: AnimeCharacterCatalog.resolve(category, null)
        val personality = AnimePersonalityProfile.forSpec(resolvedSpec)

        val resolvedUser = userMessage.ifBlank { signal.userEmotionHintText }
        val resolvedReply = reply.ifBlank { signal.spokenEmotionHintText }
        val userKey = resolvedUser.trim().lowercase()
        val replyKey = resolvedReply.trim().lowercase()

        var forceDecisionNow = false
        if (signal.turnSerial != lastTurnSerial) {
            if (lastTurnSerial >= 0) {
                seed = MotionSeed.fromEntropy(
                    (seed.phaseA * 10_000f).toLong() xor (signal.turnSerial.toLong() * 2654435761L),
                )
                directionSign = if (signal.turnSerial % 2 == 0) -directionSign else seed.tiltSideBias
                forceDecisionNow = true
            }
            lastTurnSerial = signal.turnSerial
        }

        val ai = signal.avatarAiIntent
        if (ai != null && ai.serial != lastAiIntentSerial) {
            lastAiIntentSerial = ai.serial
            forceDecisionNow = true
        }

        // Attentive reaction impulse when user interrupts / barges in.
        if (signal.interruptionSerial != lastInterruptionSerial) {
            if (lastInterruptionSerial >= 0) {
                interruptPulse = 1.0f
                momentum *= 0.45f
                forceDecisionNow = true
            }
            lastInterruptionSerial = signal.interruptionSerial
        }
        interruptPulse = (interruptPulse - dt * 2.2f).coerceAtLeast(0f)

        // Trigger explicit or contextual chat action whenever a new user message or reply arrives.
        val textChanged = (userKey != lastUserMsgKey || replyKey != lastReplyMsgKey)
        if (textChanged) {
            lastUserMsgKey = userKey
            lastReplyMsgKey = replyKey
            forceDecisionNow = true
            val detected = StageActionContext.detect(
                latestUserMessage = resolvedUser,
                latestReply = resolvedReply,
                emotion = emotion,
                category = category,
            )
            if (detected != null) {
                activateStyle(detected, category)
            }
        }

        // Ask the Universal Animation Decision Engine to refresh continuously from context & history.
        decisionTimer -= dt
        val isSpeaking = phase == Phase.Speaking
        val isListening = phase == Phase.Listening
        if (forceDecisionNow || decisionTimer <= 0f || activeDecision == null) {
            decisionTurnStep++
            val decision = decisionEngine.decide(
                phase = phase,
                spec = resolvedSpec,
                emotion = emotion,
                signal = signal,
                userMessage = resolvedUser,
                reply = resolvedReply,
                forceNovelty = forceDecisionNow,
            )
            activeDecision = decision
            val rateNow = if (isSpeaking && signal.hasLiveAudio) signal.speakingRate else 1.0f
            decisionTimer = decisionEngine.nextPhraseIntervalSeconds(
                phase = phase,
                mode = decision.conversationMode,
                speechRate = rateNow,
                personality = personality,
                turnStep = decisionTurnStep,
            )

            // Let AI intent / playful excitement organically trigger a buoyant hop or brief groove/sit.
            if (activeChatAction == null && decision.recommendedStyle != null) {
                val style = decision.recommendedStyle
                val allowAutoAction = when {
                    ai != null && ai.stance.isNotBlank() -> true
                    style == StageMotionStyle.Hop && decision.triggerHop -> true
                    style == StageMotionStyle.Sit && decision.preferSitRest -> true
                    style == StageMotionStyle.Wave && (decision.conversationMode == ConversationMode.Greeting || decision.conversationMode == ConversationMode.Farewell) -> true
                    style == StageMotionStyle.Groove && isSpeaking -> true
                    else -> false
                }
                if (allowAutoAction) {
                    activateStyle(style, category)
                }
            } else if (activeChatAction != null && ai != null && ai.stance.isNotBlank() && forceDecisionNow) {
                decision.recommendedStyle?.let { activateStyle(it, category) }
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

        val dec = activeDecision!!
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

        // Occasional unscripted grounded micro-shift beat while idle/listening (never frozen straight!).
        idleBeatTimer -= dt
        if (idleBeatTimer <= 0f) {
            idleBeatCounter++
            val h = ((idleBeatCounter * 0.61803399f + seed.phaseC) % 1f)
            val h2 = ((idleBeatCounter * 0.38196601f + seed.phaseD) % 1f)
            idleBeatTimer = 2.0f + h * 2.6f
            idleBeatPulse = 1.0f
            idleWeightDir = if (h2 > 0.5f) 1f else -1f
            idleEnergyBoost = (0.34f + h2 * 0.36f) * personality.energyLevel.coerceIn(0.8f, 1.15f)
        }
        idleBeatPulse = (idleBeatPulse - dt * 0.46f).coerceAtLeast(0f)
        val idleWave = sin(idleBeatPulse * PI.toFloat()).coerceIn(0f, 1f)

        val targetMomentum = when {
            activeChatAction != null -> 0.88f
            isSpeaking && !signal.speakingPaused ->
                (0.50f + voiceLevel * 0.30f + pulse * 0.16f) * dec.energyScale.coerceIn(0.55f, 1.15f)
            isListening -> (0.28f + voiceLevel * 0.22f + idleWave * 0.18f).coerceIn(0.22f, 0.62f)
            else -> (0.22f + idleWave * idleEnergyBoost).coerceIn(0.18f, 0.56f)
        }.coerceIn(0.16f, 0.96f)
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

        val tempo = personality.gestureTempo.coerceIn(0.8f, 1.25f)
        val paceBoost = (0.82f + activeRate * 0.26f + voiceLevel * 0.20f) * tempo
        val gaitRate = when (motionStyle) {
            StageMotionStyle.Walk -> 3.8f * tempo
            StageMotionStyle.Catwalk -> 3.1f * tempo
            StageMotionStyle.HipHop -> 5.4f * tempo
            StageMotionStyle.Groove -> 4.2f * tempo
            StageMotionStyle.Hop -> (PI.toFloat() / actionTotalDuration.coerceAtLeast(0.85f))
            StageMotionStyle.NodYes -> 4.6f
            StageMotionStyle.ShakeNo -> 5.2f
            StageMotionStyle.Wave -> 4.8f
            StageMotionStyle.BendBow -> (PI.toFloat() / actionTotalDuration.coerceAtLeast(1.8f))
            StageMotionStyle.Sit -> 1.8f
            StageMotionStyle.Poise -> (2.05f + smoothBounceEnergy * 1.45f) * paceBoost
            else -> (1.05f + idleWave * 0.45f) * tempo
        }
        val driftRate = when (motionStyle) {
            StageMotionStyle.Walk, StageMotionStyle.Catwalk -> 1.05f * tempo
            StageMotionStyle.HipHop -> 1.4f * tempo
            StageMotionStyle.Groove -> 1.15f * tempo
            StageMotionStyle.Poise -> 0.46f * paceBoost
            else -> 0.28f * tempo
        }
        accBreath = (accBreath + dt * (1.28f + voiceLevel * 0.22f)) % 628.318f
        accDrift = (accDrift + dt * driftRate) % 628.318f
        accGait = (accGait + dt * gaitRate) % 628.318f
        accLean = (accLean + dt * (0.74f + energyMix * 0.42f)) % 628.318f
        accIdle = (accIdle + dt * (0.58f + 0.22f * sin(accDrift * 0.618f))) % 628.318f

        val swayWave = sin(accDrift) * 0.58f + sin(accDrift * 1.618f + seed.phaseC) * 0.28f + cos(accDrift * 2.732f + seed.phaseB) * 0.14f

        val targetTravelAmp = when (motionStyle) {
            StageMotionStyle.Walk -> 0.055f
            StageMotionStyle.Catwalk -> 0.068f
            StageMotionStyle.HipHop -> if (category == AssistantCategory.Female) 0.018f else 0.010f
            StageMotionStyle.Groove -> if (category == AssistantCategory.Female) 0.014f else 0.008f
            StageMotionStyle.Poise -> 0.005f + 0.009f * energyMix
            StageMotionStyle.Calm -> 0.003f * idleWave
            else -> 0.0f
        }
        val styleBlend = 1f - exp(-3.8f * dt)
        smoothTravelAmp += (targetTravelAmp - smoothTravelAmp) * styleBlend

        val rawTargetPanX = when (motionStyle) {
            StageMotionStyle.Walk, StageMotionStyle.Catwalk -> directionSign * sin(accDrift * 0.85f) * smoothTravelAmp
            StageMotionStyle.HipHop, StageMotionStyle.Groove -> sin(accGait * 0.5f) * smoothTravelAmp
            StageMotionStyle.Poise -> directionSign * swayWave * smoothTravelAmp
            StageMotionStyle.Calm -> idleWeightDir * sin(accIdle) * smoothTravelAmp
            else -> 0f
        }

        val actionEnvelope = if (activeChatAction != null) {
            val fadeIn = (actionElapsed / 0.28f).coerceIn(0f, 1f)
            val fadeOut = (actionTimeRemaining / 0.48f).coerceIn(0f, 1f)
            val eIn = fadeIn * fadeIn * (3f - 2f * fadeIn)
            val eOut = fadeOut * fadeOut * (3f - 2f * fadeOut)
            minOf(eIn, eOut)
        } else {
            0f
        }

        // Genuine buoyant parabolic hop arc during Hop (lifts character cleanly while floor shadow shrinks!).
        val rawJumpArc = if (motionStyle == StageMotionStyle.Hop && activeChatAction != null) {
            val u = (actionElapsed / actionTotalDuration.coerceAtLeast(0.75f)).coerceIn(0f, 1f)
            val parabola = (4f * u * (1f - u)).coerceIn(0f, 1f)
            parabola * (0.048f + 0.022f * personality.hopAffinity)
        } else {
            0f
        }

        val targetIntensity = when {
            activeChatAction != null -> (0.24f + 0.76f * actionEnvelope).coerceIn(0.24f, 1.0f)
            motionStyle == StageMotionStyle.Poise ->
                (0.30f * voiceLevel + 0.58f * energyMix * max(voiceLevel, 0.44f)).coerceIn(0.28f, 0.88f)
            else ->
                (0.18f + 0.34f * idleWave * (0.5f + 0.5f * abs(sin(accIdle * 1.31f)))).coerceIn(0.16f, 0.52f)
        }

        val rawYaw = when (motionStyle) {
            StageMotionStyle.TurnAround -> sin(accGait * 0.85f) * actionEnvelope
            StageMotionStyle.Catwalk, StageMotionStyle.Walk -> sin(accGait) * 0.44f * actionEnvelope
            StageMotionStyle.HipHop -> sin(accGait * 0.5f) * 0.65f * actionEnvelope
            StageMotionStyle.Groove -> sin(accGait * 0.5f) * 0.52f * actionEnvelope
            else -> (dec.bodyTurnYaw + sin(accDrift * 0.9f) * 0.14f).coerceIn(-1f, 1f)
        }
        val rawBounce = when (motionStyle) {
            StageMotionStyle.HipHop -> 0.90f * actionEnvelope
            StageMotionStyle.Groove -> 0.72f * actionEnvelope
            StageMotionStyle.Hop -> 0.82f * actionEnvelope
            StageMotionStyle.Catwalk, StageMotionStyle.Walk -> 0.45f * actionEnvelope
            StageMotionStyle.Sit, StageMotionStyle.BendBow -> 0f
            else -> (dec.bounceEnergy + pulse * 0.22f).coerceIn(0f, 1f)
        }
        val rawHandL = when (motionStyle) {
            StageMotionStyle.HipHop -> (0.45f + 0.42f * sin(accGait).coerceAtLeast(0f)) * actionEnvelope
            StageMotionStyle.Hop -> (0.78f * actionEnvelope).coerceIn(0f, 1f)
            StageMotionStyle.Wave -> 0.16f * actionEnvelope
            else -> (dec.armLiftL + pulse * 0.12f * max(0f, sin(accGait))).coerceIn(-0.25f, 1f)
        }
        val rawHandR = when (motionStyle) {
            StageMotionStyle.Wave -> 0.94f * actionEnvelope
            StageMotionStyle.Hop -> (0.82f * actionEnvelope).coerceIn(0f, 1f)
            StageMotionStyle.HipHop -> (0.45f + 0.42f * (-sin(accGait)).coerceAtLeast(0f)) * actionEnvelope
            else -> (dec.armLiftR + pulse * 0.12f * max(0f, -sin(accGait))).coerceIn(-0.25f, 1f)
        }
        val rawInL = if (motionStyle == StageMotionStyle.Hop) -0.22f * actionEnvelope else dec.armInwardL
        val rawInR = if (motionStyle == StageMotionStyle.Hop) -0.22f * actionEnvelope else dec.armInwardR
        val rawFlutter = if (motionStyle == StageMotionStyle.Wave || motionStyle == StageMotionStyle.Hop) {
            (0.88f * actionEnvelope).coerceIn(0f, 1f)
        } else {
            dec.fingerFlutter
        }
        val rawLeanX = when (motionStyle) {
            StageMotionStyle.HipHop, StageMotionStyle.Groove -> sin(accGait * 0.5f) * 0.35f * actionEnvelope
            else -> dec.bodyLeanX
        }
        val rawLeanY = when (motionStyle) {
            StageMotionStyle.BendBow -> 0.85f * actionEnvelope
            StageMotionStyle.Hop -> -0.28f * actionEnvelope
            else -> dec.bodyLeanY
        }
        val rawSitBlend = if (motionStyle == StageMotionStyle.Sit) actionEnvelope else 0f

        val driftBlend = 1f - exp(-5.6f * dt)
        val improvBlend = 1f - exp(-6.6f * dt)
        val hopBlend = 1f - exp(-16f * dt)
        panX += (rawTargetPanX - panX) * driftBlend
        bgParallaxX += (-rawTargetPanX * 0.32f - bgParallaxX) * (1f - exp(-3.0f * dt))
        intensity += (targetIntensity - intensity) * driftBlend
        smoothBodyYaw += (rawYaw - smoothBodyYaw) * improvBlend
        smoothBounceEnergy += (rawBounce - smoothBounceEnergy) * improvBlend
        smoothHandLiftL += (rawHandL - smoothHandLiftL) * improvBlend
        smoothHandLiftR += (rawHandR - smoothHandLiftR) * improvBlend
        smoothArmInL += (rawInL - smoothArmInL) * improvBlend
        smoothArmInR += (rawInR - smoothArmInR) * improvBlend
        smoothFlutter += (rawFlutter - smoothFlutter) * improvBlend
        smoothLeanX += (rawLeanX - smoothLeanX) * improvBlend
        smoothLeanY += (rawLeanY - smoothLeanY) * improvBlend
        smoothPopL += (dec.shoulderPopL - smoothPopL) * improvBlend
        smoothPopR += (dec.shoulderPopR - smoothPopR) * improvBlend
        smoothSitBlend += (rawSitBlend - smoothSitBlend) * driftBlend
        smoothJumpArc += (rawJumpArc - smoothJumpArc) * hopBlend

        // Sync perspective floor shadow with grounded contact, sitting spread, and airborne hop shrink/soften!
        val hopShrink = (smoothJumpArc / 0.07f).coerceIn(0f, 1f)
        val shadowScale = when (motionStyle) {
            StageMotionStyle.Sit -> 1.0f + 0.14f * actionEnvelope
            StageMotionStyle.BendBow -> 1.0f + 0.06f * actionEnvelope
            StageMotionStyle.Walk, StageMotionStyle.Catwalk -> 0.96f + 0.05f * abs(sin(accGait))
            StageMotionStyle.HipHop, StageMotionStyle.Groove -> 0.98f + 0.04f * abs(sin(accGait))
            else -> (0.980f + 0.030f * abs(sin(accGait)) * max(energyMix, smoothBounceEnergy)).coerceIn(0.95f, 1.04f)
        } * (1f - hopShrink * 0.28f)
        val shadowAlpha = (StageCameraState.FULL_BODY_SHADOW_ALPHA * (1f - hopShrink * 0.44f)).coerceIn(0.32f, 0.92f)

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
            jumpArcNorm = smoothJumpArc.coerceIn(0f, 0.10f),
            shadowAlpha = shadowAlpha,
            shadowScale = shadowScale,
            bodyTurnYaw = smoothBodyYaw.coerceIn(-1f, 1f),
            bounceEnergy = smoothBounceEnergy.coerceIn(0f, 1f),
            handLiftL = smoothHandLiftL.coerceIn(-0.25f, 1f),
            handLiftR = smoothHandLiftR.coerceIn(-0.25f, 1f),
            armInwardL = smoothArmInL.coerceIn(-0.35f, 1f),
            armInwardR = smoothArmInR.coerceIn(-0.35f, 1f),
            fingerFlutter = smoothFlutter.coerceIn(0f, 1f),
            bodyLeanX = smoothLeanX.coerceIn(-1f, 1f),
            bodyLeanY = smoothLeanY.coerceIn(-0.5f, 1f),
            shoulderPopL = smoothPopL.coerceIn(-1f, 1f),
            shoulderPopR = smoothPopR.coerceIn(-1f, 1f),
            sitBlend = smoothSitBlend.coerceIn(0f, 1f),
            conversationMode = dec.conversationMode,
            armGestureL = dec.armGestureL,
            armGestureR = dec.armGestureR,
        )
    }

    private fun activateStyle(style: StageMotionStyle, category: AssistantCategory) {
        val gated = StageActionContext.enforceGenderPolicy(style, category)
        activeChatAction = gated
        actionTotalDuration = StageActionContext.durationFor(gated).coerceAtLeast(if (gated == StageMotionStyle.Hop) 0.85f else 2.2f)
        actionTimeRemaining = actionTotalDuration
        actionElapsed = 0f
        accGait = 0f
    }
}
