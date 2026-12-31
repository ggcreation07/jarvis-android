package app.shilex.android.ui.vrm

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Abstracted Filament session used by [VrmLoadPipeline] so production `FilamentSceneHolder`
 * and pure JVM unit tests execute the exact same incremental state machine and watchdogs.
 */
internal interface VrmNativeSession {
    fun initAndCreateAsset(
        directBuf: ByteBuffer,
        sourceLabel: String,
    )

    fun beginAsyncResourceUpload(): Boolean

    fun stepAsyncResourceUpload(): Float

    fun cancelAsyncResourceUpload()

    fun finalizeAssetScene(
        context: Context?,
        ioStreamMs: Long = 0L,
    ): VrmPipelineSceneResult

    fun destroy()
}

internal data class VrmPipelineSceneResult(
    val sceneHandle: Any,
    val stats: VrmSceneRuntimeStats,
)

internal sealed class VrmPipelineOutcome {
    data class SurfacePending(
        val sceneHandle: Any,
        val stats: VrmSceneRuntimeStats,
        val diagnostics: VrmLoadDiagnosticSnapshot,
    ) : VrmPipelineOutcome()

    data class Fallback2D(
        val reason: String,
        val diagnostics: VrmLoadDiagnosticSnapshot,
    ) : VrmPipelineOutcome()

    data class Failed(
        val reason: String,
        val diagnostics: VrmLoadDiagnosticSnapshot,
    ) : VrmPipelineOutcome()
}

internal class VrmPipelineException(
    val stageTag: String,
    message: String,
    val diagnostics: VrmLoadDiagnosticSnapshot,
    cause: Throwable? = null,
) : IllegalStateException("Stage=$stageTag: $message | ${diagnostics.formatSummary()}", cause)

/**
 * Coordinates the multi-stage VRM load pipeline:
 * 1. Memory budget check -> early graceful 2D fallback before multi-MB allocations.
 * 2. IO streaming (`Dispatchers.IO`) into native direct `ByteBuffer` with flip/rewind & stall watchdog.
 * 3. Frame yield -> `ParsingGltf` (`Engine.create` + `UbershaderProvider` + `AssetLoader.createAsset`).
 * 4. Frame yield -> Incremental non-blocking `ResourceLoader.asyncBeginLoad` / `asyncUpdateLoad` /
 *    `asyncGetLoadProgress` loop with per-stage stall/total watchdog and delayed `releaseSourceData()`.
 * 5. Hands off to `InitializingSurface` (`98%`); `VrmLoadStage.Ready` (`100%`) is ONLY reported once
 *    the first real Filament SwapChain frame completes.
 */
internal object VrmLoadPipeline {
    const val DEFAULT_STREAM_STALL_TIMEOUT_MS = 12_000L
    const val DEFAULT_GPU_STALL_TIMEOUT_MS = 15_000L
    const val DEFAULT_GPU_TOTAL_TIMEOUT_MS = 45_000L
    const val DEFAULT_SURFACE_READY_TIMEOUT_MS = 10_000L
    private const val PROGRESS_POLL_MS = 16L

    private val sessionSeq = AtomicInteger(0)

    fun nextSessionId(): Int = sessionSeq.incrementAndGet()

    suspend fun run(
        scope: CoroutineScope,
        context: Context?,
        assetData: VrmAssetResolution.Available,
        memorySnapshot: VrmMemorySnapshot,
        forceLowMemoryFallback: Boolean,
        lowMemoryDevice: Boolean,
        sessionFactory: (lowMemoryDevice: Boolean) -> VrmNativeSession,
        streamBuffer: (
            shouldCancel: () -> Boolean,
            onProgress: (bytesRead: Long, totalBytes: Long) -> Unit,
        ) -> ByteBuffer,
        onStageProgress: (Float, VrmLoadStage) -> Unit,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
        yieldFrame: suspend () -> Unit = { delay(PROGRESS_POLL_MS) },
        streamStallTimeoutMs: Long = DEFAULT_STREAM_STALL_TIMEOUT_MS,
        gpuStallTimeoutMs: Long = DEFAULT_GPU_STALL_TIMEOUT_MS,
        gpuTotalTimeoutMs: Long = DEFAULT_GPU_TOTAL_TIMEOUT_MS,
    ): VrmPipelineOutcome {
        val pipelineStartMs = clockMs()
        var currentStage = VrmLoadStage.ValidatingHeader
        var lastMilestone = "INIT"
        val expectedBytes = assetData.source.byteSize
        val bytesProcessed = AtomicLong(0L)
        var bufPos = 0
        var bufLimit = 0
        var bufCap = 0
        var gpuProgress = 0f

        fun snapshot(active: Boolean = scope.isActive): VrmLoadDiagnosticSnapshot = VrmLoadDiagnosticSnapshot(
            characterId = assetData.characterId,
            stage = currentStage,
            lastMilestone = lastMilestone,
            elapsedMs = (clockMs() - pipelineStartMs).coerceAtLeast(0L),
            bytesProcessed = bytesProcessed.get(),
            expectedBytes = expectedBytes,
            bufferPosition = bufPos,
            bufferLimit = bufLimit,
            bufferCapacity = bufCap,
            gpuUploadProgress = gpuProgress,
            coroutineActive = active,
            hasSwapChain = false,
            firstFrameRendered = false,
        )

        // 1. Memory pre-check before allocating 43+ MB direct ByteBuffer.
        val budget = VrmMemoryGuard.checkLoadBudget(
            snapshot = memorySnapshot,
            assetByteSize = expectedBytes,
            forceLowMemoryFallback = forceLowMemoryFallback,
        )
        if (!budget.allowed) {
            val reason = budget.reason ?: "Insufficient memory for 3D VRM asset"
            currentStage = VrmLoadStage.Fallback2D
            lastMilestone = "MEMORY_GUARD_FALLBACK"
            val snap = snapshot()
            VrmDiagnosticLog.warn("Memory guard triggered for ${assetData.characterId}: $reason | ${memorySnapshot.formatSummary()}")
            onStageProgress(0f, VrmLoadStage.Fallback2D)
            return VrmPipelineOutcome.Fallback2D(reason, snap)
        }

        lastMilestone = "MEMORY_BUDGET_OK"
        currentStage = VrmLoadStage.StreamingAsset
        onStageProgress(0.05f, VrmLoadStage.StreamingAsset)
        VrmDiagnosticLog.info(
            "Streaming ${assetData.sourceLabel} (%.2f MB) | ${memorySnapshot.formatSummary()}"
                .format(Locale.US, expectedBytes / (1024f * 1024f)),
        )

        var session: VrmNativeSession? = null
        var handedOff = false

        try {
            // 2. Async Dispatchers.IO streaming with watchdog & zero mainHandler.post races.
            val ioStartMs = clockMs()
            val progressCh = Channel<Pair<Long, Long>>(Channel.CONFLATED)
            val streamOutcome = CompletableDeferred<Result<ByteBuffer>>()
            val ioCancelled = java.util.concurrent.atomic.AtomicBoolean(false)

            val streamJob = scope.launch(ioDispatcher) {
                try {
                    val buf = streamBuffer(
                        { ioCancelled.get() || !isActive },
                        { read, total ->
                            bytesProcessed.set(read)
                            progressCh.trySend(read to total)
                        },
                    )
                    streamOutcome.complete(Result.success(buf))
                } catch (c: CancellationException) {
                    streamOutcome.cancel(c)
                    throw c
                } catch (t: Throwable) {
                    streamOutcome.complete(Result.failure(t))
                }
            }

            var lastBytesReported = -1L
            var lastBytesAdvanceMs = clockMs()
            var lastEmittedPct = 0.05f

            while (!streamOutcome.isCompleted) {
                if (!scope.isActive) {
                    ioCancelled.set(true)
                    streamJob.cancel()
                    throw CancellationException("VRM stream cancelled during IO")
                }
                while (true) {
                    val sample = progressCh.tryReceive().getOrNull() ?: break
                    val (read, total) = sample
                    if (read > lastBytesReported) {
                        lastBytesReported = read
                        lastBytesAdvanceMs = clockMs()
                    }
                    val frac = if (total > 0L) (read.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0.5f
                    val pct = (0.05f + frac * 0.65f).coerceAtLeast(lastEmittedPct)
                    lastEmittedPct = pct
                    onStageProgress(pct, VrmLoadStage.StreamingAsset)
                }
                val stallMs = clockMs() - lastBytesAdvanceMs
                if (stallMs > streamStallTimeoutMs) {
                    ioCancelled.set(true)
                    streamJob.cancel()
                    throw VrmPipelineException(
                        stageTag = "STREAMING_STALL",
                        message = "VRM buffer stream stalled for ${stallMs}ms at ${(lastEmittedPct * 100f).toInt()}%",
                        diagnostics = snapshot(),
                    )
                }
                yieldFrame()
            }

            while (true) {
                val sample = progressCh.tryReceive().getOrNull() ?: break
                val (read, total) = sample
                val frac = if (total > 0L) (read.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0.5f
                lastEmittedPct = (0.05f + frac * 0.65f).coerceAtLeast(lastEmittedPct)
            }
            progressCh.close()

            val directBuf = streamOutcome.await().getOrThrow()

            if (!scope.isActive) {
                throw CancellationException("VRM pipeline cancelled immediately after stream")
            }

            // Ensure buffer is readable from 0..limit and matches expected byte length.
            directBuf.rewind()
            bufPos = directBuf.position()
            bufLimit = directBuf.limit()
            bufCap = directBuf.capacity()
            bytesProcessed.set(directBuf.remaining().toLong())
            if (expectedBytes > 0L && directBuf.remaining().toLong() != expectedBytes) {
                throw VrmPipelineException(
                    stageTag = "BUFFER_CHECK",
                    message = "Incomplete direct buffer: remaining=${directBuf.remaining()}, expected=$expectedBytes",
                    diagnostics = snapshot(),
                )
            }
            val ioElapsedMs = (clockMs() - ioStartMs).coerceAtLeast(0L)
            lastMilestone = "BUFFER_READY"
            VrmDiagnosticLog.info("Stage=BUFFER_READY: ${snapshot().formatSummary()} (ioMs=$ioElapsedMs)")

            // Transition visibly out of StreamingAsset (70%) -> ParsingGltf (72%) AND yield so Compose paints it!
            currentStage = VrmLoadStage.ParsingGltf
            onStageProgress(0.72f, VrmLoadStage.ParsingGltf)
            yieldFrame()
            if (!scope.isActive) throw CancellationException("VRM pipeline cancelled before glTF init")

            // 3. Native init + Engine.create + AssetLoader.createAsset(directBuf).
            val activeSession = sessionFactory(lowMemoryDevice).also { session = it }
            val parseStartMs = clockMs()
            activeSession.initAndCreateAsset(directBuf, assetData.sourceLabel)
            val gltfParseMs = (clockMs() - parseStartMs).coerceAtLeast(0L)
            lastMilestone = "GLTF_ASSET_CREATED"
            onStageProgress(0.80f, VrmLoadStage.ParsingGltf)
            VrmDiagnosticLog.info("Stage=GLTF_PARSE: parsed ${assetData.sourceLabel} in ${gltfParseMs}ms")
            yieldFrame()
            if (!scope.isActive) throw CancellationException("VRM pipeline cancelled after glTF parse")

            // 4. Incremental non-blocking GPU texture decode & upload via ResourceLoader.asyncBeginLoad/asyncUpdateLoad.
            currentStage = VrmLoadStage.UploadingGpuResources
            onStageProgress(0.82f, VrmLoadStage.UploadingGpuResources)
            val gpuStartMs = clockMs()
            val started = activeSession.beginAsyncResourceUpload()
            if (!started) {
                throw VrmPipelineException(
                    stageTag = "GPU_RESOURCE_UPLOAD",
                    message = "Filament ResourceLoader.asyncBeginLoad returned false for ${assetData.sourceLabel}",
                    diagnostics = snapshot(),
                )
            }
            lastMilestone = "GPU_ASYNC_STARTED"

            var lastGpuAdvanceMs = clockMs()
            var lastGpuReported = -1f
            while (true) {
                if (!scope.isActive) {
                    activeSession.cancelAsyncResourceUpload()
                    throw CancellationException("VRM pipeline cancelled during GPU resource upload")
                }
                val rawProgress = activeSession.stepAsyncResourceUpload().coerceIn(0f, 1f)
                gpuProgress = rawProgress
                val now = clockMs()
                if (rawProgress > lastGpuReported + 0.001f) {
                    lastGpuReported = rawProgress
                    lastGpuAdvanceMs = now
                }
                onStageProgress(0.82f + rawProgress * 0.14f, VrmLoadStage.UploadingGpuResources)
                if (rawProgress >= 1.0f) {
                    break
                }
                val stallMs = now - lastGpuAdvanceMs
                val totalGpuMs = now - gpuStartMs
                if (stallMs > gpuStallTimeoutMs || totalGpuMs > gpuTotalTimeoutMs) {
                    activeSession.cancelAsyncResourceUpload()
                    throw VrmPipelineException(
                        stageTag = "GPU_RESOURCE_UPLOAD",
                        message = "GPU texture/mesh upload timeout (gpu=${(rawProgress * 100f).toInt()}%, stallMs=$stallMs, totalGpuMs=$totalGpuMs)",
                        diagnostics = snapshot(),
                    )
                }
                yieldFrame()
            }

            // 5. Only AFTER asyncGetLoadProgress >= 1.0f: release source data, add entities, capture rest bones.
            val gpuElapsedMs = (clockMs() - gpuStartMs).coerceAtLeast(0L)
            lastMilestone = "GPU_RESOURCES_UPLOADED"
            val finalized = activeSession.finalizeAssetScene(context, ioElapsedMs)
            handedOff = true
            currentStage = VrmLoadStage.InitializingSurface
            lastMilestone = "SCENE_FINALIZED_WAITING_SWAPCHAIN"
            onStageProgress(0.98f, VrmLoadStage.InitializingSurface)

            val doneSnap = snapshot()
            VrmDiagnosticLog.info(
                "Stage=INITIALIZING_SURFACE: ${assetData.characterId} gpuMs=$gpuElapsedMs | ${doneSnap.formatSummary()}",
            )
            return VrmPipelineOutcome.SurfacePending(
                sceneHandle = finalized.sceneHandle,
                stats = finalized.stats,
                diagnostics = doneSnap,
            )
        } catch (cancel: CancellationException) {
            if (!handedOff) {
                runCatching { session?.cancelAsyncResourceUpload() }
                runCatching { session?.destroy() }
            }
            throw cancel
        } catch (oom: OutOfMemoryError) {
            if (!handedOff) {
                runCatching { session?.cancelAsyncResourceUpload() }
                runCatching { session?.destroy() }
            }
            currentStage = VrmLoadStage.Fallback2D
            val snap = snapshot()
            val msg = "Stage=${currentStage.name}: OutOfMemoryError (${oom.message}) | ${snap.formatSummary()}"
            VrmDiagnosticLog.error(msg, oom)
            onStageProgress(0f, VrmLoadStage.Fallback2D)
            return VrmPipelineOutcome.Fallback2D(msg, snap)
        } catch (t: Throwable) {
            if (!handedOff) {
                runCatching { session?.cancelAsyncResourceUpload() }
                runCatching { session?.destroy() }
            }
            val snap = snapshot()
            val raw = t.message ?: t.javaClass.simpleName
            val msg = if (raw.contains("Stage=")) raw else "Stage=${currentStage.name}: $raw | ${snap.formatSummary()}"
            VrmDiagnosticLog.error("VRM pipeline failed for ${assetData.characterId}: $msg", t)
            currentStage = VrmLoadStage.Failed
            onStageProgress(0f, VrmLoadStage.Failed)
            return VrmPipelineOutcome.Failed(msg, snap)
        }
    }
}
