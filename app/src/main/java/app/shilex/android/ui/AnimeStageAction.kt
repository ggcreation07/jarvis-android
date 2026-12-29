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
    private var accIdle = initialSeed.phaseB * 0.73f + 1.1f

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

        // Occasional unscripted grounded micro-shift beat while idle/listening (never looping or rigid!).
        idleBeatTimer -= dt
        if (idleBeatTimer <= 0f) {
            idleBeatCounter++
            val h = ((idleBeatCounter * 0.61803399f + seed.phaseC) % 1f)
            val h2 = ((idleBeatCounter * 0.38196601f + seed.phaseD) % 1f)
            idleBeatTimer = 2.6f + h * 3.8f
            idleBeatPulse = 1.0f
            idleWeightDir = if (h2 > 0.5f) 1f else -1f
            idleEnergyBoost = 0.32f + h2 * 0.34f
        }
        idleBeatPulse = (idleBeatPulse - dt * 0.42f).coerceAtLeast(0f)
        val idleWave = sin(idleBeatPulse * kotlin.math.PI.toFloat()).coerceIn(0f, 1f)

        val targetMomentum = when {
            isSpeaking && !signal.speakingPaused -> {
                (0.46f + voiceLevel * 0.28f + pulse * 0.14f).coerceIn(0.36f, 0.88f)
            }
            isListening -> (0.20f + voiceLevel * 0.18f + idleWave * 0.16f).coerceIn(0.18f, 0.52f)
            else -> (0.14f + idleWave * idleEnergyBoost).coerceIn(0.12f, 0.46f)
        }
        val momRate = if (targetMomentum > momentum) 2.8f else 1.6f
        momentum += (targetMomentum - momentum) * (1f - exp(-momRate * dt))

        val motionSuppress = 1f - interruptPulse * 0.55f
        val energyMix = (momentum * motionSuppress).coerceIn(0f, 1f)

        // Strictly NO dance / groove / hop / pacing loops during conversation or responses!
        // Use grounded calm idle micro-behaviors when waiting, and composed Poise while speaking.
        val motionStyle = if (isSpeaking && energyMix >= 0.14f) {
            StageMotionStyle.Poise
        } else {
            StageMotionStyle.Calm
        }

        val paceBoost = 0.72f + activeRate * 0.28f + voiceLevel * 0.22f
        val gaitRate = when (motionStyle) {
            StageMotionStyle.Poise -> 1.55f * paceBoost
            else -> 0.88f + idleWave * 0.35f
        }
        val driftRate = when (motionStyle) {
            StageMotionStyle.Poise -> 0.36f * paceBoost
            else -> 0.22f
        }
        accBreath = (accBreath + dt * (1.26f + voiceLevel * 0.22f)) % 628.318f
        accDrift = (accDrift + dt * driftRate) % 628.318f
        accGait = (accGait + dt * gaitRate) % 628.318f
        accLean = (accLean + dt * (0.72f + energyMix * 0.40f)) % 628.318f
        accIdle = (accIdle + dt * (0.53f + 0.17f * sin(accDrift * 0.618f))) % 628.318f

        val swayWave = sin(accDrift) * 0.58f + sin(accDrift * 1.618f + seed.phaseC) * 0.28f + cos(accDrift * 2.732f + seed.phaseB) * 0.14f

        // Very gentle grounded weight shift only (no bouncing or pacing across the screen).
        val targetTravelAmp = if (motionStyle == StageMotionStyle.Poise) {
            0.002f + 0.006f * energyMix
        } else {
            0.002f * idleWave
        }
        val styleBlend = 1f - exp(-3.4f * dt)
        smoothTravelAmp += (targetTravelAmp - smoothTravelAmp) * styleBlend

        val rawTargetPanX = if (motionStyle == StageMotionStyle.Poise) {
            directionSign * swayWave * smoothTravelAmp
        } else {
            idleWeightDir * sin(accIdle) * smoothTravelAmp
        }

        // Keep Calm non-zero with soft breathing/weight shifts so character stays dynamically alive, never frozen!
        val baseActionIntensity = if (motionStyle == StageMotionStyle.Poise) {
            (0.24f * voiceLevel + 0.56f * energyMix * max(voiceLevel, 0.36f)).coerceIn(0.22f, 0.72f)
        } else {
            (0.12f + 0.26f * idleWave * (0.5f + 0.5f * abs(sin(accIdle * 1.31f)))).coerceIn(0.10f, 0.38f)
        }

        val shadowScale = (0.985f + 0.025f * abs(sin(accGait)) * energyMix).coerceIn(0.95f, 1.03f)

        val driftBlend = 1f - exp(-4.8f * dt)
        panX += (rawTargetPanX - panX) * driftBlend
        bgParallaxX += (-rawTargetPanX * 0.32f - bgParallaxX) * (1f - exp(-3.0f * dt))
        intensity += (baseActionIntensity - intensity) * driftBlend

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


