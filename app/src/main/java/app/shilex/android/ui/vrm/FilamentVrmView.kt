package app.shilex.android.ui.vrm

import android.content.Context
import android.os.SystemClock
import android.view.Surface
import android.view.TextureView
import android.view.View as AndroidUiView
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
import com.google.android.filament.Box
import com.google.android.filament.Camera
import com.google.android.filament.ColorGrading
import com.google.android.filament.Colors
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.Filament
import com.google.android.filament.IndirectLight
import com.google.android.filament.LightManager
import com.google.android.filament.Material
import com.google.android.filament.RenderableManager
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.SwapChain
import com.google.android.filament.ToneMapper
import com.google.android.filament.VertexBuffer
import com.google.android.filament.View
import com.google.android.filament.Viewport
import com.google.android.filament.android.UiHelper
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.Gltfio
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import java.nio.ByteBuffer
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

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
 * - Supports optional developer-lab camera orbit/zoom, lighting presets, diagnostic wireframe + axis gizmo
 *   mode, and live render telemetry with zero overhead or visual change for normal companion surfaces.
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
    explicitActionOverride: VrmActionMode? = null,
    cameraOverride: VrmCameraOverride? = null,
    lightingOverride: VrmLightingOverride? = null,
    devOverride: VrmDevTestOverride? = null,
    diagnosticMode: Boolean = false,
    forceLowMemoryFallback: Boolean = false,
    reloadKey: Int = 0,
    onLoadProgress: ((Float, VrmLoadStage) -> Unit)? = null,
    onRuntimeStats: ((VrmSceneRuntimeStats) -> Unit)? = null,
    onRenderTelemetry: ((VrmRenderTelemetry) -> Unit)? = null,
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
    val latestExplicitAction by rememberUpdatedState(explicitActionOverride)
    val latestCameraOverride by rememberUpdatedState(cameraOverride)
    val latestLightingOverride by rememberUpdatedState(lightingOverride)
    val latestDevOverride by rememberUpdatedState(devOverride)
    val latestDiagnosticMode by rememberUpdatedState(diagnosticMode)
    val latestOnLoadProgress by rememberUpdatedState(onLoadProgress)
    val latestOnRuntimeStats by rememberUpdatedState(onRuntimeStats)
    val latestOnRenderTelemetry by rememberUpdatedState(onRenderTelemetry)
    val latestOnMotionPose by rememberUpdatedState(onMotionPose)
    val latestOnError by rememberUpdatedState(onRenderError)

    val controller = remember(assetData.characterId) { VrmMotionController() }
    var activeSessionId by remember(assetData.characterId, assetData.sourceLabel, assetData.source.byteSize, forceLowMemoryFallback, reloadKey) {
        mutableStateOf(0)
    }
    var holder by remember(assetData.characterId, assetData.sourceLabel, assetData.source.byteSize, forceLowMemoryFallback, reloadKey) {
        mutableStateOf<FilamentSceneHolder?>(null)
    }

    // 1. Clean native Filament resources only when the active asset key / reload changes or composable leaves tree.
    DisposableEffect(assetData.characterId, assetData.sourceLabel, assetData.source.byteSize, forceLowMemoryFallback, reloadKey) {
        onDispose {
            activeSessionId = -1
            holder?.let {
                VrmDiagnosticLog.info("Releasing Filament 3D scene for ${assetData.characterId}")
                it.destroy()
            }
            holder = null
        }
    }

    // 2. Non-blocking incremental pipeline: Dispatchers.IO stream -> frame yields -> glTF parse -> async GPU upload -> Surface init.
    LaunchedEffect(assetData.characterId, assetData.sourceLabel, assetData.source.byteSize, forceLowMemoryFallback, reloadKey) {
        val sessionId = VrmLoadPipeline.nextSessionId()
        activeSessionId = sessionId
        val appCtx = context.applicationContext
        val memBefore = VrmMemorySnapshot.capture(appCtx)

        val outcome = VrmLoadPipeline.run(
            scope = this,
            context = appCtx,
            assetData = assetData,
            memorySnapshot = memBefore,
            forceLowMemoryFallback = forceLowMemoryFallback,
            lowMemoryDevice = memBefore.isLowRamDevice,
            sessionFactory = { lowMem ->
                FilamentSceneHolder.createSession(
                    data = assetData,
                    lowMemoryDevice = lowMem,
                    onSwapChainError = { err ->
                        if (activeSessionId == sessionId) {
                            VrmDiagnosticLog.error("Stage=SWAPCHAIN_CREATE: $err")
                            latestOnLoadProgress?.invoke(0f, VrmLoadStage.Failed)
                            latestOnError("Stage=SWAPCHAIN_CREATE: $err")
                        }
                    },
                )
            },
            streamBuffer = { shouldCancel, onProgress ->
                assetData.source.readDirectBuffer(appCtx, shouldCancel = shouldCancel, onProgress = onProgress)
            },
            onStageProgress = { pct, stage ->
                if (activeSessionId == sessionId) {
                    latestOnLoadProgress?.invoke(pct, stage)
                }
            },
            clockMs = { SystemClock.elapsedRealtime() },
        )

        if (activeSessionId != sessionId) {
            if (outcome is VrmPipelineOutcome.SurfacePending) {
                (outcome.sceneHandle as? FilamentSceneHolder)?.destroy()
            }
            return@LaunchedEffect
        }

        when (outcome) {
            is VrmPipelineOutcome.SurfacePending -> {
                val created = outcome.sceneHandle as FilamentSceneHolder
                holder?.destroy()
                holder = created
                latestOnRuntimeStats?.invoke(outcome.stats)
                latestOnRenderTelemetry?.invoke(created.snapshotTelemetry(lastError = null))
                VrmDiagnosticLog.info(
                    "Scene uploaded ${assetData.characterId} (waiting for first SwapChain frame): " +
                        "total=${outcome.stats.totalLoadMs}ms gltf=${outcome.stats.gltfCreateMs}ms gpu=${outcome.stats.resourceUploadMs}ms " +
                        "bones=${outcome.stats.boundFilamentBones}/${outcome.stats.mappedBones} " +
                        "springs=${outcome.stats.boundSpringJoints}/${outcome.stats.totalSpringJoints} " +
                        "morphTargets=${outcome.stats.maxMorphTargetCount} | ${outcome.stats.memoryAfterLoad.formatSummary()}",
                )
            }
            is VrmPipelineOutcome.Fallback2D -> {
                latestOnError(outcome.reason)
            }
            is VrmPipelineOutcome.Failed -> {
                latestOnError(outcome.reason)
            }
        }
    }

    // 3. Frame-synchronized real 3D skeletal + blendshape + SpringBone render loop (paused offscreen).
    // Only transitions VrmLoadStage to Ready ("3D Active") AFTER a real non-zero-viewport SwapChain frame renders!
    LaunchedEffect(lifecycleOwner, holder) {
        val sceneHolder = holder ?: return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var lastNs = 0L
            var firstFrameReported = false
            val surfaceWaitStartMs = SystemClock.elapsedRealtime()
            var lastTelemetryEmitMs = 0L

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
                    explicitActionOverride = latestExplicitAction,
                    springChains = assetData.metadata.springChains,
                    devOverride = latestDevOverride,
                )
                latestOnMotionPose?.invoke(pose)
                val rendered = try {
                    sceneHolder.applyPoseAndRender(
                        pose = pose,
                        showFullBody = latestFullBody,
                        cameraOverride = latestCameraOverride,
                        lightingOverride = latestLightingOverride,
                        diagnosticMode = latestDiagnosticMode,
                        frameTimestampNs = frameNs,
                    )
                } catch (t: Throwable) {
                    val msg = t.message ?: "Filament frame render failed"
                    VrmDiagnosticLog.error("Stage=FRAME_RENDER: $msg", t)
                    latestOnRenderTelemetry?.invoke(sceneHolder.snapshotTelemetry(lastError = msg))
                    latestOnLoadProgress?.invoke(0f, VrmLoadStage.Failed)
                    latestOnError("Stage=FRAME_RENDER: $msg")
                    break
                }

                val nowMs = SystemClock.elapsedRealtime()
                if (rendered && !firstFrameReported) {
                    firstFrameReported = true
                    lastTelemetryEmitMs = nowMs
                    val snap = sceneHolder.snapshotTelemetry(lastError = null)
                    latestOnRenderTelemetry?.invoke(snap)
                    VrmDiagnosticLog.info(
                        "Stage=RENDER_READY: First 3D frame rendered for ${assetData.characterId} " +
                            "(viewport=${sceneHolder.viewportSummary()}, renderables=${snap.renderableEntityCount}, " +
                            "visible=${snap.visibleRenderableCount}, materials=${snap.materialCount}, textures=${snap.textureCount}, swapChain=true)",
                    )
                    latestOnLoadProgress?.invoke(1.0f, VrmLoadStage.Ready)
                } else if (!firstFrameReported) {
                    if (nowMs - lastTelemetryEmitMs >= 160L) {
                        lastTelemetryEmitMs = nowMs
                        latestOnRenderTelemetry?.invoke(sceneHolder.snapshotTelemetry(lastError = null))
                    }
                    val waitMs = nowMs - surfaceWaitStartMs
                    if (waitMs > VrmLoadPipeline.DEFAULT_SURFACE_READY_TIMEOUT_MS) {
                        val msg = "Stage=SWAPCHAIN_TIMEOUT: No 3D SwapChain frame after ${waitMs}ms " +
                            "(${sceneHolder.surfaceDiagnosticSummary()})"
                        VrmDiagnosticLog.error(msg)
                        latestOnRenderTelemetry?.invoke(sceneHolder.snapshotTelemetry(lastError = msg))
                        latestOnLoadProgress?.invoke(0f, VrmLoadStage.Failed)
                        latestOnError(msg)
                        break
                    }
                } else if (nowMs - lastTelemetryEmitMs >= 160L) {
                    lastTelemetryEmitMs = nowMs
                    latestOnRenderTelemetry?.invoke(sceneHolder.snapshotTelemetry(lastError = null))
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
    private val indirectLight: IndirectLight?,
    private val colorGrading: ColorGrading?,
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
    private val modelBounds: VrmModelBounds,
    private val assetRenderableCount: Int,
    private val materialCount: Int,
    private val textureCount: Int,
    private val originalCullingModes: Map<Int, Material.CullingMode>,
    private val debugGizmo: VrmDebugGizmo?,
    private val onSwapChainError: (String) -> Unit,
) {
    private var uiHelper: UiHelper? = null
    private var swapChain: SwapChain? = null
    private var attachedView: TextureView? = null
    private var layoutListener: AndroidUiView.OnLayoutChangeListener? = null
    private val scratchMat = FloatArray(16)
    private val worldScratch = FloatArray(16)
    private val morphWeightCache = HashMap<Int, FloatArray>()

    private var lastFullBodyFramed: Boolean? = null
    private var lastCameraOverride: VrmCameraOverride? = null
    private var lastLightingOverride: VrmLightingOverride? = null
    private var lastDiagnosticMode: Boolean = false
    private var lastViewportW: Int = 0
    private var lastViewportH: Int = 0
    private var exprBindings: Map<VrmExpression, List<VrmMorphBinding>> = emptyMap()

    // Live render telemetry tracking
    private var currentCamPose = VrmCameraFraming.computeAutoFrame(
        bounds = modelBounds,
        aspectRatio = 1f,
        showFullBody = true,
        cameraOverride = null,
    )
    private var currentModelWorldPos = rootRestTransform.translation
    private var currentModelWorldScale = rootRestTransform.scale
    private var currentRootYawDeg = 0f
    private var renderedFrameCount = 0L
    private var fpsWindowFrames = 0
    private var fpsWindowStartNs = 0L
    private var measuredFps = 0f
    private var lastVisibleRenderables = 0
    private var lastLocalRenderError: String? = null

    fun attachTextureView(tv: TextureView) {
        if (attachedView === tv) {
            syncViewportFromTextureViewIfNeeded(tv)
            return
        }
        attachedView?.let { detachTextureView(it) }
        attachedView = tv

        val helper = UiHelper(UiHelper.ContextErrorPolicy.DONT_CHECK).apply {
            setOpaque(false)
            renderCallback = object : UiHelper.RendererCallback {
                override fun onNativeWindowChanged(surface: Surface) {
                    runCatching {
                        swapChain?.let { engine.destroySwapChain(it) }
                        // CRITICAL: forward helper.swapChainFlags (CONFIG_TRANSPARENT) for TextureView compositing!
                        val flags = swapChainFlags
                        swapChain = engine.createSwapChain(surface, flags)
                        VrmDiagnosticLog.info(
                            "Filament SwapChain created (surfaceValid=${surface.isValid}, flags=0x${flags.toString(16)}, opaque=${isOpaque})",
                        )
                    }.onFailure { err ->
                        lastLocalRenderError = "EGL SwapChain creation failed: ${err.message}"
                        onSwapChainError(lastLocalRenderError!!)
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
                    updateViewportAndProjection(width, height, "onResized")
                }
            }
            if (tv.width > 0 && tv.height > 0) {
                setDesiredSize(tv.width, tv.height)
            }
            attachTo(tv)
        }
        uiHelper = helper

        // Backup layout listener guarantees non-zero Viewport + Camera projection even if TextureView
        // became available before UiHelper attached (when UiHelper fires onResized(0, 0)).
        val listener = AndroidUiView.OnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            val w = right - left
            val h = bottom - top
            if (w > 0 && h > 0) {
                if (helper.desiredWidth != w || helper.desiredHeight != h) {
                    helper.setDesiredSize(w, h)
                }
                updateViewportAndProjection(w, h, "onLayoutChange")
            }
        }
        tv.addOnLayoutChangeListener(listener)
        layoutListener = listener
        syncViewportFromTextureViewIfNeeded(tv)
    }

    fun detachTextureView(tv: TextureView) {
        if (attachedView !== tv) return
        layoutListener?.let { l -> runCatching { tv.removeOnLayoutChangeListener(l) } }
        layoutListener = null
        runCatching { uiHelper?.detach() }
        uiHelper = null
        attachedView = null
    }

    private fun syncViewportFromTextureViewIfNeeded(tv: TextureView) {
        val w = tv.width
        val h = tv.height
        if (w > 0 && h > 0 && (view.viewport.width != w || view.viewport.height != h)) {
            uiHelper?.let {
                if (it.desiredWidth != w || it.desiredHeight != h) {
                    it.setDesiredSize(w, h)
                }
            }
            updateViewportAndProjection(w, h, "syncTextureView")
        }
    }

    private fun updateViewportAndProjection(width: Int, height: Int, source: String) {
        if (width <= 0 || height <= 0) return
        if (view.viewport.width == width && view.viewport.height == height) return
        view.viewport = Viewport(0, 0, width, height)
        val aspect = width.toDouble() / height.toDouble()
        camera.setProjection(
            VrmCameraFraming.DEFAULT_FOV_DEG.toDouble(),
            aspect,
            VrmCameraFraming.DEFAULT_NEAR.toDouble(),
            VrmCameraFraming.DEFAULT_FAR.toDouble(),
            Camera.Fov.VERTICAL,
        )
        lastFullBodyFramed = null
        lastCameraOverride = null
        VrmDiagnosticLog.info("Filament viewport resized to ${width}x$height via $source (aspect=${"%.2f".format(Locale.US, aspect)})")
    }

    fun viewportSummary(): String = "${view.viewport.width}x${view.viewport.height}"

    fun surfaceDiagnosticSummary(): String =
        "hasSwapChain=${swapChain != null}, uiHelperReady=${uiHelper?.isReadyToRender == true}, " +
            "viewAttached=${attachedView != null}, textureAvailable=${attachedView?.isAvailable == true}, " +
            "viewport=${viewportSummary()}, sceneEntities=${scene.entityCount}, renderables=${scene.renderableCount}"

    fun snapshotTelemetry(lastError: String?): VrmRenderTelemetry = VrmRenderTelemetry(
        sceneEntityCount = scene.entityCount,
        renderableEntityCount = scene.renderableCount,
        visibleRenderableCount = lastVisibleRenderables,
        assetRenderableCount = assetRenderableCount,
        materialCount = materialCount,
        textureCount = textureCount,
        morphNodeCount = morphNodeEntities.size,
        modelBounds = modelBounds,
        cameraPosition = currentCamPose.eye,
        cameraTarget = currentCamPose.target,
        cameraFovDeg = currentCamPose.fovDeg,
        cameraNear = currentCamPose.nearPlane,
        cameraFar = currentCamPose.farPlane,
        modelWorldPosition = currentModelWorldPos,
        modelWorldScale = currentModelWorldScale,
        modelRootYawDeg = currentRootYawDeg,
        viewportWidth = view.viewport.width,
        viewportHeight = view.viewport.height,
        hasSwapChain = swapChain != null,
        uiHelperReady = uiHelper?.isReadyToRender == true,
        blendModeLabel = view.blendMode.name,
        diagnosticModeActive = lastDiagnosticMode,
        frameCount = renderedFrameCount,
        fps = measuredFps,
        lastRenderError = lastError ?: lastLocalRenderError,
    )

    fun applyPoseAndRender(
        pose: VrmHumanoidPose,
        showFullBody: Boolean,
        cameraOverride: VrmCameraOverride?,
        lightingOverride: VrmLightingOverride?,
        diagnosticMode: Boolean,
        frameTimestampNs: Long,
    ): Boolean {
        attachedView?.let { syncViewportFromTextureViewIfNeeded(it) }
        val vp = view.viewport
        val viewportValid = vp.width > 0 && vp.height > 0

        // 1. Toggle developer-only Diagnostic Mode (bounding-box wireframe + RGB axes + solid opaque studio isolation).
        if (diagnosticMode != lastDiagnosticMode) {
            lastDiagnosticMode = diagnosticMode
            applyDiagnosticModeState(diagnosticMode, lightingOverride)
        }

        // 2. Auto-frame camera smoothly based on true model bounding box & viewport aspect ratio.
        val aspect = if (viewportValid) vp.width.toFloat() / vp.height.toFloat() else 1.0f
        val viewportChanged = vp.width != lastViewportW || vp.height != lastViewportH
        if (viewportChanged && viewportValid) {
            lastViewportW = vp.width
            lastViewportH = vp.height
        }
        if (cameraOverride != null) {
            if (cameraOverride != lastCameraOverride || viewportChanged) {
                frameCamera(aspect = aspect, showFullBody = showFullBody, cameraOverride = cameraOverride)
                lastCameraOverride = cameraOverride
                lastFullBodyFramed = null
            }
        } else if (lastFullBodyFramed != showFullBody || lastCameraOverride != null || viewportChanged) {
            lastCameraOverride = null
            frameCamera(aspect = aspect, showFullBody = showFullBody, cameraOverride = null)
            lastFullBodyFramed = showFullBody
        }

        // 3. Update lighting live if changed in Developer Avatar Test Mode (unless diagnostic test light active).
        if (!diagnosticMode && lightingOverride != null && lightingOverride != lastLightingOverride) {
            applyLightingOverride(lightingOverride)
            lastLightingOverride = lightingOverride
        }

        // 4. Batched skeletal & SpringBone TransformManager transaction + MANDATORY Animator.updateBoneMatrices()!
        val tm = engine.transformManager
        val rm = engine.renderableManager
        tm.openLocalTransformTransaction()
        try {
            val baseYaw = if (facesNegativeZ) 180f else 0f
            val effectiveYawDeg = baseYaw + pose.rootYawDeg
            currentRootYawDeg = effectiveYawDeg
            val rootYaw = Quat.fromEulerDeg(0f, effectiveYawDeg, 0f)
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
        } finally {
            tm.commitLocalTransformTransaction()
        }

        // CRITICAL: Upload updated skeletal joint matrices to GPU skinning buffers for all 3 meshes!
        asset.instance?.animator?.updateBoneMatrices()

        val rootInst = tm.getInstance(rootEntity)
        if (rootInst != 0) {
            tm.getWorldTransform(rootInst, worldScratch)
            currentModelWorldPos = Mat4.translationOf(worldScratch)
            currentModelWorldScale = Mat4.scaleOf(worldScratch)
        }

        // 5. Apply facial blendshape weights (visemes `aa`/`ih`/`ou`/`ee`/`oh`, emotions, blinks, gaze).
        applyMorphWeights(pose, rm)

        // 6. Strict readiness gate: SwapChain + UiHelper + non-zero Viewport + active renderables!
        val sc = swapChain ?: return false
        val helper = uiHelper ?: return false
        if (!helper.isReadyToRender || !viewportValid || scene.renderableCount <= 0) return false

        if (renderer.beginFrame(sc, frameTimestampNs)) {
            renderer.render(view)
            renderer.endFrame()
            renderedFrameCount++
            lastVisibleRenderables = runCatching { view.visibleRenderableCount }.getOrDefault(scene.renderableCount)
            fpsWindowFrames++
            if (fpsWindowStartNs == 0L) {
                fpsWindowStartNs = frameTimestampNs
            } else {
                val elapsedSec = (frameTimestampNs - fpsWindowStartNs) / 1_000_000_000f
                if (elapsedSec >= 0.5f) {
                    measuredFps = fpsWindowFrames / elapsedSec
                    fpsWindowFrames = 0
                    fpsWindowStartNs = frameTimestampNs
                }
            }
            return true
        }
        return false
    }

    private fun applyDiagnosticModeState(
        enabled: Boolean,
        lightingOverride: VrmLightingOverride?,
    ) {
        debugGizmo?.setVisible(scene, enabled)
        if (enabled) {
            view.blendMode = View.BlendMode.OPAQUE
            renderer.clearOptions = renderer.clearOptions.apply {
                clear = true
                discard = false
                clearColor = doubleArrayOf(0.08, 0.11, 0.16, 1.0)
            }
            applySimpleDiagnosticLighting()
            asset.instance?.materialInstances?.forEach { mi ->
                runCatching { mi.setCullingMode(Material.CullingMode.NONE) }
            }
            VrmDiagnosticLog.info(
                "Stage=DIAGNOSTIC_MODE: ON (bbox=${modelBounds.formatSummary()}, axisGizmo=true, blendMode=OPAQUE, testLighting=bright)",
            )
        } else {
            view.blendMode = View.BlendMode.TRANSLUCENT
            renderer.clearOptions = renderer.clearOptions.apply {
                clear = true
                discard = false
                clearColor = doubleArrayOf(0.0, 0.0, 0.0, 0.0)
            }
            applyLightingOverride(lightingOverride ?: VrmLightingOverride())
            lastLightingOverride = lightingOverride
            asset.instance?.materialInstances?.forEachIndexed { idx, mi ->
                val orig = originalCullingModes[idx] ?: Material.CullingMode.BACK
                runCatching { mi.setCullingMode(orig) }
            }
            VrmDiagnosticLog.info("Stage=DIAGNOSTIC_MODE: OFF (restored blendMode=TRANSLUCENT & studio lighting)")
        }
    }

    private fun applySimpleDiagnosticLighting() {
        val lm = engine.lightManager
        lm.getInstance(keyLightEntity).takeIf { it != 0 }?.let { inst ->
            lm.setColor(inst, 1.0f, 1.0f, 1.0f)
            lm.setIntensity(inst, 145_000f)
            lm.setDirection(inst, 0.25f, -0.45f, -0.85f)
            lm.setShadowCaster(inst, false)
        }
        lm.getInstance(fillLightEntity).takeIf { it != 0 }?.let { inst ->
            lm.setColor(inst, 0.95f, 0.97f, 1.0f)
            lm.setIntensity(inst, 95_000f)
            lm.setDirection(inst, -0.55f, -0.25f, -0.78f)
        }
        lm.getInstance(rimLightEntity).takeIf { it != 0 }?.let { inst ->
            lm.setColor(inst, 1.0f, 1.0f, 1.0f)
            lm.setIntensity(inst, 85_000f)
            lm.setDirection(inst, 0.0f, 0.30f, 0.95f)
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

    private fun frameCamera(
        aspect: Float,
        showFullBody: Boolean,
        cameraOverride: VrmCameraOverride?,
    ) {
        val camPose = VrmCameraFraming.computeAutoFrame(
            bounds = modelBounds,
            aspectRatio = aspect,
            showFullBody = showFullBody,
            cameraOverride = cameraOverride,
        )
        currentCamPose = camPose
        camera.lookAt(
            camPose.eye.x.toDouble(),
            camPose.eye.y.toDouble(),
            camPose.eye.z.toDouble(),
            camPose.target.x.toDouble(),
            camPose.target.y.toDouble(),
            camPose.target.z.toDouble(),
            0.0,
            1.0,
            0.0,
        )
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
        attachedView?.let { detachTextureView(it) }
        runCatching { uiHelper?.detach() }
        uiHelper = null
        runCatching { swapChain?.let { engine.destroySwapChain(it) } }
        swapChain = null
        runCatching { debugGizmo?.destroy(engine, scene) }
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
        runCatching { colorGrading?.let { engine.destroyColorGrading(it) } }
        runCatching { indirectLight?.let { engine.destroyIndirectLight(it) } }
        runCatching { engine.destroyScene(scene) }
        runCatching { engine.destroy() }
    }

    companion object {
        fun createSession(
            data: VrmAssetResolution.Available,
            lowMemoryDevice: Boolean,
            onSwapChainError: (String) -> Unit,
        ): VrmNativeSession = object : VrmNativeSession {
            private val sessionStartMs = SystemClock.elapsedRealtime()
            private var gltfCreateMs = 0L
            private var gpuStartMs = 0L
            private var resourceUploadMs = 0L

            private var engine: Engine? = null
            private var renderer: Renderer? = null
            private var scene: Scene? = null
            private var view: View? = null
            private var camera: Camera? = null
            private var cameraEntity = 0
            private val lightEntities = mutableListOf<Int>()
            private var indirectLight: IndirectLight? = null
            private var colorGrading: ColorGrading? = null
            private var materialProvider: UbershaderProvider? = null
            private var assetLoader: AssetLoader? = null
            private var resourceLoader: ResourceLoader? = null
            private var asset: FilamentAsset? = null
            private var handedOff = false

            override fun initAndCreateAsset(directBuf: ByteBuffer, sourceLabel: String) {
                FilamentNativeRuntime.ensureLoaded()
                val eng = Engine.create().also { engine = it }
                renderer = eng.createRenderer().apply {
                    clearOptions = clearOptions.apply {
                        clear = true
                        discard = false
                        clearColor = doubleArrayOf(0.0, 0.0, 0.0, 0.0)
                    }
                }
                val scn = eng.createScene().also { scene = it }
                // Vivid anime ColorGrading: sharpens mouth/nose linework & lifts outfit colors without washing out skin tones.
                val cg = if (!lowMemoryDevice) {
                    runCatching {
                        ColorGrading.Builder()
                            .toneMapper(ToneMapper.Generic(1.06f, 0.18f, 0.19f, 1.38f))
                            .contrast(1.15f)
                            .saturation(1.22f)
                            .vibrance(1.14f)
                            .exposure(-0.04f)
                            .build(eng)
                    }.getOrNull()
                } else {
                    null
                }.also { colorGrading = it }
                // Soft 3-band spherical harmonic studio ambience for richer face/nose/chin bounce on PBR & mixed assets.
                val ibl = runCatching {
                    val sh = floatArrayOf(
                        0.46f, 0.45f, 0.50f,  // L00 soft neutral-lavender studio ambient
                        0.08f, 0.07f, 0.09f,  // L1-1 gentle ground/sky gradient
                        0.12f, 0.11f, 0.14f,  // L10 upper key bounce
                        0.14f, 0.12f, 0.13f,  // L11 warm front fill for nose & mouth readability
                        0.0f, 0.0f, 0.0f,
                        0.0f, 0.0f, 0.0f,
                        0.0f, 0.0f, 0.0f,
                        0.0f, 0.0f, 0.0f,
                        0.0f, 0.0f, 0.0f,
                    )
                    IndirectLight.Builder()
                        .irradiance(3, sh)
                        .intensity(24_000f)
                        .build(eng)
                }.getOrNull().also { indirectLight = it }
                if (ibl != null) scn.indirectLight = ibl
                val vw = eng.createView().apply {
                    this.scene = scn
                    blendMode = View.BlendMode.TRANSLUCENT
                    setVisibleLayers(0xFF, 0xFF)
                    setPostProcessingEnabled(!lowMemoryDevice)
                    if (cg != null) this.colorGrading = cg
                    antiAliasing = if (lowMemoryDevice) View.AntiAliasing.NONE else View.AntiAliasing.FXAA
                }.also { view = it }

                cameraEntity = EntityManager.get().create()
                val cam = eng.createCamera(cameraEntity).apply {
                    setProjection(
                        VrmCameraFraming.DEFAULT_FOV_DEG.toDouble(),
                        1.0,
                        VrmCameraFraming.DEFAULT_NEAR.toDouble(),
                        VrmCameraFraming.DEFAULT_FAR.toDouble(),
                        Camera.Fov.VERTICAL,
                    )
                }.also { camera = it }
                vw.camera = cam

                lightEntities += createDirectionalLight(
                    engine = eng,
                    scene = scn,
                    intensity = 95_000f,
                    dir = floatArrayOf(0.35f, -0.55f, -0.75f),
                    r = 1.0f,
                    g = 0.96f,
                    b = 0.92f,
                    castShadows = !lowMemoryDevice,
                )
                lightEntities += createDirectionalLight(
                    engine = eng,
                    scene = scn,
                    intensity = 42_000f,
                    dir = floatArrayOf(-0.65f, -0.20f, -0.60f),
                    r = 0.80f,
                    g = 0.88f,
                    b = 1.0f,
                    castShadows = false,
                )
                lightEntities += createDirectionalLight(
                    engine = eng,
                    scene = scn,
                    intensity = 38_000f,
                    dir = floatArrayOf(0.0f, 0.35f, 0.90f),
                    r = 0.94f,
                    g = 0.86f,
                    b = 1.0f,
                    castShadows = false,
                )

                val matProvider = UbershaderProvider(eng).also { materialProvider = it }
                val aLoader = AssetLoader(eng, matProvider, EntityManager.get()).also { assetLoader = it }

                val gltfT0 = SystemClock.elapsedRealtime()
                directBuf.rewind()
                val parsedAsset = aLoader.createAsset(directBuf)
                    ?: throw IllegalStateException(
                        "Stage=GLTF_PARSE: Filament gltfio could not parse $sourceLabel (pos=${directBuf.position()}, limit=${directBuf.limit()}, remaining=${directBuf.remaining()})",
                    )
                asset = parsedAsset
                gltfCreateMs = SystemClock.elapsedRealtime() - gltfT0
            }

            override fun beginAsyncResourceUpload(): Boolean {
                val eng = engine ?: return false
                val parsedAsset = asset ?: return false
                gpuStartMs = SystemClock.elapsedRealtime()
                val rLoader = ResourceLoader(eng).also { resourceLoader = it }
                return rLoader.asyncBeginLoad(parsedAsset)
            }

            override fun stepAsyncResourceUpload(): Float {
                val rLoader = resourceLoader ?: return 0f
                rLoader.asyncUpdateLoad()
                val prog = rLoader.asyncGetLoadProgress()
                if (prog >= 1.0f && resourceUploadMs == 0L && gpuStartMs > 0L) {
                    resourceUploadMs = SystemClock.elapsedRealtime() - gpuStartMs
                }
                return prog
            }

            override fun cancelAsyncResourceUpload() {
                runCatching { resourceLoader?.asyncCancelLoad() }
            }

            override fun finalizeAssetScene(
                context: Context?,
                ioStreamMs: Long,
            ): VrmPipelineSceneResult {
                val eng = requireNotNull(engine)
                val ren = requireNotNull(renderer)
                val scn = requireNotNull(scene)
                val vw = requireNotNull(view)
                val cam = requireNotNull(camera)
                val matProvider = requireNotNull(materialProvider)
                val aLoader = requireNotNull(assetLoader)
                val rLoader = requireNotNull(resourceLoader)
                val parsedAsset = requireNotNull(asset)

                if (resourceUploadMs == 0L && gpuStartMs > 0L) {
                    resourceUploadMs = SystemClock.elapsedRealtime() - gpuStartMs
                }

                // Only release source GLB buffer AFTER async ResourceLoader finished decoding textures!
                parsedAsset.releaseSourceData()
                scn.addEntities(parsedAsset.entities)
                parsedAsset.instance?.animator?.updateBoneMatrices()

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

                // Audit all renderables (primitives, attributes, visibility layer mask, culling) & collect fallback AABB.
                val renderables = parsedAsset.renderableEntities
                var validMeshCount = 0
                var totalPrimitiveCount = 0
                var unionMinX = Float.POSITIVE_INFINITY
                var unionMinY = Float.POSITIVE_INFINITY
                var unionMinZ = Float.POSITIVE_INFINITY
                var unionMaxX = Float.NEGATIVE_INFINITY
                var unionMaxY = Float.NEGATIVE_INFINITY
                var unionMaxZ = Float.NEGATIVE_INFINITY
                val tempBox = Box()
                renderables.forEach { entity ->
                    val inst = rm.getInstance(entity)
                    if (inst == 0) return@forEach
                    val primCount = rm.getPrimitiveCount(inst)
                    val attrs = if (primCount > 0) rm.getEnabledAttributesAt(inst, 0) else emptySet()
                    if (primCount > 0 && VertexBuffer.VertexAttribute.POSITION in attrs) {
                        validMeshCount++
                        totalPrimitiveCount += primCount
                    }
                    rm.setLayerMask(inst, 0xFF, 0x01)
                    // Skinned meshes deform significantly away from static rest bounds -> prevent false frustum culling.
                    rm.setCulling(inst, false)
                    rm.getAxisAlignedBoundingBox(inst, tempBox)
                    val bc = tempBox.center
                    val be = tempBox.halfExtent
                    if (be[0].isFinite() && be[1].isFinite() && be[2].isFinite()) {
                        unionMinX = min(unionMinX, bc[0] - be[0])
                        unionMinY = min(unionMinY, bc[1] - be[1])
                        unionMinZ = min(unionMinZ, bc[2] - be[2])
                        unionMaxX = max(unionMaxX, bc[0] + be[0])
                        unionMaxY = max(unionMaxY, bc[1] + be[1])
                        unionMaxZ = max(unionMaxZ, bc[2] + be[2])
                    }
                }

                // Audit material instances and cache original culling modes so Diagnostic Mode can safely toggle NONE/restore.
                val matInstances = parsedAsset.instance?.materialInstances.orEmpty()
                val origCulling = HashMap<Int, Material.CullingMode>(matInstances.size)
                matInstances.forEachIndexed { idx, mi ->
                    origCulling[idx] = runCatching { mi.cullingMode }.getOrDefault(Material.CullingMode.BACK)
                }

                val rootEntity = parsedAsset.root
                val rootRest = captureRest(rootEntity) ?: JointRestTransform(rootEntity, Vec3.ZERO, Quat.IDENTITY, Vec3(1f, 1f, 1f))
                val assetBox = parsedAsset.boundingBox
                val assetBounds = VrmModelBounds(
                    min = Vec3(
                        assetBox.center[0] - assetBox.halfExtent[0],
                        assetBox.center[1] - assetBox.halfExtent[1],
                        assetBox.center[2] - assetBox.halfExtent[2],
                    ),
                    max = Vec3(
                        assetBox.center[0] + assetBox.halfExtent[0],
                        assetBox.center[1] + assetBox.halfExtent[1],
                        assetBox.center[2] + assetBox.halfExtent[2],
                    ),
                )
                val unionBounds = if (unionMinX.isFinite() && unionMaxX > unionMinX) {
                    VrmModelBounds(
                        min = Vec3(unionMinX, unionMinY, unionMinZ),
                        max = Vec3(unionMaxX, unionMaxY, unionMaxZ),
                    )
                } else {
                    null
                }
                val resolvedBounds = when {
                    assetBounds.isValid() -> assetBounds
                    unionBounds != null && unionBounds.isValid() -> unionBounds
                    else -> VrmModelBounds.fallbackFromHeight(data.heightMeters)
                }

                val matCount = if (matInstances.isNotEmpty()) matInstances.size else data.metadata.materialCount
                val texCount = data.metadata.textureCount.takeIf { it > 0 } ?: parsedAsset.resourceUris.size
                VrmDiagnosticLog.info(
                    "Stage=RENDER_AUDIT: sceneEntities=${scn.entityCount}, sceneRenderables=${scn.renderableCount}, " +
                        "validMeshes=$validMeshCount/${renderables.size}, prims=$totalPrimitiveCount, " +
                        "materials=$matCount, textures=$texCount, bounds=${resolvedBounds.formatSummary()}",
                )

                val gizmo = VrmDebugGizmo.createOrNull(eng, matProvider, resolvedBounds)

                val holder = FilamentSceneHolder(
                    engine = eng,
                    renderer = ren,
                    scene = scn,
                    view = vw,
                    camera = cam,
                    cameraEntity = cameraEntity,
                    keyLightEntity = lightEntities[0],
                    fillLightEntity = lightEntities[1],
                    rimLightEntity = lightEntities[2],
                    indirectLight = indirectLight,
                    colorGrading = colorGrading,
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
                    modelBounds = resolvedBounds,
                    assetRenderableCount = validMeshCount,
                    materialCount = matCount,
                    textureCount = texCount,
                    originalCullingModes = origCulling,
                    debugGizmo = gizmo,
                    onSwapChainError = onSwapChainError,
                ).also {
                    it.exprBindings = data.metadata.expressionBindings
                }
                handedOff = true

                val totalLoadMs = SystemClock.elapsedRealtime() - sessionStartMs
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
                    boundingHeightMeters = resolvedBounds.height,
                    ioStreamMs = ioStreamMs,
                    gltfCreateMs = gltfCreateMs,
                    resourceUploadMs = resourceUploadMs,
                    totalLoadMs = totalLoadMs,
                    memoryAfterLoad = VrmMemorySnapshot.capture(context),
                )
                return VrmPipelineSceneResult(sceneHandle = holder, stats = stats)
            }

            override fun destroy() {
                if (handedOff) return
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
                runCatching { colorGrading?.let { engine?.destroyColorGrading(it) } }
                runCatching { indirectLight?.let { engine?.destroyIndirectLight(it) } }
                runCatching { scene?.let { engine?.destroyScene(it) } }
                runCatching { engine?.destroy() }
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
