package app.shilex.android.ui.avatar3d

import app.shilex.android.assistant.Phase
import app.shilex.android.data.AssistantCategory
import app.shilex.android.ui.AnimeCharacterCatalog
import app.shilex.android.ui.AnimeEmotion
import app.shilex.android.ui.StageActionContext
import app.shilex.android.ui.StageMotionStyle
import kotlin.math.PI
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Anime3DAvatarTest {

    @Test
    fun allCatalogCharactersHaveUnique3DProfilesAndGenderProportions() {
        val all = AnimeCharacterCatalog.all
        assertEquals(12, all.size)

        val profiles = all.map { Anime3DProfiles.forSpec(it) }
        assertEquals(12, profiles.map { it.id }.toSet().size)
        assertEquals(12, profiles.map { it.outfitStyle }.toSet().size)

        val females = profiles.filter { it.category == AssistantCategory.Female }
        val males = profiles.filter { it.category == AssistantCategory.Male }
        assertEquals(6, females.size)
        assertEquals(6, males.size)

        females.forEach { f ->
            assertTrue("${f.id} should be marked female", f.isFemale)
            assertTrue("${f.id} should have a 3D skirt", f.hasSkirt)
        }
        males.forEach { m ->
            assertTrue("${m.id} should be marked male", !m.isFemale)
            assertTrue("${m.id} should not have a skirt", !m.hasSkirt)
        }

        val maxFemaleShoulder = females.maxOf { it.shoulderHalfWidth }
        val minMaleShoulder = males.minOf { it.shoulderHalfWidth }
        assertTrue("Females should have slimmer shoulders than males", maxFemaleShoulder < minMaleShoulder)
    }

    @Test
    fun all12MeshesHaveValidShortIndicesNoNaNsAndRealFrontBackGeometry() {
        AnimeCharacterCatalog.all.forEach { spec ->
            val profile = Anime3DProfiles.forSpec(spec)
            val meshes = Anime3DMeshBuilder.buildCharacter(profile)

            if (profile.hasSkirt) {
                assertNotNull("${spec.id} female must build skirt mesh", meshes.skirt)
            } else {
                assertNull("${spec.id} male must not build skirt mesh", meshes.skirt)
            }

            val parts = listOfNotNull(
                "headSkin" to meshes.headSkin,
                "hairMain" to meshes.hairMain,
                "hairBack" to meshes.hairBack,
                "eyesSclera" to meshes.eyesSclera,
                "eyesIrisL" to meshes.eyesIrisL,
                "eyesIrisR" to meshes.eyesIrisR,
                "eyesCatch" to meshes.eyesCatch,
                "eyelashes" to meshes.eyelashes,
                "eyelidL" to meshes.eyelidL,
                "eyelidR" to meshes.eyelidR,
                "brows" to meshes.brows,
                "mouthCavity" to meshes.mouthCavity,
                "mouthLips" to meshes.mouthLips,
                "accessoriesHead" to meshes.accessoriesHead,
                "torsoPrimary" to meshes.torsoPrimary,
                "torsoSecondary" to meshes.torsoSecondary,
                "torsoTrim" to meshes.torsoTrim,
                "pelvis" to meshes.pelvis,
                meshes.skirt?.let { "skirt" to it },
                "upperArm" to meshes.upperArm,
                "forearm" to meshes.forearm,
                "hand" to meshes.hand,
                "thigh" to meshes.thigh,
                "shin" to meshes.shin,
                "shoeBase" to meshes.shoeBase,
                "shoeAccent" to meshes.shoeAccent,
                "stageRing" to meshes.stageRing,
                "floorDisc" to meshes.floorDisc,
            )

            parts.forEach { (name, mesh) ->
                assertTrue("${spec.id}.$name must have vertices", mesh.vertexCount > 0)
                assertTrue("${spec.id}.$name vertexCount=${mesh.vertexCount} exceeds signed Short range", mesh.vertexCount < Short.MAX_VALUE)
                assertTrue("${spec.id}.$name must have triangles", mesh.indices.size >= 3 && mesh.indices.size % 3 == 0)

                for (f in mesh.vertices) {
                    assertTrue("${spec.id}.$name contains NaN/Infinite float", f.isFinite())
                }
                for (rawIdx in mesh.indices) {
                    val idx = rawIdx.toInt()
                    assertTrue("${spec.id}.$name index out of bounds: $idx >= ${mesh.vertexCount}", idx in 0 until mesh.vertexCount)
                }
            }

            // Confirm true 3D volumetric depth (front +Z and back -Z) on core head, hair, and torso parts.
            listOf(
                "headSkin" to meshes.headSkin,
                "hairMain" to meshes.hairMain,
                "torsoPrimary" to meshes.torsoPrimary,
            ).forEach { (name, mesh) ->
                val (minZ, maxZ) = zBounds(mesh)
                assertTrue("${spec.id}.$name missing front geometry (maxZ=$maxZ)", maxZ > 0.08f)
                assertTrue("${spec.id}.$name missing back geometry (minZ=$minZ)", minZ < -0.08f)
            }

            val (hairBackMinZ, _) = zBounds(meshes.hairBack)
            assertTrue("${spec.id}.hairBack must sit behind the head (minZ=$hairBackMinZ)", hairBackMinZ < -0.08f)
        }
    }

    @Test
    fun allMotionStylesStayGroundedOnFloorForBothGenders() {
        val female = Anime3DProfiles.forSpec(AnimeCharacterCatalog.resolve(AssistantCategory.Female, "f_cyber"))
        val male = Anime3DProfiles.forSpec(AnimeCharacterCatalog.resolve(AssistantCategory.Male, "m_cyber"))
        val styles = listOf(
            StageMotionStyle.Calm,
            StageMotionStyle.Poise,
            StageMotionStyle.Walk,
            StageMotionStyle.Catwalk,
            StageMotionStyle.TurnAround,
            StageMotionStyle.NodYes,
            StageMotionStyle.ShakeNo,
            StageMotionStyle.Wave,
            StageMotionStyle.BendBow,
            StageMotionStyle.Sit,
            StageMotionStyle.HipHop,
        )

        listOf(female, male).forEach { profile ->
            styles.forEach { style ->
                for (phaseIdx in 0..4) {
                    val actionPhase = (phaseIdx / 4f) * (2f * PI.toFloat())
                    val pose = Anime3DPoseEngine.evaluate(
                        profile = profile,
                        requestedStyle = style,
                        actionPhase = actionPhase,
                        actionIntensity = 1f,
                        clockSeconds = phaseIdx * 0.45f,
                        phase = Phase.Speaking,
                        emotion = AnimeEmotion.Happy,
                        blink = 0f,
                        winkAmount = 0f,
                        gazeX = 0f,
                        gazeY = 0f,
                        mouthOpen = 0.5f,
                        mouthWidth = 1f,
                        browLiftL = 0f,
                        browLiftR = 0f,
                    )
                    val lowestY = Anime3DPoseEngine.computeLowestFootY(profile, pose)
                    assertTrue(
                        "${profile.id} $style phase=$actionPhase foot not grounded (lowestY=$lowestY)",
                        abs(lowestY) < 0.005f,
                    )
                }
            }
        }
    }

    @Test
    fun strictGenderSeparationAppliesToCatwalkAndHipHop() {
        val female = Anime3DProfiles.forSpec(AnimeCharacterCatalog.resolve(AssistantCategory.Female, "f_sakura"))
        val male = Anime3DProfiles.forSpec(AnimeCharacterCatalog.resolve(AssistantCategory.Male, "m_kaze"))

        // Male requesting Catwalk must be remapped to Walk by policy.
        assertEquals(StageMotionStyle.Walk, StageActionContext.enforceGenderPolicy(StageMotionStyle.Catwalk, AssistantCategory.Male))
        assertEquals(StageMotionStyle.Catwalk, StageActionContext.enforceGenderPolicy(StageMotionStyle.Catwalk, AssistantCategory.Female))

        val maleCatwalkPose = Anime3DPoseEngine.evaluate(
            profile = male, requestedStyle = StageMotionStyle.Catwalk, actionPhase = 1.2f, actionIntensity = 1f,
            clockSeconds = 1f, phase = Phase.Speaking, emotion = AnimeEmotion.Neutral,
            blink = 0f, winkAmount = 0f, gazeX = 0f, gazeY = 0f, mouthOpen = 0f, mouthWidth = 1f, browLiftL = 0f, browLiftR = 0f,
        )
        val maleWalkPose = Anime3DPoseEngine.evaluate(
            profile = male, requestedStyle = StageMotionStyle.Walk, actionPhase = 1.2f, actionIntensity = 1f,
            clockSeconds = 1f, phase = Phase.Speaking, emotion = AnimeEmotion.Neutral,
            blink = 0f, winkAmount = 0f, gazeX = 0f, gazeY = 0f, mouthOpen = 0f, mouthWidth = 1f, browLiftL = 0f, browLiftR = 0f,
        )
        assertEquals(maleWalkPose.pelvisOffsetX, maleCatwalkPose.pelvisOffsetX, 0.0001f)
        assertEquals(maleWalkPose.pelvisRot, maleCatwalkPose.pelvisRot)

        val femaleHipHop = Anime3DPoseEngine.evaluate(
            profile = female, requestedStyle = StageMotionStyle.HipHop, actionPhase = (PI / 2).toFloat(), actionIntensity = 1f,
            clockSeconds = 0.5f, phase = Phase.Speaking, emotion = AnimeEmotion.Excited,
            blink = 0f, winkAmount = 0f, gazeX = 0f, gazeY = 0f, mouthOpen = 0.4f, mouthWidth = 1.1f, browLiftL = 0.2f, browLiftR = 0.2f,
        )
        val maleHipHop = Anime3DPoseEngine.evaluate(
            profile = male, requestedStyle = StageMotionStyle.HipHop, actionPhase = (PI / 2).toFloat(), actionIntensity = 1f,
            clockSeconds = 0.5f, phase = Phase.Speaking, emotion = AnimeEmotion.Excited,
            blink = 0f, winkAmount = 0f, gazeX = 0f, gazeY = 0f, mouthOpen = 0.4f, mouthWidth = 1.1f, browLiftL = 0.2f, browLiftR = 0.2f,
        )
        assertTrue(
            "Female hip-hop waist sway (${abs(femaleHipHop.pelvisOffsetX)}) should exceed male (${abs(maleHipHop.pelvisOffsetX)})",
            abs(femaleHipHop.pelvisOffsetX) > abs(maleHipHop.pelvisOffsetX) * 2f,
        )
    }

    @Test
    fun sitLowersPelvisWhileFeetRemainGrounded() {
        val female = Anime3DProfiles.forSpec(AnimeCharacterCatalog.resolve(AssistantCategory.Female, "f_cloud"))
        val sitPose = Anime3DPoseEngine.evaluate(
            profile = female, requestedStyle = StageMotionStyle.Sit, actionPhase = 1f, actionIntensity = 1f,
            clockSeconds = 1f, phase = Phase.Off, emotion = AnimeEmotion.Neutral,
            blink = 0f, winkAmount = 0f, gazeX = 0f, gazeY = 0f, mouthOpen = 0f, mouthWidth = 1f, browLiftL = 0f, browLiftR = 0f,
        )
        assertTrue(
            "Sit pelvisY (${sitPose.pelvisY}) must be significantly lower than standing (${female.standingPelvisY})",
            sitPose.pelvisY < female.standingPelvisY - 0.15f,
        )
        assertTrue(abs(Anime3DPoseEngine.computeLowestFootY(female, sitPose)) < 0.005f)
    }

    @Test
    fun turnAroundVoiceCommandsDetectAndRotateYaw() {
        listOf("peeche ghumo", "turn around please", "360 spin", "back dikhao").forEach { phrase ->
            assertEquals(
                "Expected TurnAround for '$phrase'",
                StageMotionStyle.TurnAround,
                StageActionContext.detect(latestUserMessage = phrase, category = AssistantCategory.Female),
            )
        }
        val male = Anime3DProfiles.forSpec(AnimeCharacterCatalog.resolve(AssistantCategory.Male, "m_ren"))
        val p0 = Anime3DPoseEngine.evaluate(
            profile = male, requestedStyle = StageMotionStyle.TurnAround, actionPhase = 0f, actionIntensity = 1f,
            clockSeconds = 0f, phase = Phase.Speaking, emotion = AnimeEmotion.Neutral,
            blink = 0f, winkAmount = 0f, gazeX = 0f, gazeY = 0f, mouthOpen = 0f, mouthWidth = 1f, browLiftL = 0f, browLiftR = 0f,
        )
        val p1 = Anime3DPoseEngine.evaluate(
            profile = male, requestedStyle = StageMotionStyle.TurnAround, actionPhase = PI.toFloat(), actionIntensity = 1f,
            clockSeconds = 1f, phase = Phase.Speaking, emotion = AnimeEmotion.Neutral,
            blink = 0f, winkAmount = 0f, gazeX = 0f, gazeY = 0f, mouthOpen = 0f, mouthWidth = 1f, browLiftL = 0f, browLiftR = 0f,
        )
        assertTrue("TurnAround must rotate rootYawDeg", abs(p1.rootYawDeg - p0.rootYawDeg) > 60f)
    }

    private fun zBounds(mesh: MeshData): Pair<Float, Float> {
        var minZ = Float.POSITIVE_INFINITY
        var maxZ = Float.NEGATIVE_INFINITY
        var i = 2
        while (i < mesh.vertices.size) {
            val z = mesh.vertices[i]
            if (z < minZ) minZ = z
            if (z > maxZ) maxZ = z
            i += 8
        }
        return minZ to maxZ
    }
}
