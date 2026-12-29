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

/** Frame-by-frame dynamic camera & connected-body stage transform driven purely by live chat energy & emotion. */
internal data class StageCameraState(
    /** Character scale multiplier: ~`1.76f` waist-up close-up when calm, pulling smoothly back to ~`0.94f` head-to-toe when zoomed out. */
    val zoom: Float = DEFAULT_CLOSE_UP_ZOOM,
    /** Normalized vertical framing offset (`+` keeps close-up waist-up; glides near `-0.015f` as camera zooms out). */
    val panYNorm: Float = DEFAULT_CLOSE_UP_PAN_Y,
    /** Normalized horizontal organic stage walk / sway offset. */
    val panXNorm: Float = 0f,
    /** Background zoom multiplier synced with camera dolly pull-back for convincing 3D depth. */
    val bgScale: Float = DEFAULT_BG_CLOSE_SCALE,
    /** Subtle background horizontal parallax drift opposing character motion. */
    val bgParallaxXNorm: Float = 0f,
    /** Character vertical breathing/bounce offset in normalized viewport height. */
    val characterBobYNorm: Float = 0f,
    /** Whole-body dynamic lean angle in degrees anchored smoothly through pelvis/waist. */
    val characterLeanDeg: Float = 0f,
    /** Continuous phase passed to [AnimeMeshDeformer] & [AnimeFullBodyRig] for alternating arms & legs. */
    val actionPhase: Float = 0f,
    /** Normalized `[0f..1f]` intensity for connected mesh shoulder/arm & leg stride motion. */
    val actionIntensity: Float = 0f,
    /** Active dynamically selected motion style ([StageMotionStyle]). */
    val motionStyle: StageMotionStyle = StageMotionStyle.Calm,
    /** Normalized airborne lift `[0f..0.16f]` during buoyant [StageMotionStyle.Hop] moments. */
    val jumpArcNorm: Float = 0f,
    /** Perspective floor shadow visibility `[0f..1f]` appearing smoothly as the camera pulls back. */
    val shadowAlpha: Float = 0f,
    /** Perspective floor shadow horizontal scale factor. */
    val shadowScale: Float = 1f,
) {
    companion object {
        const val DEFAULT_CLOSE_UP_ZOOM = 1.70f
        const val DEFAULT_CLOSE_UP_PAN_Y = 0.0f
        const val MAX_ZOOM_OUT = 1.0f
        const val DEFAULT_BG_CLOSE_SCALE = 1.20f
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
    private var fullBodyHoldSeconds = 0f
    private var zoom = StageCameraState.DEFAULT_CLOSE_UP_ZOOM
    private var panY = StageCameraState.DEFAULT_CLOSE_UP_PAN_Y
    private var panX = 0f
    private var bgScale = StageCameraState.DEFAULT_BG_CLOSE_SCALE
    private var bgParallaxX = 0f
    private var shadowAlpha = 0f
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

        // Attentive focus pull-in when user interrupts / barges in.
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

        // Full-body camera zoom-out ONLY happens when conversation context genuinely asks for it!
        val effectiveFullBody = fullBodyRequested ||
            (isSpeaking && StageZoomContext.requestsFullBody(signal.userEmotionHintText, signal.spokenEmotionHintText, emotion))
        if (effectiveFullBody) {
            fullBodyHoldSeconds = 5.5f
        } else if (!isSpeaking) {
            fullBodyHoldSeconds = (fullBodyHoldSeconds - dt).coerceAtLeast(0f)
        } else {
            // While speaking on a follow-up unrelated turn, gently retire hold so we don't stay zoomed out forever.
            fullBodyHoldSeconds = (fullBodyHoldSeconds - dt * 1.4f).coerceAtLeast(0f)
        }

        val targetMomentum = when {
            effectiveFullBody && isSpeaking -> {
                val energy = 0.72f + voiceLevel * 0.28f + pulse * 0.14f
                energy.coerceIn(0.68f, 1f)
            }
            effectiveFullBody -> 0.85f
            fullBodyHoldSeconds > 0.2f -> (fullBodyHoldSeconds / 5.5f).coerceIn(0f, 0.85f)
            else -> 0f
        }
        val momRate = if (targetMomentum > momentum) 2.8f else 1.4f
        momentum += (targetMomentum - momentum) * (1f - exp(-momRate * dt))

        // Smooth camera dolly factor: 0 = steady waist-up portrait (default), 1 = full-body head-to-toe.
        val dollySuppress = 1f - interruptPulse * 0.7f
        val dollyOut = (momentum * momentum * (3f - 2f * momentum) * dollySuppress).coerceIn(0f, 1f)

        // Pick expressive full-body style ONLY when full-body framing is active; otherwise stay calmly grounded!
        val motionStyle = when {
            dollyOut < 0.18f -> StageMotionStyle.Calm
            !isSpeaking && effectiveFullBody -> StageMotionStyle.Poise
            !isSpeaking -> StageMotionStyle.Calm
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
                emotion == AnimeEmotion.Crying ||
                (voiceLevel < 0.32f && pulse < 0.38f) ->
                StageMotionStyle.Poise
            dollyOut > 0.48f ->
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
        accLean = (accLean + dt * (0.82f + dollyOut * 0.65f)) % 628.318f

        val targetZoom = (StageCameraState.DEFAULT_CLOSE_UP_ZOOM -
            (StageCameraState.DEFAULT_CLOSE_UP_ZOOM - StageCameraState.MAX_ZOOM_OUT) * dollyOut)
            .coerceIn(StageCameraState.MAX_ZOOM_OUT, StageCameraState.DEFAULT_CLOSE_UP_ZOOM)

        val targetPanY = StageCameraState.DEFAULT_CLOSE_UP_PAN_Y
        val targetBgScale = StageCameraState.DEFAULT_BG_CLOSE_SCALE -
            (StageCameraState.DEFAULT_BG_CLOSE_SCALE - StageCameraState.BG_ZOOM_OUT_SCALE) * dollyOut

        val swayWave = sin(accDrift) * 0.62f + sin(accDrift * 1.618f + seed.phaseC) * 0.28f + cos(accDrift * 2.732f + seed.phaseB) * 0.10f

        // Zero horizontal drift during Calm / Listening / waist-up normal speech!
        val targetTravelAmp = when (motionStyle) {
            StageMotionStyle.Walk -> 0.014f + 0.085f * dollyOut
            StageMotionStyle.Groove -> 0.008f + 0.032f * dollyOut
            StageMotionStyle.Hop -> 0.006f + 0.018f * dollyOut
            StageMotionStyle.Poise -> 0.004f + 0.012f * dollyOut
            StageMotionStyle.Calm -> 0f
        }
        val styleBlend = 1f - exp(-3.8f * dt)
        smoothTravelAmp += (targetTravelAmp - smoothTravelAmp) * styleBlend

        val rawTargetPanX = when {
            motionStyle == StageMotionStyle.Calm || dollyOut < 0.18f -> 0f
            motionStyle == StageMotionStyle.Walk -> directionSign * (sin(accDrift) * 0.72f + swayWave * 0.28f) * smoothTravelAmp
            else -> directionSign * swayWave * smoothTravelAmp
        }

        val targetShadowAlpha = (dollyOut * 0.90f).coerceIn(0f, 0.90f)
        // Grounded calm stillness when idle/listening (NO wavy 0.24..0.56 energy loop!).
        val baseActionIntensity = when {
            motionStyle == StageMotionStyle.Calm -> 0f
            !isSpeaking -> (0.28f * dollyOut).coerceIn(0f, 0.45f)
            else -> (0.18f * voiceLevel + 0.82f * dollyOut * max(voiceLevel, 0.36f)).coerceIn(0f, 1f)
        }

        val targetJump = if (motionStyle == StageMotionStyle.Hop) {
            max(0f, sin(accGait)) * (0.045f + 0.045f * pulse) * dollyOut
        } else {
            0f
        }
        jumpArc += (targetJump - jumpArc) * (1f - exp(-10f * dt))

        val bobY = -jumpArc * 0.32f
        val shadowScale = ((0.96f + 0.08f * abs(sin(accGait)) * dollyOut) * (1f - jumpArc * 2.2f))
            .coerceIn(0.62f, 1.08f)

        val camBlend = 1f - exp(-3.4f * dt)
        val driftBlend = 1f - exp(-5.2f * dt)
        zoom += (targetZoom - zoom) * camBlend
        panY += (targetPanY - panY) * camBlend
        panX += (rawTargetPanX - panX) * driftBlend
        if (rawTargetPanX == 0f && abs(panX) < 0.0005f) panX = 0f
        bgScale += (targetBgScale - bgScale) * camBlend
        bgParallaxX += (-rawTargetPanX * 0.36f - bgParallaxX) * camBlend
        if (rawTargetPanX == 0f && abs(bgParallaxX) < 0.0005f) bgParallaxX = 0f
        shadowAlpha += (targetShadowAlpha - shadowAlpha) * camBlend
        intensity += (baseActionIntensity - intensity) * driftBlend
        if (baseActionIntensity == 0f && intensity < 0.002f) intensity = 0f

        return StageCameraState(
            zoom = zoom,
            panYNorm = panY,
            panXNorm = panX,
            bgScale = bgScale,
            bgParallaxXNorm = bgParallaxX,
            characterBobYNorm = bobY,
            characterLeanDeg = 0f,
            actionPhase = accGait,
            actionIntensity = intensity,
            motionStyle = motionStyle,
            jumpArcNorm = jumpArc,
            shadowAlpha = shadowAlpha,
            shadowScale = shadowScale,
        )
    }
}


