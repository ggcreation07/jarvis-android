package app.shilex.android.ui

import app.shilex.android.assistant.Phase
import app.shilex.android.audio.AvatarAiIntent
import app.shilex.android.audio.ConversationTurn
import app.shilex.android.audio.SpeechSignal
import app.shilex.android.data.AssistantCategory
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/** High-level conversational tone inferred continuously from user + assistant context + voice acoustics. */
enum class ConversationMode {
    Casual,
    Greeting,
    Farewell,
    Exciting,
    Funny,
    Playful,
    Curious,
    Explaining,
    Thinking,
    Serious,
    Emotional,
    Comforting,
}

/** Expressive upper-body arm & hand gesture families inspired by lively full-body anime motion. */
enum class ArmGesture {
    Relaxed,
    RaiseHigh,
    OpenExpress,
    HandNearFace,
    HandOnChest,
    PointExplain,
    WaveArc,
    HipRest,
    CheerLift,
    ChinRest,
}

/** Continuous full-body motion intent decided dynamically per conversation context & character personality. */
internal data class AnimationDecision(
    val conversationMode: ConversationMode,
    val emotion: AnimeEmotion,
    val recommendedStyle: StageMotionStyle?,
    val armGestureL: ArmGesture,
    val armGestureR: ArmGesture,
    val armLiftL: Float,
    val armLiftR: Float,
    /** `-0.35f` pushes outward wide; `+1.0f` pulls inward near cheeks/face/chest. */
    val armInwardL: Float,
    val armInwardR: Float,
    val fingerFlutter: Float,
    val bodyLeanX: Float,
    /** `+` leans forward attentively / bows; `-` lifts chest enthusiastically. */
    val bodyLeanY: Float,
    val bodyTurnYaw: Float,
    val bounceEnergy: Float,
    val shoulderPopL: Float,
    val shoulderPopR: Float,
    val triggerHop: Boolean,
    val preferSitRest: Boolean,
    val energyScale: Float,
    val decisionTag: String,
)

/**
 * Universal, AI/conversation-context-driven Anime Animation Decision Engine.
 *
 * Works automatically for ALL existing characters (6 female + 6 male) AND any future character added
 * to [AnimeCharacterCatalog] via [AnimePersonalityProfile.forSpec] fallback.
 *
 * Core guarantees:
 * 1. **Context first**: reads user message, assistant reply, rolling conversation history, live voice
 *    acoustics, and optional Gemini Live [AvatarAiIntent] cues — never relies on fixed command lists
 *    or timer-based loops.
 * 2. **History-aware anti-repetition**: tracks recently executed gesture signatures so even repeating
 *    the exact same sentence produces fresh, natural variations instead of replaying a preset sequence.
 * 3. **Individual personality**: each character's [AnimePersonalityProfile] weights gesture selection,
 *    tempo, energy, hop affinity, lean, and cheek/hand expressiveness so different characters react
 *    distinctly to the same conversation.
 * 4. **Strict gender separation**: feminine actions (`Catwalk`, cute cheek-framing `HandNearFace`,
 *    curvy figure-8 hip sway) never execute on [AssistantCategory.Male] characters.
 */
internal class AnimeDecisionEngine(
    initialSeed: MotionSeed = MotionSeed.fromEntropy(System.nanoTime()),
) {
    private var seed: MotionSeed = initialSeed
    private var lastTurnSerial = -1
    private var lastAiIntentSerial = -1
    private var decisionCounter = 0

    // Rolling ring buffer of recently used gesture signatures to prevent repetitive loops on same inputs.
    private val recentSignatures = ArrayDeque<String>(RECENT_HISTORY_LIMIT)
    private val recentModes = ArrayDeque<ConversationMode>(RECENT_HISTORY_LIMIT)

    // Current smoothed/held contextual decision.
    private var currentMode = ConversationMode.Casual
    private var activeSignature = ""

    fun lastConversationMode(): ConversationMode = currentMode

    fun recentGestureSignatures(): List<String> = recentSignatures.toList()

    /** Classifies the live [ConversationMode] from multilingual text, history, phase, acoustics & optional AI intent. */
    fun inferConversationMode(
        phase: Phase,
        userText: String,
        replyText: String,
        emotion: AnimeEmotion,
        signal: SpeechSignal,
    ): ConversationMode {
        // 1. Honor explicit live AI intent when fresh and recognized.
        val ai = signal.avatarAiIntent
        if (ai != null && ai.conversationMode.isNotBlank()) {
            parseConversationMode(ai.conversationMode)?.let { return it }
        }

        val userLow = userText.trim().lowercase()
        val replyLow = replyText.trim().lowercase()
        val activeLow = when (phase) {
            Phase.Listening -> userLow.ifBlank { replyLow }
            Phase.Speaking -> replyLow.ifBlank { userLow }
            Phase.Connecting -> userLow.ifBlank { replyLow }
            Phase.Off -> replyLow.ifBlank { userLow }
        }

        // 2. Semantic conversation intent detection (multilingual English + Hinglish + Hindi/Marathi).
        if (activeLow.isNotEmpty()) {
            val tokens = activeLow.split(Regex("[^a-z0-9\\u0900-\\u097F]+")).filter { it.isNotEmpty() }.toSet()
            when {
                FAREWELL_PHRASES.any { it in activeLow } || tokens.any { it in FAREWELL_WORDS } ->
                    return ConversationMode.Farewell
                GREETING_PHRASES.any { it in activeLow } || (tokens.size <= 7 && tokens.any { it in GREETING_WORDS }) ->
                    return ConversationMode.Greeting
                COMFORT_PHRASES.any { it in activeLow } || tokens.any { it in COMFORT_WORDS } ->
                    return ConversationMode.Comforting
                EXPLAIN_PHRASES.any { it in activeLow } || (activeLow.length > 90 && "?" !in activeLow) ->
                    return ConversationMode.Explaining
            }
        }

        // 3. Map rich live emotion + acoustic cues.
        return when (emotion) {
            AnimeEmotion.Funny -> ConversationMode.Funny
            AnimeEmotion.Excited -> ConversationMode.Exciting
            AnimeEmotion.Playful -> ConversationMode.Playful
            AnimeEmotion.Serious -> ConversationMode.Serious
            AnimeEmotion.Sad, AnimeEmotion.Crying -> ConversationMode.Emotional
            AnimeEmotion.Thinking, AnimeEmotion.Confusion -> ConversationMode.Thinking
            AnimeEmotion.Curiosity, AnimeEmotion.Surprised -> ConversationMode.Curious
            AnimeEmotion.Happy -> if (signal.speakingEnvelope > 0.62f || signal.speakingRate > 1.15f) {
                ConversationMode.Exciting
            } else {
                ConversationMode.Casual
            }
            AnimeEmotion.Listening -> if (userLow.endsWith("?")) ConversationMode.Curious else ConversationMode.Casual
            AnimeEmotion.Neutral -> when {
                phase == Phase.Connecting -> ConversationMode.Thinking
                signal.conversationHistory.size >= 3 && activeLow.length > 65 -> ConversationMode.Explaining
                else -> ConversationMode.Casual
            }
        }
    }

    /**
     * Produces a fresh, personality-tailored, anti-repetitive [AnimationDecision] for the current
     * conversational moment. Called irregularly as speech phrases evolve, on turn changes, or when
     * Gemini Live sends a new [AvatarAiIntent].
     */
    fun decide(
        phase: Phase,
        spec: AnimeCharacterSpec,
        emotion: AnimeEmotion,
        signal: SpeechSignal,
        userMessage: String = "",
        reply: String = "",
        forceNovelty: Boolean = false,
    ): AnimationDecision {
        val personality = AnimePersonalityProfile.forSpec(spec)
        val isFemale = spec.category == AssistantCategory.Female
        val resolvedUser = userMessage.ifBlank { signal.userEmotionHintText }
        val resolvedReply = reply.ifBlank { signal.spokenEmotionHintText }

        // Evolve entropy seed with turnSerial + character identity so different characters diverge naturally.
        val charHash = spec.id.hashCode().toLong() * 11400714819323198485UL.toLong()
        if (signal.turnSerial != lastTurnSerial) {
            seed = MotionSeed.fromEntropy(
                (seed.phaseA * 10_000f).toLong() xor
                    (signal.turnSerial.toLong() * 2654435761L) xor
                    charHash xor
                    (resolvedUser.hashCode().toLong() shl 17) xor
                    resolvedReply.hashCode().toLong(),
            )
            lastTurnSerial = signal.turnSerial
        }
        decisionCounter++

        val ai = signal.avatarAiIntent
        val hasFreshAiIntent = ai != null && ai.serial != lastAiIntentSerial
        if (hasFreshAiIntent) {
            lastAiIntentSerial = ai.serial
        }

        val mode = inferConversationMode(phase, resolvedUser, resolvedReply, emotion, signal)
        currentMode = mode
        recentModes.addLast(mode)
        while (recentModes.size > RECENT_HISTORY_LIMIT) recentModes.removeFirst()

        // Base voice energy fused with optional AI energy hint & character personality.
        val voiceAmp = when (phase) {
            Phase.Speaking -> if (signal.hasLiveAudio) {
                if (signal.speakingPaused) 0.14f else signal.speakingEnvelope.coerceIn(0f, 1f)
            } else {
                0.56f
            }
            Phase.Listening -> signal.listeningEnvelope.coerceIn(0f, 1f)
            Phase.Connecting -> 0.25f
            Phase.Off -> 0.12f
        }
        val aiEnergy = ai?.energy?.takeIf { it in 0f..1f }
        val rawEnergy = when (mode) {
            ConversationMode.Exciting, ConversationMode.Funny -> 0.86f + voiceAmp * 0.24f
            ConversationMode.Playful, ConversationMode.Greeting -> 0.72f + voiceAmp * 0.24f
            ConversationMode.Curious, ConversationMode.Explaining -> 0.54f + voiceAmp * 0.28f
            ConversationMode.Thinking -> 0.34f + voiceAmp * 0.16f
            ConversationMode.Serious -> 0.28f + voiceAmp * 0.18f
            ConversationMode.Emotional, ConversationMode.Comforting -> 0.22f + voiceAmp * 0.16f
            ConversationMode.Farewell -> 0.58f + voiceAmp * 0.16f
            ConversationMode.Casual -> 0.42f + voiceAmp * 0.30f
        }
        val energyScale = ((aiEnergy ?: rawEnergy) * (0.76f + 0.30f * personality.energyLevel)).coerceIn(0.16f, 1.25f)

        // Check explicit or AI-requested stage stance (always gender-gated!).
        val aiStance = ai?.stance?.takeIf { it.isNotBlank() }?.let { parseStance(it, spec.category) }
        val detectedStance = StageActionContext.detect(
            latestUserMessage = resolvedUser,
            latestReply = resolvedReply,
            emotion = emotion,
            category = spec.category,
        )
        // Only treat Sit as organic contextual option during calm/comforting/long-chat moments when history repeats calm tone.
        val calmStreak = recentModes.count {
            it == ConversationMode.Casual || it == ConversationMode.Comforting || it == ConversationMode.Emotional
        }
        val preferSitRest = aiStance == StageMotionStyle.Sit ||
            detectedStance == StageMotionStyle.Sit ||
            (phase == Phase.Off && calmStreak >= 6 && personality.relaxedStanceBias > 0.74f &&
                (decisionCounter % 7 == 0))

        // Select a pair of arm gestures from mode-appropriate candidates using anti-repetition scoring!
        val candidatePairs = candidateArmPairsFor(
            mode = mode,
            phase = phase,
            isFemale = isFemale,
            personality = personality,
            ai = ai,
        )
        val chosenPair = pickAntiRepetitivePair(
            candidates = candidatePairs,
            personality = personality,
            turnSeed = seed,
            decisionIndex = decisionCounter,
            forceNovelty = forceNovelty,
            historyPenalty = recentSignatures,
        )

        val gL = gateGestureForGender(chosenPair.first, isFemale)
        val gR = gateGestureForGender(chosenPair.second, isFemale)

        val signature = "${mode.name}:${gL.name}:${gR.name}"
        activeSignature = signature
        recentSignatures.addLast(signature)
        while (recentSignatures.size > RECENT_HISTORY_LIMIT) recentSignatures.removeFirst()

        // Convert discrete gesture intent into smooth continuous kinematics weighted by character personality.
        val armScale = personality.armExpressiveness.coerceIn(0.65f, 1.30f)
        val cheekScale = if (isFemale) (0.55f + 0.55f * personality.cheekGestureAffinity) else 0f
        val (baseLiftL, baseInL) = armTargetsFor(gL, energyScale, armScale, cheekScale, isFemale)
        val (baseLiftR, baseInR) = armTargetsFor(gR, energyScale, armScale, cheekScale, isFemale)

        // Subtle low-discrepancy organic micro-variation (context chooses the family; entropy varies phrasing!).
        val u1 = frac(decisionCounter * 0.61803399f + seed.phaseA + personality.signatureHueShift)
        val u2 = frac(decisionCounter * 0.75487767f + seed.phaseB + personality.signatureHueShift * 1.7f)
        val u3 = frac(decisionCounter * 0.56984029f + seed.phaseC + personality.signatureHueShift * 2.3f)
        val microL = (u1 - 0.5f) * 0.16f
        val microR = (u2 - 0.5f) * 0.16f

        val armLiftL = (baseLiftL + microL).coerceIn(-0.22f, 1.0f)
        val armLiftR = (baseLiftR + microR).coerceIn(-0.22f, 1.0f)
        val armInwardL = (baseInL + (u2 - 0.5f) * 0.12f).coerceIn(-0.35f, 1.0f)
        val armInwardR = (baseInR + (u1 - 0.5f) * 0.12f).coerceIn(-0.35f, 1.0f)

        // Wrist/finger flutter strongest during lively waving, cheer, cheek gestures, or bright playful talk.
        val gestureFlutterBase = when {
            gL == ArmGesture.WaveArc || gR == ArmGesture.WaveArc -> 0.92f
            gL == ArmGesture.HandNearFace || gR == ArmGesture.HandNearFace -> 0.78f
            gL == ArmGesture.RaiseHigh || gR == ArmGesture.RaiseHigh || gL == ArmGesture.CheerLift || gR == ArmGesture.CheerLift -> 0.84f
            gL == ArmGesture.PointExplain || gR == ArmGesture.PointExplain -> 0.58f
            else -> 0.30f
        }
        val fingerFlutter = (gestureFlutterBase * energyScale * personality.handFlutterScale).coerceIn(0f, 1.0f)

        // Dynamic upper-body lean/bend: forward lean when attentive/comforting/greeting; playful side lean when curious/funny.
        val rawLeanY = when (mode) {
            ConversationMode.Greeting, ConversationMode.Farewell -> 0.24f + 0.18f * u1
            ConversationMode.Comforting -> 0.42f
            ConversationMode.Emotional -> 0.28f
            ConversationMode.Curious -> 0.26f + 0.14f * u2
            ConversationMode.Exciting, ConversationMode.Funny -> -0.18f + 0.22f * u3
            ConversationMode.Serious -> 0.16f
            ConversationMode.Explaining -> if (phase == Phase.Listening) 0.22f else 0.10f + 0.10f * u2
            else -> if (phase == Phase.Listening) 0.24f else (u3 - 0.42f) * 0.22f
        }
        val bodyLeanY = (rawLeanY * personality.leanAffinity).coerceIn(-0.45f, 0.90f)
        val bodyLeanX = ((u1 - 0.5f) * 2f * (if (isFemale) 0.65f else 0.42f) *
            (0.45f + 0.55f * energyScale) * personality.leanAffinity).coerceIn(-0.85f, 0.85f)

        val bodyTurnYaw = ((u2 - 0.5f) * 2f * (if (isFemale) 0.80f else 0.58f) *
            (0.42f + 0.58f * energyScale) * personality.poseVarietyBias.coerceIn(0.45f, 1.0f)).coerceIn(-1f, 1f)

        val bounceEnergy = when (mode) {
            ConversationMode.Exciting, ConversationMode.Funny -> (0.62f + 0.34f * energyScale).coerceIn(0.35f, 1f)
            ConversationMode.Playful, ConversationMode.Greeting -> (0.46f + 0.30f * energyScale).coerceIn(0.25f, 0.92f)
            ConversationMode.Explaining, ConversationMode.Curious -> (0.28f + 0.28f * energyScale).coerceIn(0.16f, 0.72f)
            ConversationMode.Serious, ConversationMode.Emotional, ConversationMode.Comforting -> 0.08f
            ConversationMode.Thinking -> 0.12f
            else -> (0.20f + 0.24f * energyScale + u3 * 0.12f).coerceIn(0.10f, 0.62f)
        }

        // Playful buoyant hop: triggered organically during Exciting/Funny/Playful moments scaled by character hopAffinity!
        val hopChance = (energyScale * personality.hopAffinity)
        val triggerHop = (ai?.hop == true) || (
            phase == Phase.Speaking &&
                (mode == ConversationMode.Exciting || mode == ConversationMode.Funny || mode == ConversationMode.Playful) &&
                !preferSitRest &&
                hopChance > 0.34f &&
                u3 > (0.76f - (hopChance * 0.34f).coerceAtMost(0.30f))
            )

        // Asymmetric shoulder pops inspired by lively pink/purple hoodie reference motion.
        val popBase = (0.35f + 0.65f * bounceEnergy) * personality.shoulderExpressiveness.coerceIn(0.65f, 1.25f)
        val shoulderPopL = ((if (gL == ArmGesture.RaiseHigh || gL == ArmGesture.CheerLift || gL == ArmGesture.HandNearFace) 0.75f else -0.20f) * popBase + (u1 - 0.5f) * 0.45f).coerceIn(-1f, 1f)
        val shoulderPopR = ((if (gR == ArmGesture.RaiseHigh || gR == ArmGesture.CheerLift || gR == ArmGesture.HandNearFace) 0.75f else -0.20f) * popBase + (u2 - 0.5f) * 0.45f).coerceIn(-1f, 1f)

        val recommendedStyle = aiStance ?: detectedStance ?: when {
            triggerHop -> StageMotionStyle.Hop
            preferSitRest -> StageMotionStyle.Sit
            mode == ConversationMode.Greeting || mode == ConversationMode.Farewell ->
                if (u1 > 0.42f) StageMotionStyle.Wave else StageMotionStyle.NodYes
            mode == ConversationMode.Exciting && isFemale && u2 > 0.80f -> StageMotionStyle.Groove
            mode == ConversationMode.Funny && u2 > 0.74f -> StageMotionStyle.Groove
            else -> null
        }

        val safeStyle = recommendedStyle?.let { StageActionContext.enforceGenderPolicy(it, spec.category) }

        return AnimationDecision(
            conversationMode = mode,
            emotion = ai?.mood?.takeIf { it.isNotBlank() }?.let(::parseEmotion) ?: emotion,
            recommendedStyle = safeStyle,
            armGestureL = gL,
            armGestureR = gR,
            armLiftL = armLiftL,
            armLiftR = armLiftR,
            armInwardL = armInwardL,
            armInwardR = armInwardR,
            fingerFlutter = fingerFlutter,
            bodyLeanX = bodyLeanX,
            bodyLeanY = bodyLeanY,
            bodyTurnYaw = bodyTurnYaw,
            bounceEnergy = bounceEnergy,
            shoulderPopL = shoulderPopL,
            shoulderPopR = shoulderPopR,
            triggerHop = triggerHop,
            preferSitRest = preferSitRest,
            energyScale = energyScale,
            decisionTag = signature,
        )
    }

    /** Computes lightweight dynamic interval (seconds) until next organic phrase re-decision. */
    fun nextPhraseIntervalSeconds(
        phase: Phase,
        mode: ConversationMode,
        speechRate: Float,
        personality: AnimePersonalityProfile,
        turnStep: Int,
    ): Float {
        val h = frac(turnStep * 0.61803399f + seed.phaseD + personality.signatureHueShift)
        val pace = (speechRate.coerceIn(0.75f, 1.55f) * personality.gestureTempo.coerceIn(0.8f, 1.25f))
        return when {
            phase == Phase.Speaking && (mode == ConversationMode.Exciting || mode == ConversationMode.Funny || mode == ConversationMode.Playful) ->
                (0.85f + h * 1.15f) / pace
            phase == Phase.Speaking -> (1.05f + h * 1.45f) / pace
            phase == Phase.Listening -> (1.65f + h * 1.85f) / pace.coerceAtMost(1.1f)
            else -> 2.1f + h * 2.7f
        }
    }

    private fun candidateArmPairsFor(
        mode: ConversationMode,
        phase: Phase,
        isFemale: Boolean,
        personality: AnimePersonalityProfile,
        ai: AvatarAiIntent?,
    ): List<Pair<ArmGesture, ArmGesture>> {
        val aiL = ai?.gestureL?.takeIf { it.isNotBlank() }?.let(::parseGesture)
        val aiR = ai?.gestureR?.takeIf { it.isNotBlank() }?.let(::parseGesture)
        if (aiL != null || aiR != null) {
            return listOf((aiL ?: ArmGesture.OpenExpress) to (aiR ?: ArmGesture.OpenExpress))
        }

        if (phase == Phase.Listening) {
            return if (isFemale) {
                listOf(
                    ArmGesture.Relaxed to ArmGesture.ChinRest,
                    ArmGesture.ChinRest to ArmGesture.Relaxed,
                    ArmGesture.HandOnChest to ArmGesture.Relaxed,
                    ArmGesture.HandNearFace to ArmGesture.Relaxed,
                    ArmGesture.Relaxed to ArmGesture.HipRest,
                )
            } else {
                listOf(
                    ArmGesture.Relaxed to ArmGesture.ChinRest,
                    ArmGesture.ChinRest to ArmGesture.Relaxed,
                    ArmGesture.Relaxed to ArmGesture.Relaxed,
                    ArmGesture.HandOnChest to ArmGesture.Relaxed,
                )
            }
        }

        return when (mode) {
            ConversationMode.Exciting -> if (isFemale) {
                listOf(
                    ArmGesture.CheerLift to ArmGesture.CheerLift,
                    ArmGesture.RaiseHigh to ArmGesture.HandNearFace,
                    ArmGesture.HandNearFace to ArmGesture.RaiseHigh,
                    ArmGesture.OpenExpress to ArmGesture.CheerLift,
                    ArmGesture.RaiseHigh to ArmGesture.RaiseHigh,
                )
            } else {
                listOf(
                    ArmGesture.CheerLift to ArmGesture.CheerLift,
                    ArmGesture.RaiseHigh to ArmGesture.OpenExpress,
                    ArmGesture.OpenExpress to ArmGesture.RaiseHigh,
                    ArmGesture.OpenExpress to ArmGesture.OpenExpress,
                )
            }
            ConversationMode.Funny -> if (isFemale) {
                listOf(
                    ArmGesture.HandNearFace to ArmGesture.HandNearFace,
                    ArmGesture.HandNearFace to ArmGesture.OpenExpress,
                    ArmGesture.OpenExpress to ArmGesture.HandNearFace,
                    ArmGesture.CheerLift to ArmGesture.HipRest,
                    ArmGesture.RaiseHigh to ArmGesture.CheerLift,
                )
            } else {
                listOf(
                    ArmGesture.OpenExpress to ArmGesture.OpenExpress,
                    ArmGesture.CheerLift to ArmGesture.OpenExpress,
                    ArmGesture.HandOnChest to ArmGesture.RaiseHigh,
                    ArmGesture.RaiseHigh to ArmGesture.HipRest,
                )
            }
            ConversationMode.Playful -> if (isFemale && personality.cheekGestureAffinity > 0.35f) {
                listOf(
                    ArmGesture.HandNearFace to ArmGesture.HandNearFace,
                    ArmGesture.HandNearFace to ArmGesture.HipRest,
                    ArmGesture.HipRest to ArmGesture.HandNearFace,
                    ArmGesture.WaveArc to ArmGesture.HipRest,
                    ArmGesture.PointExplain to ArmGesture.HandNearFace,
                )
            } else {
                listOf(
                    ArmGesture.PointExplain to ArmGesture.HipRest,
                    ArmGesture.HipRest to ArmGesture.OpenExpress,
                    ArmGesture.WaveArc to ArmGesture.Relaxed,
                    ArmGesture.OpenExpress to ArmGesture.PointExplain,
                )
            }
            ConversationMode.Greeting, ConversationMode.Farewell -> listOf(
                ArmGesture.Relaxed to ArmGesture.WaveArc,
                ArmGesture.WaveArc to ArmGesture.Relaxed,
                ArmGesture.OpenExpress to ArmGesture.WaveArc,
                ArmGesture.HandOnChest to ArmGesture.WaveArc,
            )
            ConversationMode.Curious -> listOf(
                ArmGesture.ChinRest to ArmGesture.Relaxed,
                ArmGesture.Relaxed to ArmGesture.ChinRest,
                ArmGesture.OpenExpress to ArmGesture.ChinRest,
                ArmGesture.PointExplain to ArmGesture.Relaxed,
            )
            ConversationMode.Thinking -> listOf(
                ArmGesture.ChinRest to ArmGesture.HipRest,
                ArmGesture.HipRest to ArmGesture.ChinRest,
                ArmGesture.ChinRest to ArmGesture.Relaxed,
                ArmGesture.Relaxed to ArmGesture.ChinRest,
            )
            ConversationMode.Explaining -> listOf(
                ArmGesture.PointExplain to ArmGesture.OpenExpress,
                ArmGesture.OpenExpress to ArmGesture.PointExplain,
                ArmGesture.OpenExpress to ArmGesture.OpenExpress,
                ArmGesture.PointExplain to ArmGesture.Relaxed,
                ArmGesture.Relaxed to ArmGesture.PointExplain,
            )
            ConversationMode.Serious -> listOf(
                ArmGesture.Relaxed to ArmGesture.Relaxed,
                ArmGesture.OpenExpress to ArmGesture.Relaxed,
                ArmGesture.Relaxed to ArmGesture.OpenExpress,
                ArmGesture.HandOnChest to ArmGesture.Relaxed,
            )
            ConversationMode.Emotional, ConversationMode.Comforting -> if (isFemale) {
                listOf(
                    ArmGesture.HandOnChest to ArmGesture.HandOnChest,
                    ArmGesture.HandOnChest to ArmGesture.OpenExpress,
                    ArmGesture.OpenExpress to ArmGesture.HandOnChest,
                    ArmGesture.HandNearFace to ArmGesture.HandOnChest,
                )
            } else {
                listOf(
                    ArmGesture.HandOnChest to ArmGesture.OpenExpress,
                    ArmGesture.OpenExpress to ArmGesture.HandOnChest,
                    ArmGesture.HandOnChest to ArmGesture.Relaxed,
                    ArmGesture.Relaxed to ArmGesture.HandOnChest,
                )
            }
            ConversationMode.Casual -> if (isFemale) {
                listOf(
                    ArmGesture.Relaxed to ArmGesture.OpenExpress,
                    ArmGesture.OpenExpress to ArmGesture.Relaxed,
                    ArmGesture.HipRest to ArmGesture.OpenExpress,
                    ArmGesture.HandNearFace to ArmGesture.Relaxed,
                    ArmGesture.PointExplain to ArmGesture.HipRest,
                    ArmGesture.Relaxed to ArmGesture.Relaxed,
                )
            } else {
                listOf(
                    ArmGesture.Relaxed to ArmGesture.OpenExpress,
                    ArmGesture.OpenExpress to ArmGesture.Relaxed,
                    ArmGesture.HipRest to ArmGesture.Relaxed,
                    ArmGesture.Relaxed to ArmGesture.HipRest,
                    ArmGesture.PointExplain to ArmGesture.Relaxed,
                    ArmGesture.Relaxed to ArmGesture.Relaxed,
                )
            }
        }
    }

    private fun pickAntiRepetitivePair(
        candidates: List<Pair<ArmGesture, ArmGesture>>,
        personality: AnimePersonalityProfile,
        turnSeed: MotionSeed,
        decisionIndex: Int,
        forceNovelty: Boolean,
        historyPenalty: ArrayDeque<String>,
    ): Pair<ArmGesture, ArmGesture> {
        if (candidates.size == 1) return candidates.first()
        var best = candidates.first()
        var bestScore = Float.NEGATIVE_INFINITY

        val hBase = frac(decisionIndex * 0.61803399f + turnSeed.phaseC + personality.signatureHueShift)
        candidates.forEachIndexed { idx, pair ->
            val key = ":${pair.first.name}:${pair.second.name}"
            val repeatCount = historyPenalty.count { it.endsWith(key) }
            val immediateRepeat = if (historyPenalty.lastOrNull()?.endsWith(key) == true) 1f else 0f
            val noveltyJitter = frac(hBase + idx * 0.38196601f + turnSeed.phaseD * 0.37f)
            val varietyBoost = (0.35f + 0.65f * personality.poseVarietyBias) * noveltyJitter
            val penalty = repeatCount * (if (forceNovelty) 1.35f else 0.72f) + immediateRepeat * (if (forceNovelty) 1.8f else 0.95f)
            val score = varietyBoost - penalty
            if (score > bestScore) {
                bestScore = score
                best = pair
            }
        }
        return best
    }

    /** Strict gender filter: cute feminine cheek-framing never plays on male characters. */
    private fun gateGestureForGender(gesture: ArmGesture, isFemale: Boolean): ArmGesture =
        if (!isFemale && gesture == ArmGesture.HandNearFace) ArmGesture.ChinRest else gesture

    /** Returns `(lift, inward)` target pair for an arm gesture (`inward > 0` frames face/chest, `< 0` opens wide). */
    private fun armTargetsFor(
        gesture: ArmGesture,
        energy: Float,
        armScale: Float,
        cheekScale: Float,
        isFemale: Boolean,
    ): Pair<Float, Float> {
        val e = energy.coerceIn(0.20f, 1.15f)
        val (rawLift, rawIn) = when (gesture) {
            ArmGesture.Relaxed -> (0.06f * e) to 0.0f
            ArmGesture.RaiseHigh -> (0.94f * e) to -0.26f
            ArmGesture.CheerLift -> (0.88f * e) to -0.18f
            ArmGesture.OpenExpress -> (0.56f * e) to -0.28f
            ArmGesture.HandNearFace -> (0.82f * max(0.65f, e) * cheekScale.coerceAtLeast(0.65f)) to (0.86f * cheekScale.coerceAtLeast(0.55f))
            ArmGesture.HandOnChest -> (0.42f * max(0.5f, e)) to 0.68f
            ArmGesture.PointExplain -> (0.64f * e) to -0.12f
            ArmGesture.WaveArc -> (0.92f * max(0.7f, e)) to -0.30f
            ArmGesture.HipRest -> (-0.10f) to 0.28f
            ArmGesture.ChinRest -> (0.68f * max(0.55f, e)) to (if (isFemale) 0.56f else 0.48f)
        }
        return (rawLift * armScale).coerceIn(-0.22f, 1.0f) to rawIn.coerceIn(-0.35f, 1.0f)
    }

    private fun parseConversationMode(raw: String): ConversationMode? =
        ConversationMode.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }

    private fun parseEmotion(raw: String): AnimeEmotion? =
        AnimeEmotion.entries.firstOrNull {
            it.name.equals(raw.trim(), ignoreCase = true) || it.label.equals(raw.trim(), ignoreCase = true)
        }

    private fun parseGesture(raw: String): ArmGesture? =
        ArmGesture.entries.firstOrNull { it.name.equals(raw.trim().replace("_", ""), ignoreCase = true) }

    private fun parseStance(raw: String, category: AssistantCategory): StageMotionStyle? {
        val style = StageMotionStyle.entries.firstOrNull {
            it.name.equals(raw.trim().replace("_", ""), ignoreCase = true)
        } ?: return null
        return StageActionContext.enforceGenderPolicy(style, category)
    }

    private fun frac(x: Float): Float {
        val r = x % 1f
        return if (r < 0f) r + 1f else r
    }

    companion object {
        private const val RECENT_HISTORY_LIMIT = 8

        private val GREETING_PHRASES = listOf("good morning", "good evening", "good afternoon", "kaise ho", "kaisi ho", "kya haal", "kasa ahes", "kashi ahes", "nice to meet")
        private val GREETING_WORDS = setOf("hi", "hii", "hiii", "hello", "hey", "heyy", "namaste", "namaskar", "hola", "yo", "नमस्ते", "हॅलो")
        private val FAREWELL_PHRASES = listOf("good night", "see you", "take care", "bye bye", "alvida", "phir milte", "baad mein")
        private val FAREWELL_WORDS = setOf("bye", "goodbye", "tata", "goodnight", "alvida", "बाय")
        private val COMFORT_PHRASES = listOf("i am here for you", "don't worry", "dont worry", "it will be okay", "chinta mat", "tension mat", "pareshan mat", "feel better", "calm down", "main hoon na", "saath hoon")
        private val COMFORT_WORDS = setOf("breathe", "relax", "comfort", "support", "hugs", "hug")
        private val EXPLAIN_PHRASES = listOf("because", "for example", "first,", "step 1", "step 2", "matlab yeh", "iska matlab", "samjhata hoon", "samjhati hoon", "let me explain", "here is how", "basically", "therefore")
    }
}
