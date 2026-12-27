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

/**
 * Dynamic full-screen stage choreographer & camera dolly controller.
 *
 * - Calm / default framing shows the character from the **stomach/waist up** (`zoom = 1.76f`).
 * - During lively conversation, the camera smoothly pulls back (`zoom -> 0.94f`, background `1.22f -> 1.00f`)
 *   to reveal the entire character **from head crown down to shoes**, selecting stride/walk, playful groove,
 *   buoyant hop, or poised sway strictly from live voice energy, pitch, cadence, pauses, interruptions,
 *   and detected [AnimeEmotion] — zero hardcoded commands or keyword triggers.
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
    private var zoom = StageCameraState.DEFAULT_CLOSE_UP_ZOOM
    private var panY = StageCameraState.DEFAULT_CLOSE_UP_PAN_Y
    private var panX = 0f
    private var bgScale = StageCameraState.DEFAULT_BG_CLOSE_SCALE
    private var bgParallaxX = 0f
    private var shadowAlpha = 0f
    private var intensity = 0f
    private var interruptPulse = 0f
    private var jumpArc = 0f
    private var smoothBobAmp = 0.0025f
    private var smoothLeanAmp = 0.9f
    private var smoothTravelAmp = 0.012f

    fun step(
        dtSeconds: Float,
        phase: Phase,
        signal: SpeechSignal,
        emotion: AnimeEmotion = AnimeEmotion.Neutral,
        fallbackLevel: Float = 0f,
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

        // Build continuous conversational energy/momentum purely from live voice acoustics.
        val voiceMomentum = when {
            isSpeaking && !signal.speakingPaused -> {
                val energy = voiceLevel * 0.62f +
                    ((activeRate - 0.75f) / 1.1f).coerceIn(0f, 1f) * 0.24f +
                    abs(activePitch - 0.5f) * 2f * 0.18f +
                    pulse * 0.22f
                energy.coerceIn(0.18f, 1f)
            }
            isSpeaking && signal.speakingPaused -> (momentum * 0.86f).coerceIn(0.08f, 0.55f)
            isListening -> (voiceLevel * 0.28f).coerceIn(0f, 0.24f)
            else -> 0f
        }
        val momRate = if (voiceMomentum > momentum) 3.0f else 0.92f
        momentum += (voiceMomentum - momentum) * (1f - exp(-momRate * dt))

        // Smooth camera dolly factor: 0 = default stomach/waist-up close-up, 1 = zoomed-out full body.
        val voiceDolly = ((momentum - 0.20f) / 0.62f).coerceIn(0f, 1f)
        val dollySuppress = 1f - interruptPulse * 0.7f
        val dollyOut = (voiceDolly * voiceDolly * (3f - 2f * voiceDolly) * dollySuppress).coerceIn(0f, 1f)

        // Pick expressive full-body style purely from live conversation mood, voice energy, and pitch/cadence.
        val motionStyle = when {
            !isSpeaking || dollyOut < 0.14f -> StageMotionStyle.Calm
            emotion == AnimeEmotion.Funny ||
                (emotion == AnimeEmotion.Happy && (voiceLevel > 0.35f || activeRate > 1.15f || activePitch > 0.62f)) ->
                StageMotionStyle.Groove
            emotion == AnimeEmotion.Surprised && pulse > 0.45f ->
                StageMotionStyle.Hop
            emotion == AnimeEmotion.Thinking ||
                emotion == AnimeEmotion.Curiosity ||
                emotion == AnimeEmotion.Confusion ||
                emotion == AnimeEmotion.Sad ||
                emotion == AnimeEmotion.Crying ||
                (voiceLevel < 0.35f && pulse < 0.42f) ->
                StageMotionStyle.Poise
            dollyOut > 0.50f ->
                StageMotionStyle.Walk
            else ->
                StageMotionStyle.Poise
        }

        val paceBoost = 0.78f + activeRate * 0.42f + voiceLevel * 0.35f
        val gaitRate = when (motionStyle) {
            StageMotionStyle.Groove -> 5.45f * (0.85f + activeRate * 0.20f)
            StageMotionStyle.Walk -> 4.35f * (0.85f + activeRate * 0.18f)
            StageMotionStyle.Hop -> 4.85f
            StageMotionStyle.Poise -> 2.15f * paceBoost
            StageMotionStyle.Calm -> 2.10f
        }
        val driftRate = when (motionStyle) {
            StageMotionStyle.Groove -> 1.48f
            StageMotionStyle.Walk -> 1.08f
            StageMotionStyle.Hop -> 0.62f
            StageMotionStyle.Poise -> 0.62f * paceBoost
            StageMotionStyle.Calm -> 0.483f
        }
        accBreath = (accBreath + dt * (1.35f + voiceLevel * 0.35f)) % 628.318f
        accDrift = (accDrift + dt * driftRate) % 628.318f
        accGait = (accGait + dt * gaitRate) % 628.318f
        accLean = (accLean + dt * (0.873f + dollyOut * 0.75f)) % 628.318f

        val closeZoomBias = if (isListening) 0.04f * voiceLevel else 0f
        val targetZoom = (StageCameraState.DEFAULT_CLOSE_UP_ZOOM + closeZoomBias -
            (StageCameraState.DEFAULT_CLOSE_UP_ZOOM - StageCameraState.MAX_ZOOM_OUT) * dollyOut)
            .coerceIn(StageCameraState.MAX_ZOOM_OUT, 1.84f)

        val targetPanY = StageCameraState.DEFAULT_CLOSE_UP_PAN_Y
        val targetBgScale = StageCameraState.DEFAULT_BG_CLOSE_SCALE -
            (StageCameraState.DEFAULT_BG_CLOSE_SCALE - StageCameraState.BG_ZOOM_OUT_SCALE) * dollyOut

        val swayWave = sin(accDrift) * 0.62f + sin(accDrift * 1.618f + seed.phaseC) * 0.28f + cos(accDrift * 2.732f + seed.phaseB) * 0.10f
        val leanWave = sin(accLean) * 0.56f + cos(accLean * 1.414f + seed.phaseA) * 0.44f

        val targetTravelAmp = when (motionStyle) {
            StageMotionStyle.Walk -> 0.010f + 0.095f * dollyOut
            StageMotionStyle.Groove -> 0.010f + 0.055f * dollyOut
            StageMotionStyle.Hop -> 0.008f + 0.024f * dollyOut
            StageMotionStyle.Poise -> 0.008f + 0.028f * dollyOut
            StageMotionStyle.Calm -> 0.006f
        }
        val styleBlend = 1f - exp(-3.6f * dt)
        smoothTravelAmp += (targetTravelAmp - smoothTravelAmp) * styleBlend

        val targetPanX = if (motionStyle == StageMotionStyle.Walk) {
            directionSign * (sin(accDrift) * 0.72f + swayWave * 0.28f) * smoothTravelAmp
        } else {
            directionSign * swayWave * smoothTravelAmp
        }

        val targetShadowAlpha = (dollyOut * 0.88f).coerceIn(0f, 0.88f)
        val baseActionIntensity = (0.08f * voiceLevel + 0.92f * dollyOut * max(voiceLevel, 0.25f))
            .coerceIn(0f, 1f)

        val targetJump = if (motionStyle == StageMotionStyle.Hop) {
            max(0f, sin(accGait)) * (0.05f + 0.05f * pulse) * dollyOut
        } else {
            0f
        }
        jumpArc += (targetJump - jumpArc) * (1f - exp(-10f * dt))

        // Subtle organic vertical motion while keeping shoes anchored on floor shadow (only Hop lifts off).
        val targetBobAmp = when (motionStyle) {
            StageMotionStyle.Groove -> 0.006f * dollyOut * (0.5f + 0.5f * pulse)
            StageMotionStyle.Walk -> 0.005f * dollyOut * (0.5f + 0.5f * pulse)
            StageMotionStyle.Hop -> 0.004f * dollyOut
            StageMotionStyle.Poise -> 0.002f * dollyOut
            StageMotionStyle.Calm -> 0.001f
        }
        val targetLeanAmp = when (motionStyle) {
            StageMotionStyle.Groove -> 0.8f + 2.8f * dollyOut + 0.8f * (activePitch - 0.5f)
            StageMotionStyle.Walk -> 0.6f + 1.9f * dollyOut + 0.6f * (activePitch - 0.5f)
            StageMotionStyle.Hop -> 0.6f + 1.6f * dollyOut
            StageMotionStyle.Poise -> 0.5f + 1.5f * dollyOut + 0.5f * (activePitch - 0.5f)
            StageMotionStyle.Calm -> 0.4f
        }
        smoothBobAmp += (targetBobAmp - smoothBobAmp) * styleBlend
        smoothLeanAmp += (targetLeanAmp - smoothLeanAmp) * styleBlend

        val bobY = -abs(sin(accGait)) * smoothBobAmp - jumpArc * 0.28f + sin(accBreath) * 0.0015f
        val leanDeg = (leanWave * smoothLeanAmp) + directionSign * interruptPulse * 1.1f
        val shadowScale = ((0.94f + 0.09f * cos(accGait * 2f) * dollyOut) * (1f - jumpArc * 2.0f))
            .coerceIn(0.60f, 1.10f)

        val camBlend = 1f - exp(-3.4f * dt)
        val driftBlend = 1f - exp(-5.0f * dt)
        zoom += (targetZoom - zoom) * camBlend
        panY += (targetPanY - panY) * camBlend
        panX += (targetPanX - panX) * driftBlend
        bgScale += (targetBgScale - bgScale) * camBlend
        bgParallaxX += (-targetPanX * 0.42f - bgParallaxX) * camBlend
        shadowAlpha += (targetShadowAlpha - shadowAlpha) * camBlend
        intensity += (baseActionIntensity - intensity) * driftBlend

        return StageCameraState(
            zoom = zoom,
            panYNorm = panY,
            panXNorm = panX,
            bgScale = bgScale,
            bgParallaxXNorm = bgParallaxX,
            characterBobYNorm = bobY,
            characterLeanDeg = leanDeg,
            actionPhase = accGait,
            actionIntensity = intensity,
            motionStyle = motionStyle,
            jumpArcNorm = jumpArc,
            shadowAlpha = shadowAlpha,
            shadowScale = shadowScale,
        )
    }
}


