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
import kotlin.math.atan2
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
    /** Female-only playful cheek-framing touch; remapped to thoughtful neutral pose on males. */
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

        /** Detects explicit action cues from multilingual text using word boundaries to prevent substring false triggers (e.g., "nahi" != "hi"). */
        fun detectActionCue(text: String, category: AssistantCategory): VrmActionMode? {
            val low = text.trim().lowercase()
            if (low.isEmpty()) return null
            val raw = when {
                hasWord(low, "run", "running", "sprint", "bhago", "daudo", "धाव", "पळ") -> Run
                hasPhrase(low, "arms crossed", "cross arms", "fold arms", "hath bandh", "haath baandh") -> ArmsCrossed
                hasPhrase(low, "hands on waist", "hand on waist", "hands on hips", "kamar par", "kamar pe") -> HandsOnWaist
                hasWord(low, "point", "ishara", "dikhao", "dikha") -> Point
                hasPhrase(low, "turn around", "ghoom jao", "ghoomo", "ghumo", "palat") || hasWord(low, "spin", "360", "फिर", "वळ") -> TurnAround
                hasWord(low, "jump", "hop", "koodo", "kudo", "उडी") -> Jump
                hasPhrase(low, "sit down", "take a seat", "baith jao") || hasWord(low, "baith", "baitho", "बस", "बैठ") -> Sit
                hasPhrase(low, "stand up", "khade ho") || hasWord(low, "utho", "उठ") -> Stand
                hasPhrase(low, "ramp walk") || hasWord(low, "catwalk", "runway") -> Catwalk
                hasWord(low, "walk", "chalo", "चाल") -> Walk
                hasWord(low, "wave", "hello", "hey", "bye", "namaste", "tata", "hi") -> Wave
                hasWord(low, "bow", "shukriya") || hasPhrase(low, "thank you", "jhuk") -> Bow
                hasWord(low, "nod", "haan", "bilkul") -> NodYes
                hasPhrase(low, "shake head") || hasWord(low, "nope") -> ShakeNo
                hasPhrase(low, "cheek touch", "cute pose", "face touch") -> CheekTouch
                else -> null
            }
            return raw?.let { enforceGenderPolicy(it, category) }
        }

        private fun hasPhrase(text: String, vararg phrases: String): Boolean =
            phrases.any { phrase ->
                val idx = text.indexOf(phrase)
                if (idx < 0) return@any false
                val beforeOk = idx == 0 || !text[idx - 1].isLetterOrDigit()
                val afterIdx = idx + phrase.length
                val afterOk = afterIdx >= text.length || !text[afterIdx].isLetterOrDigit()
                beforeOk && afterOk
            }

        private fun hasWord(text: String, vararg words: String): Boolean =
            hasPhrase(text, *words)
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
 *
 * Eye visibility guarantees:
 * - Natural blink clusters (occasional realistic double-blink) instead of constant eye closure.
 * - Joy/Happy/Funny keep smile weights balanced so VRM eyelid morphs never vanish eyes continuously.
 * - Unified gaze convention: `eyeYawDeg > 0` looks right, `eyePitchDeg > 0` looks UP, clamped safely
 *   inside the eye opening so the iris never slips behind sclera or eyelids.
 */
class VrmExpressionSolver {
    private var blinkTimer = 2.4f
    private var blinkElapsed = -1f
    private var blinkDuration = 0.14f
    private var doubleBlinkPending = false
    private var saccadeTimer = 1.6f
    private var saccadeYawTarget = 0f
    private var saccadePitchTarget = 0f
    private var curGazeYaw = 0f
    private var curGazePitch = 0f
    private var blinkSeq = 0
    private var smoothedWeights = FloatArray(VrmExpression.entries.size)
    private var targets = FloatArray(VrmExpression.entries.size)
    private var clock = 0f
    private var heldViseme: VrmExpression? = null
    private var visemeHoldSec = 0f

    data class Output(
        val weights: Map<VrmExpression, Float>,
        val eyeYawDeg: Float,
        val eyePitchDeg: Float,
        val moodLabel: String,
        val visemeLabel: String,
    )

    fun reset() {
        blinkTimer = 2.4f
        blinkElapsed = -1f
        doubleBlinkPending = false
        saccadeTimer = 1.6f
        saccadeYawTarget = 0f
        saccadePitchTarget = 0f
        curGazeYaw = 0f
        curGazePitch = 0f
        smoothedWeights.fill(0f)
        targets.fill(0f)
        clock = 0f
        heldViseme = null
        visemeHoldSec = 0f
    }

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
        targets.fill(0f)

        // 1. Detect explicit angry mood cue alongside existing 13 AnimeEmotion states.
        val isAngry = detectAngryMood(signal, userMessage, reply, phase)
        val moodLabel = if (isAngry) "Angry" else emotion.label

        when {
            isAngry -> {
                targets[VrmExpression.Angry.ordinal] = 0.86f
            }
            emotion == AnimeEmotion.Happy -> {
                targets[VrmExpression.Happy.ordinal] = 0.56f
                targets[VrmExpression.Relaxed.ordinal] = 0.14f
            }
            emotion == AnimeEmotion.Excited -> {
                targets[VrmExpression.Happy.ordinal] = 0.64f
                targets[VrmExpression.Surprised.ordinal] = 0.18f
            }
            emotion == AnimeEmotion.Funny -> {
                targets[VrmExpression.Happy.ordinal] = 0.62f
                targets[VrmExpression.Relaxed.ordinal] = 0.22f
            }
            emotion == AnimeEmotion.Playful -> {
                targets[VrmExpression.Happy.ordinal] = 0.44f
                targets[VrmExpression.Relaxed.ordinal] = 0.24f
            }
            emotion == AnimeEmotion.Sad -> {
                targets[VrmExpression.Sad.ordinal] = 0.72f
            }
            emotion == AnimeEmotion.Crying -> {
                targets[VrmExpression.Sad.ordinal] = 0.92f
            }
            emotion == AnimeEmotion.Surprised -> {
                targets[VrmExpression.Surprised.ordinal] = 0.88f
            }
            emotion == AnimeEmotion.Confusion -> {
                targets[VrmExpression.Surprised.ordinal] = 0.26f
                targets[VrmExpression.Sad.ordinal] = 0.20f
            }
            emotion == AnimeEmotion.Curiosity -> {
                targets[VrmExpression.Surprised.ordinal] = 0.24f
                targets[VrmExpression.Happy.ordinal] = 0.20f
            }
            emotion == AnimeEmotion.Thinking -> {
                targets[VrmExpression.Neutral.ordinal] = 0.68f
                targets[VrmExpression.Relaxed.ordinal] = 0.16f
            }
            emotion == AnimeEmotion.Serious -> {
                targets[VrmExpression.Neutral.ordinal] = 0.82f
                targets[VrmExpression.Angry.ordinal] = 0.14f
            }
            emotion == AnimeEmotion.Listening -> {
                targets[VrmExpression.Relaxed.ordinal] = 0.22f
                targets[VrmExpression.Happy.ordinal] = 0.14f
            }
            else -> {
                targets[VrmExpression.Neutral.ordinal] = 0.72f
                targets[VrmExpression.Relaxed.ordinal] = 0.24f
            }
        }

        // 2. Direct real-time audio-driven lip-sync visemes (`aa`, `ih`, `ou`, `ee`, `oh`).
        // Zero synthetic oscillator: mouth openness tracks actual PCM envelope/transients directly,
        // with short vowel hysteresis to avoid jitter and snappy closure on pauses/silence.
        var activeVisemeLabel = "REST"
        var openVisemeAmount = 0f
        visemeHoldSec = (visemeHoldSec - dt).coerceAtLeast(0f)
        if (phase == Phase.Speaking) {
            val env = if (signal.hasLiveAudio) {
                if (signal.speakingPaused) 0f else signal.speakingEnvelope.coerceIn(0f, 1f)
            } else {
                fallbackLevel.coerceIn(0f, 1f)
            }
            val pulse = if (signal.hasLiveAudio && !signal.speakingPaused) {
                signal.syllablePulse.coerceIn(0f, 1f)
            } else {
                0f
            }
            val articulation = if (env > 0.045f) {
                (env * 0.86f + pulse * 0.22f).coerceIn(0f, 0.96f)
            } else {
                0f
            }
            if (articulation > 0.06f) {
                val hint = signal.visemeHint.uppercase()
                val rawViseme = when {
                    hint == "OO" || hint == "OU" || (signal.lowBandNorm > 0.78f && signal.speakingPitch < 0.36f) -> VrmExpression.Ou
                    hint == "OH" || (signal.lowBandNorm > 0.64f && signal.speakingPitch < 0.48f) -> VrmExpression.Oh
                    hint == "EE" || (signal.highBandNorm > 0.58f && signal.speakingPitch > 0.62f) -> VrmExpression.Ee
                    hint == "IH" || signal.highBandNorm > 0.52f -> VrmExpression.Ih
                    hint == "MM" && articulation < 0.22f -> null
                    else -> VrmExpression.Aa
                }
                val chosen = when {
                    rawViseme == null -> {
                        heldViseme = null
                        null
                    }
                    heldViseme != null && rawViseme != heldViseme && visemeHoldSec > 0f -> heldViseme
                    else -> {
                        if (rawViseme != heldViseme) {
                            heldViseme = rawViseme
                            visemeHoldSec = 0.055f
                        }
                        rawViseme
                    }
                }
                if (chosen != null) {
                    targets[chosen.ordinal] = articulation
                    openVisemeAmount = articulation
                    activeVisemeLabel = chosen.presetName.uppercase()
                    if (chosen == VrmExpression.Aa) {
                        targets[VrmExpression.Oh.ordinal] = articulation * 0.10f
                    } else if (chosen == VrmExpression.Ee) {
                        targets[VrmExpression.Ih.ordinal] = articulation * 0.18f
                    }
                } else {
                    activeVisemeLabel = "MM"
                }
            } else {
                heldViseme = null
                visemeHoldSec = 0f
                activeVisemeLabel = "MM"
            }
        } else {
            heldViseme = null
            visemeHoldSec = 0f
        }

        // Softly duck conflicting smile/frown mouth morphs during open vowels so visemes stay crisp & legible.
        if (openVisemeAmount > 0.08f) {
            val duck = (1f - openVisemeAmount * 0.58f).coerceIn(0.32f, 1f)
            targets[VrmExpression.Happy.ordinal] *= duck
            targets[VrmExpression.Sad.ordinal] *= duck
            targets[VrmExpression.Relaxed.ordinal] *= duck
        }

        // 3. Organic blink rhythm with occasional double-blink clusters (never chronically shut).
        blinkTimer -= dt
        if (blinkElapsed < 0f && blinkTimer <= 0f) {
            blinkElapsed = 0f
            blinkSeq++
            val fastCluster = doubleBlinkPending
            doubleBlinkPending = !fastCluster && (blinkSeq % 5 == 0)
            blinkDuration = when {
                fastCluster -> 0.11f
                emotion == AnimeEmotion.Listening || emotion == AnimeEmotion.Sad -> 0.17f
                else -> 0.12f + (sin(clock * 3.7f) * 0.5f + 0.5f) * 0.04f
            }
            val baseInterval = when {
                doubleBlinkPending -> 0.19f
                emotion == AnimeEmotion.Surprised -> 4.6f
                else -> 2.7f + (1f - personality.energyLevel) * 1.1f
            }
            blinkTimer = if (doubleBlinkPending) {
                baseInterval
            } else {
                baseInterval + (sin(clock * 1.91f) * 0.5f + 0.5f) * 2.2f
            }
        }
        var blinkW = 0f
        if (blinkElapsed >= 0f) {
            blinkElapsed += dt
            val u = blinkElapsed / blinkDuration
            if (u >= 1f) {
                blinkElapsed = -1f
            } else {
                // Smooth quick-close, softer-open curve.
                blinkW = sin(u * PI.toFloat()).coerceIn(0f, 1f)
            }
        }

        // Brief playful wink window only at peak oscillation; Funny stays bright & open (no 0.35 floor!).
        if (emotion == AnimeEmotion.Playful && sin(clock * 0.85f) > 0.90f && blinkW < 0.15f) {
            targets[VrmExpression.BlinkRight.ordinal] = 0.78f
            targets[VrmExpression.Blink.ordinal] = 0f
        } else {
            targets[VrmExpression.Blink.ordinal] = blinkW
        }

        // 4. Organic saccade eye-tracking clamped safely inside Mina's eye socket (`±7.5°` yaw, `±4.5°` pitch).
        saccadeTimer -= dt
        if (saccadeTimer <= 0f) {
            val h1 = sin(clock * 3.17f + personality.energyLevel * 5.3f)
            val h2 = cos(clock * 2.41f + 1.7f)
            when {
                emotion == AnimeEmotion.Thinking -> {
                    saccadeYawTarget = 4.6f + h1 * 2.4f
                    saccadePitchTarget = 3.2f + h2 * 1.3f
                    saccadeTimer = 1.4f + abs(h1) * 1.2f
                }
                phase == Phase.Listening -> {
                    saccadeYawTarget = h1 * 1.8f
                    saccadePitchTarget = h2 * 1.0f
                    saccadeTimer = 1.6f + abs(h2) * 1.4f
                }
                emotion == AnimeEmotion.Curiosity -> {
                    saccadeYawTarget = h1 * 4.2f
                    saccadePitchTarget = 1.6f + h2 * 1.2f
                    saccadeTimer = 1.1f + abs(h2) * 1.0f
                }
                emotion == AnimeEmotion.Sad || emotion == AnimeEmotion.Crying -> {
                    saccadeYawTarget = h1 * 2.4f
                    saccadePitchTarget = -3.8f + h2 * 0.7f
                    saccadeTimer = 2.0f + abs(h1) * 1.4f
                }
                else -> {
                    saccadeYawTarget = h1 * 3.0f
                    saccadePitchTarget = h2 * 1.6f
                    saccadeTimer = 1.8f + abs(h2) * 1.8f
                }
            }
        }
        val kGaze = 1f - exp(-7.5f * dt)
        curGazeYaw = (curGazeYaw + (saccadeYawTarget - curGazeYaw) * kGaze).coerceIn(-MAX_AUTO_GAZE_YAW, MAX_AUTO_GAZE_YAW)
        curGazePitch = (curGazePitch + (saccadePitchTarget - curGazePitch) * kGaze).coerceIn(-MAX_AUTO_GAZE_PITCH, MAX_AUTO_GAZE_PITCH)

        // Subtle matching gaze morphs (sign-consistent: +pitch = LookUp, +yaw = LookRight).
        if (curGazeYaw > 0.8f) targets[VrmExpression.LookRight.ordinal] = (curGazeYaw / 14f).coerceIn(0f, 0.55f)
        if (curGazeYaw < -0.8f) targets[VrmExpression.LookLeft.ordinal] = (-curGazeYaw / 14f).coerceIn(0f, 0.55f)
        if (curGazePitch > 0.6f) targets[VrmExpression.LookUp.ordinal] = (curGazePitch / 12f).coerceIn(0f, 0.45f)
        if (curGazePitch < -0.6f) targets[VrmExpression.LookDown.ordinal] = (-curGazePitch / 12f).coerceIn(0f, 0.45f)

        // Smooth blendshape transitions (faster close on lip visemes so silence snaps shut cleanly).
        val resultMap = LinkedHashMap<VrmExpression, Float>(VrmExpression.entries.size)
        val entries = VrmExpression.entries
        for (i in entries.indices) {
            val expr = entries[i]
            val targetVal = targets[i]
            val speed = when (expr) {
                VrmExpression.Aa, VrmExpression.Ih, VrmExpression.Ou, VrmExpression.Ee, VrmExpression.Oh ->
                    if (targetVal < smoothedWeights[i]) 34f else 28f
                VrmExpression.Blink, VrmExpression.BlinkLeft, VrmExpression.BlinkRight -> 30f
                else -> 7.5f
            }
            val k = 1f - exp(-speed * dt)
            val next = (smoothedWeights[i] + (targetVal - smoothedWeights[i]) * k).coerceIn(0f, 1f)
            smoothedWeights[i] = next
            resultMap[expr] = next
        }

        return Output(
            weights = resultMap,
            eyeYawDeg = curGazeYaw,
            eyePitchDeg = curGazePitch,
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

    companion object {
        const val MAX_AUTO_GAZE_YAW = 7.5f
        const val MAX_AUTO_GAZE_PITCH = 4.5f
    }
}

/**
 * Authoritative 55-bone dynamic procedural humanoid animation controller driving:
 * - [AnimeDecisionEngine] (AI intent, conversation history, anti-repetition, personality weighting)
 * - Smooth action cross-fading & continuous locomotion gait phases (zero harsh pose snaps)
 * - Multi-harmonic organic breathing, figure-8 weight shifting, clavicle lift, soft knee flex
 * - Analytic 2-bone Inverse Kinematics ([solveTwoBoneIk]) on BOTH arms AND BOTH legs
 * - Individual articulation of all 30 finger phalanx bones (`Thumb`, `Index`, `Middle`, `Ring`, `Little`)
 * - Low-pass filtered pelvis velocity/acceleration + thigh angles fed into garment-aware [VrmSpringPhysics]
 * - Coherent eye gaze direction matching morph target sign and preventing double-displacement clipping.
 */
class VrmMotionController internal constructor(
    private val decisionEngine: AnimeDecisionEngine = AnimeDecisionEngine(),
    private val expressionSolver: VrmExpressionSolver = VrmExpressionSolver(),
    private val springPhysics: VrmSpringPhysics = VrmSpringPhysics(),
) {
    private var clock = 0f
    private var actionClock = 0f
    private var gaitClock = 0f
    private var transitionBlend = 1f
    private var decisionTimer = 0f
    private var decisionStep = 0
    private var lastTurnSerial = -1
    private var lastAiSerial = -1
    private var lastUserKey = ""
    private var lastReplyKey = ""
    private var lastPhase: Phase = Phase.Off
    private var lastCueSignature = ""
    private var activeCueAction: VrmActionMode? = null
    private var activeCueRemainingSec = 0f
    private var holdingSit = false

    private val targets = HashMap<VrmBone, Quat>(VrmBone.entries.size + 4)
    private val smoothedRotations = HashMap<VrmBone, Quat>(VrmBone.entries.size + 4)
    private var smoothedHips = Vec3.ZERO
    private var smoothedRootYaw = 0f
    private var prevHips = Vec3.ZERO
    private var filteredVelocity = Vec3.ZERO
    private var prevFilteredVelocity = Vec3.ZERO
    private var filteredAccel = Vec3.ZERO
    private var prevRootYaw = 0f
    private var filteredTurnVel = 0f
    private var currentAction = VrmActionMode.Idle
    private var currentDecision: app.shilex.android.ui.AnimationDecision? = null
    private var lastImpulseSerial = 0
    private var activeImpulseTimer = 0f

    fun reset() {
        clock = 0f
        actionClock = 0f
        gaitClock = 0f
        transitionBlend = 1f
        decisionTimer = 0f
        lastPhase = Phase.Off
        lastCueSignature = ""
        activeCueAction = null
        activeCueRemainingSec = 0f
        holdingSit = false
        smoothedRotations.clear()
        targets.clear()
        smoothedHips = Vec3.ZERO
        smoothedRootYaw = 0f
        prevHips = Vec3.ZERO
        filteredVelocity = Vec3.ZERO
        prevFilteredVelocity = Vec3.ZERO
        filteredAccel = Vec3.ZERO
        prevRootYaw = 0f
        filteredTurnVel = 0f
        expressionSolver.reset()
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

        // 1. Chat-context-driven decision engine (NO restless looping when Off or Listening!).
        val userKey = userMessage.trim().lowercase()
        val replyKey = reply.trim().lowercase()
        val aiSerial = signal.avatarAiIntent?.serial ?: -1
        var contextChanged = false
        if (phase != lastPhase) {
            lastPhase = phase
            contextChanged = true
        }
        if (signal.turnSerial != lastTurnSerial) {
            if (lastTurnSerial >= 0) contextChanged = true
            lastTurnSerial = signal.turnSerial
        }
        if (aiSerial != lastAiSerial) {
            lastAiSerial = aiSerial
            if (aiSerial >= 0) contextChanged = true
        }
        if (userKey != lastUserKey || replyKey != lastReplyKey) {
            lastUserKey = userKey
            lastReplyKey = replyKey
            contextChanged = true
        }
        // Only run gentle phrase variation while actively speaking — stay calm & poised otherwise.
        if (phase == Phase.Speaking) {
            decisionTimer -= dt
        }
        if (contextChanged || currentDecision == null || (phase == Phase.Speaking && decisionTimer <= 0f)) {
            decisionStep++
            val dec = decisionEngine.decide(
                phase = phase,
                spec = spec,
                emotion = emotion,
                signal = signal,
                userMessage = userMessage,
                reply = reply,
                forceNovelty = contextChanged,
            )
            currentDecision = dec
            val rateNow = if (phase == Phase.Speaking && signal.hasLiveAudio) signal.speakingRate else 1.0f
            decisionTimer = decisionEngine.nextPhraseIntervalSeconds(
                phase = phase,
                mode = dec.conversationMode,
                speechRate = rateNow,
                personality = personality,
                turnStep = decisionStep,
            ).coerceIn(3.5f, 6.0f)
        }
        val dec = currentDecision!!

        // 2. One-shot chat cue actions (play naturally once per new message, then return to calm poise!).
        val cueSource = (if (phase == Phase.Speaking) reply else userMessage).trim()
        val cueSignature = "${phase.name}|${signal.turnSerial}|${cueSource.lowercase()}"
        if (cueSource.isNotEmpty() && cueSignature != lastCueSignature && phase != Phase.Off) {
            lastCueSignature = cueSignature
            val detected = VrmActionMode.detectActionCue(cueSource, spec.category)
            when (detected) {
                VrmActionMode.Sit -> {
                    holdingSit = true
                    activeCueAction = null
                    activeCueRemainingSec = 0f
                }
                VrmActionMode.Stand -> {
                    holdingSit = false
                    activeCueAction = null
                    activeCueRemainingSec = 0f
                }
                null -> Unit
                else -> {
                    holdingSit = false
                    activeCueAction = detected
                    activeCueRemainingSec = defaultCueDurationSec(detected)
                }
            }
        }
        if (activeCueAction != null) {
            activeCueRemainingSec -= dt
            if (activeCueRemainingSec <= 0f) {
                activeCueAction = null
                activeCueRemainingSec = 0f
            }
        }

        // Strict gender & context gating: zero random pose cycling during Off/Listening/Speaking.
        val stageMapped = explicitStageStyle?.takeIf { it != StageMotionStyle.Calm }?.let {
            VrmActionMode.fromStageStyle(it, spec.category)
        }
        val contextAction = when {
            holdingSit -> VrmActionMode.Sit
            activeCueAction != null -> activeCueAction!!
            phase == Phase.Off -> VrmActionMode.Idle
            phase == Phase.Listening -> VrmActionMode.Poise
            phase == Phase.Speaking -> when {
                dec.preferSitRest -> VrmActionMode.Sit
                dec.conversationMode == ConversationMode.Serious -> VrmActionMode.ArmsCrossed
                else -> VrmActionMode.Idle
            }
            else -> VrmActionMode.Idle
        }
        val effectiveOverride = devOverride?.actionOverride ?: explicitActionOverride
        val nextAction = VrmActionMode.enforceGenderPolicy(
            effectiveOverride ?: stageMapped ?: contextAction,
            spec.category,
        )
        if (nextAction != currentAction) {
            val bothLocomotion = isLocomotion(currentAction) && isLocomotion(nextAction)
            currentAction = nextAction
            transitionBlend = 0f
            if (!bothLocomotion) {
                actionClock = 0f
            }
        } else {
            actionClock += dt
        }
        transitionBlend = (transitionBlend + dt / ACTION_TRANSITION_SECONDS).coerceIn(0f, 1f)
        val gaitSpeed = when (currentAction) {
            VrmActionMode.Run -> 7.4f
            VrmActionMode.Catwalk -> 3.5f
            VrmActionMode.Walk -> 4.3f
            else -> 2.1f
        }
        gaitClock = (gaitClock + dt * gaitSpeed) % (200f * PI.toFloat())

        // 3. Facial blendshapes, organic blinks, saccade gaze & multilingual lip-sync.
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
        var hasCustomGazeOverride = false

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
                hasCustomGazeOverride = true
                effectiveEyeYaw = devOverride.gazeYawDeg.coerceIn(-16f, 16f)
                effectiveEyePitch = devOverride.gazePitchDeg.coerceIn(-12f, 12f)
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

        // 4. Multi-harmonic organic breathing, voice reactivity & weight shift.
        targets.clear()
        val voiceAmp = when (phase) {
            Phase.Speaking -> if (signal.hasLiveAudio) {
                if (signal.speakingPaused) 0.08f else signal.speakingEnvelope.coerceIn(0f, 1f)
            } else {
                fallbackLevel.coerceIn(0f, 1f)
            }
            Phase.Listening -> (signal.listeningEnvelope.coerceIn(0f, 1f) * 0.55f + 0.12f)
            else -> 0f
        }
        val speechPulse = if (phase == Phase.Speaking && !signal.speakingPaused) {
            sin(clock * 7.8f * signal.speakingRate.coerceIn(0.7f, 1.6f)) * voiceAmp
        } else {
            0f
        }

        val breath = sin(clock * (1.42f + voiceAmp * 0.20f)) * 0.72f +
            sin(clock * 0.59f + 0.9f) * 0.28f
        // Natural human phase lag: hips shift first, chest follows ~0.3s later, head follows ~0.55s later.
        val weightShift = sin(clock * 0.52f) * 0.68f + sin(clock * 0.29f + 1.4f) * 0.32f
        val weightShiftChest = sin((clock - 0.28f) * 0.52f) * 0.68f + sin((clock - 0.28f) * 0.29f + 1.4f) * 0.32f
        val weightShiftHead = sin((clock - 0.52f) * 0.52f) * 0.68f + sin((clock - 0.52f) * 0.29f + 1.4f) * 0.32f
        val fig8Depth = sin(clock * 1.04f + 0.6f) * 0.007f
        val microSway = sin(clock * 0.81f + 0.3f) * 0.60f + cos(clock * 0.41f + 2.1f) * 0.40f
        val glanceWave = sin(clock * 0.45f + 0.8f) * 0.65f + sin(clock * 0.27f + 2.4f) * 0.35f
        val listenNod = if (phase == Phase.Listening && signal.listeningEnvelope > 0.14f) {
            sin(clock * 3.2f) * signal.listeningEnvelope.coerceIn(0f, 1f) * 4.0f
        } else {
            0f
        }
        val bounce = if (phase == Phase.Speaking) abs(sin(clock * 3.4f)) * (voiceAmp * 0.18f) else 0f

        var targetHips = Vec3.ZERO
        var targetRootYaw = when (phase) {
            Phase.Speaking -> dec.bodyTurnYaw * (if (isFemale) 7.5f else 5.0f) + microSway * 1.8f
            Phase.Listening -> microSway * 1.8f
            else -> glanceWave * (if (isFemale) 2.8f else 1.8f)
        }
        var leftHandTarget: Vec3? = null
        var rightHandTarget: Vec3? = null
        // Tucked elbow poles keep upper arms hanging softly beside the ribcage (no T-pose / chicken wings).
        var leftElbowPole = Vec3(-0.155f, 1.00f, -0.24f)
        var rightElbowPole = Vec3(0.155f, 1.00f, -0.24f)
        var leftFingerPose = FingerPose.Relaxed
        var rightFingerPose = FingerPose.Relaxed
        var leftFootTarget: Vec3? = null
        var rightFootTarget: Vec3? = null
        var leftFootPitchDeg = 0f
        var rightFootPitchDeg = 0f
        var leftToePitchDeg = 0f
        var rightToePitchDeg = 0f
        // Knee poles sit well forward (+Z) so knees ALWAYS bend anatomically backward.
        var leftKneePole = Vec3(-0.09f, 0.50f, 0.85f)
        var rightKneePole = Vec3(0.09f, 0.50f, 0.85f)

        var spinePitch = 1.6f +
            breath * (1.75f + voiceAmp * 0.55f) +
            (if (phase == Phase.Listening) 2.2f else 0f) +
            (if (phase == Phase.Speaking) dec.bodyLeanY * 5.0f + speechPulse * 1.5f else microSway * 0.75f)
        var spineRoll = (if (phase == Phase.Speaking) dec.bodyLeanX * 3.6f else 0f) +
            weightShiftChest * (if (isFemale) -2.8f else -1.6f)
        var spineYaw = (if (phase == Phase.Speaking) dec.bodyTurnYaw * 4.5f else 0f) +
            glanceWave * (if (isFemale) 2.8f else 1.8f) +
            microSway * 1.2f
        var headPitch = (if (phase == Phase.Listening) -2.2f + listenNod else 0f) +
            exprOut.eyePitchDeg * 0.30f +
            breath * -1.15f +
            speechPulse * 2.1f +
            sin(clock * 0.49f + 1.1f) * 1.5f
        var headYaw = exprOut.eyeYawDeg * 0.48f +
            glanceWave * (if (isFemale) 5.2f else 3.4f) +
            (if (phase == Phase.Speaking) dec.bodyTurnYaw * 3.8f else 0f)
        var headRoll = (if (phase == Phase.Speaking) dec.bodyLeanX * -3.6f else 0f) +
            when {
                emotion == AnimeEmotion.Curiosity || phase == Phase.Listening ->
                    (if (isFemale) 5.6f else 3.0f) + sin(clock * 0.62f) * 1.4f
                else -> weightShiftHead * (if (isFemale) 2.6f else 1.4f) + sin(clock * 0.39f + 0.5f) * 1.6f
            }

        // Clavicles slope gently downward (~3.2°) at rest; breath gently LIFTS them (-Z left, +Z right).
        val clavicleLift = breath * 1.4f
        val shoulderLDropDeg = 3.2f - clavicleLift - (if (phase == Phase.Speaking) dec.shoulderPopL * 2.2f else 0f) - max(0f, weightShift) * 0.9f
        val shoulderRDropDeg = 3.2f - clavicleLift - (if (phase == Phase.Speaking) dec.shoulderPopR * 2.2f else 0f) - max(0f, -weightShift) * 0.9f
        var waistY = 0f

        when (currentAction) {
            VrmActionMode.Idle, VrmActionMode.Stand -> {
                val shiftAmpX = if (isFemale) 0.025f else 0.014f
                val hipX = weightShift * shiftAmpX
                waistY = breath * 0.006f - 0.010f - abs(weightShift) * 0.007f
                targetHips = Vec3(hipX, waistY, fig8Depth)
                spineRoll += weightShiftChest * (if (isFemale) -1.7f else -0.9f)

                val speakLift = if (phase == Phase.Speaking) (0.025f + voiceAmp * 0.09f) else 0f
                val armLagL = sin((clock - 0.42f) * 0.68f) * 0.009f
                val armLagR = cos((clock - 0.52f) * 0.64f) * 0.009f

                // Natural relaxed anime standing arms hanging smoothly beside the hips/thighs (no flared T-pose).
                var lTarget = Vec3(
                    x = -0.152f + hipX * 0.30f + armLagL * 0.45f,
                    y = 0.878f + breath * 0.009f + speakLift * 0.50f,
                    z = 0.048f + armLagL * 0.8f + speakLift * 0.55f,
                )
                var rTarget = Vec3(
                    x = 0.152f + hipX * 0.30f + armLagR * 0.45f,
                    y = 0.878f + breath * 0.009f + speakLift * 0.85f,
                    z = 0.050f + armLagR * 0.8f + speakLift * 0.72f,
                )

                if (phase == Phase.Speaking && voiceAmp > 0.10f) {
                    val accent = (0.25f + voiceAmp * 0.55f).coerceIn(0f, 0.78f)
                    val gL = mapArmGesture(
                        gesture = dec.armGestureL,
                        isLeft = true,
                        accent = accent,
                        speechPulse = speechPulse,
                        clock = clock,
                        isFemale = isFemale,
                    )
                    val gR = mapArmGesture(
                        gesture = dec.armGestureR,
                        isLeft = false,
                        accent = accent,
                        speechPulse = speechPulse,
                        clock = clock + 0.55f,
                        isFemale = isFemale,
                    )
                    if (gL != null) {
                        lTarget = lerpVec3(lTarget, gL.handTarget, accent)
                        leftElbowPole = gL.elbowPole
                        leftFingerPose = gL.fingerPose
                    }
                    if (gR != null) {
                        rTarget = lerpVec3(rTarget, gR.handTarget, accent)
                        rightElbowPole = gR.elbowPole
                        rightFingerPose = gR.fingerPose
                    }
                }
                leftHandTarget = lTarget
                rightHandTarget = rTarget

                // Grounded contrapposto stance: relaxed unweighted leg bends gently at the knee.
                leftFootTarget = Vec3(-0.088f, FOOT_BASE_Y + max(0f, -weightShift) * 0.008f, -weightShift * 0.026f)
                rightFootTarget = Vec3(0.088f, FOOT_BASE_Y + max(0f, weightShift) * 0.008f, weightShift * 0.026f)
            }
            VrmActionMode.Poise -> {
                waistY = breath * 0.006f - 0.012f
                targetHips = Vec3((if (isFemale) 0.020f else 0.010f) + weightShift * 0.010f, waistY, 0.008f)
                spineRoll += if (isFemale) -2.4f else -1.3f
                headPitch += -1.8f + listenNod
                headRoll += (if (isFemale) 4.8f else 2.6f) + sin(clock * 0.58f) * 1.2f
                val listenLift = signal.listeningEnvelope.coerceIn(0f, 1f) * 0.035f
                leftHandTarget = Vec3(-0.150f + sin(clock * 0.62f) * 0.008f, 0.885f + breath * 0.009f + listenLift * 0.35f, 0.055f)
                rightHandTarget = Vec3(0.146f + cos(clock * 0.58f) * 0.008f, 0.895f + breath * 0.009f + listenLift * 0.65f, 0.075f)
                leftFootTarget = Vec3(-0.088f, FOOT_BASE_Y, 0.016f)
                rightFootTarget = Vec3(0.088f, FOOT_BASE_Y, -0.016f)
            }
            VrmActionMode.Walk, VrmActionMode.Catwalk -> {
                val isCatwalk = currentAction == VrmActionMode.Catwalk && isFemale
                val w = gaitClock
                val stepSinL = sin(w)
                val stepSinR = -stepSinL
                val stepCos = cos(w)
                val strideZ = if (isCatwalk) 0.23f else 0.22f
                val swingLift = if (isCatwalk) 0.15f else 0.145f
                val hipSwayX = stepSinL * (if (isCatwalk) 0.036f else 0.016f)
                // Biomechanical hip drop keeps stance knee softly cushioned (~20°) while swing leg bends ~62°–68°.
                waistY = -0.022f + abs(stepCos) * 0.014f
                targetHips = Vec3(hipSwayX, waistY, 0f)
                targetRootYaw += stepSinL * (if (isCatwalk) 8f else 4.5f)
                spineYaw = -stepSinL * (if (isCatwalk) 11f else 8f)
                spineRoll = stepSinL * (if (isCatwalk) -4.8f else -2.0f)
                spinePitch = 3.2f + breath * 0.7f
                val trackX = if (isCatwalk) 0.048f else 0.086f

                val liftL = max(0f, stepSinL).let { Math.pow(it.toDouble(), 0.75).toFloat() } * swingLift +
                    max(0f, -stepSinL - 0.35f) * 0.095f
                val liftR = max(0f, stepSinR).let { Math.pow(it.toDouble(), 0.75).toFloat() } * swingLift +
                    max(0f, -stepSinR - 0.35f) * 0.095f

                leftFootTarget = Vec3(-trackX, FOOT_BASE_Y + liftL, stepSinL * strideZ)
                rightFootTarget = Vec3(trackX, FOOT_BASE_Y + liftR, stepSinR * strideZ)
                leftFootPitchDeg = footPitchForWalk(stepSinL, maxDeg = 18f)
                rightFootPitchDeg = footPitchForWalk(stepSinR, maxDeg = 18f)
                leftToePitchDeg = toePitchForWalk(stepSinL, maxDeg = 16f)
                rightToePitchDeg = toePitchForWalk(stepSinR, maxDeg = 16f)

                leftHandTarget = Vec3(-0.150f, 0.895f + max(0f, -stepSinL) * 0.045f, -stepSinL * 0.15f + 0.04f)
                rightHandTarget = Vec3(0.150f, 0.895f + max(0f, stepSinL) * 0.045f, stepSinL * 0.15f + 0.04f)
                leftFingerPose = FingerPose.Relaxed
                rightFingerPose = FingerPose.Relaxed
            }
            VrmActionMode.Run -> {
                val r = gaitClock
                val sL = sin(r)
                val sR = -sL
                val c = cos(r)
                waistY = -0.040f + abs(c) * 0.036f
                targetHips = Vec3(sL * 0.015f, waistY, 0.015f)
                spinePitch = 12f + breath * 1.0f
                spineYaw = -sL * 14f
                headPitch = -6f

                val liftL = max(0f, sL).let { Math.pow(it.toDouble(), 0.70).toFloat() } * 0.22f +
                    max(0f, -sL - 0.20f) * 0.14f
                val liftR = max(0f, sR).let { Math.pow(it.toDouble(), 0.70).toFloat() } * 0.22f +
                    max(0f, -sR - 0.20f) * 0.14f

                leftFootTarget = Vec3(-0.086f, FOOT_BASE_Y + liftL, sL * 0.28f)
                rightFootTarget = Vec3(0.086f, FOOT_BASE_Y + liftR, sR * 0.28f)
                leftFootPitchDeg = footPitchForWalk(sL, maxDeg = 26f)
                rightFootPitchDeg = footPitchForWalk(sR, maxDeg = 26f)
                leftToePitchDeg = toePitchForWalk(sL, maxDeg = 22f)
                rightToePitchDeg = toePitchForWalk(sR, maxDeg = 22f)

                leftHandTarget = Vec3(-0.155f, 1.04f + max(0f, -sL) * 0.06f, -sL * 0.20f + 0.14f)
                rightHandTarget = Vec3(0.155f, 1.04f + max(0f, sL) * 0.06f, sL * 0.20f + 0.14f)
                leftFingerPose = FingerPose.GentleFist
                rightFingerPose = FingerPose.GentleFist
            }
            VrmActionMode.Jump -> {
                val cycle = actionClock % 1.25f
                val (hipsY, kneeBend, armLift, pitch) = when {
                    cycle < 0.25f -> {
                        val u = cycle / 0.25f
                        val c = sin(u * PI.toFloat() * 0.5f)
                        JumpFrame(-0.16f * c, 0.14f * c, -0.08f * c, 10f * c)
                    }
                    cycle < 0.85f -> {
                        val u = (cycle - 0.25f) / 0.60f
                        val arc = sin(u * PI.toFloat())
                        JumpFrame(arc * 0.30f, 0.14f * arc, 0.42f * arc, -4f * arc)
                    }
                    else -> {
                        val u = (cycle - 0.85f) / 0.40f
                        val land = sin(u * PI.toFloat())
                        JumpFrame(-0.13f * land, 0.12f * land, 0.06f * land, 7f * land)
                    }
                }
                waistY = hipsY
                targetHips = Vec3(0f, hipsY, 0f)
                spinePitch = pitch
                val airFootLift = max(0f, hipsY * 0.85f) + kneeBend * 0.42f
                leftFootTarget = Vec3(-0.092f, FOOT_BASE_Y + airFootLift, -0.08f * kneeBend)
                rightFootTarget = Vec3(0.092f, FOOT_BASE_Y + airFootLift, -0.08f * kneeBend)
                leftFootPitchDeg = if (hipsY > 0.04f) -18f else 0f
                rightFootPitchDeg = if (hipsY > 0.04f) -18f else 0f
                leftHandTarget = Vec3(-0.20f, 1.02f + armLift * 0.85f, 0.12f)
                rightHandTarget = Vec3(0.20f, 1.02f + armLift * 0.85f, 0.12f)
                leftElbowPole = Vec3(-0.22f, 1.04f, -0.16f)
                rightElbowPole = Vec3(0.22f, 1.04f, -0.16f)
                leftFingerPose = FingerPose.OpenSpread
                rightFingerPose = FingerPose.OpenSpread
            }
            VrmActionMode.Sit -> {
                waistY = -0.39f
                targetHips = Vec3(weightShift * 0.005f, waistY, -0.03f)
                spinePitch = 4.6f + breath * 1.1f
                headPitch -= 2.8f
                leftFootTarget = Vec3(-0.096f, FOOT_BASE_Y, 0.36f)
                rightFootTarget = Vec3(0.096f, FOOT_BASE_Y, 0.36f)
                leftKneePole = Vec3(-0.10f, 0.56f, 0.85f)
                rightKneePole = Vec3(0.10f, 0.56f, 0.85f)
                leftHandTarget = Vec3(-0.11f, 0.62f + breath * 0.006f, 0.23f)
                rightHandTarget = Vec3(0.11f, 0.62f + breath * 0.006f + voiceAmp * 0.03f, 0.23f)
                leftFingerPose = FingerPose.Relaxed
                rightFingerPose = FingerPose.Relaxed
            }
            VrmActionMode.TurnAround -> {
                val turnPhase = (actionClock / 2.2f) % 1f
                targetRootYaw = turnPhase * 360f
                val step = sin(actionClock * 4.5f)
                waistY = -0.020f + abs(cos(actionClock * 4.5f)) * 0.014f
                targetHips = Vec3(0f, waistY, 0f)
                leftFootTarget = Vec3(-0.088f, FOOT_BASE_Y + max(0f, step) * 0.08f, step * 0.09f)
                rightFootTarget = Vec3(0.088f, FOOT_BASE_Y + max(0f, -step) * 0.08f, -step * 0.09f)
                leftHandTarget = Vec3(-0.16f, 0.90f, 0.06f)
                rightHandTarget = Vec3(0.16f, 0.90f, 0.06f)
                headYaw = -10f * sin(turnPhase * 2f * PI.toFloat())
            }
            VrmActionMode.Wave -> {
                val waveOsc = sin(actionClock * 5.8f)
                waistY = breath * 0.006f - 0.008f
                targetHips = Vec3((if (isFemale) 0.014f else 0.006f) + weightShift * 0.005f, waistY, 0f)
                spineRoll = -3.0f
                headRoll = 4.0f
                rightHandTarget = Vec3(0.20f + waveOsc * 0.055f, 1.35f + cos(actionClock * 5.8f) * 0.018f, 0.16f)
                rightElbowPole = Vec3(0.23f, 1.08f, -0.08f)
                rightFingerPose = FingerPose.Wave
                leftHandTarget = Vec3(-0.152f, 0.88f, 0.045f)
                leftFingerPose = FingerPose.Relaxed
            }
            VrmActionMode.Point -> {
                waistY = breath * 0.006f - 0.008f
                spineYaw = 6.5f
                headYaw = -3.5f
                rightHandTarget = Vec3(0.13f, 1.20f + speechPulse * 0.018f, 0.28f)
                rightElbowPole = Vec3(0.20f, 1.04f, -0.10f)
                rightFingerPose = FingerPose.PointIndex
                leftHandTarget = Vec3(-0.152f, 0.88f, 0.045f)
            }
            VrmActionMode.HandsOnWaist -> {
                waistY = breath * 0.005f - 0.008f
                targetHips = Vec3((if (isFemale) 0.018f else 0f) + weightShift * 0.006f, waistY, 0f)
                spinePitch = -1.6f
                leftHandTarget = Vec3(-0.142f, 0.92f, 0.02f)
                rightHandTarget = Vec3(0.142f, 0.92f, 0.02f)
                leftElbowPole = Vec3(-0.24f, 0.99f, -0.10f)
                rightElbowPole = Vec3(0.24f, 0.99f, -0.10f)
                leftFingerPose = FingerPose.GentleFist
                rightFingerPose = FingerPose.GentleFist
            }
            VrmActionMode.ArmsCrossed -> {
                waistY = breath * 0.005f - 0.008f
                spinePitch = -1.4f
                headPitch = 1.2f
                leftHandTarget = Vec3(0.095f, 1.08f, 0.18f)
                rightHandTarget = Vec3(-0.095f, 1.11f, 0.20f)
                leftElbowPole = Vec3(-0.20f, 0.98f, 0.08f)
                rightElbowPole = Vec3(0.20f, 1.00f, 0.10f)
                leftFingerPose = FingerPose.GentleFist
                rightFingerPose = FingerPose.GentleFist
            }
            VrmActionMode.CheekTouch -> {
                val flutter = sin(actionClock * 4.0f) * 0.014f
                waistY = sin(actionClock * 2.1f) * 0.007f - 0.008f
                targetHips = Vec3(sin(actionClock * 1.4f) * 0.016f, waistY, 0f)
                headRoll = sin(actionClock * 1.4f) * 5.8f
                spineRoll = -headRoll * 0.35f
                leftHandTarget = Vec3(-0.115f, 1.32f + flutter, 0.16f)
                rightHandTarget = Vec3(0.115f, 1.32f - flutter, 0.16f)
                leftElbowPole = Vec3(-0.20f, 1.04f, 0.06f)
                rightElbowPole = Vec3(0.20f, 1.04f, 0.06f)
                leftFingerPose = FingerPose.CheekCurl
                rightFingerPose = FingerPose.CheekCurl
            }
            VrmActionMode.HipHop, VrmActionMode.Groove -> {
                val beat = actionClock * (if (currentAction == VrmActionMode.HipHop) 5.6f else 4.4f)
                val b = abs(sin(beat))
                val s = sin(beat * 0.5f)
                waistY = -0.025f - b * (if (currentAction == VrmActionMode.HipHop) 0.065f else 0.045f)
                targetHips = Vec3(s * 0.036f, waistY, 0f)
                targetRootYaw += s * 11f
                spineRoll = -s * 6.0f
                spinePitch = 4.0f + b * 4.0f
                headPitch = b * 6.5f
                leftFootTarget = Vec3(-0.125f, FOOT_BASE_Y, s * 0.05f)
                rightFootTarget = Vec3(0.125f, FOOT_BASE_Y, -s * 0.05f)
                leftHandTarget = Vec3(-0.19f + s * 0.06f, 1.06f + cos(beat) * 0.075f, 0.18f)
                rightHandTarget = Vec3(0.19f + s * 0.06f, 1.10f - cos(beat) * 0.075f, 0.18f)
                leftElbowPole = Vec3(-0.22f, 1.00f, -0.14f)
                rightElbowPole = Vec3(0.22f, 1.00f, -0.14f)
                leftFingerPose = if (isFemale) FingerPose.Peace else FingerPose.OpenSpread
                rightFingerPose = FingerPose.OpenSpread
            }
            VrmActionMode.NodYes -> {
                val nod = sin(actionClock * 5.0f)
                headPitch = 7f + nod * 10f
                spinePitch = 2.0f + nod * 2.2f
                waistY = -0.008f
                leftHandTarget = Vec3(-0.152f, 0.88f, 0.045f)
                rightHandTarget = Vec3(0.152f, 0.88f, 0.045f)
            }
            VrmActionMode.ShakeNo -> {
                val shake = sin(actionClock * 5.4f)
                headYaw = shake * 14f
                spineYaw = shake * 3.0f
                waistY = -0.008f
                rightHandTarget = Vec3(0.16f + shake * 0.024f, 1.12f, 0.18f)
                rightElbowPole = Vec3(0.20f, 1.00f, -0.12f)
                rightFingerPose = FingerPose.OpenSpread
                leftHandTarget = Vec3(-0.152f, 0.88f, 0.045f)
            }
            VrmActionMode.Bow -> {
                val env = sin((actionClock.coerceIn(0f, 1.8f) / 1.8f) * PI.toFloat())
                spinePitch = env * 30f
                headPitch = env * 8f
                waistY = -0.008f - env * 0.034f
                targetHips = Vec3(0f, waistY, -env * 0.04f)
                leftHandTarget = Vec3(-0.12f, 0.96f - env * 0.12f, 0.19f)
                rightHandTarget = Vec3(0.12f, 0.96f - env * 0.12f, 0.19f)
            }
        }

        // Core torso / neck / head / eyes
        val pelvisPitch = spinePitch * 0.22f
        val pelvisRoll = spineRoll * 0.35f
        targets[VrmBone.Hips] = Quat.fromEulerDeg(pelvisPitch, 0f, pelvisRoll)
        targets[VrmBone.Spine] = Quat.fromEulerDeg(spinePitch * 0.44f, spineYaw * 0.40f, spineRoll * 0.44f)
        targets[VrmBone.Chest] = Quat.fromEulerDeg(spinePitch * 0.34f, spineYaw * 0.34f, spineRoll * 0.30f)
        targets[VrmBone.UpperChest] = Quat.fromEulerDeg(spinePitch * 0.20f, spineYaw * 0.26f, spineRoll * 0.20f)
        targets[VrmBone.Neck] = Quat.fromEulerDeg(headPitch * 0.42f, headYaw * 0.42f, headRoll * 0.42f)
        targets[VrmBone.Head] = Quat.fromEulerDeg(headPitch * 0.58f, headYaw * 0.58f, headRoll * 0.58f)

        // Coherent eye bone rotation: -pitchX tilts iris UP (matching LookUp morph target!).
        val eyeBoneScale = if (hasCustomGazeOverride) 0.55f else 0.36f
        val safeEyePitch = (-effectiveEyePitch * eyeBoneScale).coerceIn(-6f, 6f)
        val safeEyeYaw = (effectiveEyeYaw * eyeBoneScale).coerceIn(-7f, 7f)
        targets[VrmBone.LeftEye] = Quat.fromEulerDeg(safeEyePitch, safeEyeYaw, 0f)
        targets[VrmBone.RightEye] = Quat.fromEulerDeg(safeEyePitch, safeEyeYaw, 0f)

        // Correct clavicle Z sign: Left rest -X (+Z drops DOWN), Right rest +X (-Z drops DOWN).
        targets[VrmBone.LeftShoulder] = Quat.fromEulerDeg(0f, 0f, shoulderLDropDeg)
        targets[VrmBone.RightShoulder] = Quat.fromEulerDeg(0f, 0f, -shoulderRDropDeg)

        val jawOpen = maxOf(
            finalExprWeights[VrmExpression.Aa] ?: 0f,
            finalExprWeights[VrmExpression.Oh] ?: 0f,
            (finalExprWeights[VrmExpression.Ou] ?: 0f) * 0.5f,
            (finalExprWeights[VrmExpression.Ee] ?: 0f) * 0.4f,
        )
        targets[VrmBone.Jaw] = Quat.fromEulerDeg(jawOpen * 6.5f, 0f, 0f)

        // 5. Analytic 2-bone IK for BOTH arms using real Mina shoulder/arm proportions.
        val shoulderPosL = Vec3(-SHOULDER_HALF_W, SHOULDER_BASE_Y + waistY, 0f)
        val shoulderPosR = Vec3(SHOULDER_HALF_W, SHOULDER_BASE_Y + waistY, 0f)
        leftHandTarget?.let { target ->
            val ikL = solveTwoBoneIk(
                rootPos = shoulderPosL,
                targetPos = target,
                poleHintPos = leftElbowPole,
                upperLen = ARM_UPPER_LEN,
                lowerLen = ARM_LOWER_LEN,
                restUpperDir = Vec3(-1f, 0f, 0f),
                restLowerDir = Vec3(-1f, 0f, 0f),
            )
            targets[VrmBone.LeftUpperArm] = ikL.rootDelta
            targets[VrmBone.LeftLowerArm] = ikL.midDelta
            val wristFlutter = if (phase == Phase.Speaking) {
                sin((clock - 0.18f) * 3.8f) * (voiceAmp * 5.0f)
            } else {
                sin((clock - 0.25f) * 0.72f) * 2.2f
            }
            // Subtle relaxed inward wrist curve so palms rest gently beside the thighs (not flat robot paddles).
            targets[VrmBone.LeftHand] = Quat.fromEulerDeg(wristFlutter * 0.35f, wristFlutter - 4.0f, 5.0f)
        }
        rightHandTarget?.let { target ->
            val ikR = solveTwoBoneIk(
                rootPos = shoulderPosR,
                targetPos = target,
                poleHintPos = rightElbowPole,
                upperLen = ARM_UPPER_LEN,
                lowerLen = ARM_LOWER_LEN,
                restUpperDir = Vec3(1f, 0f, 0f),
                restLowerDir = Vec3(1f, 0f, 0f),
            )
            targets[VrmBone.RightUpperArm] = ikR.rootDelta
            targets[VrmBone.RightLowerArm] = ikR.midDelta
            val wristFlutter = when {
                currentAction == VrmActionMode.Wave -> sin(actionClock * 7.2f) * 14f
                phase == Phase.Speaking -> cos((clock - 0.22f) * 3.6f) * (voiceAmp * 5.5f)
                else -> cos((clock - 0.30f) * 0.68f) * 2.2f
            }
            targets[VrmBone.RightHand] = Quat.fromEulerDeg(wristFlutter * 0.35f, wristFlutter + 4.0f, -5.0f)
        }

        // 6. Analytic 2-bone IK for BOTH legs using real Mina hip/thigh/shin proportions.
        val hipPosL = Vec3(-HIP_HALF_W, HIP_BASE_Y + waistY, 0f)
        val hipPosR = Vec3(HIP_HALF_W, HIP_BASE_Y + waistY, 0f)
        val fL = leftFootTarget ?: Vec3(-0.088f, FOOT_BASE_Y, 0f)
        val fR = rightFootTarget ?: Vec3(0.088f, FOOT_BASE_Y, 0f)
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
        targets[VrmBone.LeftFoot] = Quat.fromEulerDeg(leftFootPitchDeg, 0f, 0f)
        targets[VrmBone.LeftToes] = Quat.fromEulerDeg(leftToePitchDeg, 0f, 0f)

        targets[VrmBone.RightUpperLeg] = ikLegR.rootDelta
        targets[VrmBone.RightLowerLeg] = ikLegR.midDelta
        targets[VrmBone.RightFoot] = Quat.fromEulerDeg(rightFootPitchDeg, 0f, 0f)
        targets[VrmBone.RightToes] = Quat.fromEulerDeg(rightToePitchDeg, 0f, 0f)

        // Compute true forward thigh pitch degrees so skirt panels part cleanly around raising legs.
        val leftThighFwdDeg = Math.toDegrees(atan2(ikLegL.rootWorldDir.z.toDouble(), -ikLegL.rootWorldDir.y.toDouble())).toFloat()
        val rightThighFwdDeg = Math.toDegrees(atan2(ikLegR.rootWorldDir.z.toDouble(), -ikLegR.rootWorldDir.y.toDouble())).toFloat()

        // 7. Individual articulation for ALL 30 finger phalanx bones (15 left + 15 right).
        val effectiveLeftFingers = devOverride?.leftFingerPoseOverride ?: leftFingerPose
        val effectiveRightFingers = devOverride?.rightFingerPoseOverride ?: rightFingerPose
        applyFingerPose(targets, isLeft = true, pose = effectiveLeftFingers, flutter = dec.fingerFlutter, clock = clock)
        applyFingerPose(targets, isLeft = false, pose = effectiveRightFingers, flutter = dec.fingerFlutter, clock = clock + 0.7f)

        val inspectBone = devOverride?.inspectBone
        if (inspectBone != null && abs(devOverride.inspectBoneDeg) > 0.1f) {
            val baseQ = targets[inspectBone] ?: Quat.IDENTITY
            val testQ = Quat.fromEulerDeg(devOverride.inspectBoneDeg, devOverride.inspectBoneDeg * 0.35f, 0f)
            targets[inspectBone] = (testQ * baseQ).normalized()
        }

        // 8. Soft, organic human quaternion slerp blending (gentle inertia instead of robotic snap).
        val easeTransition = transitionBlend * transitionBlend * (3f - 2f * transitionBlend)
        val rotRate = 4.6f + easeTransition * 3.2f
        val hipsRate = 4.8f + easeTransition * 2.8f
        val yawRate = 4.2f + easeTransition * 2.2f
        val kRot = 1f - exp(-rotRate * dt)
        val kHips = 1f - exp(-hipsRate * dt)
        val kYaw = 1f - exp(-yawRate * dt)
        targets.forEach { (bone, targetQ) ->
            val prevQ = smoothedRotations[bone] ?: targetQ
            smoothedRotations[bone] = prevQ.slerp(targetQ, kRot)
        }
        smoothedHips = Vec3(
            smoothedHips.x + (targetHips.x - smoothedHips.x) * kHips,
            smoothedHips.y + (targetHips.y - smoothedHips.y) * kHips,
            smoothedHips.z + (targetHips.z - smoothedHips.z) * kHips,
        )
        var yawDiff = (targetRootYaw - smoothedRootYaw) % 360f
        if (yawDiff > 180f) yawDiff -= 360f
        if (yawDiff < -180f) yawDiff += 360f
        smoothedRootYaw = (smoothedRootYaw + yawDiff * kYaw) % 360f

        // 9. Low-pass filtered velocity/acceleration fed to garment-aware SpringBone physics (eliminates 1/dt^2 spikes).
        val rawVel = (smoothedHips - prevHips) * (1f / dt)
        val kVel = 1f - exp(-10f * dt)
        filteredVelocity = Vec3(
            filteredVelocity.x + (rawVel.x - filteredVelocity.x) * kVel,
            filteredVelocity.y + (rawVel.y - filteredVelocity.y) * kVel,
            filteredVelocity.z + (rawVel.z - filteredVelocity.z) * kVel,
        )
        val rawAccel = (filteredVelocity - prevFilteredVelocity) * (1f / dt)
        val kAcc = 1f - exp(-8f * dt)
        filteredAccel = Vec3(
            filteredAccel.x + (rawAccel.x - filteredAccel.x) * kAcc,
            filteredAccel.y + (rawAccel.y - filteredAccel.y) * kAcc,
            filteredAccel.z + (rawAccel.z - filteredAccel.z) * kAcc,
        )
        var rawYawStep = (smoothedRootYaw - prevRootYaw) % 360f
        if (rawYawStep > 180f) rawYawStep -= 360f
        if (rawYawStep < -180f) rawYawStep += 360f
        val rawTurnVel = rawYawStep / dt
        filteredTurnVel += (rawTurnVel - filteredTurnVel) * kVel

        prevHips = smoothedHips
        prevFilteredVelocity = filteredVelocity
        prevRootYaw = smoothedRootYaw

        if (devOverride != null && devOverride.springImpulseSerial != lastImpulseSerial) {
            lastImpulseSerial = devOverride.springImpulseSerial
            activeImpulseTimer = 0.65f
        }
        val impulseAccel = if (activeImpulseTimer > 0f) {
            activeImpulseTimer = (activeImpulseTimer - dt).coerceAtLeast(0f)
            val s = sin(clock * 14f)
            Vec3(s * 2.8f, 1.8f, cos(clock * 11f) * 2.4f)
        } else {
            Vec3.ZERO
        }

        val springsEnabled = devOverride?.springPhysicsEnabled != false
        val springRotations = if (springsEnabled) {
            springPhysics.step(
                dtSeconds = dt,
                chains = springChains,
                rootAccel = Vec3(
                    (filteredAccel.x + impulseAccel.x).coerceIn(-3.5f, 3.5f),
                    (filteredAccel.y + impulseAccel.y).coerceIn(-3.5f, 3.5f),
                    (filteredAccel.z + impulseAccel.z).coerceIn(-3.5f, 3.5f),
                ),
                bodyTurnAngularVel = filteredTurnVel.coerceIn(-280f, 280f),
                headYawDeg = headYaw,
                headPitchDeg = headPitch,
                bounceEnergy = dec.bounceEnergy + bounce * 0.35f + (if (activeImpulseTimer > 0f) 0.72f else 0f),
                isFemale = isFemale,
                leftThighForwardDeg = leftThighFwdDeg,
                rightThighForwardDeg = rightThighFwdDeg,
                pelvisPitchDeg = pelvisPitch,
                pelvisRollDeg = pelvisRoll,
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

    private fun isLocomotion(mode: VrmActionMode): Boolean =
        mode == VrmActionMode.Walk || mode == VrmActionMode.Catwalk || mode == VrmActionMode.Run

    private fun defaultCueDurationSec(mode: VrmActionMode): Float = when (mode) {
        VrmActionMode.Wave, VrmActionMode.NodYes, VrmActionMode.ShakeNo, VrmActionMode.Bow -> 2.1f
        VrmActionMode.Point -> 2.6f
        VrmActionMode.Jump -> 1.25f
        VrmActionMode.TurnAround -> 2.2f
        VrmActionMode.Walk, VrmActionMode.Catwalk, VrmActionMode.Run -> 3.6f
        VrmActionMode.ArmsCrossed, VrmActionMode.HandsOnWaist, VrmActionMode.CheekTouch -> 2.8f
        else -> 2.4f
    }

    private fun footPitchForWalk(stepSin: Float, maxDeg: Float): Float = when {
        stepSin > 0.25f -> stepSin * maxDeg * 0.65f     // Dorsiflexion preparing heel strike
        stepSin < -0.25f -> stepSin * maxDeg            // Plantarflexion pushing off toe
        else -> 0f
    }

    private fun toePitchForWalk(stepSin: Float, maxDeg: Float): Float =
        if (stepSin < -0.20f) (-stepSin - 0.20f) * maxDeg else 0f

    private data class JumpFrame(
        val hipsY: Float,
        val kneeBend: Float,
        val armLift: Float,
        val pitch: Float,
    )

    private data class ArmGestureTarget(
        val handTarget: Vec3,
        val elbowPole: Vec3,
        val fingerPose: FingerPose,
    )

    private fun lerpVec3(a: Vec3, b: Vec3, t: Float): Vec3 = Vec3(
        x = a.x + (b.x - a.x) * t,
        y = a.y + (b.y - a.y) * t,
        z = a.z + (b.z - a.z) * t,
    )

    private fun mapArmGesture(
        gesture: ArmGesture,
        isLeft: Boolean,
        accent: Float,
        speechPulse: Float,
        clock: Float,
        isFemale: Boolean,
    ): ArmGestureTarget? {
        val side = if (isLeft) -1f else 1f
        val pulse = speechPulse * 0.028f
        val drift = sin(clock * 1.9f) * 0.014f * accent
        // Keep speaking gestures compact and conversational in front of the torso (never wide T-pose arms).
        return when (gesture) {
            ArmGesture.Relaxed -> null
            ArmGesture.OpenExpress -> ArmGestureTarget(
                handTarget = Vec3(side * (0.19f + abs(drift) * 0.6f), 1.06f + pulse, 0.21f),
                elbowPole = Vec3(side * 0.21f, 0.98f, -0.18f),
                fingerPose = FingerPose.OpenSpread,
            )
            ArmGesture.HandOnChest -> ArmGestureTarget(
                handTarget = Vec3(side * 0.058f, 1.13f + pulse * 0.5f, 0.18f),
                elbowPole = Vec3(side * 0.19f, 0.98f, -0.06f),
                fingerPose = FingerPose.OpenSpread,
            )
            ArmGesture.HandNearFace -> if (isFemale) {
                ArmGestureTarget(
                    handTarget = Vec3(side * 0.12f, 1.29f + pulse * 0.55f, 0.16f),
                    elbowPole = Vec3(side * 0.20f, 1.02f, -0.04f),
                    fingerPose = FingerPose.CheekCurl,
                )
            } else {
                ArmGestureTarget(
                    handTarget = Vec3(side * 0.16f, 1.06f + pulse * 0.45f, 0.18f),
                    elbowPole = Vec3(side * 0.20f, 0.98f, -0.16f),
                    fingerPose = FingerPose.Relaxed,
                )
            }
            ArmGesture.ChinRest -> ArmGestureTarget(
                handTarget = Vec3(side * 0.068f, 1.28f + drift * 0.4f, 0.16f),
                elbowPole = Vec3(side * 0.18f, 1.00f, -0.02f),
                fingerPose = FingerPose.Relaxed,
            )
            ArmGesture.PointExplain -> ArmGestureTarget(
                handTarget = Vec3(side * 0.15f, 1.14f + pulse, 0.25f),
                elbowPole = Vec3(side * 0.20f, 1.00f, -0.14f),
                fingerPose = FingerPose.PointIndex,
            )
            ArmGesture.WaveArc -> ArmGestureTarget(
                handTarget = Vec3(side * (0.20f + sin(clock * 4.8f) * 0.04f), 1.30f + drift, 0.16f),
                elbowPole = Vec3(side * 0.23f, 1.06f, -0.10f),
                fingerPose = FingerPose.Wave,
            )
            ArmGesture.RaiseHigh -> ArmGestureTarget(
                handTarget = Vec3(side * 0.20f, 1.34f + pulse, 0.15f),
                elbowPole = Vec3(side * 0.22f, 1.08f, -0.12f),
                fingerPose = FingerPose.OpenSpread,
            )
            ArmGesture.CheerLift -> ArmGestureTarget(
                handTarget = Vec3(side * 0.21f, 1.26f + abs(pulse) * 1.2f, 0.18f),
                elbowPole = Vec3(side * 0.22f, 1.04f, -0.12f),
                fingerPose = if (isFemale) FingerPose.Peace else FingerPose.OpenSpread,
            )
            ArmGesture.HipRest -> ArmGestureTarget(
                handTarget = Vec3(side * 0.145f, 0.93f, 0.03f),
                elbowPole = Vec3(side * 0.23f, 0.99f, -0.14f),
                fingerPose = FingerPose.GentleFist,
            )
        }
    }

    private fun applyFingerPose(
        out: MutableMap<VrmBone, Quat>,
        isLeft: Boolean,
        pose: FingerPose,
        flutter: Float,
        clock: Float,
    ) {
        val sign = if (isLeft) 1f else -1f
        val waveMicro = sin(clock * 4.2f) * flutter * 5f
        val (thumb, index, middle, ring, little) = when (pose) {
            FingerPose.Relaxed -> FingerTuple(
                curl = Triple(12f, 14f, 10f),
                index = Triple(18f + waveMicro * 0.25f, 22f, 16f),
                middle = Triple(22f, 26f, 18f),
                ring = Triple(26f, 30f, 22f),
                little = Triple(32f, 34f, 24f),
            )
            FingerPose.OpenSpread, FingerPose.Wave -> FingerTuple(
                curl = Triple(6f, 8f, 6f),
                index = Triple(4f + waveMicro * 0.35f, 6f, 4f),
                middle = Triple(4f - waveMicro * 0.25f, 6f, 4f),
                ring = Triple(6f + waveMicro * 0.20f, 8f, 6f),
                little = Triple(10f, 10f, 8f),
            )
            FingerPose.PointIndex -> FingerTuple(
                curl = Triple(28f, 26f, 18f),
                index = Triple(2f, 2f, 0f),
                middle = Triple(76f, 82f, 52f),
                ring = Triple(80f, 86f, 56f),
                little = Triple(82f, 86f, 58f),
            )
            FingerPose.GentleFist -> FingerTuple(
                curl = Triple(32f, 38f, 26f),
                index = Triple(68f, 74f, 48f),
                middle = Triple(72f, 78f, 52f),
                ring = Triple(74f, 80f, 54f),
                little = Triple(76f, 82f, 56f),
            )
            FingerPose.Peace -> FingerTuple(
                curl = Triple(30f, 26f, 18f),
                index = Triple(2f, 2f, 0f),
                middle = Triple(2f, 2f, 0f),
                ring = Triple(78f, 82f, 52f),
                little = Triple(80f, 84f, 54f),
            )
            FingerPose.CheekCurl -> FingerTuple(
                curl = Triple(14f, 16f, 12f),
                index = Triple(24f + waveMicro * 0.30f, 28f, 20f),
                middle = Triple(28f - waveMicro * 0.25f, 32f, 22f),
                ring = Triple(32f, 34f, 24f),
                little = Triple(36f, 38f, 26f),
            )
        }
        val (splayIdx, splayMid, splayRing, splayLit) = when (pose) {
            FingerPose.GentleFist -> listOf(0f, 0f, 0f, 0f)
            FingerPose.Peace -> listOf(5.5f, -3.5f, 0f, 0f)
            FingerPose.OpenSpread, FingerPose.Wave -> listOf(3.0f, 0f, -2.5f, -4.5f)
            else -> listOf(1.8f, 0f, -1.5f, -2.8f)
        }

        // Thumb rests forward (-Z) and dips palmward (-Y, toward +Z center): negative Y yaw swings inward!
        val thumbMetaQ = Quat.fromEulerDeg(
            pitchX = thumb.first * 0.20f,
            yawY = -(10f + thumb.first * 0.42f) * sign,
            rollZ = thumb.first * 0.55f * sign,
        )
        val thumbProxQ = Quat.fromEulerDeg(0f, -thumb.second * 0.45f * sign, thumb.second * 0.65f * sign)
        val thumbDistQ = Quat.fromEulerDeg(0f, -thumb.third * 0.35f * sign, thumb.third * 0.70f * sign)

        if (isLeft) {
            out[VrmBone.LeftThumbMetacarpal] = thumbMetaQ
            out[VrmBone.LeftThumbProximal] = thumbProxQ
            out[VrmBone.LeftThumbDistal] = thumbDistQ
            writeFinger(out, VrmBone.LeftIndexProximal, VrmBone.LeftIndexIntermediate, VrmBone.LeftIndexDistal, index, sign, splayIdx)
            writeFinger(out, VrmBone.LeftMiddleProximal, VrmBone.LeftMiddleIntermediate, VrmBone.LeftMiddleDistal, middle, sign, splayMid)
            writeFinger(out, VrmBone.LeftRingProximal, VrmBone.LeftRingIntermediate, VrmBone.LeftRingDistal, ring, sign, splayRing)
            writeFinger(out, VrmBone.LeftLittleProximal, VrmBone.LeftLittleIntermediate, VrmBone.LeftLittleDistal, little, sign, splayLit)
        } else {
            out[VrmBone.RightThumbMetacarpal] = thumbMetaQ
            out[VrmBone.RightThumbProximal] = thumbProxQ
            out[VrmBone.RightThumbDistal] = thumbDistQ
            writeFinger(out, VrmBone.RightIndexProximal, VrmBone.RightIndexIntermediate, VrmBone.RightIndexDistal, index, sign, -splayIdx)
            writeFinger(out, VrmBone.RightMiddleProximal, VrmBone.RightMiddleIntermediate, VrmBone.RightMiddleDistal, middle, sign, -splayMid)
            writeFinger(out, VrmBone.RightRingProximal, VrmBone.RightRingIntermediate, VrmBone.RightRingDistal, ring, sign, -splayRing)
            writeFinger(out, VrmBone.RightLittleProximal, VrmBone.RightLittleIntermediate, VrmBone.RightLittleDistal, little, sign, -splayLit)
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
        // POSITIVE curl * sign rotates glTF T-pose fingers (-X left, +X right) DOWN into palm (-Y).
        // Previous negative sign bent fingers UP/BACKWARD causing stretched splayed hands.
        out[prox] = Quat.fromEulerDeg(0f, splayDeg, curl.first * sign)
        out[inter] = Quat.fromEulerDeg(0f, 0f, curl.second * sign)
        out[dist] = Quat.fromEulerDeg(0f, 0f, curl.third * sign)
    }

    private data class FingerTuple(
        val curl: Triple<Float, Float, Float>,
        val index: Triple<Float, Float, Float>,
        val middle: Triple<Float, Float, Float>,
        val ring: Triple<Float, Float, Float>,
        val little: Triple<Float, Float, Float>,
    )

    companion object {
        // Real bone proportions measured from bundled Mina VRM (`f_cloud.vrm`).
        const val ARM_UPPER_LEN = 0.175f
        const val ARM_LOWER_LEN = 0.213f
        const val SHOULDER_BASE_Y = 1.25f
        const val SHOULDER_HALF_W = 0.098f
        const val LEG_UPPER_LEN = 0.388f
        const val LEG_LOWER_LEN = 0.387f
        const val HIP_BASE_Y = 0.905f
        const val HIP_HALF_W = 0.068f
        const val FOOT_BASE_Y = 0.135f
        const val ACTION_TRANSITION_SECONDS = 0.36f
    }
}
