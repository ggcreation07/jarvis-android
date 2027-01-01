package app.shilex.android.ui.vrm

import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Pipeline stage emitted while validating and uploading a 3D VRM/GLB asset to Filament. */
enum class VrmLoadStage(val label: String) {
    Idle("Idle"),
    ValidatingHeader("Validating VRM header"),
    StreamingAsset("Streaming VRM buffer"),
    ParsingGltf("Parsing glTF asset"),
    UploadingGpuResources("Uploading textures & meshes"),
    InitializingSurface("Initializing 3D surface"),
    Ready("3D Active"),
    Fallback2D("2D Fallback Active"),
    Failed("Render Error"),
}

/** Structured runtime watchdog snapshot captured during VRM streaming, parsing, GPU upload, and surface init. */
data class VrmLoadDiagnosticSnapshot(
    val characterId: String,
    val stage: VrmLoadStage,
    val lastMilestone: String,
    val elapsedMs: Long,
    val bytesProcessed: Long = 0L,
    val expectedBytes: Long = 0L,
    val bufferPosition: Int = 0,
    val bufferLimit: Int = 0,
    val bufferCapacity: Int = 0,
    val gpuUploadProgress: Float = 0f,
    val coroutineActive: Boolean = true,
    val hasSwapChain: Boolean = false,
    val firstFrameRendered: Boolean = false,
) {
    fun formatSummary(): String =
        "stage=${stage.name}, milestone=$lastMilestone, elapsed=${elapsedMs}ms, " +
            "bytes=$bytesProcessed/$expectedBytes, buf=$bufferPosition/$bufferLimit/$bufferCapacity, " +
            "gpu=${(gpuUploadProgress * 100f).toInt()}%, active=$coroutineActive, " +
            "swapChain=$hasSwapChain, firstFrame=$firstFrameRendered"
}

/** Framing presets for the Developer Avatar Test Mode camera. */
enum class VrmCameraPreset(
    val label: String,
    val pitchDeg: Float,
    val yawDeg: Float,
    val zoom: Float,
    val showFullBody: Boolean,
    val focusHeightFraction: Float,
) {
    FullBody("Full Body", pitchDeg = 4f, yawDeg = 0f, zoom = 1.0f, showFullBody = true, focusHeightFraction = 0.50f),
    Portrait("Portrait", pitchDeg = 2f, yawDeg = 0f, zoom = 1.0f, showFullBody = false, focusHeightFraction = 0.81f),
    FaceCloseUp("Face", pitchDeg = 0f, yawDeg = 0f, zoom = 1.75f, showFullBody = false, focusHeightFraction = 0.87f),
    HandsDetail("Hands", pitchDeg = 10f, yawDeg = 18f, zoom = 1.45f, showFullBody = false, focusHeightFraction = 0.72f),
    BackView("Back 180°", pitchDeg = 5f, yawDeg = 180f, zoom = 1.0f, showFullBody = true, focusHeightFraction = 0.50f),
}

/** Real-time camera override applied in Developer Avatar Test Mode. */
data class VrmCameraOverride(
    val preset: VrmCameraPreset = VrmCameraPreset.FullBody,
    val orbitYawDeg: Float = 0f,
    val orbitPitchDeg: Float = 4f,
    val zoomMultiplier: Float = 1.0f,
)

/** Studio lighting preset for testing VRM/MToon unlit & PBR surface response. */
enum class VrmLightingPreset(
    val label: String,
    val keyRgb: FloatArray,
    val fillRgb: FloatArray,
    val rimRgb: FloatArray,
    val keyDir: FloatArray,
) {
    StudioNeutral(
        label = "Studio",
        keyRgb = floatArrayOf(1.0f, 0.96f, 0.92f),
        fillRgb = floatArrayOf(0.80f, 0.88f, 1.0f),
        rimRgb = floatArrayOf(0.94f, 0.86f, 1.0f),
        keyDir = floatArrayOf(0.35f, -0.55f, -0.75f),
    ),
    WarmGolden(
        label = "Golden",
        keyRgb = floatArrayOf(1.0f, 0.85f, 0.65f),
        fillRgb = floatArrayOf(0.92f, 0.80f, 0.74f),
        rimRgb = floatArrayOf(1.0f, 0.90f, 0.60f),
        keyDir = floatArrayOf(0.55f, -0.40f, -0.72f),
    ),
    CyberCool(
        label = "Cyber",
        keyRgb = floatArrayOf(0.76f, 0.92f, 1.0f),
        fillRgb = floatArrayOf(0.65f, 0.70f, 1.0f),
        rimRgb = floatArrayOf(0.95f, 0.48f, 1.0f),
        keyDir = floatArrayOf(-0.42f, -0.48f, -0.76f),
    ),
    RimBacklit(
        label = "Rim",
        keyRgb = floatArrayOf(0.86f, 0.90f, 0.98f),
        fillRgb = floatArrayOf(0.58f, 0.66f, 0.84f),
        rimRgb = floatArrayOf(0.90f, 1.0f, 0.95f),
        keyDir = floatArrayOf(0.20f, -0.35f, 0.90f),
    ),
}

/** Lighting parameters configurable live in Developer Avatar Test Mode. */
data class VrmLightingOverride(
    val preset: VrmLightingPreset = VrmLightingPreset.StudioNeutral,
    val intensityMultiplier: Float = 1.0f,
    val shadowsEnabled: Boolean = true,
)

/** Optional developer-lab motion, expression, finger, spring, and bone-inspection overrides. */
data class VrmDevTestOverride(
    val actionOverride: VrmActionMode? = null,
    val simulatedSpeechActive: Boolean = false,
    val simulatedSpeechLevel: Float = 0.72f,
    val forcedViseme: VrmExpression? = null,
    val forcedExpression: VrmExpression? = null,
    val forcedExpressionWeight: Float = 1.0f,
    val forceBlink: Boolean = false,
    val forceBlinkLeft: Boolean = false,
    val forceBlinkRight: Boolean = false,
    val gazeYawDeg: Float = 0f,
    val gazePitchDeg: Float = 0f,
    val springPhysicsEnabled: Boolean = true,
    val springImpulseSerial: Int = 0,
    val leftFingerPoseOverride: FingerPose? = null,
    val rightFingerPoseOverride: FingerPose? = null,
    val inspectBone: VrmBone? = null,
    val inspectBoneDeg: Float = 0f,
)

/** Captured JVM, native heap, and system RAM snapshot during VRM validation/loading. */
data class VrmMemorySnapshot(
    val jvmUsedMb: Float,
    val jvmMaxMb: Float,
    val nativeAllocatedMb: Float,
    val deviceAvailMb: Long,
    val deviceTotalMb: Long,
    val isLowMemorySystem: Boolean,
    val isLowRamDevice: Boolean,
) {
    fun formatSummary(): String =
        "JVM %.1f/%.0f MB · Native %.1f MB · Free RAM %d/%d MB%s".format(
            Locale.US,
            jvmUsedMb,
            jvmMaxMb,
            nativeAllocatedMb,
            deviceAvailMb,
            deviceTotalMb,
            if (isLowRamDevice || isLowMemorySystem) " [LOW-MEM]" else "",
        )

    companion object {
        fun capture(context: Context?): VrmMemorySnapshot {
            val rt = Runtime.getRuntime()
            val jvmUsedMb = (rt.totalMemory() - rt.freeMemory()) / (1024f * 1024f)
            val jvmMaxMb = rt.maxMemory() / (1024f * 1024f)
            val nativeAllocatedMb = runCatching {
                Debug.getNativeHeapAllocatedSize() / (1024f * 1024f)
            }.getOrDefault(0f)

            var availMb = 0L
            var totalMb = 0L
            var lowMem = false
            var lowRam = false
            if (context != null) {
                runCatching {
                    val am = context.getSystemService(ActivityManager::class.java)
                    if (am != null) {
                        val mi = ActivityManager.MemoryInfo()
                        am.getMemoryInfo(mi)
                        availMb = mi.availMem / (1024L * 1024L)
                        totalMb = mi.totalMem / (1024L * 1024L)
                        lowMem = mi.lowMemory
                        lowRam = am.isLowRamDevice
                    }
                }
            }
            return VrmMemorySnapshot(
                jvmUsedMb = jvmUsedMb,
                jvmMaxMb = jvmMaxMb,
                nativeAllocatedMb = nativeAllocatedMb,
                deviceAvailMb = availMb,
                deviceTotalMb = totalMb,
                isLowMemorySystem = lowMem,
                isLowRamDevice = lowRam,
            )
        }
    }
}

/** Memory safety decision before allocating a multi-megabyte native direct ByteBuffer for Filament. */
data class VrmMemoryBudgetResult(
    val allowed: Boolean,
    val reason: String? = null,
    val snapshot: VrmMemorySnapshot,
)

object VrmMemoryGuard {
    /** Evaluates whether loading [assetByteSize] into native GL/gltfio memory is safe right now. */
    fun checkLoadBudget(
        snapshot: VrmMemorySnapshot,
        assetByteSize: Long,
        forceLowMemoryFallback: Boolean = false,
    ): VrmMemoryBudgetResult {
        if (forceLowMemoryFallback) {
            return VrmMemoryBudgetResult(
                allowed = false,
                reason = "Low-memory simulation active; switching gracefully to 2D fallback",
                snapshot = snapshot,
            )
        }
        val assetMb = (assetByteSize / (1024L * 1024L)).coerceAtLeast(1L)
        if (snapshot.isLowMemorySystem) {
            return VrmMemoryBudgetResult(
                allowed = false,
                reason = "System reported lowMemory=true (${snapshot.deviceAvailMb} MB free); using 2D fallback for $assetMb MB VRM",
                snapshot = snapshot,
            )
        }
        // Require at least ~3x asset size (direct buffer + gltfio parse + GPU textures) or >=160 MB on large assets.
        val minRequiredAvailMb = if (assetMb >= 25L) maxOf(160L, assetMb * 3L) else 96L
        if (snapshot.deviceAvailMb > 0L && snapshot.deviceAvailMb < minRequiredAvailMb) {
            return VrmMemoryBudgetResult(
                allowed = false,
                reason = "Available RAM (${snapshot.deviceAvailMb} MB) below ${minRequiredAvailMb} MB budget for $assetMb MB 3D VRM",
                snapshot = snapshot,
            )
        }
        if (snapshot.isLowRamDevice && assetMb >= 30L) {
            return VrmMemoryBudgetResult(
                allowed = false,
                reason = "Android Go/Low-RAM device cannot safely hold $assetMb MB 3D VRM textures; using 2D fallback",
                snapshot = snapshot,
            )
        }
        return VrmMemoryBudgetResult(allowed = true, snapshot = snapshot)
    }
}

/** Real-time runtime telemetry reported after Filament binds entities in the loaded `FilamentAsset`. */
data class VrmSceneRuntimeStats(
    val characterId: String,
    val sourceLabel: String,
    val fileSizeMb: Float,
    val formatLabel: String,
    val mappedBones: Int,
    val boundFilamentBones: Int,
    val boundFingerBones: Int,
    val unboundBoneNames: List<String>,
    val springChainCount: Int,
    val totalSpringJoints: Int,
    val boundSpringJoints: Int,
    val morphEntityCount: Int,
    val maxMorphTargetCount: Int,
    val boundingHeightMeters: Float,
    val ioStreamMs: Long,
    val gltfCreateMs: Long,
    val resourceUploadMs: Long,
    val totalLoadMs: Long,
    val memoryAfterLoad: VrmMemorySnapshot,
)

/** Axis-aligned 3D bounding box computed from the loaded Filament asset in world meters. */
data class VrmModelBounds(
    val min: Vec3,
    val max: Vec3,
) {
    val center: Vec3
        get() = Vec3(
            (min.x + max.x) * 0.5f,
            (min.y + max.y) * 0.5f,
            (min.z + max.z) * 0.5f,
        )

    val size: Vec3
        get() = Vec3(
            (max.x - min.x).coerceAtLeast(0f),
            (max.y - min.y).coerceAtLeast(0f),
            (max.z - min.z).coerceAtLeast(0f),
        )

    val width: Float get() = size.x
    val height: Float get() = size.y
    val depth: Float get() = size.z

    fun isValid(): Boolean =
        width.isFinite() && height.isFinite() && depth.isFinite() &&
            height > 0.1f && (width > 0.05f || depth > 0.05f)

    fun formatSummary(): String =
        "min(%.2f,%.2f,%.2f)..max(%.2f,%.2f,%.2f) · size=%.2f×%.2f×%.2fm".format(
            Locale.US,
            min.x,
            min.y,
            min.z,
            max.x,
            max.y,
            max.z,
            width,
            height,
            depth,
        )

    companion object {
        fun fallbackFromHeight(heightMeters: Float): VrmModelBounds {
            val h = heightMeters.coerceIn(0.8f, 2.6f)
            return VrmModelBounds(
                min = Vec3(-0.45f, 0f, -0.25f),
                max = Vec3(0.45f, h, 0.25f),
            )
        }
    }
}

/** Computed camera pose (`eye`, `target`, projection planes) returned by [VrmCameraFraming]. */
data class VrmCameraPose(
    val eye: Vec3,
    val target: Vec3,
    val fovDeg: Float,
    val nearPlane: Float,
    val farPlane: Float,
)

/**
 * Pure JVM auto-framing solver guaranteeing Mina's full bounding box sits cleanly inside the active
 * Filament camera frustum across `FullBody`, `Portrait`, `FaceCloseUp`, `HandsDetail`, `BackView`,
 * and live orbit/zoom gestures, regardless of viewport aspect ratio.
 */
object VrmCameraFraming {
    const val DEFAULT_FOV_DEG = 28.0f
    const val DEFAULT_NEAR = 0.12f
    const val DEFAULT_FAR = 50.0f

    fun computeAutoFrame(
        bounds: VrmModelBounds,
        aspectRatio: Float,
        showFullBody: Boolean,
        cameraOverride: VrmCameraOverride?,
    ): VrmCameraPose {
        val safeAspect = aspectRatio.coerceIn(0.35f, 3.0f)
        val c = bounds.center
        val h = bounds.height.coerceIn(0.8f, 2.6f)
        val w = bounds.width.coerceIn(0.3f, 2.2f)
        val d = bounds.depth.coerceIn(0.2f, 2.2f)
        val halfFovRad = Math.toRadians(DEFAULT_FOV_DEG.toDouble() * 0.5)
        val tanHalfV = kotlin.math.tan(halfFovRad).toFloat().coerceAtLeast(0.05f)
        val tanHalfH = (tanHalfV * safeAspect).coerceAtLeast(0.05f)

        val preset = cameraOverride?.preset
            ?: if (showFullBody) VrmCameraPreset.FullBody else VrmCameraPreset.Portrait
        val effectiveFullBody = cameraOverride?.preset?.showFullBody ?: showFullBody

        // Ensure full bounding box fits both vertically (76% fill) and horizontally (72% fill) for Full Body.
        val fullVertDist = (h * 0.5f) / (0.76f * tanHalfV)
        val fullHorizDist = (kotlin.math.max(w, d) * 0.5f) / (0.72f * tanHalfH)
        val baseFullDist = kotlin.math.max(fullVertDist, fullHorizDist).coerceIn(2.6f, 6.2f)

        // Portrait frames chest-to-hair comfortably with horizontal margin so arms/twintails never clip narrow viewports.
        val portraitHalfSpanV = h * 0.28f
        val portraitHalfSpanH = (w * 0.42f).coerceAtLeast(0.36f)
        val portraitVertDist = portraitHalfSpanV / (0.84f * tanHalfV)
        val portraitHorizDist = portraitHalfSpanH / (0.82f * tanHalfH)
        val portraitDist = kotlin.math.max(portraitVertDist, portraitHorizDist).coerceIn(1.35f, 3.1f)

        val baseDist = if (effectiveFullBody) baseFullDist else portraitDist
        val zoom = (cameraOverride?.zoomMultiplier ?: 1.0f).coerceIn(0.45f, 2.6f)
        val dist = (baseDist / zoom).coerceIn(0.50f, 14.0f)

        val focusFraction = when {
            cameraOverride?.preset != null && cameraOverride.preset != VrmCameraPreset.Portrait ->
                cameraOverride.preset.focusHeightFraction
            effectiveFullBody -> 0.50f
            else -> 0.77f
        }
        val targetY = bounds.min.y + h * focusFraction
        val target = Vec3(c.x, targetY, c.z)

        val yawDeg = cameraOverride?.orbitYawDeg ?: 0f
        val pitchDeg = (cameraOverride?.orbitPitchDeg ?: if (effectiveFullBody) 4f else 2f).coerceIn(-45f, 60f)
        val yawRad = Math.toRadians(yawDeg.toDouble())
        val pitchRad = Math.toRadians(pitchDeg.toDouble())

        val horiz = dist * kotlin.math.cos(pitchRad).toFloat()
        val eye = Vec3(
            x = target.x + horiz * kotlin.math.sin(yawRad).toFloat(),
            y = target.y + dist * kotlin.math.sin(pitchRad).toFloat(),
            z = target.z + horiz * kotlin.math.cos(yawRad).toFloat(),
        )
        return VrmCameraPose(
            eye = eye,
            target = target,
            fovDeg = DEFAULT_FOV_DEG,
            nearPlane = DEFAULT_NEAR,
            farPlane = DEFAULT_FAR,
        )
    }

    /** Returns true when [point] projects inside normalized clip bounds `[-1, 1]` and `[near, far]`. */
    fun isPointInFrustum(
        point: Vec3,
        pose: VrmCameraPose,
        aspectRatio: Float,
    ): Boolean {
        val fwd = (pose.target - pose.eye).normalized(Vec3.FORWARD)
        val right = fwd.cross(Vec3.UP).normalized(Vec3.RIGHT)
        val up = right.cross(fwd).normalized(Vec3.UP)
        val rel = point - pose.eye
        val depth = rel.dot(fwd)
        if (depth <= pose.nearPlane || depth >= pose.farPlane) return false
        val halfV = depth * kotlin.math.tan(Math.toRadians(pose.fovDeg * 0.5)).toFloat()
        val halfH = halfV * aspectRatio.coerceIn(0.35f, 3.0f)
        val rx = kotlin.math.abs(rel.dot(right))
        val ry = kotlin.math.abs(rel.dot(up))
        return rx <= halfH * 1.02f && ry <= halfV * 1.02f
    }
}

/** Live per-frame Filament scene & render pipeline diagnostics displayed in Developer Lab. */
data class VrmRenderTelemetry(
    val sceneEntityCount: Int = 0,
    val renderableEntityCount: Int = 0,
    val visibleRenderableCount: Int = 0,
    val assetRenderableCount: Int = 0,
    val materialCount: Int = 0,
    val textureCount: Int = 0,
    val morphNodeCount: Int = 0,
    val modelBounds: VrmModelBounds = VrmModelBounds.fallbackFromHeight(1.64f),
    val cameraPosition: Vec3 = Vec3.ZERO,
    val cameraTarget: Vec3 = Vec3.ZERO,
    val cameraFovDeg: Float = VrmCameraFraming.DEFAULT_FOV_DEG,
    val cameraNear: Float = VrmCameraFraming.DEFAULT_NEAR,
    val cameraFar: Float = VrmCameraFraming.DEFAULT_FAR,
    val modelWorldPosition: Vec3 = Vec3.ZERO,
    val modelWorldScale: Vec3 = Vec3(1f, 1f, 1f),
    val modelRootYawDeg: Float = 0f,
    val viewportWidth: Int = 0,
    val viewportHeight: Int = 0,
    val hasSwapChain: Boolean = false,
    val uiHelperReady: Boolean = false,
    val blendModeLabel: String = "TRANSLUCENT",
    val diagnosticModeActive: Boolean = false,
    val frameCount: Long = 0L,
    val fps: Float = 0f,
    val lastRenderError: String? = null,
)

/** Logcat + in-app diagnostic ring buffer for on-device VRM loading, memory, and GPU error tracing. */
object VrmDiagnosticLog {
    private const val TAG = "JarvisVrm"
    private const val MAX_ENTRIES = 120
    private val timeFmt = ThreadLocal.withInitial { SimpleDateFormat("HH:mm:ss.SSS", Locale.US) }

    data class Entry(
        val timestamp: String,
        val level: String,
        val message: String,
    )

    private val lock = Any()
    private val buffer = ArrayDeque<Entry>(MAX_ENTRIES)
    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()

    fun info(message: String) {
        append("INFO", message)
        runCatching { Log.i(TAG, message) }
    }

    fun warn(message: String) {
        append("WARN", message)
        runCatching { Log.w(TAG, message) }
    }

    fun error(message: String, throwable: Throwable? = null) {
        val full = if (throwable != null) "$message (${throwable.javaClass.simpleName}: ${throwable.message})" else message
        append("ERR", full)
        runCatching { Log.e(TAG, full, throwable) }
    }

    fun clear() {
        synchronized(lock) {
            buffer.clear()
            _entries.value = emptyList()
        }
    }

    private fun append(level: String, message: String) {
        val stamp = timeFmt.get()?.format(Date()) ?: "--:--:--"
        synchronized(lock) {
            if (buffer.size >= MAX_ENTRIES) buffer.removeFirst()
            buffer.addLast(Entry(stamp, level, message))
            _entries.value = buffer.toList()
        }
    }
}

/** Coordinates opening the hidden Developer Avatar Test Mode cleanly above the main scaffold. */
object VrmDeveloperNavigator {
    private val _open = MutableStateFlow(false)
    val open: StateFlow<Boolean> = _open.asStateFlow()

    fun open() {
        _open.value = true
    }

    fun close() {
        _open.value = false
    }
}
