package app.shilex.android.ui.vrm

import app.shilex.android.assistant.Phase
import app.shilex.android.audio.SpeechSignal
import app.shilex.android.data.AssistantCategory
import app.shilex.android.ui.AnimeCharacterSpec
import app.shilex.android.ui.AnimeDecisionEngine
import app.shilex.android.ui.AnimeEmotion
import app.shilex.android.ui.AnimePersonalityProfile
import app.shilex.android.ui.ArmGesture
import app.shilex.android.ui.ConversationMode
import app.shilex.android.ui.StageMotionStyle
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin

/** Real 3D humanoid action modes driven by bone hierarchy, analytic 2-bone IK, and root transforms. */
enum class VrmActionMode {
    Idle,
    Poise,
    Walk,
    Run,
    /** Female-only runway stride; automatically remapped to [Walk] on male characters. */
    Catwalk,
    /** Full 3-phase jump: crouch anticipation -> airborne tuck -> cushioned landing recovery. */
    Jump,
    Sit,
    Stand,
    /** Real 180°–360° 3D Y-axis root rotation. */
    TurnAround,
    HipHop,
    Groove,
    Wave,
    Point,
    HandsOnWaist,
    ArmsCrossed,
    /** Female-only playful cheek-framing touch; remapped to thoughtful chin/neutral pose on males. */
    CheekTouch,
    NodYes,
    ShakeNo,
    Bow;

    companion object {
        fun enforceGenderPolicy(mode: VrmActionMode, category: AssistantCategory): VrmActionMode {
            if (category == AssistantCategory.Male) {
                return when (mode) {
                    Catwalk -> Walk
                    CheekTouch -> Stand
                    else -> mode
                }
            }
            return mode
        }

        fun fromStageStyle(style: StageMotionStyle, category: AssistantCategory): VrmActionMode {
            val mapped = when (style) {
                StageMotionStyle.Calm -> Idle
                StageMotionStyle.Poise -> Poise
                StageMotionStyle.Walk -> Walk
                StageMotionStyle.Catwalk -> Catwalk
                StageMotionStyle.NodYes -> NodYes
                StageMotionStyle.ShakeNo -> ShakeNo
                StageMotionStyle.Wave -> Wave
                StageMotionStyle.BendBow -> Bow
                StageMotionStyle.Sit -> Sit
                StageMotionStyle.HipHop -> HipHop
                StageMotionStyle.TurnAround -> TurnAround
                StageMotionStyle.Groove -> Groove
                StageMotionStyle.Hop -> Jump
            }
            return enforceGenderPolicy(mapped, category)
        }

        /** Detects explicit action cues from multilingual text (English / Hinglish / Hindi / Marathi). */
        fun detectActionCue(text: String, category: AssistantCategory): VrmActionMode? {
            val low = text.trim().lowercase()
            if (low.isEmpty()) return null
            val raw = when {
                containsAny(low, "run", "running", "sprint", "bhago", "daudo", "धाव", "पळ") -> Run
                containsAny(low, "arms crossed", "cross arms", "fold arms", "hath bandh", "haath baandh") -> ArmsCrossed
                containsAny(low, "hands on waist", "hand on waist", "hands on hips", "kamar par", "kamar pe") -> HandsOnWaist
                containsAny(low, "point", "ishara", "point karo", "dikha") -> Point
                containsAny(low, "turn around", "spin", "360", "ghumo", "ghoomo", "palat", "फिर", "वळ") -> TurnAround
                containsAny(low, "jump", "hop", "koodo", "kudo", "उडी") -> Jump
                containsAny(low, "sit down", "baith", "baitho", "take a seat", "बस", "बैठ") -> Sit
                containsAny(low, "stand up", "khade ho", "utho", "उठ", "उभे रहा") -> Stand
                containsAny(low, "catwalk", "ramp walk", "runway") -> Catwalk
                containsAny(low, "walk", "chalo", "chal", "चाल") -> Walk
                containsAny(low, "wave", "hi ", "hello", "bye", "namaste", "tata") -> Wave
                containsAny(low, "bow", "jhuk", "shukriya", "thank you") -> Bow
                containsAny(low, "cheek", "gaal", "cute pose", "face touch") -> CheekTouch
                else -> null
            }
            return raw?.let { enforceGenderPolicy(it, category) }
        }

        private fun containsAny(text: String, vararg terms: String): Boolean =
            terms.any { it in text }
    }
}

/** Complete single-frame 3D humanoid pose emitted by [VrmMotionController] to Filament. */
data class VrmHumanoidPose(
    /** Hips offset in meters relative to rest pose (`Y` up, `+Z` toward viewer in Filament space). */
    val hipsOffset: Vec3,
    /** World root yaw rotation in degrees (real 3D turn for Walk/TurnAround/HipHop/Groove). */
    val rootYawDeg: Float,
    /** Local delta rotations layered on top of each bone's glTF rest transform (zero stretching). */
    val boneRotations: Map<VrmBone, Quat>,
    /** Normalized VRM blendshape weights `[0f, 1f]` for visemes, blinks, gaze, and emotions. */
    val expressions: Map<VrmExpression, Float>,
    /** Active spring-bone delta rotations keyed by glTF node index. */
    val springNodeRotations: Map<Int, Quat>,
    val activeAction: VrmActionMode,
    val activeMoodLabel: String,
    val activeVisemeLabel: String,
)

/** Finger pose preset driving all 15 individual phalanx bones on a single hand. */
enum class FingerPose {
    Relaxed,
    OpenSpread,
    Wave,
    PointIndex,
    GentleFist,
    Peace,
    CheekCurl,
}

/**
 * Pure JVM facial expression, blink, gaze, and multilingual audio-driven lip-sync solver mapping
 * live [SpeechSignal] acoustics + [AnimeEmotion] + AI mood intent directly to [VrmExpression] weights.
 */
class VrmExpressionSolver {
    private var blinkTimer = 2.6f
    private var blinkElapsed = -1f
    private var blinkDuration = 0.14f
    private var smoothedWeights = EnumMapHolder()
    private var clock = 0f

    private class EnumMapHolder {
        val map = FloatArray(VrmExpression.entries.size)
        operator fun get(e: VrmExpression): Float = map[e.ordinal]
        operator fun set(e: VrmExpression, v: Float) { map[e.ordinal] = v }
    }

    data class Output(
        val weights: Map<VrmExpression, Float>,
        val eyeYawDeg: Float,
        val eyePitchDeg: Float,
        val moodLabel: String,
        val visemeLabel: String,
    )

    fun solve(
        dtSeconds: Float,
        phase: Phase,
        emotion: AnimeEmotion,
        signal: SpeechSignal,
        fallbackLevel: Float,
        userMessage: String,
        reply: String,
        personality: AnimePersonalityProfile,
    ): Output {
        val dt = dtSeconds.coerceIn(0.001f, 0.05f)
        clock = (clock + dt) % 1000f

        val targets = FloatArray(VrmExpression.entries.size)

        // 1. Detect explicit angry mood cue alongside existing 13 AnimeEmotion states without breaking enums.
        val isAngry = detectAngryMood(signal, userMessage, reply, phase)
        val moodLabel = if (isAngry) "Angry" else emotion.label

        when {
            isAngry -> {
                targets[VrmExpression.Angry.ordinal] = 0.90f
            }
            emotion == AnimeEmotion.Happy -> {
                targets[VrmExpression.Happy.ordinal] = 0.72f
            }
            emotion == AnimeEmotion.Excited -> {
                targets[VrmExpression.Happy.ordinal] = 0.92f
                targets[VrmExpression.Surprised.ordinal] = 0.20f
            }
            emotion == AnimeEmotion.Funny -> {
                targets[VrmExpression.Happy.ordinal] = 0.95f
                targets[VrmExpression.Relaxed.ordinal] = 0.28f
            }
            emotion == AnimeEmotion.Playful -> {
                targets[VrmExpression.Happy.ordinal] = 0.56f
                targets[VrmExpression.Relaxed.ordinal] = 0.34f
            }
            emotion == AnimeEmotion.Sad -> {
                targets[VrmExpression.Sad.ordinal] = 0.78f
            }
            emotion == AnimeEmotion.Crying -> {
                targets[VrmExpression.Sad.ordinal] = 1.0f
            }
            emotion == AnimeEmotion.Surprised -> {
                targets[VrmExpression.Surprised.ordinal] = 0.92f
            }
            emotion == AnimeEmotion.Confusion -> {
                targets[VrmExpression.Surprised.ordinal] = 0.30f
                targets[VrmExpression.Sad.ordinal] = 0.22f
            }
            emotion == AnimeEmotion.Curiosity -> {
                targets[VrmExpression.Surprised.ordinal] = 0.28f
                targets[VrmExpression.Happy.ordinal] = 0.22f
            }
            emotion == AnimeEmotion.Thinking -> {
                targets[VrmExpression.Neutral.ordinal] = 0.65f
                targets[VrmExpression.Relaxed.ordinal] = 0.18f
            }
            emotion == AnimeEmotion.Serious -> {
                targets[VrmExpression.Neutral.ordinal] = 0.85f
                targets[VrmExpression.Angry.ordinal] = 0.16f
            }
            emotion == AnimeEmotion.Listening -> {
                targets[VrmExpression.Relaxed.ordinal] = 0.28f
                targets[VrmExpression.Happy.ordinal] = 0.15f
            }
            else -> {
                targets[VrmExpression.Neutral.ordinal] = 0.80f
                targets[VrmExpression.Relaxed.ordinal] = 0.16f
            }
        }

        // 2. Real-time audio-driven lip-sync visemes (`aa`, `ih`, `ou`, `ee`, `oh`) for Hindi/Marathi/Hinglish/English.
        var activeVisemeLabel = "REST"
        if (phase == Phase.Speaking) {
            val env = if (signal.hasLiveAudio) {
                if (signal.speakingPaused) 0f else signal.speakingEnvelope.coerceIn(0f, 1f)
            } else {
                fallbackLevel.coerceIn(0f, 1f)
            }
            val pulse = if (signal.hasLiveAudio && !signal.speakingPaused) signal.syllablePulse.coerceIn(0f, 1f) else 0f
            val rate = signal.speakingRate.coerceIn(0.65f, 1.85f)
            val articulation = if (env > 0.04f) {
                ((env * 0.82f + pulse * 0.28f) * (0.76f + 0.24f * (sin(clock * 12.2f * rate) * 0.5f + 0.5f))).coerceIn(0f, 1f)
            } else {
                0f
            }
            if (articulation > 0.05f) {
                val hint = signal.visemeHint.uppercase()
                val viseme = when {
                    hint == "OO" || hint == "OU" || (signal.lowBandNorm > 0.78f && signal.speakingPitch < 0.36f) -> VrmExpression.Ou
                    hint == "OH" || (signal.lowBandNorm > 0.64f && signal.speakingPitch < 0.48f) -> VrmExpression.Oh
                    hint == "EE" || (signal.highBandNorm > 0.58f && signal.speakingPitch > 0.62f) -> VrmExpression.Ee
                    hint == "IH" || signal.highBandNorm > 0.52f -> VrmExpression.Ih
                    hint == "MM" && articulation < 0.25f -> null
                    else -> VrmExpression.Aa
                }
                if (viseme != null) {
                    targets[viseme.ordinal] = articulation
                    activeVisemeLabel = viseme.presetName.uppercase()
                    // Gentle vowel co-articulation blend makes mouth transitions feel human instead of robotic.
                    if (viseme == VrmExpression.Aa) {
                        targets[VrmExpression.Oh.ordinal] = articulation * 0.14f
                    } else if (viseme == VrmExpression.Ee) {
                        targets[VrmExpression.Ih.ordinal] = articulation * 0.22f
                    }
                } else {
                    activeVisemeLabel = "MM"
                }
            } else {
                activeVisemeLabel = "MM"
            }
        }

        // 3. Natural blinking + playful winks (never blink continuously while crying tightly or wide surprised).
        blinkTimer -= dt
        if (blinkElapsed < 0f && blinkTimer <= 0f) {
            blinkElapsed = 0f
            blinkDuration = if (emotion == AnimeEmotion.Listening || emotion == AnimeEmotion.Sad) 0.18f else (0.12f + (sin(clock * 3.7f) * 0.5f + 0.5f) * 0.05f)
            val baseInterval = if (emotion == AnimeEmotion.Surprised) 4.4f else (2.4f + (1f - personality.energyLevel) * 1.1f)
            blinkTimer = baseInterval + (sin(clock * 1.91f) * 0.5f + 0.5f) * 2.1f
        }
        var blinkW = 0f
        if (blinkElapsed >= 0f) {
            blinkElapsed += dt
            val u = blinkElapsed / blinkDuration
            if (u >= 1f) {
                blinkElapsed = -1f
            } else {
                blinkW = sin(u * PI.toFloat()).coerceIn(0f, 1f)
            }
        }
        if (emotion == AnimeEmotion.Playful && sin(clock * 1.3f) > 0.72f) {
            targets[VrmExpression.BlinkRight.ordinal] = max(targets[VrmExpression.BlinkRight.ordinal], 0.88f)
            targets[VrmExpression.Blink.ordinal] = 0f
        } else if (emotion == AnimeEmotion.Funny) {
            targets[VrmExpression.Blink.ordinal] = max(blinkW, 0.35f)
        } else {
            targets[VrmExpression.Blink.ordinal] = blinkW
        }

        // 4. Eye contact & subtle natural gaze drift (thinking glances up-right, listening locks onto user).
        val (eyeYaw, eyePitch) = when {
            phase == Phase.Listening -> (sin(clock * 0.85f) * 2.2f) to (sin(clock * 0.65f) * 1.2f)
            emotion == AnimeEmotion.Thinking -> (9.5f + sin(clock * 0.7f) * 2.5f) to (6.5f + cos(clock * 0.5f) * 1.5f)
            emotion == AnimeEmotion.Curiosity -> (sin(clock * 1.1f) * 5.0f) to 2.5f
            emotion == AnimeEmotion.Sad || emotion == AnimeEmotion.Crying -> (sin(clock * 0.6f) * 3.0f) to -7.5f
            else -> (sin(clock * 0.78f) * 3.2f) to (sin(clock * 0.52f) * 1.8f)
        }
        if (eyeYaw > 1.5f) targets[VrmExpression.LookRight.ordinal] = (eyeYaw / 14f).coerceIn(0f, 1f)
        if (eyeYaw < -1.5f) targets[VrmExpression.LookLeft.ordinal] = (-eyeYaw / 14f).coerceIn(0f, 1f)
        if (eyePitch > 1.0f) targets[VrmExpression.LookUp.ordinal] = (eyePitch / 12f).coerceIn(0f, 1f)
        if (eyePitch < -1.0f) targets[VrmExpression.LookDown.ordinal] = (-eyePitch / 12f).coerceIn(0f, 1f)

        // Smooth blendshape transitions (snappier on lip visemes & blinks, silkier on emotions).
        val resultMap = LinkedHashMap<VrmExpression, Float>(VrmExpression.entries.size)
        VrmExpression.entries.forEach { expr ->
            val speed = when (expr) {
                VrmExpression.Aa, VrmExpression.Ih, VrmExpression.Ou, VrmExpression.Ee, VrmExpression.Oh -> 26f
                VrmExpression.Blink, VrmExpression.BlinkLeft, VrmExpression.BlinkRight -> 32f
                else -> 8.5f
            }
            val k = 1f - exp(-speed * dt)
            val next = (smoothedWeights[expr] + (targets[expr.ordinal] - smoothedWeights[expr]) * k).coerceIn(0f, 1f)
            smoothedWeights[expr] = next
            resultMap[expr] = next
        }

        return Output(
            weights = resultMap,
            eyeYawDeg = eyeYaw,
            eyePitchDeg = eyePitch,
            moodLabel = moodLabel,
            visemeLabel = activeVisemeLabel,
        )
    }

    private fun detectAngryMood(
        signal: SpeechSignal,
        userMessage: String,
        reply: String,
        phase: Phase,
    ): Boolean {
        val aiMood = signal.avatarAiIntent?.mood?.trim()?.lowercase().orEmpty()
        if (aiMood == "angry" || aiMood == "mad" || aiMood == "annoyed" || aiMood == "gussa") return true
        val text = (if (phase == Phase.Speaking) reply.ifBlank { signal.spokenEmotionHintText } else userMessage.ifBlank { signal.userEmotionHintText }).lowercase()
        if (text.isBlank()) return false
        return listOf("angry", "furious", "gussa", "naraz", "annoyed", "rag", "रागावले", "गुस्सा").any { it in text }
    }
}

/**
 * Full 53-bone real 3D humanoid motion controller driven by:
 * - [AnimeDecisionEngine] (AI intent, conversation history, anti-repetition, personality weighting)
 * - Analytic 2-bone Inverse Kinematics ([solveTwoBoneIk]) on BOTH arms AND BOTH legs (zero stretching!)
 * - Individual articulation of all 30 finger phalanx bones (`Thumb`, `Index`, `Middle`, `Ring`, `Little`)
 * - Natural human-like actions: Walk, Run, Catwalk (female only), Jump (3-phase), Sit, Stand, TurnAround (180°-360°),
 *   Wave, Point, HandsOnWaist, ArmsCrossed, CheekTouch (female only), HipHop, Groove, NodYes, ShakeNo, Bow
 * - Smooth quaternion `slerp` blending & [VrmSpringPhysics] secondary motion for hair/cloth.
 */
class VrmMotionController internal constructor(
    private val decisionEngine: AnimeDecisionEngine = AnimeDecisionEngine(),
    private val expressionSolver: VrmExpressionSolver = VrmExpressionSolver(),
    private val springPhysics: VrmSpringPhysics = VrmSpringPhysics(),
) {
    private var clock = 0f
    private var actionClock = 0f
    private var decisionTimer = 0f
    private var decisionStep = 0
    private var lastTurnSerial = -1
    private var lastAiSerial = -1
    private var lastUserKey = ""
    private var lastReplyKey = ""

    private var smoothedRotations = HashMap<VrmBone, Quat>()
    private var smoothedHips = Vec3.ZERO
    private var smoothedRootYaw = 0f
    private var prevHips = Vec3.ZERO
    private var prevVelocity = Vec3.ZERO
    private var prevRootYaw = 0f
    private var currentAction = VrmActionMode.Idle
    private var currentDecision: app.shilex.android.ui.AnimationDecision? = null
    private var lastImpulseSerial = 0
    private var activeImpulseTimer = 0f

    fun reset() {
        clock = 0f
        actionClock = 0f
        decisionTimer = 0f
        smoothedRotations.clear()
        smoothedHips = Vec3.ZERO
        smoothedRootYaw = 0f
        prevHips = Vec3.ZERO
        prevVelocity = Vec3.ZERO
        prevRootYaw = 0f
        springPhysics.reset()
        currentAction = VrmActionMode.Idle
        currentDecision = null
        lastImpulseSerial = 0
        activeImpulseTimer = 0f
    }

    fun step(
        dtSeconds: Float,
        phase: Phase,
        spec: AnimeCharacterSpec,
        emotion: AnimeEmotion,
        signal: SpeechSignal,
        fallbackLevel: Float = 0f,
        userMessage: String = "",
        reply: String = "",
        explicitStageStyle: StageMotionStyle? = null,
        explicitActionOverride: VrmActionMode? = null,
        springChains: List<VrmSpringChain> = emptyList(),
        devOverride: VrmDevTestOverride? = null,
    ): VrmHumanoidPose {
        val dt = dtSeconds.coerceIn(0.001f, 0.05f)
        clock = (clock + dt) % 10_000f
        val isFemale = spec.category == AssistantCategory.Female
        val personality = AnimePersonalityProfile.forSpec(spec)

        // 1. Re-run dynamic AI/context decision engine cleanly when turn/intent/phrase advances.
        val userKey = userMessage.trim().lowercase()
        val replyKey = reply.trim().lowercase()
        val aiSerial = signal.avatarAiIntent?.serial ?: -1
        var forceNow = false
        if (signal.turnSerial != lastTurnSerial) {
            if (lastTurnSerial >= 0) forceNow = true
            lastTurnSerial = signal.turnSerial
        }
        if (aiSerial != lastAiSerial) {
            lastAiSerial = aiSerial
            if (aiSerial >= 0) forceNow = true
        }
        if (userKey != lastUserKey || replyKey != lastReplyKey) {
            lastUserKey = userKey
            lastReplyKey = replyKey
            forceNow = true
        }
        decisionTimer -= dt
        if (forceNow || decisionTimer <= 0f || currentDecision == null) {
            decisionStep++
            val dec = decisionEngine.decide(
                phase = phase,
                spec = spec,
                emotion = emotion,
                signal = signal,
                userMessage = userMessage,
                reply = reply,
                forceNovelty = forceNow,
            )
            currentDecision = dec
            val rateNow = if (phase == Phase.Speaking && signal.hasLiveAudio) signal.speakingRate else 1.0f
            decisionTimer = decisionEngine.nextPhraseIntervalSeconds(
                phase = phase,
                mode = dec.conversationMode,
                speechRate = rateNow,
                personality = personality,
                turnStep = decisionStep,
            )
        }
        val dec = currentDecision!!

        // 2. Resolve active real 3D action mode with strict gender gating.
        val cueAction = VrmActionMode.detectActionCue(
            text = (if (phase == Phase.Speaking) reply else userMessage).ifBlank { userMessage },
            category = spec.category,
        )
        val stageMapped = explicitStageStyle?.takeIf { it != StageMotionStyle.Calm }?.let {
            VrmActionMode.fromStageStyle(it, spec.category)
        }
        val decisionAction = when {
            dec.triggerHop -> VrmActionMode.Jump
            dec.preferSitRest -> VrmActionMode.Sit
            dec.recommendedStyle != null -> VrmActionMode.fromStageStyle(dec.recommendedStyle, spec.category)
            dec.armGestureL == ArmGesture.HandNearFace || dec.armGestureR == ArmGesture.HandNearFace ->
                VrmActionMode.enforceGenderPolicy(VrmActionMode.CheekTouch, spec.category)
            dec.armGestureL == ArmGesture.WaveArc || dec.armGestureR == ArmGesture.WaveArc -> VrmActionMode.Wave
            dec.armGestureL == ArmGesture.PointExplain || dec.armGestureR == ArmGesture.PointExplain -> VrmActionMode.Point
            dec.conversationMode == ConversationMode.Serious -> VrmActionMode.ArmsCrossed
            dec.conversationMode == ConversationMode.Playful && isFemale -> VrmActionMode.HandsOnWaist
            dec.conversationMode == ConversationMode.Greeting || dec.conversationMode == ConversationMode.Farewell -> VrmActionMode.Wave
            phase == Phase.Listening -> VrmActionMode.Poise
            else -> VrmActionMode.Idle
        }
        val effectiveOverride = devOverride?.actionOverride ?: explicitActionOverride
        val nextAction = VrmActionMode.enforceGenderPolicy(
            effectiveOverride ?: stageMapped ?: cueAction ?: decisionAction,
            spec.category,
        )
        if (nextAction != currentAction) {
            currentAction = nextAction
            actionClock = 0f
        } else {
            actionClock += dt
        }

        // 3. Facial blendshapes, blink, eye gaze, and Hindi/Marathi/Hinglish/English lip-sync.
        val exprOut = expressionSolver.solve(
            dtSeconds = dt,
            phase = phase,
            emotion = dec.emotion,
            signal = signal,
            fallbackLevel = fallbackLevel,
            userMessage = userMessage,
            reply = reply,
            personality = personality,
        )
        val finalExprWeights = LinkedHashMap<VrmExpression, Float>(exprOut.weights)
        var effectiveEyeYaw = exprOut.eyeYawDeg
        var effectiveEyePitch = exprOut.eyePitchDeg
        var effectiveMoodLabel = exprOut.moodLabel
        var effectiveVisemeLabel = exprOut.visemeLabel

        if (devOverride != null) {
            devOverride.forcedExpression?.let { forced ->
                listOf(
                    VrmExpression.Neutral,
                    VrmExpression.Happy,
                    VrmExpression.Angry,
                    VrmExpression.Sad,
                    VrmExpression.Relaxed,
                    VrmExpression.Surprised,
                ).forEach { finalExprWeights[it] = if (it == forced) devOverride.forcedExpressionWeight.coerceIn(0f, 1f) else 0f }
                effectiveMoodLabel = "${forced.name} (${(devOverride.forcedExpressionWeight * 100).toInt()}%)"
            }
            if (devOverride.forceBlink) finalExprWeights[VrmExpression.Blink] = 1f
            if (devOverride.forceBlinkLeft) finalExprWeights[VrmExpression.BlinkLeft] = 1f
            if (devOverride.forceBlinkRight) finalExprWeights[VrmExpression.BlinkRight] = 1f
            if (devOverride.gazeYawDeg != 0f || devOverride.gazePitchDeg != 0f) {
                effectiveEyeYaw = devOverride.gazeYawDeg
                effectiveEyePitch = devOverride.gazePitchDeg
                finalExprWeights[VrmExpression.LookRight] = if (effectiveEyeYaw > 1f) (effectiveEyeYaw / 14f).coerceIn(0f, 1f) else 0f
                finalExprWeights[VrmExpression.LookLeft] = if (effectiveEyeYaw < -1f) (-effectiveEyeYaw / 14f).coerceIn(0f, 1f) else 0f
                finalExprWeights[VrmExpression.LookUp] = if (effectiveEyePitch > 1f) (effectiveEyePitch / 12f).coerceIn(0f, 1f) else 0f
                finalExprWeights[VrmExpression.LookDown] = if (effectiveEyePitch < -1f) (-effectiveEyePitch / 12f).coerceIn(0f, 1f) else 0f
            }
            devOverride.forcedViseme?.let { vis ->
                listOf(VrmExpression.Aa, VrmExpression.Ih, VrmExpression.Ou, VrmExpression.Ee, VrmExpression.Oh).forEach {
                    finalExprWeights[it] = if (it == vis) devOverride.simulatedSpeechLevel.coerceIn(0f, 1f) else 0f
                }
                effectiveVisemeLabel = vis.presetName.uppercase()
            }
        }

        // 4. Build target 53-bone local delta rotations using IK + layered human kinematics.
        val targets = HashMap<VrmBone, Quat>(VrmBone.entries.size)
        var targetHips = Vec3.ZERO
        var targetRootYaw = dec.bodyTurnYaw * (if (isFemale) 14f else 9f)
        var leftHandTarget: Vec3? = null
        var rightHandTarget: Vec3? = null
        var leftElbowPole = Vec3(-0.34f, 1.05f, -0.22f)
        var rightElbowPole = Vec3(0.34f, 1.05f, -0.22f)
        var leftFingerPose = FingerPose.Relaxed
        var rightFingerPose = FingerPose.Relaxed
        var leftFootTarget: Vec3? = null
        var rightFootTarget: Vec3? = null
        var leftKneePole = Vec3(-0.14f, 0.50f, 0.45f)
        var rightKneePole = Vec3(0.14f, 0.50f, 0.45f)

        val breath = sin(clock * (1.85f + dec.bounceEnergy * 0.4f))
        val sway = sin(clock * 0.92f)
        val bounce = abs(sin(clock * 3.8f)) * dec.bounceEnergy
        var spinePitch = 2.0f + breath * 1.4f + dec.bodyLeanY * 8.0f
        var spineRoll = dec.bodyLeanX * 6.5f + sway * (if (isFemale) 2.6f else 1.3f)
        var spineYaw = dec.bodyTurnYaw * 6.0f
        var headPitch = (if (phase == Phase.Listening) -2.5f else 0f) + exprOut.eyePitchDeg * 0.28f + breath * 1.2f
        var headYaw = exprOut.eyeYawDeg * 0.35f + sin(clock * 0.65f) * 3.0f
        var headRoll = dec.bodyLeanX * -5.0f + (if (emotion == AnimeEmotion.Curiosity || phase == Phase.Listening) (if (isFemale) 7.5f else 4.2f) else sway * 1.8f)

        val shoulderLPop = dec.shoulderPopL * 6.5f
        val shoulderRPop = dec.shoulderPopR * 6.5f
        var waistY = 0f

        when (currentAction) {
            VrmActionMode.Idle, VrmActionMode.Stand -> {
                waistY = breath * 0.008f
                targetHips = Vec3(sway * (if (isFemale) 0.016f else 0.006f), waistY, 0f)
                // Relaxed natural arms hanging near hips with slight outward clearance (zero torso clipping).
                leftHandTarget = Vec3(-0.24f, 0.88f + breath * 0.015f, 0.06f)
                rightHandTarget = Vec3(0.24f, 0.88f + breath * 0.015f, 0.06f)
                if (dec.armGestureL == ArmGesture.OpenExpress) leftHandTarget = Vec3(-0.36f, 1.12f, 0.22f)
                if (dec.armGestureR == ArmGesture.OpenExpress) rightHandTarget = Vec3(0.36f, 1.12f, 0.22f)
                if (dec.armGestureL == ArmGesture.HandOnChest) {
                    leftHandTarget = Vec3(-0.08f, 1.22f, 0.22f)
                    leftFingerPose = FingerPose.OpenSpread
                }
                if (dec.armGestureR == ArmGesture.HandOnChest) {
                    rightHandTarget = Vec3(0.08f, 1.22f, 0.22f)
                    rightFingerPose = FingerPose.OpenSpread
                }
            }
            VrmActionMode.Poise -> {
                waistY = breath * 0.006f
                targetHips = Vec3(if (isFemale) 0.024f else 0.008f, waistY, 0.01f)
                spineRoll += if (isFemale) -3.5f else -1.5f
                headPitch -= 2.2f
                headRoll += if (isFemale) 6.5f else 3.2f
                rightHandTarget = if (phase == Phase.Listening) Vec3(0.11f, 1.38f, 0.20f) else Vec3(0.26f, 0.90f, 0.08f)
                rightFingerPose = if (phase == Phase.Listening) FingerPose.CheekCurl else FingerPose.Relaxed
                leftHandTarget = Vec3(-0.25f, 0.90f, 0.08f)
            }
            VrmActionMode.Walk, VrmActionMode.Catwalk -> {
                val isCatwalk = currentAction == VrmActionMode.Catwalk && isFemale
                val freq = if (isCatwalk) 3.4f else 4.2f
                val w = actionClock * freq
                val stepSin = sin(w)
                val stepCos = cos(w)
                val strideZ = if (isCatwalk) 0.24f else 0.22f
                val liftH = if (isCatwalk) 0.085f else 0.075f
                val hipSwayX = sin(w) * (if (isCatwalk) 0.048f else 0.020f)
                waistY = abs(stepCos) * 0.028f - 0.015f
                targetHips = Vec3(hipSwayX, waistY, 0f)
                targetRootYaw += sin(w) * (if (isCatwalk) 11f else 5.5f)
                spineYaw = -sin(w) * (if (isCatwalk) 14f else 9f)
                spineRoll = sin(w) * (if (isCatwalk) -6.5f else -2.5f)
                spinePitch = 4.0f
                val trackX = if (isCatwalk) 0.045f else 0.095f
                leftFootTarget = Vec3(-trackX, 0.04f + max(0f, stepSin) * liftH, stepSin * strideZ)
                rightFootTarget = Vec3(trackX, 0.04f + max(0f, -stepSin) * liftH, -stepSin * strideZ)
                // Counter-swinging arms for natural human gait.
                leftHandTarget = Vec3(-0.24f, 0.96f + max(0f, -stepSin) * 0.08f, -stepSin * 0.22f + 0.06f)
                rightHandTarget = Vec3(0.24f, 0.96f + max(0f, stepSin) * 0.08f, stepSin * 0.22f + 0.06f)
                leftFingerPose = FingerPose.Relaxed
                rightFingerPose = FingerPose.Relaxed
            }
            VrmActionMode.Run -> {
                val r = actionClock * 7.6f
                val s = sin(r)
                val c = cos(r)
                waistY = abs(c) * 0.058f - 0.032f
                targetHips = Vec3(s * 0.018f, waistY, 0.02f)
                spinePitch = 14f
                spineYaw = -s * 16f
                headPitch = -8f
                leftFootTarget = Vec3(-0.095f, 0.05f + max(0f, s) * 0.19f, s * 0.34f)
                rightFootTarget = Vec3(0.095f, 0.05f + max(0f, -s) * 0.19f, -s * 0.34f)
                leftHandTarget = Vec3(-0.22f, 1.16f + max(0f, -s) * 0.12f, -s * 0.28f + 0.22f)
                rightHandTarget = Vec3(0.22f, 1.16f + max(0f, s) * 0.12f, s * 0.28f + 0.22f)
                leftFingerPose = FingerPose.GentleFist
                rightFingerPose = FingerPose.GentleFist
            }
            VrmActionMode.Jump -> {
                // Smooth repeating 1.25s 3-phase jump arc: crouch anticipation -> airborne tuck -> cushioned land.
                val cycle = actionClock % 1.25f
                val (hipsY, kneeBend, armLift, pitch) = when {
                    cycle < 0.25f -> {
                        val u = cycle / 0.25f
                        val c = sin(u * PI.toFloat() * 0.5f)
                        JumpFrame(-0.18f * c, 0.16f * c, -0.10f * c, 12f * c)
                    }
                    cycle < 0.85f -> {
                        val u = (cycle - 0.25f) / 0.60f
                        val arc = sin(u * PI.toFloat())
                        JumpFrame(arc * 0.36f, 0.10f * arc, 0.56f * arc, -6f * arc)
                    }
                    else -> {
                        val u = (cycle - 0.85f) / 0.40f
                        val land = sin(u * PI.toFloat())
                        JumpFrame(-0.15f * land, 0.13f * land, 0.08f * land, 9f * land)
                    }
                }
                waistY = hipsY
                targetHips = Vec3(0f, hipsY, 0f)
                spinePitch = pitch
                val airFootLift = max(0f, hipsY * 0.85f) + kneeBend * 0.4f
                leftFootTarget = Vec3(-0.11f, 0.04f + airFootLift, -0.06f * kneeBend)
                rightFootTarget = Vec3(0.11f, 0.04f + airFootLift, -0.06f * kneeBend)
                leftHandTarget = Vec3(-0.34f, 1.15f + armLift, 0.16f)
                rightHandTarget = Vec3(0.34f, 1.15f + armLift, 0.16f)
                leftElbowPole = Vec3(-0.46f, 1.18f, -0.18f)
                rightElbowPole = Vec3(0.46f, 1.18f, -0.18f)
                leftFingerPose = FingerPose.OpenSpread
                rightFingerPose = FingerPose.OpenSpread
            }
            VrmActionMode.Sit -> {
                waistY = -0.38f
                targetHips = Vec3(0f, waistY, -0.04f)
                spinePitch = 5.5f + breath * 1.4f
                headPitch -= 3.5f
                // Thighs forward, shins vertically down to grounded feet.
                leftFootTarget = Vec3(-0.12f, 0.04f, 0.36f)
                rightFootTarget = Vec3(0.12f, 0.04f, 0.36f)
                leftKneePole = Vec3(-0.12f, 0.56f, 0.65f)
                rightKneePole = Vec3(0.12f, 0.56f, 0.65f)
                leftHandTarget = Vec3(-0.14f, 0.66f, 0.28f)
                rightHandTarget = Vec3(0.14f, 0.66f, 0.28f)
                leftFingerPose = FingerPose.Relaxed
                rightFingerPose = FingerPose.Relaxed
            }
            VrmActionMode.TurnAround -> {
                // True 3D 360° Y-axis root rotation (not a flat 2D flip).
                val turnPhase = (actionClock / 2.2f) % 1f
                targetRootYaw = turnPhase * 360f
                val step = sin(actionClock * 4.5f)
                waistY = abs(cos(actionClock * 4.5f)) * 0.02f
                targetHips = Vec3(0f, waistY, 0f)
                leftFootTarget = Vec3(-0.11f, 0.04f + max(0f, step) * 0.04f, step * 0.08f)
                rightFootTarget = Vec3(0.11f, 0.04f + max(0f, -step) * 0.04f, -step * 0.08f)
                leftHandTarget = Vec3(-0.28f, 1.06f, 0.12f)
                rightHandTarget = Vec3(0.28f, 1.06f, 0.12f)
                headYaw = -12f * sin(turnPhase * 2f * PI.toFloat())
            }
            VrmActionMode.Wave -> {
                val waveOsc = sin(actionClock * 6.8f)
                waistY = breath * 0.01f
                targetHips = Vec3(if (isFemale) 0.02f else 0.008f, waistY, 0f)
                spineRoll = -4.5f
                headRoll = 5.5f
                rightHandTarget = Vec3(0.36f + waveOsc * 0.09f, 1.56f + cos(actionClock * 6.8f) * 0.03f, 0.18f)
                rightElbowPole = Vec3(0.48f, 1.24f, -0.05f)
                rightFingerPose = FingerPose.Wave
                leftHandTarget = Vec3(-0.24f, 0.90f, 0.06f)
                leftFingerPose = FingerPose.Relaxed
            }
            VrmActionMode.Point -> {
                waistY = breath * 0.008f
                spineYaw = 9f
                headYaw = -5f
                rightHandTarget = Vec3(0.16f, 1.32f, 0.48f)
                rightElbowPole = Vec3(0.34f, 1.15f, -0.08f)
                rightFingerPose = FingerPose.PointIndex
                leftHandTarget = Vec3(-0.22f, 0.94f, 0.10f)
            }
            VrmActionMode.HandsOnWaist -> {
                waistY = breath * 0.008f
                targetHips = Vec3(if (isFemale) 0.03f else 0f, waistY, 0f)
                spinePitch = -2.5f
                leftHandTarget = Vec3(-0.19f, 0.94f, 0.02f)
                rightHandTarget = Vec3(0.19f, 0.94f, 0.02f)
                leftElbowPole = Vec3(-0.48f, 1.04f, -0.08f)
                rightElbowPole = Vec3(0.48f, 1.04f, -0.08f)
                leftFingerPose = FingerPose.GentleFist
                rightFingerPose = FingerPose.GentleFist
            }
            VrmActionMode.ArmsCrossed -> {
                waistY = breath * 0.006f
                spinePitch = -2.0f
                headPitch = 1.5f
                // Opposite forearms cross naturally over chest without interpenetrating torso.
                leftHandTarget = Vec3(0.13f, 1.16f, 0.24f)
                rightHandTarget = Vec3(-0.13f, 1.19f, 0.28f)
                leftElbowPole = Vec3(-0.34f, 1.02f, 0.12f)
                rightElbowPole = Vec3(0.34f, 1.04f, 0.16f)
                leftFingerPose = FingerPose.GentleFist
                rightFingerPose = FingerPose.GentleFist
            }
            VrmActionMode.CheekTouch -> {
                // Female-only playful cheek-framing gesture inspired by anime hoodie reference motion.
                val flutter = sin(actionClock * 5.2f) * 0.025f
                waistY = sin(actionClock * 2.6f) * 0.015f
                targetHips = Vec3(sin(actionClock * 1.9f) * 0.032f, waistY, 0f)
                headRoll = sin(actionClock * 1.9f) * 9.5f
                spineRoll = -headRoll * 0.35f
                leftHandTarget = Vec3(-0.16f, 1.48f + flutter, 0.20f)
                rightHandTarget = Vec3(0.16f, 1.48f - flutter, 0.20f)
                leftElbowPole = Vec3(-0.38f, 1.12f, 0.12f)
                rightElbowPole = Vec3(0.38f, 1.12f, 0.12f)
                leftFingerPose = FingerPose.CheekCurl
                rightFingerPose = FingerPose.CheekCurl
            }
            VrmActionMode.HipHop, VrmActionMode.Groove -> {
                val beat = actionClock * (if (currentAction == VrmActionMode.HipHop) 5.8f else 4.6f)
                val b = abs(sin(beat))
                val s = sin(beat * 0.5f)
                waistY = -b * (if (currentAction == VrmActionMode.HipHop) 0.085f else 0.055f)
                targetHips = Vec3(s * 0.055f, waistY, 0f)
                targetRootYaw += s * 16f
                spineRoll = -s * 8.5f
                spinePitch = 5.0f + b * 6f
                headPitch = b * 9f
                leftFootTarget = Vec3(-0.16f, 0.04f, s * 0.05f)
                rightFootTarget = Vec3(0.16f, 0.04f, -s * 0.05f)
                leftHandTarget = Vec3(-0.32f + s * 0.10f, 1.18f + cos(beat) * 0.12f, 0.24f)
                rightHandTarget = Vec3(0.32f + s * 0.10f, 1.24f - cos(beat) * 0.12f, 0.24f)
                leftFingerPose = if (isFemale) FingerPose.Peace else FingerPose.OpenSpread
                rightFingerPose = FingerPose.OpenSpread
            }
            VrmActionMode.NodYes -> {
                val nod = sin(actionClock * 5.2f)
                headPitch = 10f + nod * 12f
                spinePitch = 3f + nod * 3f
                leftHandTarget = Vec3(-0.24f, 0.90f, 0.06f)
                rightHandTarget = Vec3(0.24f, 0.90f, 0.06f)
            }
            VrmActionMode.ShakeNo -> {
                val shake = sin(actionClock * 6.0f)
                headYaw = shake * 18f
                spineYaw = shake * 4f
                rightHandTarget = Vec3(0.26f + shake * 0.04f, 1.26f, 0.28f)
                rightFingerPose = FingerPose.OpenSpread
                leftHandTarget = Vec3(-0.24f, 0.90f, 0.06f)
            }
            VrmActionMode.Bow -> {
                val env = sin((actionClock.coerceIn(0f, 1.8f) / 1.8f) * PI.toFloat())
                spinePitch = env * 34f
                headPitch = env * 10f
                waistY = -env * 0.04f
                targetHips = Vec3(0f, waistY, -env * 0.05f)
                leftHandTarget = Vec3(-0.14f, 1.02f - env * 0.14f, 0.24f)
                rightHandTarget = Vec3(0.14f, 1.02f - env * 0.14f, 0.24f)
            }
        }

        // Core torso / neck / head / eyes
        targets[VrmBone.Hips] = Quat.fromEulerDeg(spinePitch * 0.2f, 0f, spineRoll * 0.35f)
        targets[VrmBone.Spine] = Quat.fromEulerDeg(spinePitch * 0.45f, spineYaw * 0.4f, spineRoll * 0.45f)
        targets[VrmBone.Chest] = Quat.fromEulerDeg(spinePitch * 0.35f, spineYaw * 0.35f, spineRoll * 0.30f)
        targets[VrmBone.UpperChest] = Quat.fromEulerDeg(spinePitch * 0.20f, spineYaw * 0.25f, spineRoll * 0.20f)
        targets[VrmBone.Neck] = Quat.fromEulerDeg(headPitch * 0.42f, headYaw * 0.42f, headRoll * 0.42f)
        targets[VrmBone.Head] = Quat.fromEulerDeg(headPitch * 0.58f, headYaw * 0.58f, headRoll * 0.58f)
        targets[VrmBone.LeftEye] = Quat.fromEulerDeg(effectiveEyePitch, effectiveEyeYaw, 0f)
        targets[VrmBone.RightEye] = Quat.fromEulerDeg(effectiveEyePitch, effectiveEyeYaw, 0f)
        targets[VrmBone.LeftShoulder] = Quat.fromEulerDeg(0f, 0f, shoulderLPop)
        targets[VrmBone.RightShoulder] = Quat.fromEulerDeg(0f, 0f, -shoulderRPop)

        // Subtle jaw assist during vowel openness (works alongside blendshapes).
        val jawOpen = max(finalExprWeights[VrmExpression.Aa] ?: 0f, finalExprWeights[VrmExpression.Oh] ?: 0f)
        targets[VrmBone.Jaw] = Quat.fromEulerDeg(jawOpen * 10f, 0f, 0f)

        // 5. Analytic 2-bone IK for BOTH arms (constant rigid bone lengths, zero stretching!).
        val shoulderPosL = Vec3(-0.18f, 1.38f + waistY, 0f)
        val shoulderPosR = Vec3(0.18f, 1.38f + waistY, 0f)
        leftHandTarget?.let { target ->
            val ikL = solveTwoBoneIk(
                rootPos = shoulderPosL,
                targetPos = target,
                poleHintPos = leftElbowPole,
                upperLen = ARM_UPPER_LEN,
                lowerLen = ARM_LOWER_LEN,
                restUpperDir = Vec3(-1f, 0f, 0f), // Standard VRM T-pose rest direction
                restLowerDir = Vec3(-1f, 0f, 0f),
            )
            targets[VrmBone.LeftUpperArm] = ikL.rootDelta
            targets[VrmBone.LeftLowerArm] = ikL.midDelta
            val wristFlutter = sin(clock * 5.2f) * (dec.fingerFlutter * 10f)
            targets[VrmBone.LeftHand] = Quat.fromEulerDeg(wristFlutter * 0.4f, wristFlutter, 0f)
        }
        rightHandTarget?.let { target ->
            val ikR = solveTwoBoneIk(
                rootPos = shoulderPosR,
                targetPos = target,
                poleHintPos = rightElbowPole,
                upperLen = ARM_UPPER_LEN,
                lowerLen = ARM_LOWER_LEN,
                restUpperDir = Vec3(1f, 0f, 0f), // Standard VRM T-pose rest direction
                restLowerDir = Vec3(1f, 0f, 0f),
            )
            targets[VrmBone.RightUpperArm] = ikR.rootDelta
            targets[VrmBone.RightLowerArm] = ikR.midDelta
            val wristFlutter = if (currentAction == VrmActionMode.Wave) {
                sin(actionClock * 8.4f) * 20f
            } else {
                cos(clock * 5.0f) * (dec.fingerFlutter * 10f)
            }
            targets[VrmBone.RightHand] = Quat.fromEulerDeg(wristFlutter * 0.35f, wristFlutter, 0f)
        }

        // 6. Analytic 2-bone IK for BOTH legs (grounded Walk, Run, Catwalk, Sit, Jump, HipHop).
        val hipPosL = Vec3(-0.095f, 0.86f + waistY, 0f)
        val hipPosR = Vec3(0.095f, 0.86f + waistY, 0f)
        val fL = leftFootTarget ?: Vec3(-0.105f, 0.04f, 0f)
        val fR = rightFootTarget ?: Vec3(0.105f, 0.04f, 0f)
        val ikLegL = solveTwoBoneIk(
            rootPos = hipPosL,
            targetPos = fL,
            poleHintPos = leftKneePole,
            upperLen = LEG_UPPER_LEN,
            lowerLen = LEG_LOWER_LEN,
            restUpperDir = Vec3(0f, -1f, 0f),
            restLowerDir = Vec3(0f, -1f, 0f),
        )
        val ikLegR = solveTwoBoneIk(
            rootPos = hipPosR,
            targetPos = fR,
            poleHintPos = rightKneePole,
            upperLen = LEG_UPPER_LEN,
            lowerLen = LEG_LOWER_LEN,
            restUpperDir = Vec3(0f, -1f, 0f),
            restLowerDir = Vec3(0f, -1f, 0f),
        )
        targets[VrmBone.LeftUpperLeg] = ikLegL.rootDelta
        targets[VrmBone.LeftLowerLeg] = ikLegL.midDelta
        targets[VrmBone.LeftFoot] = Quat.fromEulerDeg(if (currentAction == VrmActionMode.Jump) 18f else 0f, 0f, 0f)
        targets[VrmBone.LeftToes] = Quat.fromEulerDeg(if (currentAction == VrmActionMode.Walk || currentAction == VrmActionMode.Run) -8f else 0f, 0f, 0f)

        targets[VrmBone.RightUpperLeg] = ikLegR.rootDelta
        targets[VrmBone.RightLowerLeg] = ikLegR.midDelta
        targets[VrmBone.RightFoot] = Quat.fromEulerDeg(if (currentAction == VrmActionMode.Jump) 18f else 0f, 0f, 0f)
        targets[VrmBone.RightToes] = Quat.fromEulerDeg(if (currentAction == VrmActionMode.Walk || currentAction == VrmActionMode.Run) -8f else 0f, 0f, 0f)

        // 7. Individual articulation for ALL 30 finger phalanx bones (15 left + 15 right).
        val effectiveLeftFingers = devOverride?.leftFingerPoseOverride ?: leftFingerPose
        val effectiveRightFingers = devOverride?.rightFingerPoseOverride ?: rightFingerPose
        applyFingerPose(targets, isLeft = true, pose = effectiveLeftFingers, flutter = dec.fingerFlutter, clock = clock)
        applyFingerPose(targets, isLeft = false, pose = effectiveRightFingers, flutter = dec.fingerFlutter, clock = clock + 0.7f)

        // Optional developer single-bone inspector delta rotation layered on top for bone axis check.
        val inspectBone = devOverride?.inspectBone
        if (inspectBone != null && abs(devOverride.inspectBoneDeg) > 0.1f) {
            val baseQ = targets[inspectBone] ?: Quat.IDENTITY
            val testQ = Quat.fromEulerDeg(devOverride.inspectBoneDeg, devOverride.inspectBoneDeg * 0.35f, 0f)
            targets[inspectBone] = (testQ * baseQ).normalized()
        }

        // 8. Smooth quaternion slerp blending so transitions between actions are silky & organic.
        val kRot = 1f - exp(-10.5f * dt)
        val kHips = 1f - exp(-9.5f * dt)
        val kYaw = 1f - exp(-7.5f * dt)
        targets.forEach { (bone, targetQ) ->
            val prevQ = smoothedRotations[bone] ?: targetQ
            smoothedRotations[bone] = prevQ.slerp(targetQ, kRot)
        }
        smoothedHips = Vec3(
            smoothedHips.x + (targetHips.x - smoothedHips.x) * kHips,
            smoothedHips.y + (targetHips.y - smoothedHips.y) * kHips,
            smoothedHips.z + (targetHips.z - smoothedHips.z) * kHips,
        )
        // Shortest-arc wrap for continuous 360° root yaw rotation.
        var yawDiff = (targetRootYaw - smoothedRootYaw) % 360f
        if (yawDiff > 180f) yawDiff -= 360f
        if (yawDiff < -180f) yawDiff += 360f
        smoothedRootYaw = (smoothedRootYaw + yawDiff * kYaw) % 360f

        // 9. Secondary SpringBone physics fed by true root velocity, acceleration & optional test impulse.
        val vel = (smoothedHips - prevHips) * (1f / dt)
        val accel = (vel - prevVelocity) * (1f / dt)
        val turnAngVel = (smoothedRootYaw - prevRootYaw) / dt
        prevHips = smoothedHips
        prevVelocity = vel
        prevRootYaw = smoothedRootYaw

        if (devOverride != null && devOverride.springImpulseSerial != lastImpulseSerial) {
            lastImpulseSerial = devOverride.springImpulseSerial
            activeImpulseTimer = 0.65f
        }
        val impulseAccel = if (activeImpulseTimer > 0f) {
            activeImpulseTimer = (activeImpulseTimer - dt).coerceAtLeast(0f)
            val s = sin(clock * 16f)
            Vec3(s * 3.4f, 2.2f, cos(clock * 13f) * 3.0f)
        } else {
            Vec3.ZERO
        }

        val springsEnabled = devOverride?.springPhysicsEnabled != false
        val springRotations = if (springsEnabled) {
            springPhysics.step(
                dtSeconds = dt,
                chains = springChains,
                rootAccel = Vec3(
                    (accel.x + impulseAccel.x).coerceIn(-4f, 4f),
                    (accel.y + impulseAccel.y).coerceIn(-4f, 4f),
                    (accel.z + impulseAccel.z).coerceIn(-4f, 4f),
                ),
                bodyTurnAngularVel = turnAngVel.coerceIn(-360f, 360f),
                headYawDeg = headYaw,
                headPitchDeg = headPitch,
                bounceEnergy = dec.bounceEnergy + bounce * 0.4f + (if (activeImpulseTimer > 0f) 0.85f else 0f),
                isFemale = isFemale,
            )
        } else {
            emptyMap()
        }

        return VrmHumanoidPose(
            hipsOffset = smoothedHips,
            rootYawDeg = smoothedRootYaw,
            boneRotations = HashMap(smoothedRotations),
            expressions = finalExprWeights,
            springNodeRotations = springRotations,
            activeAction = currentAction,
            activeMoodLabel = effectiveMoodLabel,
            activeVisemeLabel = effectiveVisemeLabel,
        )
    }

    private data class JumpFrame(
        val hipsY: Float,
        val kneeBend: Float,
        val armLift: Float,
        val pitch: Float,
    )

    private fun applyFingerPose(
        out: MutableMap<VrmBone, Quat>,
        isLeft: Boolean,
        pose: FingerPose,
        flutter: Float,
        clock: Float,
    ) {
        val sign = if (isLeft) 1f else -1f
        val waveMicro = sin(clock * 4.4f) * flutter * 8f
        // Per-finger `(proximal, intermediate, distal)` curl degrees in natural human flexion direction.
        val (thumb, index, middle, ring, little) = when (pose) {
            FingerPose.Relaxed -> FingerTuple(
                curl = Triple(10f, 12f, 8f),
                index = Triple(16f + waveMicro * 0.3f, 20f, 14f),
                middle = Triple(22f, 24f, 16f),
                ring = Triple(28f, 30f, 20f),
                little = Triple(34f, 34f, 24f),
            )
            FingerPose.OpenSpread, FingerPose.Wave -> FingerTuple(
                curl = Triple(-6f, 0f, 2f),
                index = Triple(2f + waveMicro * 0.4f, 4f, 4f),
                middle = Triple(2f - waveMicro * 0.3f, 4f, 4f),
                ring = Triple(4f + waveMicro * 0.25f, 6f, 4f),
                little = Triple(8f, 6f, 6f),
            )
            FingerPose.PointIndex -> FingerTuple(
                curl = Triple(28f, 26f, 18f),
                index = Triple(-2f, 0f, 0f), // Index cleanly extended!
                middle = Triple(78f, 84f, 52f),
                ring = Triple(82f, 88f, 56f),
                little = Triple(84f, 88f, 58f),
            )
            FingerPose.GentleFist -> FingerTuple(
                curl = Triple(36f, 42f, 30f),
                index = Triple(70f, 76f, 50f),
                middle = Triple(74f, 80f, 54f),
                ring = Triple(76f, 82f, 56f),
                little = Triple(78f, 84f, 58f),
            )
            FingerPose.Peace -> FingerTuple(
                curl = Triple(34f, 28f, 20f),
                index = Triple(-4f, 0f, 0f),
                middle = Triple(-2f, 0f, 0f),
                ring = Triple(80f, 84f, 52f),
                little = Triple(82f, 86f, 54f),
            )
            FingerPose.CheekCurl -> FingerTuple(
                curl = Triple(14f, 16f, 12f),
                index = Triple(24f + waveMicro * 0.4f, 28f, 20f),
                middle = Triple(28f - waveMicro * 0.3f, 32f, 22f),
                ring = Triple(32f, 34f, 24f),
                little = Triple(36f, 38f, 26f),
            )
        }

        if (isLeft) {
            out[VrmBone.LeftThumbMetacarpal] = Quat.fromEulerDeg(thumb.first * 0.5f, 14f, thumb.first * 0.4f * sign)
            out[VrmBone.LeftThumbProximal] = Quat.fromEulerDeg(0f, thumb.second * sign, 0f)
            out[VrmBone.LeftThumbDistal] = Quat.fromEulerDeg(0f, thumb.third * sign, 0f)
            writeFinger(out, VrmBone.LeftIndexProximal, VrmBone.LeftIndexIntermediate, VrmBone.LeftIndexDistal, index, sign, 6f)
            writeFinger(out, VrmBone.LeftMiddleProximal, VrmBone.LeftMiddleIntermediate, VrmBone.LeftMiddleDistal, middle, sign, 0f)
            writeFinger(out, VrmBone.LeftRingProximal, VrmBone.LeftRingIntermediate, VrmBone.LeftRingDistal, ring, sign, -5f)
            writeFinger(out, VrmBone.LeftLittleProximal, VrmBone.LeftLittleIntermediate, VrmBone.LeftLittleDistal, little, sign, -10f)
        } else {
            out[VrmBone.RightThumbMetacarpal] = Quat.fromEulerDeg(thumb.first * 0.5f, -14f, thumb.first * 0.4f * sign)
            out[VrmBone.RightThumbProximal] = Quat.fromEulerDeg(0f, thumb.second * sign, 0f)
            out[VrmBone.RightThumbDistal] = Quat.fromEulerDeg(0f, thumb.third * sign, 0f)
            writeFinger(out, VrmBone.RightIndexProximal, VrmBone.RightIndexIntermediate, VrmBone.RightIndexDistal, index, sign, -6f)
            writeFinger(out, VrmBone.RightMiddleProximal, VrmBone.RightMiddleIntermediate, VrmBone.RightMiddleDistal, middle, sign, 0f)
            writeFinger(out, VrmBone.RightRingProximal, VrmBone.RightRingIntermediate, VrmBone.RightRingDistal, ring, sign, 5f)
            writeFinger(out, VrmBone.RightLittleProximal, VrmBone.RightLittleIntermediate, VrmBone.RightLittleDistal, little, sign, 10f)
        }
    }

    private fun writeFinger(
        out: MutableMap<VrmBone, Quat>,
        prox: VrmBone,
        inter: VrmBone,
        dist: VrmBone,
        curl: Triple<Float, Float, Float>,
        sign: Float,
        splayDeg: Float,
    ) {
        out[prox] = Quat.fromEulerDeg(0f, splayDeg, -curl.first * sign)
        out[inter] = Quat.fromEulerDeg(0f, 0f, -curl.second * sign)
        out[dist] = Quat.fromEulerDeg(0f, 0f, -curl.third * sign)
    }

    private data class FingerTuple(
        val curl: Triple<Float, Float, Float>,
        val index: Triple<Float, Float, Float>,
        val middle: Triple<Float, Float, Float>,
        val ring: Triple<Float, Float, Float>,
        val little: Triple<Float, Float, Float>,
    )

    companion object {
        const val ARM_UPPER_LEN = 0.28f
        const val ARM_LOWER_LEN = 0.25f
        const val LEG_UPPER_LEN = 0.43f
        const val LEG_LOWER_LEN = 0.42f
    }
}
