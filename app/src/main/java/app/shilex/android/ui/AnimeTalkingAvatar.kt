package app.shilex.android.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.shilex.android.R
import app.shilex.android.assistant.Phase
import app.shilex.android.audio.SpeechExpressionBus
import app.shilex.android.audio.SpeechSignal
import app.shilex.android.data.AssistantCategory
import app.shilex.android.ui.vrm.FilamentVrmView
import app.shilex.android.ui.vrm.VrmActionMode
import app.shilex.android.ui.vrm.VrmAssetRepository
import app.shilex.android.ui.vrm.VrmAssetResolution
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/** Phoneme / expression mouth shapes driven by real-time audio acoustics and emotional context. */
enum class AnimeViseme {
    Rest,
    MM,
    AA,
    EE,
    OH,
    OO,
    Smile,
    Laugh,
    Surprised,
    Sad,
    Smirk,
}

/** Pure math helper driving real-time audio-synced multi-viseme anime lip-sync & shape modulation. */
internal object AnimeMouthSync {
    data class MouthFrame(
        val open: Float,
        val jawDropNorm: Float,
        val widthMod: Float,
        val viseme: AnimeViseme = AnimeViseme.Rest,
    )

    data class MouthTarget(
        val open: Float,
        val jawDropNorm: Float,
        val widthMod: Float,
        val viseme: AnimeViseme = AnimeViseme.Rest,
    )

    /** Resolves active viseme strictly from live acoustic metrics + emotion (closed/resting outside Speaking). */
    fun resolveViseme(
        phase: Phase,
        signal: SpeechSignal,
        emotion: AnimeEmotion,
        mouthOpen: Float,
    ): AnimeViseme {
        if (phase != Phase.Speaking) {
            return when (emotion) {
                AnimeEmotion.Sad, AnimeEmotion.Crying -> AnimeViseme.Sad
                AnimeEmotion.Playful -> AnimeViseme.Smirk
                AnimeEmotion.Happy, AnimeEmotion.Excited, AnimeEmotion.Funny -> AnimeViseme.Smile
                else -> AnimeViseme.Rest
            }
        }
        if (signal.speakingPaused || mouthOpen <= 0.08f) return AnimeViseme.MM
        if (emotion == AnimeEmotion.Funny && mouthOpen > 0.36f) return AnimeViseme.Laugh
        if (emotion == AnimeEmotion.Surprised && mouthOpen > 0.32f) return AnimeViseme.Surprised
        return when (signal.visemeHint) {
            "OO" -> AnimeViseme.OO
            "OH" -> AnimeViseme.OH
            "EE" -> AnimeViseme.EE
            "AA" -> AnimeViseme.AA
            "MM" -> if (mouthOpen > 0.24f) AnimeViseme.AA else AnimeViseme.MM
            else -> when {
                signal.highBandNorm > 0.54f || signal.speakingPitch > 0.66f -> AnimeViseme.EE
                signal.lowBandNorm > 0.78f && signal.speakingPitch < 0.36f -> AnimeViseme.OO
                signal.lowBandNorm > 0.64f && signal.speakingPitch < 0.48f -> AnimeViseme.OH
                else -> AnimeViseme.AA
            }
        }
    }

    /**
     * Real-time audio-driven lip-sync target integrating Gemini PCM / Android TTS envelope,
     * pitch/brightness formant balance, speech speed, syllable onset bursts, and pauses.
     * Returns strictly closed (`0f`) outside [Phase.Speaking] or during silent mid-speech pauses.
     */
    fun targetMouth(
        phase: Phase,
        signal: SpeechSignal,
        fallbackLevel: Float,
        clockSeconds: Float,
        emotion: AnimeEmotion = AnimeEmotion.Neutral,
    ): MouthTarget {
        if (phase != Phase.Speaking) {
            return MouthTarget(open = 0f, jawDropNorm = 0f, widthMod = 1f, viseme = resolveViseme(phase, signal, emotion, 0f))
        }
        if (signal.hasLiveAudio) {
            if (signal.speakingPaused || signal.speakingEnvelope <= 0.04f) {
                return MouthTarget(open = 0f, jawDropNorm = 0f, widthMod = 1f, viseme = AnimeViseme.MM)
            }
            val env = signal.speakingEnvelope.coerceIn(0f, 1f)
            val rate = signal.speakingRate.coerceIn(0.65f, 1.85f)
            val pulse = signal.syllablePulse.coerceIn(0f, 1f)
            val pitch = signal.speakingPitch.coerceIn(0f, 1f)

            // Live micro-articulation scaled strictly by actual audio loudness & speaking cadence.
            val microArticulation = 0.72f + 0.28f * (sin(clockSeconds * (12.5f * rate)) * 0.5f + 0.5f)
            val drivenOpen = ((env * 0.78f + pulse * 0.28f) * microArticulation).coerceIn(0f, 1f)

            // Brighter high-pitch vowels ("ee"/"aa") widen slightly; deeper tones ("oo"/"oh") round subtly.
            val widthMod = (0.93f + pitch * 0.13f + 0.02f * pulse).coerceIn(0.91f, 1.07f)
            val jawDrop = (drivenOpen * (0.90f + 0.18f * pulse + (1f - pitch) * 0.08f)).coerceIn(0f, 1.15f)
            val viseme = resolveViseme(phase, signal, emotion, drivenOpen)
            return MouthTarget(open = drivenOpen, jawDropNorm = jawDrop, widthMod = widthMod, viseme = viseme)
        }

        val open = targetOpen(phase, fallbackLevel, clockSeconds)
        val frame = mouthFrame(phase, open, clockSeconds)
        val viseme = resolveViseme(phase, signal, emotion, frame.open)
        return MouthTarget(open = frame.open, jawDropNorm = frame.jawDropNorm, widthMod = frame.widthMod, viseme = viseme)
    }

    /**
     * Backwards-compatible phonetic fallback target mouth-open in `[0f, 1f]`.
     * Strictly `0f` outside [Phase.Speaking].
     */
    fun targetOpen(phase: Phase, level: Float, clockSeconds: Float): Float {
        if (phase != Phase.Speaking) return 0f
        val safeLevel = level.coerceIn(0f, 1f)
        val syllable = (sin(clockSeconds * 15.8f) * 0.5f + 0.5f)
        val secondary = (sin(clockSeconds * 8.9f + 1.2f) * 0.5f + 0.5f)
        val phraseGate = sin(clockSeconds * 2.4f + 0.4f)
        val breathPause = if (phraseGate < -0.74f) 0.05f else 1f
        val consonantDip = if (sin(clockSeconds * 21.5f) < -0.82f) 0.14f else 1f
        val cadence = ((0.64f * syllable) + (0.36f * secondary)) * breathPause * consonantDip
        val driven = if (safeLevel > 0.05f) {
            val boosted = (safeLevel * 1.35f).coerceIn(0f, 1f)
            (0.18f * cadence + 0.92f * boosted) * (0.30f + 0.70f * syllable) * consonantDip
        } else {
            cadence * 0.98f
        }
        return driven.coerceIn(0f, 1f)
    }

    /** Multi-viseme mouth geometry helper producing natural 'aa'/'oh'/'ee' lip modulation while talking. */
    fun mouthFrame(phase: Phase, mouthOpen: Float, clockSeconds: Float): MouthFrame {
        if (phase != Phase.Speaking || mouthOpen <= 0.04f) {
            return MouthFrame(open = 0f, jawDropNorm = 0f, widthMod = 1f)
        }
        val visemeCycle = sin(clockSeconds * 7.4f + 0.6f)
        val widthMod = (1f + visemeCycle * 0.08f * mouthOpen).coerceIn(0.88f, 1.12f)
        val jawDropNorm = (mouthOpen * (0.85f + 0.30f * (sin(clockSeconds * 11.2f) * 0.5f + 0.5f))).coerceIn(0f, 1.2f)
        return MouthFrame(open = mouthOpen, jawDropNorm = jawDropNorm, widthMod = widthMod)
    }

    /** Backwards-compatible motion helper used by unit tests. */
    data class AvatarMotion(
        val shiftX: Float,
        val shiftY: Float,
        val scale: Float,
        val tiltDegrees: Float,
    )

    fun idleAndTalkMotion(
        phase: Phase,
        clockSeconds: Float,
        voice: Float,
        mouthOpen: Float,
        energy: Float,
    ): AvatarMotion {
        val p = AnimeMotionEngine.pose(
            phase = phase,
            category = AssistantCategory.Female,
            emotion = AnimeEmotion.Neutral,
            clockSeconds = clockSeconds,
            voice = voice,
            mouthOpen = mouthOpen,
        )
        return AvatarMotion(p.shiftX, p.shiftY, p.scale, p.tiltDegrees)
    }

    /** Closed/idle + open/talking drawable pair for default gender categories. */
    fun framesFor(category: AssistantCategory): Pair<Int, Int> = when (category) {
        AssistantCategory.Female ->
            R.drawable.img_cyber_f_idle_1797774185172 to R.drawable.img_cyber_f_talk_1797774210226
        AssistantCategory.Male ->
            R.drawable.img_cyber_m_idle_1797774187287 to R.drawable.img_cyber_m_talk_1797774209971
    }

    /** Blinking (closed-eyes) drawable resource for default gender categories. */
    fun blinkFrameFor(category: AssistantCategory): Int = when (category) {
        AssistantCategory.Female -> R.drawable.img_cyber_f_blink_1797774209301
        AssistantCategory.Male -> R.drawable.img_cyber_m_blink_1797774210195
    }
}

/**
 * Interactive live anime companion renderer supporting ALL catalog characters across Home, Default Assistant
 * dock, and Floating Overlay while strictly preserving original face, hair, eyes, outfit & proportions:
 * - Split-rig chest/shoulders + neck-pivoted head + partitioned outer hair follow-through sway
 * - Non-repeating real-time procedural motion driven by voice speed, pitch, volume, pauses & interruptions
 * - Live Gemini PCM & Android TextToSpeech synchronized multi-viseme lip-sync (strictly closed while listening)
 * - Automatic Hindi/Hinglish/Marathi/English + prosody emotions (Happy, Curiosity, Surprise, Thinking, Confusion, Listening, Sad, Crying, Funny)
 */
@Composable
fun AnimeTalkingAvatar(
    category: AssistantCategory,
    phase: Phase,
    modifier: Modifier = Modifier,
    characterId: String? = null,
    level: Float = 0f,
    latestReply: String = "",
    latestUserMessage: String = "",
    emotionOverride: AnimeEmotion? = null,
    speechSignal: SpeechSignal? = null,
    preserveBottom: Boolean = false,
    showFullBody: Boolean = false,
    showAmbientMist: Boolean = true,
    showStatusAccents: Boolean = true,
    stageWalkPhase: Float = 0f,
    stageActionIntensity: Float = 0f,
    stageMotionStyle: StageMotionStyle = StageMotionStyle.Calm,
    stageJumpArcNorm: Float = 0f,
    stageBodyTurnYaw: Float = 0f,
    stageBounceEnergy: Float = 0f,
    stageHandLiftL: Float = 0f,
    stageHandLiftR: Float = 0f,
    stageArmInwardL: Float = 0f,
    stageArmInwardR: Float = 0f,
    stageFingerFlutter: Float = 0f,
    stageBodyLeanX: Float = 0f,
    stageBodyLeanY: Float = 0f,
    stageShoulderPopL: Float = 0f,
    stageShoulderPopR: Float = 0f,
    explicitActionOverride: VrmActionMode? = null,
    allow3D: Boolean = true,
    bottomFadeColor: Color = Color.Transparent,
    contentDescription: String? = null,
) {
    val context = LocalContext.current
    val spec = remember(category, characterId) {
        AnimeCharacterCatalog.resolve(category, characterId)
    }
    val avatarConfig = remember(spec.id) {
        AvatarConfigRegistry.forCharacter(spec)
    }
    val personality = avatarConfig.personality
    val visualTheme = avatarConfig.visualTheme

    var vrmResolution by remember(spec.id, allow3D) { mutableStateOf<VrmAssetResolution?>(null) }
    var vrmRenderError by remember(spec.id, allow3D) { mutableStateOf<String?>(null) }
    LaunchedEffect(spec.id, allow3D) {
        vrmRenderError = null
        vrmResolution = if (allow3D) {
            withContext(Dispatchers.IO) {
                VrmAssetRepository.loadAndValidate(context.applicationContext, spec.id)
            }
        } else {
            null
        }
    }
    val activeVrm = (vrmResolution as? VrmAssetResolution.Available)?.takeIf { allow3D && vrmRenderError == null }

    var portraitAssets by remember(spec.id, showFullBody) { mutableStateOf<FuturisticPortraitAssets?>(null) }
    var fullBodyAssets by remember(spec.id, showFullBody) { mutableStateOf<FullBodyCutoutAssets?>(null) }
    LaunchedEffect(spec.id, showFullBody, vrmResolution, vrmRenderError, allow3D) {
        if (allow3D) {
            val currentRes = vrmResolution ?: return@LaunchedEffect
            if (currentRes is VrmAssetResolution.Available && vrmRenderError == null) {
                return@LaunchedEffect
            }
        }
        if (showFullBody) {
            fullBodyAssets = withContext(Dispatchers.Default) {
                AnimeCutoutProcessor.getOrProcessFullBodyAssets(
                    context = context.applicationContext,
                    spec = spec,
                    theme = visualTheme,
                )
            }
        } else {
            portraitAssets = withContext(Dispatchers.Default) {
                AnimeCutoutProcessor.getOrProcessFuturisticPortrait(
                    context = context.applicationContext,
                    spec = spec,
                    theme = visualTheme,
                )
            }
        }
    }

    val liveSignal by SpeechExpressionBus.signal.collectAsStateWithLifecycle()
    val effectiveSignal = speechSignal ?: liveSignal
    val envBucket = (effectiveSignal.speakingEnvelope * 5f).toInt()
    val rateBucket = (effectiveSignal.speakingRate * 4f).toInt()

    val aiMoodEmotion = remember(effectiveSignal.avatarAiIntent?.mood) {
        val mood = effectiveSignal.avatarAiIntent?.mood?.trim().orEmpty()
        if (mood.isEmpty()) {
            null
        } else {
            AnimeEmotion.entries.firstOrNull {
                it.name.equals(mood, ignoreCase = true) || it.label.equals(mood, ignoreCase = true)
            }
        }
    }

    val emotion = emotionOverride ?: aiMoodEmotion ?: remember(
        latestReply,
        latestUserMessage,
        phase,
        effectiveSignal.spokenEmotionHintText,
        effectiveSignal.userEmotionHintText,
        effectiveSignal.speakingPaused,
        effectiveSignal.speakingPitch,
        effectiveSignal.listeningPitch,
        effectiveSignal.listeningEnvelope,
        envBucket,
        rateBucket,
    ) {
        AnimeEmotionDetector.detect(
            latestReply = latestReply,
            phase = phase,
            latestUserMessage = latestUserMessage,
            signal = effectiveSignal,
        )
    }
    val glowPalette = remember(category, emotion, spec.id) {
        AnimeMotionEngine.glowColors(
            category = category,
            emotion = emotion,
            neutralPrimary = spec.glowPrimary,
            neutralSecondary = spec.glowSecondary,
        )
    }

    val latestPhase by rememberUpdatedState(phase)
    val latestLevel by rememberUpdatedState(level)
    val latestEmotion by rememberUpdatedState(emotion)
    val latestCategory by rememberUpdatedState(category)
    val latestSignal by rememberUpdatedState(effectiveSignal)
    val latestPersonality by rememberUpdatedState(personality)
    val latestSpec by rememberUpdatedState(spec)
    val latestReplyText by rememberUpdatedState(latestReply)
    val latestUserText by rememberUpdatedState(latestUserMessage)
    val latestShowFullBody by rememberUpdatedState(showFullBody)

    val lifecycleOwner = LocalLifecycleOwner.current
    val rig = remember { ProceduralAnimeRig() }
    val portraitDecisionEngine = remember(spec.id) { AnimeDecisionEngine() }
    var clock by remember { mutableFloatStateOf(0f) }
    var voice by remember { mutableFloatStateOf(0f) }
    var mouthOpen by remember { mutableFloatStateOf(0f) }
    var mouthWidth by remember { mutableFloatStateOf(1f) }
    var mouthJawDrop by remember { mutableFloatStateOf(0f) }
    var activeViseme by remember { mutableStateOf(AnimeViseme.Rest) }
    var blink by remember { mutableFloatStateOf(0f) }
    var pLeanX by remember { mutableFloatStateOf(0f) }
    var pLeanY by remember { mutableFloatStateOf(0f) }
    var pPopL by remember { mutableFloatStateOf(0f) }
    var pPopR by remember { mutableFloatStateOf(0f) }
    var pYaw by remember { mutableFloatStateOf(0f) }
    var pose by remember {
        mutableStateOf(
            AnimeMotionEngine.pose(phase, category, emotion, 0f, 0f, 0f),
        )
    }

    // Smooth frame-synchronized 2D fallback rig loop (skipped when real 3D FilamentVrmView is active).
    LaunchedEffect(lifecycleOwner, portraitDecisionEngine, activeVrm) {
        if (activeVrm != null) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var lastNs = 0L
            var decisionTimer = 0f
            var decisionStep = 0
            var lastTurnSerial = -1
            var lastAiSerial = -1
            var lastUserKey = ""
            var lastReplyKey = ""
            var activeDecision: AnimationDecision? = null
            while (true) {
                val frameNs = withFrameNanos { it }
                if (lastNs == 0L) {
                    lastNs = frameNs
                    continue
                }
                val dt = ((frameNs - lastNs) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                lastNs = frameNs
                clock = (clock + dt) % 10_000f

                val curPhase = latestPhase
                val curEmotion = latestEmotion
                val curCat = latestCategory
                val sig = latestSignal
                val fallbackV = latestLevel.coerceIn(0f, 1f)

                val targetV = when {
                    curPhase == Phase.Speaking && sig.hasLiveAudio ->
                        if (sig.speakingPaused) 0.04f else sig.speakingEnvelope
                    curPhase == Phase.Listening ->
                        max(sig.listeningEnvelope, fallbackV)
                    curPhase == Phase.Speaking -> fallbackV
                    else -> 0f
                }.coerceIn(0f, 1f)

                val mouthTarget = AnimeMouthSync.targetMouth(curPhase, sig, fallbackV, clock, curEmotion)
                voice += (targetV - voice) * (1f - exp(-14f * dt))

                // Snappier open/close transitions stop lip motion cleanly right on speech pause/interruption.
                val mouthBlend = if (mouthTarget.open > mouthOpen) 1f - exp(-34f * dt) else 1f - exp(-28f * dt)
                mouthOpen += (mouthTarget.open - mouthOpen) * mouthBlend
                mouthWidth += (mouthTarget.widthMod - mouthWidth) * (1f - exp(-22f * dt))
                mouthJawDrop += (mouthTarget.jawDropNorm - mouthJawDrop) * (1f - exp(-24f * dt))
                activeViseme = mouthTarget.viseme

                val curPersonality = latestPersonality
                pose = rig.step(
                    dtSeconds = dt,
                    phase = curPhase,
                    category = curCat,
                    emotion = curEmotion,
                    signal = sig,
                    mouthOpen = mouthOpen,
                    fallbackLevel = fallbackV,
                    personality = curPersonality,
                )
                blink = rig.currentBlink()

                // Compact portrait surfaces (Home, Assist Dock, Floating Orb, Picker) also run context-driven motion.
                if (!latestShowFullBody) {
                    val userKey = latestUserText.trim().lowercase()
                    val replyKey = latestReplyText.trim().lowercase()
                    val aiSerial = sig.avatarAiIntent?.serial ?: -1
                    var forceNow = false
                    if (sig.turnSerial != lastTurnSerial) {
                        if (lastTurnSerial >= 0) forceNow = true
                        lastTurnSerial = sig.turnSerial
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
                    if (forceNow || decisionTimer <= 0f || activeDecision == null) {
                        decisionStep++
                        val decision = portraitDecisionEngine.decide(
                            phase = curPhase,
                            spec = latestSpec,
                            emotion = curEmotion,
                            signal = sig,
                            userMessage = latestUserText,
                            reply = latestReplyText,
                            forceNovelty = forceNow,
                        )
                        activeDecision = decision
                        val rateNow = if (curPhase == Phase.Speaking && sig.hasLiveAudio) sig.speakingRate else 1.0f
                        decisionTimer = portraitDecisionEngine.nextPhraseIntervalSeconds(
                            phase = curPhase,
                            mode = decision.conversationMode,
                            speechRate = rateNow,
                            personality = curPersonality,
                            turnStep = decisionStep,
                        )
                    }
                    val dec = activeDecision
                    val kLean = 1f - exp(-4.8f * dt)
                    val kPop = 1f - exp(-6.8f * dt)
                    pLeanX += ((dec?.bodyLeanX ?: 0f) - pLeanX) * kLean
                    pLeanY += ((dec?.bodyLeanY ?: 0f) - pLeanY) * kLean
                    pPopL += ((dec?.shoulderPopL ?: 0f) - pPopL) * kPop
                    pPopR += ((dec?.shoulderPopR ?: 0f) - pPopR) * kPop
                    pYaw += ((dec?.bodyTurnYaw ?: 0f) - pYaw) * (1f - exp(-3.6f * dt))
                }
            }
        }
    }

    val loadedPortrait = portraitAssets
    val loadedFullBody = fullBodyAssets
    val mouthFrame = remember(phase, mouthOpen, mouthWidth, mouthJawDrop, activeViseme) {
        if (phase != Phase.Speaking || mouthOpen <= 0.04f) {
            AnimeMouthSync.MouthFrame(0f, 0f, 1f, activeViseme)
        } else {
            AnimeMouthSync.MouthFrame(mouthOpen, mouthJawDrop, mouthWidth, activeViseme)
        }
    }

    val semanticsMod = if (contentDescription != null) {
        modifier.semantics { this.contentDescription = contentDescription }
    } else {
        modifier
    }

    if (activeVrm != null) {
        val vrmModifier = if (!showFullBody) {
            Modifier
                .fillMaxSize()
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                .drawWithContent {
                    drawContent()
                    // Smooth curved vertical fade dissolves the hard waist/hip cut-out like the 2D anime portraits.
                    drawRect(
                        brush = Brush.verticalGradient(
                            colorStops = arrayOf(
                                0.00f to Color.Black,
                                0.63f to Color.Black,
                                0.74f to Color.Black.copy(alpha = 0.70f),
                                0.85f to Color.Black.copy(alpha = 0.28f),
                                0.96f to Color.Transparent,
                                1.00f to Color.Transparent,
                            ),
                        ),
                        blendMode = BlendMode.DstIn,
                    )
                }
        } else {
            Modifier.fillMaxSize()
        }
        Box(
            modifier = semanticsMod,
            contentAlignment = Alignment.Center,
        ) {
            FilamentVrmView(
                assetData = activeVrm,
                spec = spec,
                phase = phase,
                emotion = emotion,
                signal = effectiveSignal,
                fallbackLevel = level,
                latestUserMessage = latestUserMessage,
                latestReply = latestReply,
                showFullBody = showFullBody,
                stageMotionStyle = stageMotionStyle,
                explicitActionOverride = explicitActionOverride,
                modifier = vrmModifier,
                onRenderError = { reason -> vrmRenderError = reason },
            )
            if (!showFullBody) {
                Canvas(Modifier.fillMaxSize()) {
                    val w = size.width
                    val h = size.height
                    // Soft luminous mist band softens the waist dissolve edge without looking boxy.
                    if (showAmbientMist) {
                        val mistCenter = Offset(w * 0.5f, h * 0.82f)
                        drawOval(
                            brush = Brush.radialGradient(
                                colorStops = arrayOf(
                                    0.00f to glowPalette.primary.copy(alpha = 0.16f),
                                    0.48f to glowPalette.secondary.copy(alpha = 0.10f),
                                    1.00f to Color.Transparent,
                                ),
                                center = mistCenter,
                                radius = w * 0.50f,
                            ),
                            topLeft = Offset(0f, h * 0.66f),
                            size = androidx.compose.ui.geometry.Size(w, h * 0.34f),
                        )
                    }
                    // Guaranteed GPU-independent fade-to-screen-background scrim on opaque pages (e.g. HomeScreen).
                    if (bottomFadeColor != Color.Transparent) {
                        drawRect(
                            brush = Brush.verticalGradient(
                                colorStops = arrayOf(
                                    0.00f to Color.Transparent,
                                    0.64f to Color.Transparent,
                                    0.76f to bottomFadeColor.copy(alpha = 0.38f),
                                    0.87f to bottomFadeColor.copy(alpha = 0.78f),
                                    0.96f to bottomFadeColor,
                                    1.00f to bottomFadeColor,
                                ),
                            ),
                        )
                    }
                }
            }
        }
        return
    }

    val boxAspect = if (showFullBody) 1f / AnimeFullBodyRig.FULL_BODY_HEIGHT_RATIO else 1f
    Box(
        modifier = semanticsMod.aspectRatio(boxAspect),
        contentAlignment = Alignment.Center,
    ) {

        val primaryColor = glowPalette.primary
        val meshPaint = remember(spec.id, visualTheme) {
            android.graphics.Paint(
                android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG,
            ).apply {
                colorFilter = AnimeHdAtmosphere.createHdAndroidColorFilter(
                    contrast = visualTheme.gradeContrast,
                    saturation = visualTheme.gradeSaturation,
                    brightness = visualTheme.gradeBrightness,
                )
            }
        }
        val glowPaint = remember {
            android.graphics.Paint(
                android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG,
            )
        }

        if (showFullBody) {
            if (loadedFullBody == null) return@Box
            val fbVerts = remember { FloatArray(AnimeFullBodyRig.FLOAT_ARRAY_SIZE) }
            val fbAndroidBitmap = remember(loadedFullBody.cutout) { loadedFullBody.cutout.asAndroidBitmap() }
            val glowAndroidBitmap = remember(loadedFullBody.glowAura) { loadedFullBody.glowAura.asAndroidBitmap() }

            Canvas(Modifier.fillMaxSize()) {
                val drawW = size.width
                val drawH = size.height

                // Soft atmospheric rim bloom echoing the character's unique palette behind hair & shoulders.
                with(AnimeHdAtmosphere) {
                    drawCharacterRimLight(
                        center = Offset(drawW * 0.5f, drawH * 0.28f),
                        radius = drawW * 0.62f,
                        primary = visualTheme.glowTop,
                        secondary = visualTheme.glowBottom,
                        clock = clock,
                        voice = voice,
                        strength = 0.72f * visualTheme.rimGlowStrength,
                    )
                }

                // Single seamless full-body anime character mesh (grounded feet, human kinematics, jaw-locked speech).
                AnimeFullBodyRig.computeMeshVertices(
                    outVerts = fbVerts,
                    dstLeft = 0f,
                    dstTop = 0f,
                    dstW = drawW,
                    dstH = drawH,
                    density = density,
                    spec = spec,
                    pose = pose,
                    motionStyle = stageMotionStyle,
                    actionPhase = stageWalkPhase,
                    actionIntensity = stageActionIntensity,
                    jumpArcNorm = stageJumpArcNorm,
                    mouthOpen = mouthFrame.open,
                    blink = blink,
                    mouthWidth = mouthFrame.widthMod,
                    viseme = mouthFrame.viseme,
                    emotion = emotion,
                    bodyTurnYaw = stageBodyTurnYaw,
                    bounceEnergy = stageBounceEnergy,
                    handLiftL = stageHandLiftL,
                    handLiftR = stageHandLiftR,
                    armInwardL = stageArmInwardL,
                    armInwardR = stageArmInwardR,
                    fingerFlutter = stageFingerFlutter,
                    bodyLeanX = stageBodyLeanX,
                    bodyLeanY = stageBodyLeanY,
                    shoulderPopL = stageShoulderPopL,
                    shoulderPopR = stageShoulderPopR,
                )

                // Silhouette-hugging dual-tone graded glow halo moving 1:1 with the EXACT same mesh vertices!
                val glowBreath = 0.78f + 0.14f * sin(clock * 1.45f) + (if (avatarConfig.voiceHooks.glowReactsToVoice) voice * 0.24f else 0f)
                glowPaint.alpha = (glowBreath * visualTheme.rimGlowStrength * 225f).roundToInt().coerceIn(115, 250)
                val glowScale = 1.022f + voice * 0.012f
                scale(scaleX = glowScale, scaleY = glowScale, pivot = Offset(drawW * 0.5f, drawH * 0.52f)) {
                    drawIntoCanvas { canvas ->
                        canvas.nativeCanvas.drawBitmapMesh(
                            glowAndroidBitmap,
                            AnimeFullBodyRig.MESH_COLS,
                            AnimeFullBodyRig.MESH_ROWS,
                            fbVerts,
                            0,
                            null,
                            0,
                            glowPaint,
                        )
                    }
                }

                drawIntoCanvas { canvas ->
                    canvas.nativeCanvas.drawBitmapMesh(
                        fbAndroidBitmap,
                        AnimeFullBodyRig.MESH_COLS,
                        AnimeFullBodyRig.MESH_ROWS,
                        fbVerts,
                        0,
                        null,
                        0,
                        meshPaint,
                    )
                }

                // Exact SAME rigid skull transform as the bitmap mesh -> 0.0 px drift between head, eyes & mouth!
                val headTx = AnimeFullBodyRig.computeHeadTransform(
                    dstLeft = 0f,
                    dstTop = 0f,
                    dstW = drawW,
                    dstH = drawH,
                    density = density,
                    spec = spec,
                    pose = pose,
                    motionStyle = stageMotionStyle,
                    actionPhase = stageWalkPhase,
                    actionIntensity = stageActionIntensity,
                    jumpArcNorm = stageJumpArcNorm,
                    mouthOpen = mouthFrame.open,
                    bodyTurnYaw = stageBodyTurnYaw,
                    bounceEnergy = stageBounceEnergy,
                    handLiftL = stageHandLiftL,
                    handLiftR = stageHandLiftR,
                    armInwardL = stageArmInwardL,
                    armInwardR = stageArmInwardR,
                    fingerFlutter = stageFingerFlutter,
                    bodyLeanX = stageBodyLeanX,
                    bodyLeanY = stageBodyLeanY,
                    shoulderPopL = stageShoulderPopL,
                    shoulderPopR = stageShoulderPopR,
                )
                translate(left = headTx.offsetX, top = headTx.offsetY) {
                    rotate(
                        degrees = headTx.tiltDegrees,
                        pivot = Offset(headTx.pivotX, headTx.pivotY),
                    ) {
                        with(AnimeFullBodyRig) {
                            drawFullBodyExpressionOverlay(
                                spec = spec,
                                pose = pose,
                                emotion = emotion,
                                mouthOpen = mouthFrame.open,
                                mouthWidth = mouthFrame.widthMod,
                                blink = blink,
                                dstLeft = 0f,
                                dstTop = 0f,
                                dstW = drawW,
                                dstH = drawH,
                                clock = clock,
                                viseme = mouthFrame.viseme,
                            )
                        }
                    }
                }

                if (showStatusAccents) {
                    drawLightweightStatusAccents(
                        phase = phase,
                        emotion = emotion,
                        primary = primaryColor,
                        secondary = glowPalette.secondary,
                        clock = clock,
                        voice = voice,
                    )
                }
            }
            return@Box
        }

        if (loadedPortrait == null) return@Box
        val meshVerts = remember { FloatArray(AnimeMeshDeformer.FLOAT_ARRAY_SIZE) }
        val pAndroidBitmap = remember(loadedPortrait.cutout) { loadedPortrait.cutout.asAndroidBitmap() }
        val pGlowAndroidBitmap = remember(loadedPortrait.glowAura) { loadedPortrait.glowAura.asAndroidBitmap() }
        val pSpec = loadedPortrait.portraitSpec
        val pCrop = loadedPortrait.crop

        Canvas(Modifier.fillMaxSize()) {
            val sidePad = if (preserveBottom) 0f else size.width * 0.03f
            val drawW = size.width - sidePad * 2f
            val drawH = if (preserveBottom) size.height else size.height * 0.96f
            val topY = if (preserveBottom) 0f else (size.height - drawH) * 0.65f

            val neckPivot = Offset(
                x = sidePad + drawW * pSpec.neckPivotX,
                y = topY + drawH * (pSpec.neckJointY + 0.01f).coerceAtMost(0.75f),
            )

            // Soft ambient radial mist behind compact floating avatar.
            if (showAmbientMist) {
                val rimAlpha = when (phase) {
                    Phase.Listening -> (0.22f + 0.14f * voice).coerceIn(0f, 0.36f)
                    Phase.Speaking -> (0.20f + 0.14f * voice).coerceIn(0f, 0.36f)
                    Phase.Connecting -> 0.24f
                    Phase.Off -> 0.16f
                }
                drawLightweightMist(
                    primary = visualTheme.glowTop,
                    secondary = visualTheme.glowBottom,
                    topY = topY,
                    drawH = drawH,
                    alpha = rimAlpha,
                )
            }
            // Futuristic dual-tone rim bloom behind portrait hair crown & shoulders.
            with(AnimeHdAtmosphere) {
                drawCharacterRimLight(
                    center = Offset(sidePad + drawW * 0.5f, topY + drawH * 0.34f),
                    radius = drawW * 0.54f,
                    primary = visualTheme.glowTop,
                    secondary = visualTheme.glowBottom,
                    clock = clock,
                    voice = voice,
                    strength = 0.78f * visualTheme.rimGlowStrength,
                )
            }

            // 1. Continuous C¹ single-mesh portrait deformation driven strictly by organic idle/voice rig.
            AnimeMeshDeformer.computeVertices(
                outVerts = meshVerts,
                dstLeft = sidePad,
                dstTop = topY,
                dstW = drawW,
                dstH = drawH,
                density = density,
                spec = pSpec,
                pose = pose,
                stageWalkPhase = stageWalkPhase,
                stageActionIntensity = stageActionIntensity,
                blink = blink,
                mouthOpen = mouthFrame.open,
                mouthWidth = mouthFrame.widthMod,
                viseme = mouthFrame.viseme,
                emotion = emotion,
                bodyLeanX = pLeanX,
                bodyLeanY = pLeanY,
                shoulderPopL = pPopL,
                shoulderPopR = pPopR,
                bodyTurnYaw = pYaw,
            )

            // Silhouette-hugging dual-tone graded glow halo moving 1:1 with the EXACT portrait mesh!
            val glowBreath = 0.78f + 0.14f * sin(clock * 1.45f) + (if (avatarConfig.voiceHooks.glowReactsToVoice) voice * 0.26f else 0f)
            glowPaint.alpha = (glowBreath * visualTheme.rimGlowStrength * 225f).roundToInt().coerceIn(115, 250)
            val glowScale = 1.032f + voice * 0.014f
            scale(scaleX = glowScale, scaleY = glowScale, pivot = Offset(sidePad + drawW * 0.5f, topY + drawH * 0.45f)) {
                drawIntoCanvas { canvas ->
                    canvas.nativeCanvas.drawBitmapMesh(
                        pGlowAndroidBitmap,
                        AnimeMeshDeformer.MESH_COLS,
                        AnimeMeshDeformer.MESH_ROWS,
                        meshVerts,
                        0,
                        null,
                        0,
                        glowPaint,
                    )
                }
            }

            drawIntoCanvas { canvas ->
                canvas.nativeCanvas.drawBitmapMesh(
                    pAndroidBitmap,
                    AnimeMeshDeformer.MESH_COLS,
                    AnimeMeshDeformer.MESH_ROWS,
                    meshVerts,
                    0,
                    null,
                    0,
                    meshPaint,
                )
            }

            // 2. Exact rigid-locked futuristic expression & multi-viseme mouth overlay mapped 1:1 to crop coordinates.
            val virtualDstW = drawW / pCrop.width
            val virtualDstH = drawH / pCrop.height
            val virtualDstLeft = sidePad - pCrop.left * virtualDstW
            val virtualDstTop = topY - pCrop.top * virtualDstH

            translate(
                left = pose.headShiftX * density + pLeanX * drawW * 0.012f,
                top = pose.headNodY * density + pLeanY * drawH * 0.014f,
            ) {
                rotate(degrees = pose.headTiltDegrees + pLeanX * 2.2f, pivot = neckPivot) {
                    with(AnimeFullBodyRig) {
                        drawFullBodyExpressionOverlay(
                            spec = spec,
                            pose = pose,
                            emotion = emotion,
                            mouthOpen = mouthFrame.open,
                            mouthWidth = mouthFrame.widthMod,
                            blink = blink,
                            dstLeft = virtualDstLeft,
                            dstTop = virtualDstTop,
                            dstW = virtualDstW,
                            dstH = virtualDstH,
                            clock = clock,
                            viseme = mouthFrame.viseme,
                        )
                    }
                }
            }

            // 3. Soft glowing status accents reacting to mood & live voice.
            if (showStatusAccents) {
                drawLightweightStatusAccents(
                    phase = phase,
                    emotion = emotion,
                    primary = primaryColor,
                    secondary = glowPalette.secondary,
                    clock = clock,
                    voice = voice,
                )
            }
        }
    }
}


/** Very subtle airy haze under the fading chest edge (smooth multi-stop blend, zero sharp halo rings). */
private fun DrawScope.drawLightweightMist(
    primary: Color,
    secondary: Color,
    topY: Float,
    drawH: Float,
    alpha: Float,
) {
    val cx = size.width / 2f
    val mistY = topY + drawH * 0.68f
    val mistRadius = size.width * 0.44f
    drawCircle(
        brush = Brush.radialGradient(
            colorStops = arrayOf(
                0.0f to primary.copy(alpha = (alpha * 0.36f).coerceAtMost(0.15f)),
                0.45f to secondary.copy(alpha = (alpha * 0.18f).coerceAtMost(0.08f)),
                0.78f to secondary.copy(alpha = (alpha * 0.05f).coerceAtMost(0.025f)),
                1.0f to Color.Transparent,
            ),
            center = Offset(cx, mistY),
            radius = mistRadius,
        ),
        radius = mistRadius,
        center = Offset(cx, mistY),
    )
}

/**
 * Renders the open/talking mouth sprite 1:1 pixel-locked inside [headFeathered], applying subtle
 * focal multi-viseme width & jaw-drop modulation around lip center with zero ghosting or double chin.
 */
private fun DrawScope.drawCrispLipSyncMouth(
    featheredMouth: ImageBitmap,
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    rect: MouthOverlayRect,
    frame: AnimeMouthSync.MouthFrame,
) {
    val raw = ((frame.open - 0.04f) / 0.56f).coerceIn(0f, 1f)
    val crispAlpha = raw * raw * (3f - 2f * raw)
    if (crispAlpha <= 0.01f) return
    val dx = (left + width * rect.left).roundToInt()
    val dy = (top + height * rect.top).roundToInt()
    val boxW = (width * (rect.right - rect.left)).roundToInt().coerceAtLeast(1)
    val boxH = (height * (rect.bottom - rect.top)).roundToInt().coerceAtLeast(1)

    val lipCenter = Offset(dx + boxW * 0.5f, dy + boxH * 0.5f)
    val scaleX = frame.widthMod.coerceIn(0.91f, 1.07f)
    val scaleY = (0.89f + frame.jawDropNorm * 0.19f).coerceIn(0.88f, 1.10f)

    scale(scaleX = scaleX, scaleY = scaleY, pivot = lipCenter) {
        drawImage(
            image = featheredMouth,
            dstOffset = IntOffset(dx, dy),
            dstSize = IntSize(boxW, boxH),
            alpha = crispAlpha,
        )
    }
}

/**
 * Subtle character-harmonized facial expression overlays calibrated per character:
 * - Soft eye gaze catchlight micro-shift reflecting thinking, curiosity, confusion & focused listening
 * - Warm cheek blush (Happy, Funny, Curiosity, Listening)
 * - Asymmetric eyebrow nuances (Curiosity arch, Confusion furrow, Surprised lift, Sad/Crying worry)
 * - Joyful eye-corner curve (Funny) & teardrops (Crying)
 */
private fun DrawScope.drawRealisticExpressionOverlay(
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    spec: AnimeCharacterSpec,
    pose: AnimeMotionEngine.Pose,
    emotion: AnimeEmotion,
    blink: Float,
    clock: Float,
) {
    val eyeY = top + height * spec.eyeY
    val leftEyeX = left + width * spec.leftEyeX
    val rightEyeX = left + width * spec.rightEyeX
    val eyeSpan = abs(rightEyeX - leftEyeX).coerceAtLeast(width * 0.10f)

    // 0. Dual luminous iris catchlights bringing portrait eyes to HD sparkle.
    with(AnimeHdAtmosphere) {
        drawLuminousIrisCatchlights(
            leftEyeX = leftEyeX,
            rightEyeX = rightEyeX,
            eyeY = eyeY,
            eyeSpan = eyeSpan,
            heightRef = height,
            gazeX = pose.eyeGazeX,
            gazeY = pose.eyeGazeY,
            blink = blink,
            clock = clock,
            accentTint = spec.glowPrimary,
        )
    }

    // 1. Soft warm cheek blush ovals with delicate sheen streaks.
    if (pose.blushAlpha > 0.01f) {
        val blushY = eyeY + height * 0.055f
        with(AnimeHdAtmosphere) {
            drawSoftAnimeBlush(
                leftEyeX = leftEyeX,
                rightEyeX = rightEyeX,
                blushY = blushY,
                eyeSpan = eyeSpan,
                blushAlpha = pose.blushAlpha,
            )
        }
    }

    // 2. Refined, character-harmonized asymmetric eyebrow accent curves.
    val browSignal = max(abs(pose.leftBrowLift), max(abs(pose.rightBrowLift), abs(pose.browAsymmetryDeg)))
    if (browSignal > 0.20f && blink < 0.72f) {
        val browColor = Color(0xFF4A3B36).copy(alpha = (browSignal * 0.40f).coerceIn(0f, 0.42f))
        val strokeW = (width * 0.0095f).coerceAtLeast(1.2f * density)
        val browWidth = eyeSpan * 0.44f

        // Left eyebrow
        val lBaseY = eyeY - height * 0.052f - pose.leftBrowLift * height * 0.013f
        val lInnerDrop = if (pose.leftBrowLift < 0f) abs(pose.leftBrowLift) * height * 0.014f else 0f
        val lOuterDrop = if (pose.leftBrowLift > 0.35f) -pose.leftBrowLift * height * 0.007f else 0f
        val leftPath = Path().apply {
            moveTo(leftEyeX - browWidth * 0.55f, lBaseY + lOuterDrop + lInnerDrop * 0.45f)
            quadraticTo(leftEyeX, lBaseY - height * 0.010f, leftEyeX + browWidth * 0.50f, lBaseY - lInnerDrop)
        }
        drawPath(leftPath, color = browColor, style = Stroke(width = strokeW, cap = StrokeCap.Round))

        // Right eyebrow (supports independent Curiosity arch & Confusion asymmetry)
        val rBaseY = eyeY - height * 0.052f - pose.rightBrowLift * height * 0.013f
        val rInnerDrop = if (pose.rightBrowLift < 0f) abs(pose.rightBrowLift) * height * 0.014f else 0f
        val rOuterDrop = if (pose.rightBrowLift > 0.35f) -pose.rightBrowLift * height * 0.007f else 0f
        val rightPath = Path().apply {
            moveTo(rightEyeX - browWidth * 0.50f, rBaseY - rInnerDrop)
            quadraticTo(rightEyeX, rBaseY - height * 0.010f, rightEyeX + browWidth * 0.55f, rBaseY + rOuterDrop + rInnerDrop * 0.45f)
        }
        drawPath(rightPath, color = browColor, style = Stroke(width = strokeW, cap = StrokeCap.Round))
    }

    // 3. Cheerful squint highlight under eyes when laughing (Funny).
    if (emotion == AnimeEmotion.Funny && blink < 0.5f) {
        val squintColor = Color(0xFF4A3B36).copy(alpha = 0.28f)
        val w = eyeSpan * 0.36f
        val sy = eyeY + height * 0.025f
        val strokeW = (width * 0.009f).coerceAtLeast(1.1f * density)
        listOf(leftEyeX, rightEyeX).forEach { ex ->
            val p = Path().apply {
                moveTo(ex - w, sy)
                quadraticTo(ex, sy - height * 0.012f, ex + w, sy)
            }
            drawPath(p, color = squintColor, style = Stroke(width = strokeW, cap = StrokeCap.Round))
        }
    }

    // 4. Delicate glistening teardrops when Crying.
    if (emotion == AnimeEmotion.Crying) {
        drawAnimeTears(leftEyeX, rightEyeX, eyeY, width, height, clock)
    }
}

/** Draws subtle glistening teardrops sliding cleanly down from lower eye corners. */
private fun DrawScope.drawAnimeTears(
    leftEyeX: Float,
    rightEyeX: Float,
    eyeY: Float,
    width: Float,
    height: Float,
    clock: Float,
) {
    listOf(leftEyeX to 0f, rightEyeX to 0.42f).forEach { (ex, offset) ->
        val p = (clock * 0.9f + offset) % 1f
        val dropY = eyeY + height * 0.018f + p * height * 0.11f
        val dropAlpha = if (p < 0.15f) p / 0.15f else (1f - (p - 0.15f) / 0.85f)
        val r = width * 0.014f
        val tearPath = Path().apply {
            moveTo(ex, dropY - r * 1.7f)
            quadraticTo(ex + r * 1.15f, dropY, ex, dropY + r * 1.15f)
            quadraticTo(ex - r * 1.15f, dropY, ex, dropY - r * 1.7f)
            close()
        }
        drawPath(
            path = tearPath,
            color = Color(0xFF7DD3FC).copy(alpha = (dropAlpha * 0.88f).coerceIn(0f, 1f)),
        )
        drawCircle(
            color = Color.White.copy(alpha = (dropAlpha * 0.85f).coerceIn(0f, 1f)),
            radius = r * 0.32f,
            center = Offset(ex - r * 0.22f, dropY - r * 0.18f),
        )
    }
}

/** Smooth circular glow status accents reacting to emotion & voice activity. */
private fun DrawScope.drawLightweightStatusAccents(
    phase: Phase,
    emotion: AnimeEmotion,
    primary: Color,
    secondary: Color,
    clock: Float,
    voice: Float,
) {
    val cx = size.width / 2f
    val sideR = size.minDimension * 0.42f
    if (phase == Phase.Listening && emotion == AnimeEmotion.Listening) {
        val bx = cx + sideR * 0.88f
        val by = size.height * 0.34f
        val dotAlpha = (0.35f + 0.45f * voice).coerceIn(0.25f, 0.80f)
        repeat(3) { i ->
            val pulse = 0.45f + 0.55f * (sin(clock * 6.4f + i * 1.2f) * 0.5f + 0.5f) * (0.4f + 0.6f * voice)
            val orbR = (2.1f + pulse * 1.6f) * density
            val x = bx + i * 5.2f * density
            val y = by - i * 2.2f * density
            drawCircle(
                color = primary.copy(alpha = dotAlpha * (1f - i * 0.14f)),
                radius = orbR,
                center = Offset(x, y),
            )
        }
        return
    }

    when (emotion) {
        AnimeEmotion.Funny -> {
            repeat(3) { i ->
                val side = if (i % 2 == 0) -1f else 1f
                val t = (clock * 1.6f + i * 0.45f) % 1f
                val sx = cx + side * sideR * (0.86f + 0.10f * i)
                val sy = size.height * (0.30f + 0.14f * i) - t * 12f * density
                drawFourPointStar(
                    center = Offset(sx, sy),
                    radius = (3.4f + (i % 2) * 1.4f) * density,
                    color = (if (i % 2 == 0) secondary else primary).copy(alpha = (1f - t) * 0.7f),
                )
            }
        }
        AnimeEmotion.Happy, AnimeEmotion.Excited -> {
            val count = if (emotion == AnimeEmotion.Excited) 4 else 2
            repeat(count) { i ->
                val side = if (i % 2 == 0) -1f else 1f
                val sx = cx + side * sideR * (0.86f + (i / 2) * 0.12f)
                val sy = size.height * (0.28f + 0.10f * i) + sin(clock * (if (emotion == AnimeEmotion.Excited) 3.8f else 2.2f) + i) * 4f * density
                val twinkle = 0.3f + 0.65f * (sin(clock * 3.6f + i * 1.5f) * 0.5f + 0.5f)
                drawFourPointStar(
                    center = Offset(sx, sy),
                    radius = (if (emotion == AnimeEmotion.Excited) 3.8f else 3.2f) * density,
                    color = (if (i % 2 == 0) primary else secondary).copy(alpha = twinkle * 0.72f),
                )
            }
        }
        AnimeEmotion.Playful -> {
            repeat(2) { i ->
                val sx = cx + sideR * (0.84f + i * 0.10f)
                val sy = size.height * (0.24f + i * 0.08f) + sin(clock * 3.0f + i * 1.4f) * 3.5f * density
                drawFourPointStar(
                    center = Offset(sx, sy),
                    radius = (3.1f + i * 0.8f) * density,
                    color = (if (i == 0) primary else secondary).copy(alpha = 0.66f),
                )
            }
        }
        AnimeEmotion.Curiosity -> {
            repeat(2) { i ->
                val rise = sin(clock * 2.8f + i * 1.1f) * 3.2f * density
                val sx = cx + sideR * (0.82f + i * 0.11f)
                val sy = size.height * (0.28f - i * 0.06f) + rise
                drawFourPointStar(
                    center = Offset(sx, sy),
                    radius = (2.8f + i * 1.0f) * density,
                    color = secondary.copy(alpha = 0.52f + 0.18f * voice),
                )
            }
        }
        AnimeEmotion.Confusion -> {
            val sx = cx - sideR * 0.82f
            val sy = size.height * 0.25f + sin(clock * 3.2f) * 2.2f * density
            drawCircle(
                color = secondary.copy(alpha = 0.44f),
                radius = 3.2f * density,
                center = Offset(sx, sy),
                style = Stroke(width = 1.4f * density),
            )
            drawCircle(
                color = primary.copy(alpha = 0.40f),
                radius = 2.0f * density,
                center = Offset(sx - 6f * density, sy - 6f * density),
            )
        }
        AnimeEmotion.Surprised -> {
            repeat(2) { i ->
                val side = if (i == 0) -1f else 1f
                val pulse = 0.5f + 0.5f * sin(clock * 6.0f + i)
                drawFourPointStar(
                    center = Offset(cx + side * sideR * 0.88f, size.height * 0.24f),
                    radius = (3.4f + pulse * 1.4f) * density,
                    color = primary.copy(alpha = 0.65f),
                )
            }
        }
        AnimeEmotion.Sad, AnimeEmotion.Crying -> {
            repeat(3) { i ->
                val side = if (i % 2 == 0) -1f else 1f
                val p = (clock * 0.75f + i * 0.33f) % 1f
                val rx = cx + side * sideR * (0.84f + 0.08f * i)
                val ry = size.height * (0.20f + p * 0.54f)
                drawCircle(
                    color = primary.copy(alpha = (1f - p) * 0.34f),
                    radius = (2.0f + (1f - p) * 1.2f) * density,
                    center = Offset(rx, ry),
                )
            }
        }
        AnimeEmotion.Thinking -> {
            repeat(3) { i ->
                val bob = sin(clock * 2.6f + i * 0.9f) * 2.8f * density
                drawCircle(
                    color = primary.copy(alpha = 0.38f + 0.14f * i),
                    radius = (2.2f + i * 1.1f) * density,
                    center = Offset(cx + sideR * (0.76f + i * 0.10f), size.height * (0.30f - i * 0.05f) + bob),
                )
            }
        }
        else -> Unit
    }
}

private fun DrawScope.drawFourPointStar(center: Offset, radius: Float, color: Color) {
    val inner = radius * 0.32f
    val path = Path().apply {
        moveTo(center.x, center.y - radius)
        lineTo(center.x + inner, center.y - inner)
        lineTo(center.x + radius, center.y)
        lineTo(center.x + inner, center.y + inner)
        lineTo(center.x, center.y + radius)
        lineTo(center.x - inner, center.y + inner)
        lineTo(center.x - radius, center.y)
        lineTo(center.x - inner, center.y - inner)
        close()
    }
    drawPath(path, color = color)
}
