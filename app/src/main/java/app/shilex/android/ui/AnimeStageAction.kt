package app.shilex.android.ui

import app.shilex.android.assistant.Phase
import app.shilex.android.audio.SpeechSignal
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin

/** Dynamic full-body posture/movement mood chosen automatically from live voice acoustics & emotion. */
enum class StageMotionStyle {
    Calm,
    Walk,
    Groove,
    Hop,
    Poise,
}

/** Frame-by-frame full-body stage motion state driven by live voice energy & emotion (always constant 1.0x full-body framing). */
internal data class StageCameraState(
    /** Always `1.0f` on Full-Screen stage — full head-to-toe anime visible with zero zoom in/out. */
    val zoom: Float = FULL_BODY_ZOOM,
    /** Constant `0f` vertical framing offset (no dolly pan zooming). */
    val panYNorm: Float = 0f,
    /** Subtle horizontal organic stage sway offset while actively speaking/grooving (`0f` when Calm). */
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
    /** Normalized `[0f..1f]` intensity for connected mesh shoulder/arm & leg rhythm. */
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

/** Pure JVM-testable context detector deciding when the camera should genuinely zoom out head-to-toe. */
internal object StageZoomContext {
    private val FULL_BODY_PHRASES = listOf(
        "full body", "full-body", "fullbody", "head to toe", "head-to-toe",
        "poora dikhao", "pura dikhao", "poori dikhao", "puri dikhao",
        "poora dekhna", "pura dekhna", "poora body", "pura body",
        "sar se pair", "sir se pair", "show outfit", "my outfit", "your outfit",
        "show dress", "your dress", "show shoes", "your shoes", "fit check",
        "outfit check", "dress dikhao", "shoes dikhao", "boots dikhao",
        "kapde dikhao", "stand up", "khade ho", "khadi ho", "step back",
        "peeche ho", "piche hato", "zoom out", "camera peeche", "show yourself",
        "chal kar dikhao", "chalkar dikhao", "dance", "naach", "naacho",
        "nacho", "nach ", "nachke", "nach kar", "walk", "chalo ", "chalte",
        "jump", "kood", "koodo", "spin", "ghoom", "ghumo", "twirl",
        "turn around", "catwalk", "pose", "stretch", "exercise", "workout",
        "bhaag", "bhago", "bow",
    )

    private val FULL_BODY_WORDS = setOf(
        "dance", "dancing", "dancer", "walk", "walking", "jump", "jumping",
        "hop", "spin", "twirl", "bow", "pose", "run", "running", "outfit",
        "shoes", "boots", "sneakers", "dress", "nach", "naach", "nacho",
        "kood", "koodo", "ghoom", "ghumo", "joota", "jootey", "kapde",
        "catwalk", "workout", "stretch", "squat", "exercise",
    )

    fun requestsFullBody(
        latestUserMessage: String,
        latestReply: String = "",
        emotion: AnimeEmotion = AnimeEmotion.Neutral,
    ): Boolean {
        if (latestUserMessage.isBlank() && latestReply.isBlank()) return false
        val combined = "${latestUserMessage.trim()} ${latestReply.trim()}".lowercase()
        if (FULL_BODY_PHRASES.any { it in combined }) return true
        val tokens = combined.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
        if (tokens.any { it in FULL_BODY_WORDS }) return true
        // Explicit joyful surprise only zooms if chat text already hints at playful movement.
        return emotion == AnimeEmotion.Excited && ("!" in latestReply && "let's" in combined && "move" in combined)
    }
}

/**
 * Dynamic full-screen stage choreographer & camera dolly controller.
 *
 * - Default framing keeps the character **steadily waist-up / portrait** (`zoom = 1.70f`) during
 *   ALL normal conversations, listening, and idle — never zooming out randomly on every reply.
 * - Smoothly dollies out to **head-to-toe full body** (`zoom -> 1.0f`) ONLY when the chat context
 *   actually warrants full-body display or movement (e.g., dance, walk, jump, pose, outfit/shoes,
 *   "poora dikhao" / "full body"), holding briefly before gliding back to waist-up.
 * - When quiet, listening, or calm, the character stays **firmly grounded with zero horizontal drift**
 *   (no floating/waving in air).
 */
internal class DynamicStageChoreographer(
    initialSeed: MotionSeed = MotionSeed.fromEntropy(System.nanoTime()),
) {
    private var seed: MotionSeed = initialSeed
    private var lastTurnSerial = -1
    private var lastInterruptionSerial = -1
    private var directionSign = initialSeed.tiltSideBias

    private var accBreath = initialSeed.phaseA
    private var accDrift = initialSeed.phaseB
    private var accGait = initialSeed.phaseC
    private var accLean = initialSeed.phaseD

    private var momentum = 0f
    private var panX = 0f
    private var bgParallaxX = 0f
    private var intensity = 0f
    private var interruptPulse = 0f
    private var jumpArc = 0f
    private var smoothTravelAmp = 0f

    fun step(
        dtSeconds: Float,
        phase: Phase,
        signal: SpeechSignal,
        emotion: AnimeEmotion = AnimeEmotion.Neutral,
        fallbackLevel: Float = 0f,
        fullBodyRequested: Boolean = false,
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
                momentum *= 0.35f
            }
            lastInterruptionSerial = signal.interruptionSerial
        }
        interruptPulse = (interruptPulse - dt * 2.2f).coerceAtLeast(0f)

        val isSpeaking = phase == Phase.Speaking
        val isListening = phase == Phase.Listening

        val voiceLevel = when {
            isSpeaking && signal.hasLiveAudio -> if (signal.speakingPaused) 0.04f else signal.speakingEnvelope
            isSpeaking -> fallbackLevel.coerceIn(0f, 1f)
            isListening -> max(signal.listeningEnvelope, fallbackLevel * 0.7f).coerceIn(0f, 1f)
            else -> 0f
        }.coerceIn(0f, 1f)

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
        val pulse = if (isSpeaking && !signal.speakingPaused) {
            max(signal.syllablePulse, voiceLevel * 0.6f)
        } else {
            0f
        }

        val activeMovementIntent = fullBodyRequested ||
            (isSpeaking && StageZoomContext.requestsFullBody(signal.userEmotionHintText, signal.spokenEmotionHintText, emotion))

        val targetMomentum = when {
            isSpeaking && !signal.speakingPaused -> {
                val base = if (activeMovementIntent) 0.85f else 0.42f
                (base + voiceLevel * 0.25f + pulse * 0.12f).coerceIn(0.32f, 1f)
            }
            activeMovementIntent -> 0.58f
            else -> 0f
        }
        val momRate = if (targetMomentum > momentum) 3.0f else 1.8f
        momentum += (targetMomentum - momentum) * (1f - exp(-momRate * dt))

        val motionSuppress = 1f - interruptPulse * 0.7f
        val energyMix = (momentum * motionSuppress).coerceIn(0f, 1f)

        // Pick expressive full-body style during active speech; stay firmly grounded & calm when idle/listening.
        val motionStyle = when {
            !isSpeaking && !activeMovementIntent -> StageMotionStyle.Calm
            !isSpeaking && activeMovementIntent -> StageMotionStyle.Poise
            energyMix < 0.14f -> StageMotionStyle.Calm
            emotion == AnimeEmotion.Funny || emotion == AnimeEmotion.Excited ||
                ((emotion == AnimeEmotion.Happy || emotion == AnimeEmotion.Playful) &&
                    (voiceLevel > 0.32f || activeRate > 1.12f || activePitch > 0.60f)) ->
                StageMotionStyle.Groove
            emotion == AnimeEmotion.Surprised && pulse > 0.45f ->
                StageMotionStyle.Hop
            emotion == AnimeEmotion.Thinking ||
                emotion == AnimeEmotion.Curiosity ||
                emotion == AnimeEmotion.Confusion ||
                emotion == AnimeEmotion.Serious ||
                emotion == AnimeEmotion.Sad ||
                emotion == AnimeEmotion.Crying ->
                StageMotionStyle.Poise
            activeMovementIntent ->
                StageMotionStyle.Walk
            else ->
                StageMotionStyle.Poise
        }

        val paceBoost = 0.78f + activeRate * 0.42f + voiceLevel * 0.35f
        val gaitRate = when (motionStyle) {
            StageMotionStyle.Groove -> 5.45f * (0.85f + activeRate * 0.20f)
            StageMotionStyle.Walk -> 4.35f * (0.85f + activeRate * 0.18f)
            StageMotionStyle.Hop -> 4.85f
            StageMotionStyle.Poise -> 1.85f * paceBoost
            StageMotionStyle.Calm -> 1.15f
        }
        val driftRate = when (motionStyle) {
            StageMotionStyle.Groove -> 1.42f
            StageMotionStyle.Walk -> 1.05f
            StageMotionStyle.Hop -> 0.58f
            StageMotionStyle.Poise -> 0.48f * paceBoost
            StageMotionStyle.Calm -> 0f
        }
        accBreath = (accBreath + dt * (1.28f + voiceLevel * 0.28f)) % 628.318f
        if (driftRate > 0f) {
            accDrift = (accDrift + dt * driftRate) % 628.318f
        }
        accGait = (accGait + dt * gaitRate) % 628.318f
        accLean = (accLean + dt * (0.82f + energyMix * 0.65f)) % 628.318f

        val swayWave = sin(accDrift) * 0.62f + sin(accDrift * 1.618f + seed.phaseC) * 0.28f + cos(accDrift * 2.732f + seed.phaseB) * 0.10f

        // Zero horizontal drift during Calm / Listening!
        val targetTravelAmp = when (motionStyle) {
            StageMotionStyle.Walk -> 0.014f + 0.068f * energyMix
            StageMotionStyle.Groove -> 0.008f + 0.026f * energyMix
            StageMotionStyle.Hop -> 0.005f + 0.014f * energyMix
            StageMotionStyle.Poise -> 0.003f + 0.009f * energyMix
            StageMotionStyle.Calm -> 0f
        }
        val styleBlend = 1f - exp(-3.8f * dt)
        smoothTravelAmp += (targetTravelAmp - smoothTravelAmp) * styleBlend

        val rawTargetPanX = when {
            motionStyle == StageMotionStyle.Calm -> 0f
            motionStyle == StageMotionStyle.Walk -> directionSign * (sin(accDrift) * 0.72f + swayWave * 0.28f) * smoothTravelAmp
            else -> directionSign * swayWave * smoothTravelAmp
        }

        val baseActionIntensity = when {
            motionStyle == StageMotionStyle.Calm -> 0f
            !isSpeaking -> (0.28f * energyMix).coerceIn(0f, 0.42f)
            else -> (0.20f * voiceLevel + 0.80f * energyMix * max(voiceLevel, 0.34f)).coerceIn(0f, 1f)
        }

        val targetJump = if (motionStyle == StageMotionStyle.Hop) {
            max(0f, sin(accGait)) * (0.040f + 0.040f * pulse) * energyMix
        } else {
            0f
        }
        jumpArc += (targetJump - jumpArc) * (1f - exp(-10f * dt))

        val bobY = -jumpArc * 0.32f
        val shadowScale = ((0.97f + 0.06f * abs(sin(accGait)) * energyMix) * (1f - jumpArc * 2.2f))
            .coerceIn(0.68f, 1.06f)

        val driftBlend = 1f - exp(-5.2f * dt)
        panX += (rawTargetPanX - panX) * driftBlend
        if (rawTargetPanX == 0f && abs(panX) < 0.0005f) panX = 0f
        bgParallaxX += (-rawTargetPanX * 0.36f - bgParallaxX) * (1f - exp(-3.4f * dt))
        if (rawTargetPanX == 0f && abs(bgParallaxX) < 0.0005f) bgParallaxX = 0f
        intensity += (baseActionIntensity - intensity) * driftBlend
        if (baseActionIntensity == 0f && intensity < 0.002f) intensity = 0f

        return StageCameraState(
            zoom = StageCameraState.FULL_BODY_ZOOM,
            panYNorm = 0f,
            panXNorm = panX,
            bgScale = 1.0f,
            bgParallaxXNorm = bgParallaxX,
            characterBobYNorm = bobY,
            characterLeanDeg = 0f,
            actionPhase = accGait,
            actionIntensity = intensity,
            motionStyle = motionStyle,
            jumpArcNorm = jumpArc,
            shadowAlpha = StageCameraState.FULL_BODY_SHADOW_ALPHA,
            shadowScale = shadowScale,
        )
    }
}


