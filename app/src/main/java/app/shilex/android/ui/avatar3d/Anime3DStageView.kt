package app.shilex.android.ui.avatar3d

import android.opengl.GLSurfaceView
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.shilex.android.assistant.Phase
import app.shilex.android.audio.SpeechExpressionBus
import app.shilex.android.data.AssistantCategory
import app.shilex.android.ui.AnimeCharacterCatalog
import app.shilex.android.ui.AnimeEmotion
import app.shilex.android.ui.AnimeEmotionDetector
import app.shilex.android.ui.AnimeMouthSync
import app.shilex.android.ui.AvatarConfigRegistry
import app.shilex.android.ui.ProceduralAnimeRig
import app.shilex.android.ui.StageMotionStyle
import kotlin.math.exp
import kotlin.math.max

/**
 * Interactive 360° real-time 3D anime avatar Compose viewport powered by OpenGL ES 2.0.
 *
 * - True articulated front, side, and back 3D geometry — zero flat-image stretching on any movement!
 * - Smooth drag-to-orbit 360° horizontal rotation so the user can spin & inspect front, sides & back.
 * - Live Gemini PCM & Android TTS lip-sync, 3D eyelid blink, gaze tracking, and dynamic human actions.
 */
@Composable
fun Anime3DStageView(
    category: AssistantCategory,
    characterId: String?,
    phase: Phase,
    level: Float,
    latestReply: String,
    latestUserMessage: String,
    motionStyle: StageMotionStyle = StageMotionStyle.Calm,
    actionPhase: Float = 0f,
    actionIntensity: Float = 0f,
    targetYawDeg: Float = 0f,
    autoSpinActive: Boolean = false,
    onYawDrag: ((Float) -> Unit)? = null,
    isPortrait: Boolean = false,
    contentDescription: String? = null,
    modifier: Modifier = Modifier,
) {
    val spec = remember(category, characterId) {
        AnimeCharacterCatalog.resolve(category, characterId)
    }
    val profile = remember(spec.id) { Anime3DProfiles.forSpec(spec) }
    val avatarConfig = remember(spec.id) { AvatarConfigRegistry.forCharacter(spec) }
    val liveSignal by SpeechExpressionBus.signal.collectAsStateWithLifecycle()

    val emotion = remember(
        latestReply,
        latestUserMessage,
        phase,
        liveSignal.spokenEmotionHintText,
        liveSignal.userEmotionHintText,
        liveSignal.speakingPaused,
    ) {
        AnimeEmotionDetector.detect(
            latestReply = latestReply,
            phase = phase,
            latestUserMessage = latestUserMessage,
            signal = liveSignal,
        )
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    val rig = remember { ProceduralAnimeRig() }
    var clock by remember { mutableFloatStateOf(0f) }
    var voice by remember { mutableFloatStateOf(0f) }
    var mouthOpen by remember { mutableFloatStateOf(0f) }
    var mouthWidth by remember { mutableFloatStateOf(1f) }
    var blink by remember { mutableFloatStateOf(0f) }
    var wink by remember { mutableFloatStateOf(0f) }
    var gazeX by remember { mutableFloatStateOf(0f) }
    var gazeY by remember { mutableFloatStateOf(0f) }
    var browL by remember { mutableFloatStateOf(0f) }
    var browR by remember { mutableFloatStateOf(0f) }

    val latestPhase by rememberUpdatedState(phase)
    val latestEmotion by rememberUpdatedState(emotion)
    val latestCategory by rememberUpdatedState(category)
    val latestSignal by rememberUpdatedState(liveSignal)
    val latestLevel by rememberUpdatedState(level)
    val latestPersonality by rememberUpdatedState(avatarConfig.personality)

    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var lastNs = 0L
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
                val sig = latestSignal
                val fb = latestLevel.coerceIn(0f, 1f)
                val targetV = when {
                    curPhase == Phase.Speaking && sig.hasLiveAudio -> if (sig.speakingPaused) 0.04f else sig.speakingEnvelope
                    curPhase == Phase.Listening -> max(sig.listeningEnvelope, fb)
                    curPhase == Phase.Speaking -> fb
                    else -> 0f
                }.coerceIn(0f, 1f)
                val mt = AnimeMouthSync.targetMouth(curPhase, sig, fb, clock, latestEmotion)
                voice += (targetV - voice) * (1f - exp(-14f * dt))
                mouthOpen += (mt.open - mouthOpen) * (1f - exp(-30f * dt))
                mouthWidth += (mt.widthMod - mouthWidth) * (1f - exp(-22f * dt))
                val pose = rig.step(
                    dtSeconds = dt,
                    phase = curPhase,
                    category = latestCategory,
                    emotion = latestEmotion,
                    signal = sig,
                    mouthOpen = mouthOpen,
                    fallbackLevel = fb,
                    personality = latestPersonality,
                )
                blink = rig.currentBlink()
                wink = pose.winkAmount
                gazeX = pose.eyeGazeX
                gazeY = pose.eyeGazeY
                browL = pose.leftBrowLift
                browR = pose.rightBrowLift
            }
        }
    }

    val renderState = Anime3DRenderState(
        profile = profile,
        phase = phase,
        emotion = emotion,
        motionStyle = motionStyle,
        actionPhase = actionPhase,
        actionIntensity = actionIntensity,
        blink = blink,
        winkAmount = wink,
        gazeX = gazeX,
        gazeY = gazeY,
        mouthOpen = mouthOpen,
        mouthWidth = mouthWidth,
        browLiftL = browL,
        browLiftR = browR,
        voiceLevel = voice,
        targetYawDeg = targetYawDeg,
        autoSpinActive = autoSpinActive,
        cameraMode = if (isPortrait) Camera3DMode.PortraitBust else Camera3DMode.FullBody,
        bgTop = Rgb3.fromColor(avatarConfig.visualTheme.gradientTop),
        bgMid = Rgb3.fromColor(avatarConfig.visualTheme.gradientMid),
        bgBottom = Rgb3.fromColor(avatarConfig.visualTheme.gradientBottom),
    )

    val renderer = remember { Anime3DRenderer(renderState) }
    LaunchedEffect(renderState) {
        renderer.updateState(renderState)
    }

    var glViewRef by remember { mutableStateOf<GLSurfaceView?>(null) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> glViewRef?.onResume()
                Lifecycle.Event.ON_PAUSE -> glViewRef?.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            glViewRef?.onPause()
        }
    }

    val dragMod = if (onYawDrag != null) {
        Modifier.pointerInput(onYawDrag) {
            detectHorizontalDragGestures { _, dragAmount ->
                onYawDrag(dragAmount * 0.65f)
            }
        }
    } else {
        Modifier
    }

    val semMod = if (contentDescription != null) {
        modifier.semantics { this.contentDescription = contentDescription }
    } else {
        modifier
    }

    Box(modifier = semMod.then(dragMod).testTag("anime_3d_stage_view")) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                GLSurfaceView(ctx).apply {
                    setEGLContextClientVersion(2)
                    setEGLConfigChooser(8, 8, 8, 8, 16, 0)
                    setZOrderOnTop(false)
                    setRenderer(renderer)
                    renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
                    glViewRef = this
                }
            },
            update = { view ->
                glViewRef = view
                renderer.updateState(renderState)
            },
        )
    }
}
