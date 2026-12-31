package app.shilex.android.ui.vrm

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.TextureView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.shilex.android.assistant.Phase
import app.shilex.android.audio.SpeechSignal
import app.shilex.android.ui.AnimeCharacterSpec
import app.shilex.android.ui.AnimeEmotion
import app.shilex.android.ui.StageMotionStyle
import com.google.android.filament.Camera
import com.google.android.filament.Colors
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.Filament
import com.google.android.filament.LightManager
import com.google.android.filament.RenderableManager
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.SwapChain
import com.google.android.filament.View
import com.google.android.filament.Viewport
import com.google.android.filament.android.UiHelper
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.Gltfio
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/** Cached local rest transform of a glTF/VRM joint entity (prevents mesh stretching). */
private data class JointRestTransform(
    val entity: Int,
    val translation: Vec3,
    val rotation: Quat,
    val scale: Vec3,
)

/** Ensures both `libfilament-jni.so` and `libgltfio-jni.so` are loaded once before any gltfio/Engine JNI calls. */
internal object FilamentNativeRuntime {
    @Volatile
    private var loaded: Boolean = false

    fun ensureLoaded(
        initFilament: () -> Unit = { Filament.init() },
        initGltfio: () -> Unit = { Gltfio.init() },
    ) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            try {
                initFilament()
                initGltfio()
                loaded = true
                VrmDiagnosticLog.info("Stage=NATIVE_INIT: Filament and Gltfio native libraries loaded")
            } catch (e: UnsatisfiedLinkError) {
                throw IllegalStateException(
                    "Stage=NATIVE_INIT: Failed loading Filament/Gltfio native library (${e.message})",
                    e,
                )
            }
        }
    }

    internal fun resetForTesting() {
        synchronized(this) {
            loaded = false
        }
    }
}

/**
 * Production Google Filament `1.75.0` real 3D VRM/GLB humanoid renderer wrapped inside Compose.
 *
 * - Streams 43+ MB VRM assets off the Main thread on `Dispatchers.IO` with live progress & memory checks.
 * - True 3D skeletal hierarchy (up to 55 bones incl. 30 fingers), 2-bone IK, root 360° yaw,
 *   blendshape facial expressions + audio-driven lip-sync visemes, and damped SpringBone physics.
 * - Supports optional developer-lab camera orbit/zoom, lighting presets, and live diagnostic callbacks
 *   with zero overhead or visual change for normal companion surfaces.
 * - Never fakes 3D: on low-RAM guards, OOM, or GPU/EGL SwapChain error, logs details and invokes
 *   [onRenderError] so `AnimeTalkingAvatar` falls back cleanly to the 2D cutout.
 */
@Composable
fun FilamentVrmView(
    assetData: VrmAssetResolution.Available,
    spec: AnimeCharacterSpec,
    phase: Phase,
    emotion: AnimeEmotion,
    signal: SpeechSignal,
    fallbackLevel: Float,
    latestUserMessage: String,
    latestReply: String,
    showFullBody: Boolean,
    stageMotionStyle: StageMotionStyle,
    modifier: Modifier = Modifier,
    cameraOverride: VrmCameraOverride? = null,
    lightingOverride: VrmLightingOverride? = null,
    devOverride: VrmDevTestOverride? = null,
    forceLowMemoryFallback: Boolean = false,
    onLoadProgress: ((Float, VrmLoadStage) -> Unit)? = null,
    onRuntimeStats: ((VrmSceneRuntimeStats) -> Unit)? = null,
    onMotionPose: ((VrmHumanoidPose) -> Unit)? = null,
    onRenderError: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val latestSpec by rememberUpdatedState(spec)
    val latestPhase by rememberUpdatedState(phase)
    val latestEmotion by rememberUpdatedState(emotion)
    val latestSignal by rememberUpdatedState(signal)
    val latestLevel by rememberUpdatedState(fallbackLevel)
    val latestUser by rememberUpdatedState(latestUserMessage)
    val latestReplyText by rememberUpdatedState(latestReply)
    val latestFullBody by rememberUpdatedState(showFullBody)
    val latestStageStyle by rememberUpdatedState(stageMotionStyle)
    val latestCameraOverride by rememberUpdatedState(cameraOverride)
    val latestLightingOverride by rememberUpdatedState(lightingOverride)
    val latestDevOverride by rememberUpdatedState(devOverride)
    val latestOnLoadProgress by rememberUpdatedState(onLoadProgress)
    val latestOnRuntimeStats by rememberUpdatedState(onRuntimeStats)
    val latestOnMotionPose by rememberUpdatedState(onMotionPose)
    val latestOnError by rememberUpdatedState(onRenderError)

    val controller = remember(assetData.characterId) { VrmMotionController() }
    var holder by remember(assetData.characterId, assetData.sourceLabel, assetData.source.byteSize, forceLowMemoryFallback) {
        mutableStateOf<FilamentSceneHolder?>(null)
    }

    // 1. Clean native Filament resources only when the active asset key changes or composable leaves tree.
    DisposableEffect(assetData.characterId, assetData.sourceLabel, assetData.source.byteSize, forceLowMemoryFallback) {
        onDispose {
            holder?.let {
                VrmDiagnosticLog.info("Releasing Filament 3D scene for ${assetData.characterId}")
                it.destroy()
            }
            holder = null
        }
    }

    // 2. Async background IO streaming + Main-thread Filament scene creation (never retains 43 MB buffer in Compose state).
    LaunchedEffect(assetData.characterId, assetData.sourceLabel, assetData.source.byteSize, forceLowMemoryFallback) {
        val appCtx = context.applicationContext
        val memBefore = VrmMemorySnapshot.capture(appCtx)
        val budget = VrmMemoryGuard.checkLoadBudget(
            snapshot = memBefore,
            assetByteSize = assetData.source.byteSize,
            forceLowMemoryFallback = forceLowMemoryFallback,
        )
        if (!budget.allowed) {
            val reason = budget.reason ?: "Insufficient memory for 3D VRM asset"
            VrmDiagnosticLog.warn("Memory guard triggered for ${assetData.characterId}: $reason | ${memBefore.formatSummary()}")
            latestOnLoadProgress?.invoke(0f, VrmLoadStage.Fallback2D)
            latestOnError(reason)
            return@LaunchedEffect
        }

        VrmDiagnosticLog.info(
            "Streaming ${assetData.sourceLabel} (%.2f MB) | ${memBefore.formatSummary()}"
                .format(Locale.US, assetData.source.byteSize / (1024f * 1024f)),
        )
        latestOnLoadProgress?.invoke(0.05f, VrmLoadStage.StreamingAsset)
        val mainHandler = Handler(Looper.getMainLooper())

        var currentStage = "BUFFER_READ"
        try {
            val (directBuf, ioMs) = withContext(Dispatchers.IO) {
                val t0 = android.os.SystemClock.elapsedRealtime()
                val direct = assetData.source.readDirectBuffer(appCtx) { bytesRead, totalBytes ->
                    val frac = if (totalBytes > 0L) (bytesRead.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0.5f
                    mainHandler.post {
                        latestOnLoadProgress?.invoke(0.05f + frac * 0.65f, VrmLoadStage.StreamingAsset)
                    }
                }
                direct to (android.os.SystemClock.elapsedRealtime() - t0)
            }
            coroutineContext.ensureActive()

            currentStage = "FILAMENT_INIT"
            latestOnLoadProgress?.invoke(0.76f, VrmLoadStage.ParsingGltf)
            val result = FilamentSceneHolder.create(
                context = appCtx,
                data = assetData,
                directBuf = directBuf,
                ioStreamMs = ioMs,
                lowMemoryDevice = memBefore.isLowRamDevice,
                onStageUpdate = { pct, stage ->
                    currentStage = stage.name
                    latestOnLoadProgress?.invoke(pct, stage)
                },
                onError = { err ->
                    VrmDiagnosticLog.error("Stage=SWAPCHAIN_CREATE: $err")
                    latestOnLoadProgress?.invoke(0f, VrmLoadStage.Failed)
                    latestOnError("Stage=SWAPCHAIN_CREATE: $err")
                },
            )
            // If coroutine was cancelled while initializing, destroy immediately so native Engine never leaks.
            try {
                coroutineContext.ensureActive()
            } catch (cancel: CancellationException) {
                result.holder.destroy()
                throw cancel
            }

            holder?.destroy()
            holder = result.holder
            latestOnRuntimeStats?.invoke(result.stats)
            latestOnLoadProgress?.invoke(1.0f, VrmLoadStage.Ready)
            VrmDiagnosticLog.info(
                "3D Ready ${assetData.characterId}: total=${result.stats.totalLoadMs}ms " +
                    "(io=${result.stats.ioStreamMs}ms gltf=${result.stats.gltfCreateMs}ms gpu=${result.stats.resourceUploadMs}ms) " +
                    "bones=${result.stats.boundFilamentBones}/${result.stats.mappedBones} " +
                    "springs=${result.stats.boundSpringJoints}/${result.stats.totalSpringJoints} " +
                    "morphTargets=${result.stats.maxMorphTargetCount} | ${result.stats.memoryAfterLoad.formatSummary()}",
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (oom: OutOfMemoryError) {
            val msg = "Stage=$currentStage: OutOfMemoryError loading/rendering ${assetData.sourceLabel} (${oom.message})"
            VrmDiagnosticLog.error(msg, oom)
            latestOnLoadProgress?.invoke(0f, VrmLoadStage.Fallback2D)
            latestOnError(msg)
        } catch (t: Throwable) {
            val raw = t.message ?: "${t.javaClass.simpleName}: Filament 3D renderer unavailable"
            val msg = if (raw.contains("Stage=")) raw else "Stage=$currentStage: $raw"
            VrmDiagnosticLog.error("Filament init/load failed for ${assetData.characterId}: $msg", t)
            latestOnLoadProgress?.invoke(0f, VrmLoadStage.Failed)
            latestOnError(msg)
        }
    }

    // 3. Frame-synchronized real 3D skeletal + blendshape + SpringBone render loop (paused offscreen).
    LaunchedEffect(lifecycleOwner, holder) {
        val sceneHolder = holder ?: return@LaunchedEffect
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

                val pose = controller.step(
                    dtSeconds = dt,
                    phase = latestPhase,
                    spec = latestSpec,
                    emotion = latestEmotion,
                    signal = latestSignal,
                    fallbackLevel = latestLevel,
                    userMessage = latestUser,
                    reply = latestReplyText,
                    explicitStageStyle = latestStageStyle,
                    springChains = assetData.metadata.springChains,
                    devOverride = latestDevOverride,
                )
                latestOnMotionPose?.invoke(pose)
                try {
                    sceneHolder.applyPoseAndRender(
                        pose = pose,
                        showFullBody = latestFullBody,
                        cameraOverride = latestCameraOverride,
                        lightingOverride = latestLightingOverride,
                    )
                } catch (t: Throwable) {
                    val msg = t.message ?: "Filament frame render failed"
                    VrmDiagnosticLog.error("Filament render error: $msg", t)
                    latestOnLoadProgress?.invoke(0f, VrmLoadStage.Failed)
                    latestOnError(msg)
                    break
                }
            }
        }
    }

    AndroidView(
        modifier = modifier.testTag("filament_vrm_view_${assetData.characterId}"),
        factory = { ctx ->
            TextureView(ctx).apply {
                isOpaque = false
                holder?.attachTextureView(this)
            }
        },
        update = { tv ->
            holder?.attachTextureView(tv)
        },
        onRelease = { tv ->
            holder?.detachTextureView(tv)
        },
    )
}

/** Encapsulates native Google Filament resources & per-frame skeletal/morph transform uploads. */
private class FilamentSceneHolder private constructor(
    private val engine: Engine,
    private val renderer: Renderer,
    private val scene: Scene,
    private val view: View,
    private val camera: Camera,
    private val cameraEntity: Int,
    private val keyLightEntity: Int,
    private val fillLightEntity: Int,
    private val rimLightEntity: Int,
    private val materialProvider: UbershaderProvider,
    private val assetLoader: AssetLoader,
    private val resourceLoader: ResourceLoader,
    private val asset: FilamentAsset,
    private val facesNegativeZ: Boolean,
    private val boneRestTransforms: Map<VrmBone, JointRestTransform>,
    private val springRestTransforms: Map<Int, JointRestTransform>,
    private val morphNodeEntities: Map<Int, Int>,
    private val rootEntity: Int,
    private val rootRestTransform: JointRestTransform,
    private val modelMinY: Float,
    private val modelCenterY: Float,
    private val modelHeight: Float,
    private val onSwapChainError: (String) -> Unit,
) {
    data class CreateResult(
        val holder: FilamentSceneHolder,
        val stats: VrmSceneRuntimeStats,
    )

    private var uiHelper: UiHelper? = null
    private var swapChain: SwapChain? = null
    private var attachedView: TextureView? = null
    private val scratchMat = FloatArray(16)
    private val morphWeightCache = HashMap<Int, FloatArray>()
    private var lastFullBodyFramed: Boolean? = null
    private var lastCameraOverride: VrmCameraOverride? = null
    private var lastLightingOverride: VrmLightingOverride? = null
    private var exprBindings: Map<VrmExpression, List<VrmMorphBinding>> = emptyMap()

    fun attachTextureView(tv: TextureView) {
        if (attachedView === tv) return
        attachedView?.let { detachTextureView(it) }
        attachedView = tv

        val helper = UiHelper(UiHelper.ContextErrorPolicy.DONT_CHECK).apply {
            setOpaque(false)
            renderCallback = object : UiHelper.RendererCallback {
                override fun onNativeWindowChanged(surface: Surface) {
                    runCatching {
                        swapChain?.let { engine.destroySwapChain(it) }
                        swapChain = engine.createSwapChain(surface)
                        VrmDiagnosticLog.info("Filament SwapChain created (surface valid=${surface.isValid})")
                    }.onFailure { err ->
                        onSwapChainError("EGL SwapChain creation failed: ${err.message}")
                    }
                }

                override fun onDetachedFromSurface() {
                    runCatching {
                        swapChain?.let {
                            engine.destroySwapChain(it)
                            swapChain = null
                        }
                        engine.flushAndWait()
                        VrmDiagnosticLog.info("Filament SwapChain detached")
                    }
                }

                override fun onResized(width: Int, height: Int) {
                    if (width <= 0 || height <= 0) return
                    view.viewport = Viewport(0, 0, width, height)
                    val aspect = width.toDouble() / height.toDouble()
                    camera.setProjection(28.0, aspect, 0.1, 24.0, Camera.Fov.VERTICAL)
                    lastFullBodyFramed = null
                    lastCameraOverride = null
                    VrmDiagnosticLog.info("Filament viewport resized to ${width}x$height")
                }
            }
            attachTo(tv)
        }
        uiHelper = helper
    }

    fun detachTextureView(tv: TextureView) {
        if (attachedView !== tv) return
        runCatching { uiHelper?.detach() }
        uiHelper = null
        attachedView = null
    }

    fun applyPoseAndRender(
        pose: VrmHumanoidPose,
        showFullBody: Boolean,
        cameraOverride: VrmCameraOverride?,
        lightingOverride: VrmLightingOverride?,
    ) {
        val tm = engine.transformManager
        val rm = engine.renderableManager

        // 1. Auto-frame camera smoothly based on bounding box (or developer orbit/zoom override).
        if (cameraOverride != null) {
            if (cameraOverride != lastCameraOverride) {
                frameCameraWithOverride(cameraOverride)
                lastCameraOverride = cameraOverride
                lastFullBodyFramed = null
            }
        } else if (lastFullBodyFramed != showFullBody || lastCameraOverride != null) {
            lastCameraOverride = null
            frameCamera(showFullBody)
            lastFullBodyFramed = showFullBody
        }

        // 1b. Update lighting live if changed in Developer Avatar Test Mode.
        if (lightingOverride != null && lightingOverride != lastLightingOverride) {
            applyLightingOverride(lightingOverride)
            lastLightingOverride = lightingOverride
        }

        // 2. Orient model to face +Z camera (VRoid VRM 0.x and VRM 1.0 assets face -Z -> rotate 180° around Y).
        val baseYaw = if (facesNegativeZ) 180f else 0f
        val rootYaw = Quat.fromEulerDeg(0f, baseYaw + pose.rootYawDeg, 0f)
        val rootInstance = tm.getInstance(rootEntity)
        if (rootInstance != 0) {
            Mat4.writeTrs(
                out = scratchMat,
                t = rootRestTransform.translation,
                r = rootYaw * rootRestTransform.rotation,
                s = rootRestTransform.scale,
            )
            tm.setTransform(rootInstance, scratchMat)
        }

        fun toAssetFrame(q: Quat): Quat =
            if (facesNegativeZ) Quat(-q.x, -q.y, q.z, q.w) else q

        val hipsDelta = if (facesNegativeZ) {
            Vec3(pose.hipsOffset.x, pose.hipsOffset.y, -pose.hipsOffset.z)
        } else {
            pose.hipsOffset
        }

        // 3. Apply hierarchical bone rotations on top of rest pose (NEVER stretches limbs!).
        pose.boneRotations.forEach { (bone, deltaRot) ->
            val rest = boneRestTransforms[bone] ?: return@forEach
            val inst = tm.getInstance(rest.entity)
            if (inst == 0) return@forEach
            val translation = if (bone == VrmBone.Hips) {
                rest.translation + hipsDelta
            } else {
                rest.translation
            }
            Mat4.writeTrs(
                out = scratchMat,
                t = translation,
                r = toAssetFrame(deltaRot) * rest.rotation,
                s = rest.scale,
            )
            tm.setTransform(inst, scratchMat)
        }

        // 4. Apply secondary SpringBone physics offsets onto hair, braids, ears, and skirt.
        pose.springNodeRotations.forEach { (nodeIdx, springDelta) ->
            val rest = springRestTransforms[nodeIdx] ?: return@forEach
            val inst = tm.getInstance(rest.entity)
            if (inst == 0) return@forEach
            Mat4.writeTrs(
                out = scratchMat,
                t = rest.translation,
                r = toAssetFrame(springDelta) * rest.rotation,
                s = rest.scale,
            )
            tm.setTransform(inst, scratchMat)
        }

        // 5. Apply facial blendshape weights (visemes `aa`/`ih`/`ou`/`ee`/`oh`, emotions, blinks, gaze).
        applyMorphWeights(pose, rm)

        // 6. Render frame if native SwapChain is attached and ready.
        val sc = swapChain ?: return
        val helper = uiHelper ?: return
        if (!helper.isReadyToRender) return
        if (renderer.beginFrame(sc, System.nanoTime())) {
            renderer.render(view)
            renderer.endFrame()
        }
    }

    private fun applyMorphWeights(pose: VrmHumanoidPose, rm: RenderableManager) {
        if (morphNodeEntities.isEmpty()) return
        morphWeightCache.values.forEach { it.fill(0f) }

        pose.expressions.forEach { (expr, weight) ->
            if (weight <= 0.002f) return@forEach
            val bindings = exprBindings[expr] ?: return@forEach
            bindings.forEach { bind ->
                val entity = morphNodeEntities[bind.nodeIndex] ?: return@forEach
                val inst = rm.getInstance(entity)
                if (inst == 0) return@forEach
                val count = rm.getMorphTargetCount(inst)
                if (bind.morphIndex !in 0 until count) return@forEach
                val buf = morphWeightCache.getOrPut(entity) { FloatArray(count) }
                buf[bind.morphIndex] = max(buf[bind.morphIndex], (weight * bind.weightMultiplier).coerceIn(0f, 1f))
            }
        }

        morphWeightCache.forEach { (entity, weights) ->
            val inst = rm.getInstance(entity)
            if (inst != 0) {
                rm.setMorphWeights(inst, weights, 0)
            }
        }
    }

    private fun frameCamera(showFullBody: Boolean) {
        val h = modelHeight.coerceIn(0.8f, 2.6f)
        if (showFullBody) {
            val targetY = modelCenterY
            val dist = (h * 2.15f).coerceIn(2.6f, 5.2f)
            camera.lookAt(0.0, (targetY + 0.06f).toDouble(), dist.toDouble(), 0.0, targetY.toDouble(), 0.0, 0.0, 1.0, 0.0)
        } else {
            val headY = modelCenterY + h * 0.31f
            val dist = (h * 0.92f).coerceIn(1.1f, 2.4f)
            camera.lookAt(0.0, (headY + 0.02f).toDouble(), dist.toDouble(), 0.0, headY.toDouble(), 0.0, 0.0, 1.0, 0.0)
        }
    }

    private fun frameCameraWithOverride(override: VrmCameraOverride) {
        val h = modelHeight.coerceIn(0.8f, 2.6f)
        val baseDist = if (override.preset.showFullBody) {
            (h * 2.15f).coerceIn(2.6f, 5.2f)
        } else {
            (h * 0.96f).coerceIn(1.05f, 2.5f)
        }
        val dist = (baseDist / override.zoomMultiplier.coerceIn(0.45f, 2.6f)).toDouble()
        val targetY = (modelMinY + h * override.preset.focusHeightFraction).toDouble()
        val yawRad = Math.toRadians(override.orbitYawDeg.toDouble())
        val pitchRad = Math.toRadians(override.orbitPitchDeg.coerceIn(-45f, 60f).toDouble())

        val horiz = dist * cos(pitchRad)
        val camX = horiz * sin(yawRad)
        val camY = targetY + dist * sin(pitchRad)
        val camZ = horiz * cos(yawRad)
        camera.lookAt(camX, camY, camZ, 0.0, targetY, 0.0, 0.0, 1.0, 0.0)
    }

    private fun applyLightingOverride(override: VrmLightingOverride) {
        val lm = engine.lightManager
        val mult = override.intensityMultiplier.coerceIn(0.2f, 2.4f)
        val preset = override.preset

        val keyInst = lm.getInstance(keyLightEntity)
        if (keyInst != 0) {
            val rgb = Colors.toLinear(Colors.RgbType.SRGB, preset.keyRgb[0], preset.keyRgb[1], preset.keyRgb[2])
            lm.setColor(keyInst, rgb[0], rgb[1], rgb[2])
            lm.setIntensity(keyInst, 95_000f * mult)
            lm.setDirection(keyInst, preset.keyDir[0], preset.keyDir[1], preset.keyDir[2])
            lm.setShadowCaster(keyInst, override.shadowsEnabled)
        }
        val fillInst = lm.getInstance(fillLightEntity)
        if (fillInst != 0) {
            val rgb = Colors.toLinear(Colors.RgbType.SRGB, preset.fillRgb[0], preset.fillRgb[1], preset.fillRgb[2])
            lm.setColor(fillInst, rgb[0], rgb[1], rgb[2])
            lm.setIntensity(fillInst, 42_000f * mult)
        }
        val rimInst = lm.getInstance(rimLightEntity)
        if (rimInst != 0) {
            val rgb = Colors.toLinear(Colors.RgbType.SRGB, preset.rimRgb[0], preset.rimRgb[1], preset.rimRgb[2])
            lm.setColor(rimInst, rgb[0], rgb[1], rgb[2])
            lm.setIntensity(rimInst, 38_000f * mult)
        }
    }

    fun destroy() {
        runCatching { uiHelper?.detach() }
        uiHelper = null
        runCatching { swapChain?.let { engine.destroySwapChain(it) } }
        swapChain = null
        runCatching {
            scene.removeEntities(asset.entities)
            assetLoader.destroyAsset(asset)
        }
        runCatching { resourceLoader.destroy() }
        runCatching { assetLoader.destroy() }
        runCatching { materialProvider.destroy() }
        runCatching {
            listOf(keyLightEntity, fillLightEntity, rimLightEntity).forEach {
                scene.removeEntity(it)
                engine.destroyEntity(it)
                EntityManager.get().destroy(it)
            }
        }
        runCatching {
            engine.destroyCameraComponent(cameraEntity)
            EntityManager.get().destroy(cameraEntity)
        }
        runCatching { engine.destroyRenderer(renderer) }
        runCatching { engine.destroyView(view) }
        runCatching { engine.destroyScene(scene) }
        runCatching { engine.destroy() }
    }

    companion object {
        fun create(
            context: Context,
            data: VrmAssetResolution.Available,
            directBuf: ByteBuffer,
            ioStreamMs: Long,
            lowMemoryDevice: Boolean,
            onStageUpdate: (Float, VrmLoadStage) -> Unit,
            onError: (String) -> Unit,
        ): CreateResult {
            val totalT0 = android.os.SystemClock.elapsedRealtime()
            FilamentNativeRuntime.ensureLoaded()

            var engine: Engine? = null
            var renderer: Renderer? = null
            var scene: Scene? = null
            var view: View? = null
            var cameraEntity = 0
            val lightEntities = mutableListOf<Int>()
            var materialProvider: UbershaderProvider? = null
            var assetLoader: AssetLoader? = null
            var resourceLoader: ResourceLoader? = null
            var asset: FilamentAsset? = null

            try {
                val eng = Engine.create().also { engine = it }
                val ren = eng.createRenderer().apply {
                    clearOptions = clearOptions.apply {
                        clear = true
                        clearColor = doubleArrayOf(0.0, 0.0, 0.0, 0.0)
                    }
                }.also { renderer = it }
                val scn = eng.createScene().also { scene = it }
                val vw = eng.createView().apply {
                    this.scene = scn
                    blendMode = View.BlendMode.TRANSLUCENT
                    setPostProcessingEnabled(!lowMemoryDevice)
                    antiAliasing = if (lowMemoryDevice) View.AntiAliasing.NONE else View.AntiAliasing.FXAA
                }.also { view = it }

                cameraEntity = EntityManager.get().create()
                val camera = eng.createCamera(cameraEntity)
                vw.camera = camera

                val keyLight = createDirectionalLight(
                    engine = eng,
                    scene = scn,
                    intensity = 95_000f,
                    dir = floatArrayOf(0.35f, -0.55f, -0.75f),
                    r = 1.0f,
                    g = 0.96f,
                    b = 0.92f,
                    castShadows = !lowMemoryDevice,
                ).also { lightEntities += it }
                val fillLight = createDirectionalLight(
                    engine = eng,
                    scene = scn,
                    intensity = 42_000f,
                    dir = floatArrayOf(-0.65f, -0.20f, -0.60f),
                    r = 0.80f,
                    g = 0.88f,
                    b = 1.0f,
                    castShadows = false,
                ).also { lightEntities += it }
                val rimLight = createDirectionalLight(
                    engine = eng,
                    scene = scn,
                    intensity = 38_000f,
                    dir = floatArrayOf(0.0f, 0.35f, 0.90f),
                    r = 0.94f,
                    g = 0.86f,
                    b = 1.0f,
                    castShadows = false,
                ).also { lightEntities += it }

                val matProvider = UbershaderProvider(eng).also { materialProvider = it }
                val aLoader = AssetLoader(eng, matProvider, EntityManager.get()).also { assetLoader = it }

                val gltfT0 = android.os.SystemClock.elapsedRealtime()
                directBuf.rewind()
                val parsedAsset = aLoader.createAsset(directBuf)
                    ?: throw IllegalStateException(
                        "Stage=GLTF_PARSE: Filament gltfio could not parse ${data.sourceLabel} (remaining=${directBuf.remaining()})",
                    )
                asset = parsedAsset
                val gltfCreateMs = android.os.SystemClock.elapsedRealtime() - gltfT0

                onStageUpdate(0.88f, VrmLoadStage.UploadingGpuResources)
                val resT0 = android.os.SystemClock.elapsedRealtime()
                val rLoader = ResourceLoader(eng).also { resourceLoader = it }
                rLoader.loadResources(parsedAsset)
                parsedAsset.releaseSourceData()
                scn.addEntities(parsedAsset.entities)
                val resourceUploadMs = android.os.SystemClock.elapsedRealtime() - resT0

                val tm = eng.transformManager
                val rm = eng.renderableManager
                val scratch = FloatArray(16)
                fun captureRest(entity: Int): JointRestTransform? {
                    val inst = tm.getInstance(entity)
                    if (inst == 0) return null
                    tm.getTransform(inst, scratch)
                    return JointRestTransform(
                        entity = entity,
                        translation = Mat4.translationOf(scratch),
                        rotation = Mat4.rotationOf(scratch),
                        scale = Mat4.scaleOf(scratch),
                    )
                }

                val boneRest = HashMap<VrmBone, JointRestTransform>()
                val unboundBones = mutableListOf<String>()
                data.metadata.boneToNodeIndex.forEach { (bone, nodeIdx) ->
                    val nodeName = data.metadata.nodeNames.getOrNull(nodeIdx)
                    val entity = if (nodeName != null) parsedAsset.getFirstEntityByName(nodeName) else 0
                    val rest = if (entity != 0) captureRest(entity) else null
                    if (rest != null) {
                        boneRest[bone] = rest
                    } else {
                        unboundBones += "${bone.vrmName}($nodeName)"
                    }
                }

                val springRest = HashMap<Int, JointRestTransform>()
                var totalSpringJoints = 0
                data.metadata.springChains.forEach { chain ->
                    chain.jointNodeIndices.forEach { nodeIdx ->
                        totalSpringJoints++
                        if (nodeIdx in springRest) return@forEach
                        val nodeName = data.metadata.nodeNames.getOrNull(nodeIdx) ?: return@forEach
                        val entity = parsedAsset.getFirstEntityByName(nodeName)
                        if (entity != 0) {
                            captureRest(entity)?.let { springRest[nodeIdx] = it }
                        }
                    }
                }

                val morphEntities = HashMap<Int, Int>()
                var maxMorphTargets = 0
                data.metadata.expressionBindings.values.flatten().forEach { bind ->
                    if (bind.nodeIndex in morphEntities) return@forEach
                    val nodeName = data.metadata.nodeNames.getOrNull(bind.nodeIndex) ?: return@forEach
                    val entity = parsedAsset.getFirstEntityByName(nodeName)
                    if (entity != 0) {
                        morphEntities[bind.nodeIndex] = entity
                        val inst = rm.getInstance(entity)
                        if (inst != 0) {
                            val targetCount = rm.getMorphTargetCount(inst)
                            maxMorphTargets = max(maxMorphTargets, targetCount)
                            VrmDiagnosticLog.info("Filament bound morph node '$nodeName' (targets=$targetCount)")
                        }
                    }
                }

                val rootEntity = parsedAsset.root
                val rootRest = captureRest(rootEntity) ?: JointRestTransform(rootEntity, Vec3.ZERO, Quat.IDENTITY, Vec3(1f, 1f, 1f))
                val box = parsedAsset.boundingBox
                val centerY = box.center[1]
                val height = (box.halfExtent[1] * 2f).takeIf { it > 0.2f } ?: data.heightMeters
                val minY = centerY - height * 0.5f

                val holder = FilamentSceneHolder(
                    engine = eng,
                    renderer = ren,
                    scene = scn,
                    view = vw,
                    camera = camera,
                    cameraEntity = cameraEntity,
                    keyLightEntity = keyLight,
                    fillLightEntity = fillLight,
                    rimLightEntity = rimLight,
                    materialProvider = matProvider,
                    assetLoader = aLoader,
                    resourceLoader = rLoader,
                    asset = parsedAsset,
                    facesNegativeZ = data.metadata.facesNegativeZ,
                    boneRestTransforms = boneRest,
                    springRestTransforms = springRest,
                    morphNodeEntities = morphEntities,
                    rootEntity = rootEntity,
                    rootRestTransform = rootRest,
                    modelMinY = minY,
                    modelCenterY = centerY,
                    modelHeight = height,
                    onSwapChainError = onError,
                ).also {
                    it.exprBindings = data.metadata.expressionBindings
                }

                val totalLoadMs = ioStreamMs + (android.os.SystemClock.elapsedRealtime() - totalT0)
                val stats = VrmSceneRuntimeStats(
                    characterId = data.characterId,
                    sourceLabel = data.sourceLabel,
                    fileSizeMb = data.source.byteSize / (1024f * 1024f),
                    formatLabel = data.metadata.format.name,
                    mappedBones = data.metadata.boneToNodeIndex.size,
                    boundFilamentBones = boneRest.size,
                    boundFingerBones = boneRest.keys.count { it.isFinger },
                    unboundBoneNames = unboundBones,
                    springChainCount = data.metadata.springChains.size,
                    totalSpringJoints = totalSpringJoints,
                    boundSpringJoints = springRest.size,
                    morphEntityCount = morphEntities.size,
                    maxMorphTargetCount = maxMorphTargets,
                    boundingHeightMeters = height,
                    ioStreamMs = ioStreamMs,
                    gltfCreateMs = gltfCreateMs,
                    resourceUploadMs = resourceUploadMs,
                    totalLoadMs = totalLoadMs,
                    memoryAfterLoad = VrmMemorySnapshot.capture(context),
                )
                return CreateResult(holder = holder, stats = stats)
            } catch (t: Throwable) {
                asset?.let { a ->
                    runCatching { scene?.removeEntities(a.entities) }
                    runCatching { assetLoader?.destroyAsset(a) }
                }
                runCatching { resourceLoader?.destroy() }
                runCatching { assetLoader?.destroy() }
                runCatching { materialProvider?.destroy() }
                lightEntities.forEach { light ->
                    runCatching { scene?.removeEntity(light) }
                    runCatching { engine?.destroyEntity(light) }
                    runCatching { EntityManager.get().destroy(light) }
                }
                if (cameraEntity != 0) {
                    runCatching { engine?.destroyCameraComponent(cameraEntity) }
                    runCatching { EntityManager.get().destroy(cameraEntity) }
                }
                runCatching { renderer?.let { engine?.destroyRenderer(it) } }
                runCatching { view?.let { engine?.destroyView(it) } }
                runCatching { scene?.let { engine?.destroyScene(it) } }
                runCatching { engine?.destroy() }
                throw t
            }
        }

        private fun createDirectionalLight(
            engine: Engine,
            scene: Scene,
            intensity: Float,
            dir: FloatArray,
            r: Float,
            g: Float,
            b: Float,
            castShadows: Boolean,
        ): Int {
            val entity = EntityManager.get().create()
            val rgb = Colors.toLinear(Colors.RgbType.SRGB, r, g, b)
            LightManager.Builder(LightManager.Type.DIRECTIONAL)
                .color(rgb[0], rgb[1], rgb[2])
                .intensity(intensity)
                .direction(dir[0], dir[1], dir[2])
                .castShadows(castShadows)
                .build(engine, entity)
            scene.addEntity(entity)
            return entity
        }
    }
}
