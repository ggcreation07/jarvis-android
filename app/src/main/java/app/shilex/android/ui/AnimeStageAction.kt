package app.shilex.android.ui

import app.shilex.android.assistant.Phase
import app.shilex.android.audio.SpeechSignal
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin

/** Frame-by-frame dynamic camera & connected-body stage transform driven purely by live voice chat signals. */
internal data class StageCameraState(
    /** Character scale multiplier: ~`1.46f` waist-up close-up when calm, pulling smoothly back to ~`0.84f` on high conversational energy. */
    val zoom: Float = DEFAULT_CLOSE_UP_ZOOM,
    /** Normalized vertical framing offset (`+` keeps close-up waist-up; glides near `0f` as camera zooms out). */
    val panYNorm: Float = DEFAULT_CLOSE_UP_PAN_Y,
    /** Normalized horizontal organic stage drift (non-repeating sway/walk). */
    val panXNorm: Float = 0f,
    /** Background zoom multiplier synced with camera dolly pull-back for convincing 3D depth. */
    val bgScale: Float = DEFAULT_BG_CLOSE_SCALE,
    /** Subtle background horizontal parallax drift opposing character motion. */
    val bgParallaxXNorm: Float = 0f,
    /** Character vertical breathing/bounce offset in normalized viewport height. */
    val characterBobYNorm: Float = 0f,
    /** Whole-body dynamic lean angle in degrees anchored at bottom center. */
    val characterLeanDeg: Float = 0f,
    /** Continuous phase passed to [AnimeMeshDeformer] for opposing shoulder/arm swing. */
    val actionPhase: Float = 0f,
    /** Normalized `[0f..1f]` intensity for connected mesh shoulder/arm motion. */
    val actionIntensity: Float = 0f,
    /** Perspective floor shadow visibility `[0f..1f]` appearing smoothly as the camera pulls back. */
    val shadowAlpha: Float = 0f,
    /** Perspective floor shadow horizontal scale factor. */
    val shadowScale: Float = 1f,
) {
    companion object {
        const val DEFAULT_CLOSE_UP_ZOOM = 1.46f
        const val DEFAULT_CLOSE_UP_PAN_Y = 0.21f
        const val MAX_ZOOM_OUT = 0.84f
        const val DEFAULT_BG_CLOSE_SCALE = 1.15f
        const val BG_ZOOM_OUT_SCALE = 1.0f
    }
}

/**
 * Pure voice-driven cinematic camera dolly & dynamic full-body choreographer.
 *
 * ZERO hardcoded command words, ZERO preset buttons, ZERO fixed animation loops:
 * - Calm / idle / gentle listening holds a natural waist/stomach-up close-up with living micro-drift.
 * - Live speech loudness, pitch, speaking speed, syllable bursts, and conversational momentum smoothly
 *   pull the camera back (dolly zoom-out with parallax & floor shadow) while driving non-repeating
 *   sway, lean, bounce, and opposing shoulder motion via incommensurate irrational accumulators.
 * - Pauses settle smoothly; interruptions snap focus attentively; every conversation turn evolves its seed.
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

    fun step(
        dtSeconds: Float,
        phase: Phase,
        signal: SpeechSignal,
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

        // Crisp attentive focus pull-in when user interrupts / barges in.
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

        // Build continuous conversational energy/momentum directly from live voice acoustics (no keyword triggers).
        val targetMomentum = when {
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
        val momRate = if (targetMomentum > momentum) 2.4f else 0.78f
        momentum += (targetMomentum - momentum) * (1f - exp(-momRate * dt))

        // Incommensurate irrational accumulators ensure movements never repeat on a fixed loop.
        val speedFactor = (0.78f + activeRate * 0.42f + voiceLevel * 0.35f)
        accBreath = (accBreath + dt * (1.35f + voiceLevel * 0.35f)) % 628.318f
        accDrift = (accDrift + dt * (0.483f * speedFactor)) % 628.318f
        accGait = (accGait + dt * (2.618f * speedFactor)) % 628.318f
        accLean = (accLean + dt * (0.873f * speedFactor)) % 628.318f

        // Smooth camera dolly factor: 0 = default waist-up close-up, 1 = zoomed-out dynamic full view.
        val dollyOutRaw = ((momentum - 0.20f) / 0.62f).coerceIn(0f, 1f)
        val dollyOut = (dollyOutRaw * dollyOutRaw * (3f - 2f * dollyOutRaw) * (1f - interruptPulse * 0.7f))
            .coerceIn(0f, 1f)

        val closeZoomBias = if (isListening) 0.04f * voiceLevel else 0f
        val targetZoom = (StageCameraState.DEFAULT_CLOSE_UP_ZOOM + closeZoomBias -
            (StageCameraState.DEFAULT_CLOSE_UP_ZOOM - StageCameraState.MAX_ZOOM_OUT) * dollyOut)
            .coerceIn(StageCameraState.MAX_ZOOM_OUT, 1.54f)

        val targetPanY = StageCameraState.DEFAULT_CLOSE_UP_PAN_Y * (1f - dollyOut) - 0.02f * dollyOut
        val targetBgScale = StageCameraState.DEFAULT_BG_CLOSE_SCALE -
            (StageCameraState.DEFAULT_BG_CLOSE_SCALE - StageCameraState.BG_ZOOM_OUT_SCALE) * dollyOut

        val swayWave = sin(accDrift) * 0.62f + sin(accDrift * 1.732f + seed.phaseC) * 0.38f
        val leanWave = sin(accLean) * 0.58f + cos(accLean * 1.414f + seed.phaseA) * 0.42f
        val targetPanX = directionSign * swayWave * (0.012f + 0.072f * dollyOut)
        val targetShadowAlpha = (dollyOut * 0.88f).coerceIn(0f, 0.88f)
        val targetIntensity = (0.08f * voiceLevel + 0.92f * dollyOut * max(voiceLevel, 0.25f)).coerceIn(0f, 1f)

        val bobAmp = 0.0025f + 0.017f * dollyOut * (0.45f + 0.55f * pulse)
        val bobY = -abs(sin(accGait)) * bobAmp + sin(accBreath) * 0.003f
        val leanDeg = (leanWave * (0.9f + 3.6f * dollyOut + 1.2f * (activePitch - 0.5f))) +
            directionSign * interruptPulse * 1.4f
        val shadowScale = (0.92f + 0.14f * cos(accGait * 2f) * dollyOut).coerceIn(0.68f, 1.12f)

        val camBlend = 1f - exp(-2.9f * dt)
        val driftBlend = 1f - exp(-4.4f * dt)
        zoom += (targetZoom - zoom) * camBlend
        panY += (targetPanY - panY) * camBlend
        panX += (targetPanX - panX) * driftBlend
        bgScale += (targetBgScale - bgScale) * camBlend
        bgParallaxX += (-targetPanX * 0.38f - bgParallaxX) * camBlend
        shadowAlpha += (targetShadowAlpha - shadowAlpha) * camBlend
        intensity += (targetIntensity - intensity) * driftBlend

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
            shadowAlpha = shadowAlpha,
            shadowScale = shadowScale,
        )
    }
}
