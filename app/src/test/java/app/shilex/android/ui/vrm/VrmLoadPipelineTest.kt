package app.shilex.android.ui.vrm

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class VrmLoadPipelineTest {

    private fun healthyMemory() = VrmMemorySnapshot(
        jvmUsedMb = 40f,
        jvmMaxMb = 512f,
        nativeAllocatedMb = 55f,
        deviceAvailMb = 1400L,
        deviceTotalMb = 6144L,
        isLowMemorySystem = false,
        isLowRamDevice = false,
    )

    private inner class FakeNativeSession(
        private val initError: Throwable? = null,
        private val beginUploadOk: Boolean = true,
        private val gpuSteps: List<Float> = listOf(0.25f, 0.65f, 1.0f),
    ) : VrmNativeSession {
        var initCalled = false
        var beginUploadCalled = false
        var stepCount = 0
        var cancelUploadCalled = false
        var finalizeCalled = false
        var destroyCalled = false
        var lastDirectBufCap = -1
        var lastDirectBufPos = -1
        var lastDirectBufLimit = -1

        private val dummyStats = VrmSceneRuntimeStats(
            characterId = "f_cloud",
            sourceLabel = "test/f_cloud.vrm",
            fileSizeMb = 43.17f,
            formatLabel = "Vrm0",
            mappedBones = 53,
            boundFilamentBones = 53,
            boundFingerBones = 30,
            unboundBoneNames = emptyList(),
            springChainCount = 21,
            totalSpringJoints = 69,
            boundSpringJoints = 69,
            morphEntityCount = 1,
            maxMorphTargetCount = 76,
            boundingHeightMeters = 1.64f,
            ioStreamMs = 12L,
            gltfCreateMs = 45L,
            resourceUploadMs = 120L,
            totalLoadMs = 177L,
            memoryAfterLoad = healthyMemory(),
        )

        override fun initAndCreateAsset(directBuf: ByteBuffer, sourceLabel: String) {
            initCalled = true
            lastDirectBufPos = directBuf.position()
            lastDirectBufLimit = directBuf.limit()
            lastDirectBufCap = directBuf.capacity()
            initError?.let { throw it }
        }

        override fun beginAsyncResourceUpload(): Boolean {
            beginUploadCalled = true
            return beginUploadOk
        }

        override fun stepAsyncResourceUpload(): Float {
            val idx = stepCount.coerceAtMost(gpuSteps.lastIndex)
            stepCount++
            return gpuSteps[idx]
        }

        override fun cancelAsyncResourceUpload() {
            cancelUploadCalled = true
        }

        override fun finalizeAssetScene(context: Context?, ioStreamMs: Long): VrmPipelineSceneResult {
            finalizeCalled = true
            return VrmPipelineSceneResult(
                sceneHandle = "fake_holder",
                stats = dummyStats.copy(ioStreamMs = ioStreamMs),
            )
        }

        override fun destroy() {
            destroyCalled = true
        }
    }

    private fun fakeAsset(byteSize: Long = 1024L): VrmAssetResolution.Available {
        val dummyMeta = VrmModelMetadata(
            format = VrmModelFormat.Vrm0,
            title = "Jade R6 Green",
            nodeNames = emptyList(),
            boneToNodeIndex = emptyMap(),
            facesNegativeZ = true,
            springChains = emptyList(),
            expressionBindings = emptyMap(),
            validation = VrmValidationReport(
                isValid = true,
                format = VrmModelFormat.Vrm0,
                missingRequiredBones = emptyList(),
                totalMappedBones = 53,
                fingerBoneCount = 30,
                mappedExpressionCount = 18,
                springChainCount = 21,
            ),
        )
        return VrmAssetResolution.Available(
            characterId = "f_cloud",
            sourceLabel = "/data/user/0/app.shilex.android/files/avatars/f_cloud.vrm",
            source = VrmAssetSource.SideloadedFile("/tmp/fake.vrm", byteSize),
            metadata = dummyMeta,
            heightMeters = 1.64f,
        )
    }

    private fun validDirectGlb(size: Int = 1024): ByteBuffer {
        return ByteBuffer.allocateDirect(size).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x46546C67) // "glTF"
            putInt(2)
            putInt(size)
            position(0)
            limit(size)
        }
    }

    @Test
    fun pipelineDetects70PercentStreamingStallAndTriggersWatchdog() = runBlocking {
        val fakeClock = AtomicLong(0L)
        val stallObservedCancel = AtomicBoolean(false)
        val stageHistory = mutableListOf<Pair<Float, VrmLoadStage>>()
        val session = FakeNativeSession()

        val outcome = VrmLoadPipeline.run(
            scope = this,
            context = null,
            assetData = fakeAsset(1024L),
            memorySnapshot = healthyMemory(),
            forceLowMemoryFallback = false,
            lowMemoryDevice = false,
            sessionFactory = { session },
            streamBuffer = { shouldCancel, onProgress ->
                // Report full 70% streaming progress (1024/1024), then stall waiting on a phantom read.
                onProgress(1024L, 1024L)
                while (!shouldCancel()) {
                    Thread.sleep(5)
                }
                stallObservedCancel.set(true)
                throw CancellationException("aborted after stall")
            },
            onStageProgress = { pct, stage -> stageHistory += pct to stage },
            ioDispatcher = Dispatchers.IO,
            clockMs = { fakeClock.get() },
            yieldFrame = { fakeClock.addAndGet(50L) },
            streamStallTimeoutMs = 200L,
        )

        assertTrue("Expected Failed outcome on streaming stall, got $outcome", outcome is VrmPipelineOutcome.Failed)
        val failed = outcome as VrmPipelineOutcome.Failed
        assertTrue("Expected STREAMING_STALL tag in reason: ${failed.reason}", failed.reason.contains("STREAMING_STALL"))
        assertTrue("Stalled IO read must receive cooperative cancellation", stallObservedCancel.get())
        assertFalse("Filament native init must NOT run after a stream stall", session.initCalled)
        assertEquals(VrmLoadStage.Failed, stageHistory.last().second)
    }

    @Test
    fun pipelineAndStreamRejectIncompleteBufferBeforeFilamentInit() = runBlocking {
        // 1. VrmAssetSource.streamToDirectBuffer rejects premature EOF before declared size.
        val shortBytes = ByteArray(100) { 0x01 }
        val streamErr = runCatching {
            VrmAssetSource.streamToDirectBuffer(
                input = ByteArrayInputStream(shortBytes),
                knownLength = 1024L,
            )
        }.exceptionOrNull()
        assertTrue(streamErr is IOException)
        assertTrue(streamErr!!.message!!.contains("BUFFER_READ"))

        // 2. VrmLoadPipeline rejects undersized direct ByteBuffer at BUFFER_CHECK before Filament receives it.
        val session = FakeNativeSession()
        val outcome = VrmLoadPipeline.run(
            scope = this,
            context = null,
            assetData = fakeAsset(45_269_136L),
            memorySnapshot = healthyMemory(),
            forceLowMemoryFallback = false,
            lowMemoryDevice = false,
            sessionFactory = { session },
            streamBuffer = { _, onProgress ->
                onProgress(512L, 45_269_136L)
                validDirectGlb(512)
            },
            onStageProgress = { _, _ -> },
            ioDispatcher = Dispatchers.IO,
            yieldFrame = {},
        )

        assertTrue(outcome is VrmPipelineOutcome.Failed)
        assertTrue((outcome as VrmPipelineOutcome.Failed).reason.contains("BUFFER_CHECK"))
        assertFalse("Incomplete buffer must never reach Filament AssetLoader", session.initCalled)
    }

    @Test
    fun pipelineCancelsCleanlyDuringGpuUploadAndAllowsImmediateRetry() = runBlocking {
        val enteredGpuLoop = kotlinx.coroutines.CompletableDeferred<Unit>()
        val firstSession = FakeNativeSession(gpuSteps = listOf(0.25f, 0.25f, 0.25f))
        var sawCancel = false

        val job = launch {
            try {
                VrmLoadPipeline.run(
                    scope = this,
                    context = null,
                    assetData = fakeAsset(1024L),
                    memorySnapshot = healthyMemory(),
                    forceLowMemoryFallback = false,
                    lowMemoryDevice = false,
                    sessionFactory = { firstSession },
                    streamBuffer = { _, onProgress ->
                        onProgress(1024L, 1024L)
                        validDirectGlb(1024)
                    },
                    onStageProgress = { _, stage ->
                        if (stage == VrmLoadStage.UploadingGpuResources) {
                            enteredGpuLoop.complete(Unit)
                        }
                    },
                    ioDispatcher = Dispatchers.IO,
                    yieldFrame = { kotlinx.coroutines.delay(5L) },
                )
            } catch (_: CancellationException) {
                sawCancel = true
            }
        }

        enteredGpuLoop.await()
        kotlinx.coroutines.delay(15L)
        job.cancel()
        job.join()

        assertTrue("CancellationException must cancel coroutine cleanly", sawCancel)
        assertTrue("ResourceLoader.asyncCancelLoad must run on cancellation", firstSession.cancelUploadCalled)
        assertTrue("Partial native session must be destroyed on cancellation", firstSession.destroyCalled)
        assertFalse("Cancelled session must not finalize", firstSession.finalizeCalled)

        // Subsequent retry must succeed normally and never remain stuck.
        val retrySession = FakeNativeSession(gpuSteps = listOf(0.5f, 1.0f))
        val retryOutcome = VrmLoadPipeline.run(
            scope = this,
            context = null,
            assetData = fakeAsset(1024L),
            memorySnapshot = healthyMemory(),
            forceLowMemoryFallback = false,
            lowMemoryDevice = false,
            sessionFactory = { retrySession },
            streamBuffer = { _, onProgress ->
                onProgress(1024L, 1024L)
                validDirectGlb(1024)
            },
            onStageProgress = { _, _ -> },
            ioDispatcher = Dispatchers.IO,
            yieldFrame = {},
        )
        assertTrue("Retry after cancellation must succeed cleanly: $retryOutcome", retryOutcome is VrmPipelineOutcome.SurfacePending)
        assertTrue(retrySession.finalizeCalled)
        assertFalse(retrySession.destroyCalled)
    }

    @Test
    fun pipelineDestroysNativeSessionOnFilamentInitFailure() = runBlocking {
        val failingSession = FakeNativeSession(
            initError = IllegalStateException("Stage=NATIVE_INIT: libgltfio-jni.so missing"),
        )
        val stageHistory = mutableListOf<Pair<Float, VrmLoadStage>>()

        val outcome = VrmLoadPipeline.run(
            scope = this,
            context = null,
            assetData = fakeAsset(1024L),
            memorySnapshot = healthyMemory(),
            forceLowMemoryFallback = false,
            lowMemoryDevice = false,
            sessionFactory = { failingSession },
            streamBuffer = { _, onProgress ->
                onProgress(1024L, 1024L)
                validDirectGlb(1024)
            },
            onStageProgress = { pct, stage -> stageHistory += pct to stage },
            ioDispatcher = Dispatchers.IO,
            yieldFrame = {},
        )

        assertTrue(outcome is VrmPipelineOutcome.Failed)
        val failed = outcome as VrmPipelineOutcome.Failed
        assertTrue(failed.reason.contains("NATIVE_INIT"))
        assertTrue("Native session must be cleaned up on init failure", failingSession.destroyCalled)
        assertEquals(VrmLoadStage.Failed, stageHistory.last().second)
    }

    @Test
    fun pipelineDetectsGpuResourceUploadTimeoutAndCancelsAsyncLoader() = runBlocking {
        val fakeClock = AtomicLong(0L)
        val stalledGpuSession = FakeNativeSession(
            beginUploadOk = true,
            // Advances once to 40%, then remains stuck at 40% forever.
            gpuSteps = listOf(0.40f),
        )

        val outcome = VrmLoadPipeline.run(
            scope = this,
            context = null,
            assetData = fakeAsset(1024L),
            memorySnapshot = healthyMemory(),
            forceLowMemoryFallback = false,
            lowMemoryDevice = false,
            sessionFactory = { stalledGpuSession },
            streamBuffer = { _, onProgress ->
                onProgress(1024L, 1024L)
                validDirectGlb(1024)
            },
            onStageProgress = { _, _ -> },
            ioDispatcher = Dispatchers.IO,
            clockMs = { fakeClock.get() },
            yieldFrame = { fakeClock.addAndGet(50L) },
            gpuStallTimeoutMs = 200L,
            gpuTotalTimeoutMs = 500L,
        )

        assertTrue("GPU stall must fail cleanly, got $outcome", outcome is VrmPipelineOutcome.Failed)
        val failed = outcome as VrmPipelineOutcome.Failed
        assertTrue(failed.reason.contains("GPU_RESOURCE_UPLOAD"))
        assertTrue(failed.reason.contains("40%"))
        assertTrue(stalledGpuSession.cancelUploadCalled)
        assertTrue(stalledGpuSession.destroyCalled)
        assertFalse(stalledGpuSession.finalizeCalled)
    }

    @Test
    fun pipelineTransitionsMonotonicallyThroughStagesToInitializingSurfaceNeverFakeReady() = runBlocking {
        val session = FakeNativeSession(gpuSteps = listOf(0.25f, 0.70f, 1.0f))
        val stages = mutableListOf<Pair<Float, VrmLoadStage>>()

        val outcome = VrmLoadPipeline.run(
            scope = this,
            context = null,
            assetData = fakeAsset(1024L),
            memorySnapshot = healthyMemory(),
            forceLowMemoryFallback = false,
            lowMemoryDevice = false,
            sessionFactory = { session },
            streamBuffer = { _, onProgress ->
                onProgress(512L, 1024L)
                onProgress(1024L, 1024L)
                validDirectGlb(1024)
            },
            onStageProgress = { pct, stage -> stages += pct to stage },
            ioDispatcher = Dispatchers.IO,
            yieldFrame = {},
        )

        assertTrue("Expected SurfacePending outcome, got $outcome", outcome is VrmPipelineOutcome.SurfacePending)
        val pending = outcome as VrmPipelineOutcome.SurfacePending
        assertEquals(0, session.lastDirectBufPos)
        assertEquals(1024, session.lastDirectBufLimit)
        assertTrue(session.finalizeCalled)
        assertFalse(session.destroyCalled)

        // Verify stages progress strictly forward and NEVER emit Ready before SwapChain renders first frame.
        val distinctStageOrder = stages.map { it.second }.fold(mutableListOf<VrmLoadStage>()) { acc, st ->
            if (acc.lastOrNull() != st) acc += st
            acc
        }
        assertEquals(
            listOf(
                VrmLoadStage.StreamingAsset,
                VrmLoadStage.ParsingGltf,
                VrmLoadStage.UploadingGpuResources,
                VrmLoadStage.InitializingSurface,
            ),
            distinctStageOrder,
        )
        assertFalse(
            "Pipeline must NOT emit Ready (3D Active) before SwapChain renders its first frame",
            stages.any { it.second == VrmLoadStage.Ready },
        )
        assertEquals(VrmLoadStage.InitializingSurface, stages.last().second)
        assertEquals(0.98f, stages.last().first, 0.001f)
        assertEquals("SCENE_FINALIZED_WAITING_SWAPCHAIN", pending.diagnostics.lastMilestone)

        // Verify progress values are monotonically non-decreasing.
        for (i in 1 until stages.size) {
            assertTrue(
                "Progress regressed at index $i: ${stages[i - 1]} -> ${stages[i]}",
                stages[i].first >= stages[i - 1].first,
            )
        }
    }

    @Test
    fun pipelineTriggersImmediateFallback2DOnLowMemoryBeforeAnyBufferAllocation() = runBlocking {
        var streamCalled = false
        var sessionCreated = false
        val stages = mutableListOf<Pair<Float, VrmLoadStage>>()

        val lowMem = healthyMemory().copy(deviceAvailMb = 96L)
        val outcome = VrmLoadPipeline.run(
            scope = this,
            context = null,
            assetData = fakeAsset(45_269_136L),
            memorySnapshot = lowMem,
            forceLowMemoryFallback = false,
            lowMemoryDevice = false,
            sessionFactory = {
                sessionCreated = true
                FakeNativeSession()
            },
            streamBuffer = { _, _ ->
                streamCalled = true
                validDirectGlb(1024)
            },
            onStageProgress = { pct, stage -> stages += pct to stage },
            ioDispatcher = Dispatchers.IO,
            yieldFrame = {},
        )

        assertTrue(outcome is VrmPipelineOutcome.Fallback2D)
        assertFalse("Low memory guard must abort BEFORE streaming 43 MB buffer", streamCalled)
        assertFalse("Low memory guard must abort BEFORE Filament init", sessionCreated)
        assertEquals(listOf(0f to VrmLoadStage.Fallback2D), stages)
    }
}
