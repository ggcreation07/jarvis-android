package app.shilex.android.ui.vrm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileInputStream

class VrmRenderingAuditTest {

    // Exact glTF mesh vertex bounds observed in app/src/main/assets/avatars/f_cloud.vrm
    private val minaActualBounds = VrmModelBounds(
        min = Vec3(-0.599f, 0.0002f, -0.271f),
        max = Vec3(0.599f, 1.640f, 0.358f),
    )

    @Test
    fun fullBodyAutoFrameKeepsAllEightBoundingBoxCornersInsideFrustumAcrossAspectRatios() {
        val aspectRatios = listOf(0.56f, 0.75f, 1.0f, 1.35f, 1.78f)
        val corners = listOf(
            Vec3(minaActualBounds.min.x, minaActualBounds.min.y, minaActualBounds.min.z),
            Vec3(minaActualBounds.max.x, minaActualBounds.min.y, minaActualBounds.min.z),
            Vec3(minaActualBounds.min.x, minaActualBounds.max.y, minaActualBounds.min.z),
            Vec3(minaActualBounds.max.x, minaActualBounds.max.y, minaActualBounds.min.z),
            Vec3(minaActualBounds.min.x, minaActualBounds.min.y, minaActualBounds.max.z),
            Vec3(minaActualBounds.max.x, minaActualBounds.min.y, minaActualBounds.max.z),
            Vec3(minaActualBounds.min.x, minaActualBounds.max.y, minaActualBounds.max.z),
            Vec3(minaActualBounds.max.x, minaActualBounds.max.y, minaActualBounds.max.z),
        )

        aspectRatios.forEach { aspect ->
            val cam = VrmCameraFraming.computeAutoFrame(
                bounds = minaActualBounds,
                aspectRatio = aspect,
                showFullBody = true,
                cameraOverride = VrmCameraOverride(
                    preset = VrmCameraPreset.FullBody,
                    orbitYawDeg = VrmCameraPreset.FullBody.yawDeg,
                    orbitPitchDeg = VrmCameraPreset.FullBody.pitchDeg,
                    zoomMultiplier = VrmCameraPreset.FullBody.zoom,
                ),
            )
            assertTrue("Eye must sit in front (+Z) of character at aspect=$aspect", cam.eye.z > minaActualBounds.max.z)
            corners.forEach { corner ->
                assertTrue(
                    "Corner $corner fell outside FullBody frustum at aspect=$aspect (eye=${cam.eye}, target=${cam.target})",
                    VrmCameraFraming.isPointInFrustum(corner, cam, aspect),
                )
            }
        }
    }

    @Test
    fun allCameraPresetsFrameExpectedRegionsWithinNearFarPlanes() {
        val aspect = 1.25f

        val portrait = VrmCameraFraming.computeAutoFrame(
            bounds = minaActualBounds,
            aspectRatio = aspect,
            showFullBody = false,
            cameraOverride = VrmCameraOverride(
                preset = VrmCameraPreset.Portrait,
                orbitYawDeg = VrmCameraPreset.Portrait.yawDeg,
                orbitPitchDeg = VrmCameraPreset.Portrait.pitchDeg,
                zoomMultiplier = VrmCameraPreset.Portrait.zoom,
            ),
        )
        assertTrue(
            "Portrait must keep head center inside frustum",
            VrmCameraFraming.isPointInFrustum(Vec3(0f, 1.42f, 0f), portrait, aspect),
        )

        val face = VrmCameraFraming.computeAutoFrame(
            bounds = minaActualBounds,
            aspectRatio = aspect,
            showFullBody = false,
            cameraOverride = VrmCameraOverride(
                preset = VrmCameraPreset.FaceCloseUp,
                orbitYawDeg = VrmCameraPreset.FaceCloseUp.yawDeg,
                orbitPitchDeg = VrmCameraPreset.FaceCloseUp.pitchDeg,
                zoomMultiplier = VrmCameraPreset.FaceCloseUp.zoom,
            ),
        )
        assertTrue(
            "FaceCloseUp must focus higher than Portrait and keep face center in frustum",
            face.target.y > portrait.target.y &&
                VrmCameraFraming.isPointInFrustum(Vec3(0f, 1.43f, 0f), face, aspect),
        )

        val hands = VrmCameraFraming.computeAutoFrame(
            bounds = minaActualBounds,
            aspectRatio = aspect,
            showFullBody = false,
            cameraOverride = VrmCameraOverride(
                preset = VrmCameraPreset.HandsDetail,
                orbitYawDeg = VrmCameraPreset.HandsDetail.yawDeg,
                orbitPitchDeg = VrmCameraPreset.HandsDetail.pitchDeg,
                zoomMultiplier = VrmCameraPreset.HandsDetail.zoom,
            ),
        )
        assertTrue(
            "HandsDetail must frame chest/hands height (${hands.target.y}) cleanly inside frustum",
            hands.target.y < portrait.target.y &&
                VrmCameraFraming.isPointInFrustum(Vec3(0f, hands.target.y, 0f), hands, aspect),
        )

        val back = VrmCameraFraming.computeAutoFrame(
            bounds = minaActualBounds,
            aspectRatio = aspect,
            showFullBody = true,
            cameraOverride = VrmCameraOverride(
                preset = VrmCameraPreset.BackView,
                orbitYawDeg = VrmCameraPreset.BackView.yawDeg,
                orbitPitchDeg = VrmCameraPreset.BackView.pitchDeg,
                zoomMultiplier = VrmCameraPreset.BackView.zoom,
            ),
        )
        assertTrue("BackView camera must orbit behind model (-Z)", back.eye.z < minaActualBounds.min.z)
        assertTrue(
            "BackView must keep full model center in frustum",
            VrmCameraFraming.isPointInFrustum(minaActualBounds.center, back, aspect),
        )
    }

    @Test
    fun minaVrmReportsAccurateMaterialAndTextureCounts() {
        val candidates = listOf(
            File("app/src/main/assets/avatars/f_cloud.vrm"),
            File("src/main/assets/avatars/f_cloud.vrm"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("f_cloud.vrm not found in test working dir ${File(".").absolutePath}")

        val meta = FileInputStream(file).use { GlbVrmParser.parseAndValidate(it, file.length()) }
        assertTrue(meta.validation.isValid)
        assertEquals(30, meta.materialCount)
        assertEquals(13, meta.textureCount)
        assertTrue(meta.facesNegativeZ)
    }

    @Test
    fun renderTelemetryAndFallbackBoundsMaintainFiniteSanity() {
        val fb = VrmModelBounds.fallbackFromHeight(1.64f)
        assertTrue(fb.isValid())
        assertEquals(1.64f, fb.height, 0.01f)

        val telemetry = VrmRenderTelemetry(
            sceneEntityCount = 152,
            renderableEntityCount = 3,
            visibleRenderableCount = 3,
            assetRenderableCount = 3,
            materialCount = 30,
            textureCount = 13,
            viewportWidth = 1080,
            viewportHeight = 816,
            hasSwapChain = true,
            uiHelperReady = true,
            frameCount = 60L,
            fps = 60f,
        )
        assertTrue(telemetry.hasSwapChain)
        assertEquals(3, telemetry.visibleRenderableCount)
        assertEquals(30, telemetry.materialCount)
        assertEquals(13, telemetry.textureCount)
    }
}
