package app.shilex.android.ui.vrm

import app.shilex.android.assistant.Phase
import app.shilex.android.audio.AvatarAiIntent
import app.shilex.android.audio.SpeechSignal
import app.shilex.android.data.AssistantCategory
import app.shilex.android.ui.AnimeCharacterCatalog
import app.shilex.android.ui.AnimeEmotion
import app.shilex.android.ui.AnimePersonalityProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import kotlin.math.abs
import kotlin.math.sqrt

class VrmHumanoidSystemTest {

    private fun buildGlb(json: String): ByteArray {
        val rawJson = json.toByteArray(StandardCharsets.UTF_8)
        val pad = (4 - (rawJson.size % 4)) % 4
        val chunkLen = rawJson.size + pad
        val totalLen = 12 + 8 + chunkLen
        val buf = ByteBuffer.allocate(totalLen).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(0x46546C67) // "glTF"
        buf.putInt(2)
        buf.putInt(totalLen)
        buf.putInt(chunkLen)
        buf.putInt(0x4E4F534A) // "JSON"
        buf.put(rawJson)
        repeat(pad) { buf.put(' '.code.toByte()) }
        return buf.array()
    }

    private fun all53NodesJson(): String {
        return VrmBone.entries.joinToString(",") { """{"name":"${it.vrmName}"}""" } +
            """,{"name":"FaceMesh","mesh":0},{"name":"HairChain_0"},{"name":"HairChain_1"}"""
    }

    @Test
    fun glbParserAcceptsFullVrm1With53BonesExpressionsAndSpringBones() {
        val faceNodeIdx = VrmBone.entries.size
        val hair0 = faceNodeIdx + 1
        val hair1 = faceNodeIdx + 2
        val boneEntries = VrmBone.entries.mapIndexed { idx, bone ->
            """"${bone.vrmName}":{"node":$idx}"""
        }.joinToString(",")
        val json = """
            {
              "asset":{"version":"2.0"},
              "nodes":[${all53NodesJson()}],
              "meshes":[{"name":"Face","extras":{"targetNames":["aa","ih","ou","ee","oh"]}}],
              "extensions":{
                "VRMC_vrm":{
                  "specVersion":"1.0",
                  "meta":{"name":"Mina Pilot"},
                  "humanoid":{"humanBones":{$boneEntries}},
                  "expressions":{
                    "preset":{
                      "aa":{"morphTargetBinds":[{"node":$faceNodeIdx,"index":0,"weight":1.0}]},
                      "happy":{"morphTargetBinds":[{"node":$faceNodeIdx,"index":1,"weight":0.95}]},
                      "angry":{"morphTargetBinds":[{"node":$faceNodeIdx,"index":2,"weight":1.0}]},
                      "blink":{"morphTargetBinds":[{"node":$faceNodeIdx,"index":3,"weight":1.0}]}
                    }
                  }
                },
                "VRMC_springBone":{
                  "specVersion":"1.0",
                  "springs":[
                    {
                      "name":"BackHair",
                      "joints":[
                        {"node":$hair0,"stiffness":1.1,"gravityPower":0.3,"dragForce":0.45,"hitRadius":0.02},
                        {"node":$hair1,"stiffness":1.0,"gravityPower":0.3,"dragForce":0.45,"hitRadius":0.02}
                      ]
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val meta = GlbVrmParser.parseAndValidate(buildGlb(json))
        assertEquals(VrmModelFormat.Vrm1, meta.format)
        assertTrue(meta.validation.isValid)
        assertEquals("Mina Pilot", meta.title)
        assertEquals(55, meta.validation.totalMappedBones)
        assertEquals(VrmBone.entries.size, meta.validation.totalMappedBones)
        assertEquals(30, meta.validation.fingerBoneCount)
        assertTrue(meta.validation.missingRequiredBones.isEmpty())
        assertTrue(meta.expressionBindings.containsKey(VrmExpression.Aa))
        assertTrue(meta.expressionBindings.containsKey(VrmExpression.Happy))
        assertTrue(meta.expressionBindings.containsKey(VrmExpression.Angry))
        assertTrue(meta.expressionBindings.containsKey(VrmExpression.Oh))
        assertEquals(1, meta.springChains.size)
        assertEquals("BackHair", meta.springChains[0].name)
    }

    @Test
    fun glbParserSupportsVrm0AndRejectsInvalidOrIncompleteModels() {
        val requiredArray = VrmBone.requiredBones.mapIndexed { idx, bone ->
            """{"bone":"${bone.vrmName}","node":$idx}"""
        }.joinToString(",")
        val requiredNodes = VrmBone.requiredBones.joinToString(",") { """{"name":"${it.vrmName}"}""" } +
            """,{"name":"Face","mesh":0},{"name":"Skirt0"}"""
        val vrm0Json = """
            {
              "asset":{"version":"2.0"},
              "nodes":[$requiredNodes],
              "meshes":[{"name":"Face"}],
              "extensions":{
                "VRM":{
                  "meta":{"title":"Mina VRM0"},
                  "humanoid":{"humanBones":[$requiredArray]},
                  "blendShapeMaster":{
                    "blendShapeGroups":[
                      {"presetName":"joy","binds":[{"mesh":0,"index":0,"weight":100}]},
                      {"presetName":"a","binds":[{"mesh":0,"index":1,"weight":80}]}
                    ]
                  },
                  "secondaryAnimation":{
                    "boneGroups":[{"comment":"Skirt","bones":[${VrmBone.requiredBones.size + 1}],"stiffiness":1.2,"gravityPower":0.4,"dragForce":0.5}]
                  }
                }
              }
            }
        """.trimIndent()
        val meta0 = GlbVrmParser.parseAndValidate(buildGlb(vrm0Json))
        assertEquals(VrmModelFormat.Vrm0, meta0.format)
        assertTrue(meta0.validation.isValid)
        assertTrue(meta0.expressionBindings.containsKey(VrmExpression.Happy))
        assertEquals(0.8f, meta0.expressionBindings[VrmExpression.Aa]!!.first().weightMultiplier, 0.01f)
        assertEquals(1, meta0.springChains.size)

        // Corrupted magic bytes -> rejected cleanly
        val badMagic = ByteArray(64) { 0x11 }
        assertFalse(GlbVrmParser.parseAndValidate(badMagic).validation.isValid)

        // Valid GLB missing humanoid bones -> rejected cleanly
        val noBonesGlb = buildGlb("""{"asset":{"version":"2.0"},"nodes":[{"name":"StaticPlane"}]}""")
        val invalidMeta = GlbVrmParser.parseAndValidate(noBonesGlb)
        assertFalse(invalidMeta.validation.isValid)
        assertEquals(VrmBone.requiredBones.size, invalidMeta.validation.missingRequiredBones.size)
    }

    @Test
    fun realAvatarManifestContainsAll12CharactersWithMinaPilot() {
        val manifestFile = File("src/main/assets/avatars/avatar_manifest.json").takeIf { it.exists() }
            ?: File("app/src/main/assets/avatars/avatar_manifest.json")
        assertTrue("Manifest file must exist at assets/avatars/avatar_manifest.json", manifestFile.exists())
        val manifest = VrmAvatarManifest.parseJson(manifestFile.readText())
        assertEquals("f_cloud", manifest.pilotCharacterId)
        assertEquals(12, manifest.entries.size)
        val mina = manifest.entryFor("f_cloud")!!
        assertTrue(mina.isPilot)
        assertEquals("Mina", mina.name)
        assertEquals("avatars/f_cloud.vrm", mina.assetPath)
        assertEquals("avatars/f_cloud.glb", mina.fallbackAssetPath)
        assertEquals(1.64f, mina.heightMeters, 0.001f)
    }

    @Test
    fun glbParserDetectsFilamentNodeNameDracoAndMaterialCompatibility() {
        val requiredArray = VrmBone.entries.mapIndexed { idx, bone ->
            """"${bone.vrmName}":{"node":$idx}"""
        }.joinToString(",")
        val fullNodes = VrmBone.entries.joinToString(",") { """{"name":"${it.vrmName}"}""" } +
            """,{"name":"FaceMesh","mesh":0},{"name":"Hair_0"},{"name":"Hair_1"}"""
        val faceIdx = VrmBone.entries.size
        val fullJson = """
            {
              "asset":{"version":"2.0"},
              "nodes":[$fullNodes],
              "meshes":[{"name":"Face","extras":{"targetNames":["aa","ih","ou","ee","oh"]}}],
              "materials":[{"name":"MinaMat","pbrMetallicRoughness":{"baseColorFactor":[1,1,1,1]}}],
              "extensions":{
                "VRMC_vrm":{
                  "specVersion":"1.0",
                  "humanoid":{"humanBones":{$requiredArray}},
                  "expressions":{
                    "preset":{
                      "blink":{"morphTargetBinds":[{"node":$faceIdx,"index":0,"weight":1}]},
                      "happy":{"morphTargetBinds":[{"node":$faceIdx,"index":1,"weight":1}]},
                      "angry":{"morphTargetBinds":[{"node":$faceIdx,"index":2,"weight":1}]},
                      "sad":{"morphTargetBinds":[{"node":$faceIdx,"index":3,"weight":1}]},
                      "relaxed":{"morphTargetBinds":[{"node":$faceIdx,"index":4,"weight":1}]},
                      "surprised":{"morphTargetBinds":[{"node":$faceIdx,"index":5,"weight":1}]}
                    }
                  }
                },
                "VRMC_springBone":{
                  "springs":[{"name":"Hair","joints":[{"node":${faceIdx + 1}},{"node":${faceIdx + 2}}]}]
                }
              }
            }
        """.trimIndent()
        val fullReport = GlbVrmParser.parseAndValidate(buildGlb(fullJson)).validation
        assertTrue(fullReport.isValid)
        assertTrue(fullReport.supportsLocomotionAndPoses)
        assertTrue(fullReport.supportsFullFingerGestures)
        assertTrue(fullReport.supportsLipSyncVisemes)
        assertTrue(fullReport.supportsEmotionalFacialRig)
        assertTrue(fullReport.supportsSpringPhysics)
        assertTrue(fullReport.unnamedOrDuplicateNodeWarnings.isEmpty())
        assertTrue(fullReport.filamentCompatibilityWarnings.isEmpty())

        // Draco-compressed GLB -> rejected cleanly for Filament gltfio
        val dracoJson = """
            {
              "asset":{"version":"2.0"},
              "extensionsRequired":["KHR_draco_mesh_compression"],
              "nodes":[${VrmBone.requiredBones.joinToString(",") { """{"name":"${it.vrmName}"}""" }}],
              "meshes":[{"name":"Body"}]
            }
        """.trimIndent()
        val dracoReport = GlbVrmParser.parseAndValidate(buildGlb(dracoJson)).validation
        assertFalse(dracoReport.isValid)
        assertTrue(dracoReport.filamentCompatibilityWarnings.any { "KHR_draco_mesh_compression" in it })

        // Duplicate/unnamed bone node triggers Filament lookup warning
        val dupBoneMap = VrmBone.requiredBones.mapIndexed { idx, bone ->
            """"${bone.vrmName}":{"node":$idx}"""
        }.joinToString(",")
        val dupNodes = VrmBone.requiredBones.mapIndexed { idx, bone ->
            if (idx == 0) """{"name":""}""" else """{"name":"${bone.vrmName}"}"""
        }.joinToString(",")
        val dupReport = GlbVrmParser.parseAndValidate(
            buildGlb("""{"asset":{"version":"2.0"},"nodes":[$dupNodes],"extensions":{"VRMC_vrm":{"humanoid":{"humanBones":{$dupBoneMap}}}}}"""),
        ).validation
        assertTrue(dupReport.unnamedOrDuplicateNodeWarnings.isNotEmpty())
        assertFalse(dupReport.supportsLocomotionAndPoses)
    }

    @Test
    fun mathAndTwoBoneIkPreserveConstantRigidBoneLengthsAndNeverNan() {
        val t = Vec3(0.25f, 1.12f, -0.34f)
        val r = Quat.fromEulerDeg(18f, -35f, 12f)
        val s = Vec3(1.0f, 1.0f, 1.0f)
        val m = FloatArray(16)
        Mat4.writeTrs(m, t, r, s)
        val tOut = Mat4.translationOf(m)
        val rOut = Mat4.rotationOf(m)
        assertTrue((tOut - t).length() < 1e-4f)
        val dot = abs(r.x * rOut.x + r.y * rOut.y + r.z * rOut.z + r.w * rOut.w)
        assertTrue("Rotation round-trip dot=$dot", dot > 0.9995f)

        val upperLen = 0.28f
        val lowerLen = 0.25f
        val shoulder = Vec3(0.18f, 1.38f, 0f)
        val target = Vec3(0.32f, 1.56f, 0.20f)
        val pole = Vec3(0.45f, 1.24f, -0.05f)
        val ik = solveTwoBoneIk(
            rootPos = shoulder,
            targetPos = target,
            poleHintPos = pole,
            upperLen = upperLen,
            lowerLen = lowerLen,
            restUpperDir = Vec3(1f, 0f, 0f),
            restLowerDir = Vec3(1f, 0f, 0f),
        )
        val l1 = (ik.midJointWorldPos - shoulder).length()
        val l2 = (ik.endJointWorldPos - ik.midJointWorldPos).length()
        assertEquals("Upper arm bone length must never stretch", upperLen, l1, 1e-4f)
        assertEquals("Lower arm bone length must never stretch", lowerLen, l2, 1e-4f)
        assertTrue("Wrist should reach reachable target", (ik.endJointWorldPos - target).length() < 2e-3f)

        // Out-of-reach target clamps smoothly without stretching or NaN.
        val farTarget = Vec3(5f, 5f, 5f)
        val ikFar = solveTwoBoneIk(shoulder, farTarget, pole, upperLen, lowerLen, Vec3(1f, 0f, 0f), Vec3(1f, 0f, 0f))
        assertFalse(ikFar.midJointWorldPos.x.isNaN())
        assertTrue((ikFar.endJointWorldPos - shoulder).length() <= upperLen + lowerLen + 1e-3f)
    }

    @Test
    fun motionControllerDrivesAllActionsIndependentFingers3DTurnAndGenderGating() {
        val mina = AnimeCharacterCatalog.resolve(AssistantCategory.Female, "f_cloud")
        val male = AnimeCharacterCatalog.forCategory(AssistantCategory.Male).first()
        val ctrl = VrmMotionController()

        fun runAction(spec: app.shilex.android.ui.AnimeCharacterSpec, action: VrmActionMode, frames: Int = 35): VrmHumanoidPose {
            var last: VrmHumanoidPose? = null
            repeat(frames) {
                last = ctrl.step(
                    dtSeconds = 1f / 30f,
                    phase = Phase.Speaking,
                    spec = spec,
                    emotion = AnimeEmotion.Happy,
                    signal = SpeechSignal(hasLiveAudio = true, speakingEnvelope = 0.7f, visemeHint = "AA"),
                    fallbackLevel = 0.7f,
                    explicitActionOverride = action,
                )
            }
            return last!!
        }

        // Wave raises arm independently and activates all 30 finger bones.
        val wavePose = runAction(mina, VrmActionMode.Wave)
        assertEquals(VrmActionMode.Wave, wavePose.activeAction)
        assertEquals(30, wavePose.boneRotations.keys.count { it.isFinger })
        assertNotEquals(wavePose.boneRotations[VrmBone.RightUpperArm], Quat.IDENTITY)
        assertNotEquals(wavePose.boneRotations[VrmBone.RightLowerArm], Quat.IDENTITY)

        // Point extends right index while curling right middle finger differently.
        val pointPose = runAction(mina, VrmActionMode.Point)
        assertNotEquals(
            pointPose.boneRotations[VrmBone.RightIndexProximal],
            pointPose.boneRotations[VrmBone.RightMiddleProximal],
        )

        // Walk produces non-zero leg articulation; Sit lowers hips and bends knees strongly.
        val walkPose = runAction(mina, VrmActionMode.Walk, frames = 20)
        assertNotEquals(walkPose.boneRotations[VrmBone.LeftUpperLeg], Quat.IDENTITY)
        assertNotEquals(walkPose.boneRotations[VrmBone.RightLowerLeg], Quat.IDENTITY)

        val sitPose = runAction(mina, VrmActionMode.Sit, frames = 40)
        assertTrue("Sit must lower hips below rest height, got ${sitPose.hipsOffset.y}", sitPose.hipsOffset.y < -0.20f)

        // Jump transitions smoothly with positive airborne hips height during arc phase.
        ctrl.reset()
        var peakHipsY = Float.NEGATIVE_INFINITY
        repeat(40) {
            val p = ctrl.step(1f / 30f, Phase.Speaking, mina, AnimeEmotion.Excited, SpeechSignal(), explicitActionOverride = VrmActionMode.Jump)
            if (p.hipsOffset.y > peakHipsY) peakHipsY = p.hipsOffset.y
        }
        assertTrue("Jump must go airborne above ground, peakY=$peakHipsY", peakHipsY > 0.12f)

        // TurnAround performs genuine 3D root yaw rotation.
        ctrl.reset()
        var maxYaw = 0f
        repeat(50) {
            val p = ctrl.step(1f / 30f, Phase.Speaking, mina, AnimeEmotion.Happy, SpeechSignal(), explicitActionOverride = VrmActionMode.TurnAround)
            if (abs(p.rootYawDeg) > maxYaw) maxYaw = abs(p.rootYawDeg)
        }
        assertTrue("TurnAround must rotate root in 3D space, maxYaw=$maxYaw", maxYaw > 80f)

        // ArmsCrossed & HandsOnWaist & CheekTouch (female allowed).
        assertEquals(VrmActionMode.ArmsCrossed, runAction(mina, VrmActionMode.ArmsCrossed, 10).activeAction)
        assertEquals(VrmActionMode.HandsOnWaist, runAction(mina, VrmActionMode.HandsOnWaist, 10).activeAction)
        assertEquals(VrmActionMode.CheekTouch, runAction(mina, VrmActionMode.CheekTouch, 10).activeAction)

        // Strict male gender gating: Catwalk -> Walk, CheekTouch -> Stand.
        assertEquals(VrmActionMode.Walk, runAction(male, VrmActionMode.Catwalk, 8).activeAction)
        assertEquals(VrmActionMode.Stand, runAction(male, VrmActionMode.CheekTouch, 8).activeAction)
    }

    @Test
    fun expressionSolverMapsHindiMarathiVisemesAngryAndSpringPhysicsStaysBounded() {
        val mina = AnimeCharacterCatalog.resolve(AssistantCategory.Female, "f_cloud")
        val personality = AnimePersonalityProfile.forSpec(mina)
        val solver = VrmExpressionSolver()

        var out: VrmExpressionSolver.Output? = null
        repeat(15) {
            out = solver.solve(
                dtSeconds = 1f / 30f,
                phase = Phase.Speaking,
                emotion = AnimeEmotion.Happy,
                signal = SpeechSignal(
                    hasLiveAudio = true,
                    speakingEnvelope = 0.82f,
                    speakingPitch = 0.30f,
                    lowBandNorm = 0.82f,
                    visemeHint = "OU",
                ),
                fallbackLevel = 0.8f,
                userMessage = "namaste",
                reply = "tumhi kase ahat?",
                personality = personality,
            )
        }
        assertTrue("OU viseme should open during rounded vowel speech", (out!!.weights[VrmExpression.Ou] ?: 0f) > 0.35f)
        assertTrue("Happy blendshape should blend smoothly", (out!!.weights[VrmExpression.Happy] ?: 0f) > 0.45f)

        // Angry cue detected cleanly from AI intent / Hinglish / Marathi text without breaking enums.
        repeat(20) {
            out = solver.solve(
                dtSeconds = 1f / 30f,
                phase = Phase.Speaking,
                emotion = AnimeEmotion.Serious,
                signal = SpeechSignal(
                    avatarAiIntent = AvatarAiIntent(mood = "angry", serial = 1),
                    hasLiveAudio = false,
                ),
                fallbackLevel = 0f,
                userMessage = "gussa kyun ho?",
                reply = "",
                personality = personality,
            )
        }
        assertEquals("Angry", out!!.moodLabel)
        assertTrue((out!!.weights[VrmExpression.Angry] ?: 0f) > 0.65f)

        // SpringBone secondary physics stays bounded under extreme acceleration.
        val springs = VrmSpringPhysics()
        val chains = listOf(VrmSpringChain("TwinTail", listOf(10, 11, 12), stiffness = 1.2f, gravityPower = 0.4f, dragForce = 0.35f))
        var result: Map<Int, Quat> = emptyMap()
        repeat(30) {
            result = springs.step(
                dtSeconds = 0.03f,
                chains = chains,
                rootAccel = Vec3(40f, -30f, 35f),
                bodyTurnAngularVel = 500f,
                headYawDeg = 25f,
                headPitchDeg = -18f,
                bounceEnergy = 1.0f,
                isFemale = true,
            )
        }
        assertEquals(3, result.size)
        result.values.forEach { q ->
            val len = sqrt(q.x * q.x + q.y * q.y + q.z * q.z + q.w * q.w)
            assertEquals("Spring quaternion must stay normalized", 1f, len, 1e-3f)
        }
    }

    @Test
    fun bundledMinaVrmValidatesAllBonesVisemesSpringsAndDrivesController() {
        val vrmFile = File("src/main/assets/avatars/f_cloud.vrm").takeIf { it.exists() }
            ?: File("app/src/main/assets/avatars/f_cloud.vrm")
        assertTrue("Bundled Mina VRM must exist at assets/avatars/f_cloud.vrm", vrmFile.exists())

        val meta = vrmFile.inputStream().use { GlbVrmParser.parseAndValidate(it, vrmFile.length()) }
        val report = meta.validation
        assertEquals(VrmModelFormat.Vrm0, meta.format)
        assertTrue("Mina VRM must pass humanoid + Filament validation: ${report.errorMessage}", report.isValid)
        assertTrue("VRoid VRM 0.x face/toes orient along -Z", meta.facesNegativeZ)
        assertEquals(53, report.totalMappedBones)
        assertEquals(30, report.fingerBoneCount)
        assertTrue(report.supportsLocomotionAndPoses)
        assertTrue(report.supportsFullFingerGestures)
        assertTrue(report.supportsLipSyncVisemes)
        assertTrue(report.supportsEmotionalFacialRig)
        assertTrue(report.supportsSpringPhysics)
        assertTrue("All referenced node names must be non-empty & unique", report.unnamedOrDuplicateNodeWarnings.isEmpty())
        assertTrue("Expected expanded per-strand spring chains (>=20), got ${meta.springChains.size}", meta.springChains.size >= 20)
        assertTrue("Twintail chain should expand all 10 child joints", meta.springChains.any { it.jointNodeIndices.size >= 10 })

        // Step VrmMotionController with Mina's real SpringBone chains across key actions.
        val mina = AnimeCharacterCatalog.resolve(AssistantCategory.Female, "f_cloud")
        val ctrl = VrmMotionController()
        var lastPose: VrmHumanoidPose? = null
        listOf(
            VrmActionMode.Wave,
            VrmActionMode.Walk,
            VrmActionMode.Jump,
            VrmActionMode.Sit,
            VrmActionMode.TurnAround,
            VrmActionMode.CheekTouch,
        ).forEach { mode ->
            repeat(12) {
                lastPose = ctrl.step(
                    dtSeconds = 1f / 30f,
                    phase = Phase.Speaking,
                    spec = mina,
                    emotion = AnimeEmotion.Happy,
                    signal = SpeechSignal(hasLiveAudio = true, speakingEnvelope = 0.78f, visemeHint = "AA"),
                    fallbackLevel = 0.75f,
                    explicitActionOverride = mode,
                    springChains = meta.springChains,
                )
            }
        }
        val expectedSpringNodes = meta.springChains.sumOf { it.jointNodeIndices.size }
        assertTrue("All $expectedSpringNodes spring joints must animate", lastPose!!.springNodeRotations.size >= expectedSpringNodes)
    }

    @Test
    fun memoryGuardEnforcesBudgetAndGracefulFallbackOnLowMemoryDevices() {
        val assetBytes = 45_269_136L // 43.17 MB Mina VRM
        val healthy = VrmMemorySnapshot(
            jvmUsedMb = 48f,
            jvmMaxMb = 512f,
            nativeAllocatedMb = 62f,
            deviceAvailMb = 1200L,
            deviceTotalMb = 6144L,
            isLowMemorySystem = false,
            isLowRamDevice = false,
        )
        assertTrue(VrmMemoryGuard.checkLoadBudget(healthy, assetBytes).allowed)

        // Low-RAM Android Go device must reject 43 MB VRM cleanly.
        val lowRamGo = healthy.copy(isLowRamDevice = true)
        val goRes = VrmMemoryGuard.checkLoadBudget(lowRamGo, assetBytes)
        assertFalse(goRes.allowed)
        assertTrue(goRes.reason!!.contains("Low-RAM"))

        // System lowMemory flag triggers graceful fallback.
        val sysLow = healthy.copy(isLowMemorySystem = true)
        assertFalse(VrmMemoryGuard.checkLoadBudget(sysLow, assetBytes).allowed)

        // Insufficient free RAM triggers graceful fallback.
        val tightAvail = healthy.copy(deviceAvailMb = 95L)
        assertFalse(VrmMemoryGuard.checkLoadBudget(tightAvail, assetBytes).allowed)

        // Developer Lab manual fallback simulation switch works cleanly.
        assertFalse(VrmMemoryGuard.checkLoadBudget(healthy, assetBytes, forceLowMemoryFallback = true).allowed)
    }

    @Test
    fun devTestOverrideDrivesAllTenActionsVisemesExpressionsSpringsFingersAndBoneInspector() {
        val mina = AnimeCharacterCatalog.resolve(AssistantCategory.Female, "f_cloud")
        val springChains = listOf(VrmSpringChain("HairTail", listOf(200, 201), stiffness = 1.0f, gravityPower = 0.35f, dragForce = 0.45f))
        val ctrl = VrmMotionController()

        val requestedActions = listOf(
            VrmActionMode.Walk,
            VrmActionMode.Run,
            VrmActionMode.TurnAround,
            VrmActionMode.Wave,
            VrmActionMode.Point,
            VrmActionMode.Jump,
            VrmActionMode.Sit,
            VrmActionMode.Stand,
            VrmActionMode.NodYes,
            VrmActionMode.ShakeNo,
        )
        requestedActions.forEach { action ->
            var lastPose: VrmHumanoidPose? = null
            repeat(18) {
                lastPose = ctrl.step(
                    dtSeconds = 1f / 30f,
                    phase = Phase.Speaking,
                    spec = mina,
                    emotion = AnimeEmotion.Neutral,
                    signal = SpeechSignal(hasLiveAudio = true, speakingEnvelope = 0.8f, visemeHint = "AA"),
                    springChains = springChains,
                    devOverride = VrmDevTestOverride(actionOverride = action),
                )
            }
            assertEquals("Action override must activate $action", action, lastPose!!.activeAction)
            assertFalse("Hips Y must never NaN on $action", lastPose!!.hipsOffset.y.isNaN())
            assertTrue("All 30 finger bones must stay populated on $action", lastPose!!.boneRotations.keys.count { it.isFinger } == 30)
        }

        // Forced expression, forced viseme, blink/wink, gaze, SpringBone off vs on + impulse, finger pose & bone inspect.
        val forcedPose = ctrl.step(
            dtSeconds = 1f / 30f,
            phase = Phase.Off,
            spec = mina,
            emotion = AnimeEmotion.Neutral,
            signal = SpeechSignal(),
            springChains = springChains,
            devOverride = VrmDevTestOverride(
                actionOverride = VrmActionMode.Stand,
                forcedViseme = VrmExpression.Oh,
                simulatedSpeechLevel = 0.88f,
                forcedExpression = VrmExpression.Happy,
                forcedExpressionWeight = 0.92f,
                forceBlink = true,
                gazeYawDeg = 14f,
                gazePitchDeg = -8f,
                springPhysicsEnabled = false,
                leftFingerPoseOverride = FingerPose.Peace,
                rightFingerPoseOverride = FingerPose.GentleFist,
                inspectBone = VrmBone.Neck,
                inspectBoneDeg = 35f,
            ),
        )
        assertEquals(0.88f, forcedPose.expressions[VrmExpression.Oh]!!, 0.01f)
        assertEquals(0.92f, forcedPose.expressions[VrmExpression.Happy]!!, 0.01f)
        assertEquals(1.0f, forcedPose.expressions[VrmExpression.Blink]!!, 0.01f)
        assertTrue(forcedPose.expressions[VrmExpression.LookRight]!! > 0.8f)
        assertTrue("Spring rotations must be empty when disabled", forcedPose.springNodeRotations.isEmpty())
        assertNotEquals(Quat.IDENTITY, forcedPose.boneRotations[VrmBone.Neck])
        assertNotEquals(forcedPose.boneRotations[VrmBone.LeftIndexProximal], forcedPose.boneRotations[VrmBone.RightIndexProximal])

        // Re-enabling spring physics + firing an impulse populates spring rotations without NaN.
        val impulsePose = ctrl.step(
            dtSeconds = 1f / 30f,
            phase = Phase.Off,
            spec = mina,
            emotion = AnimeEmotion.Neutral,
            signal = SpeechSignal(),
            springChains = springChains,
            devOverride = VrmDevTestOverride(
                springPhysicsEnabled = true,
                springImpulseSerial = 1,
            ),
        )
        assertEquals(2, impulsePose.springNodeRotations.size)

        // Navigator & Diagnostic log state
        VrmDeveloperNavigator.open()
        assertTrue(VrmDeveloperNavigator.open.value)
        VrmDeveloperNavigator.close()
        assertFalse(VrmDeveloperNavigator.open.value)

        VrmDiagnosticLog.clear()
        VrmDiagnosticLog.info("unit-test-entry")
        assertTrue(VrmDiagnosticLog.entries.value.any { it.message == "unit-test-entry" })
        VrmDiagnosticLog.clear()
        assertTrue(VrmDiagnosticLog.entries.value.isEmpty())
    }

    private class FakeApkAssetAccess(
        override val filesDir: File,
        private val realAssetsRoot: File,
        private val overrides: Map<String, ByteArray> = emptyMap(),
        private val blockedPaths: Set<String> = emptySet(),
    ) : VrmAssetAccess {
        val openCounts = LinkedHashMap<String, Int>()

        override fun openAsset(assetPath: String): InputStream {
            openCounts[assetPath] = (openCounts[assetPath] ?: 0) + 1
            if (assetPath in blockedPaths) {
                throw FileNotFoundException("Blocked test asset: $assetPath")
            }
            overrides[assetPath]?.let { return ByteArrayInputStream(it) }
            val file = File(realAssetsRoot, assetPath)
            if (!file.isFile) throw FileNotFoundException("Missing asset: $assetPath")
            return FileInputStream(file)
        }

        override fun assetLengthOrNull(assetPath: String): Long? {
            if (assetPath in blockedPaths) return null
            overrides[assetPath]?.let { return it.size.toLong() }
            val file = File(realAssetsRoot, assetPath)
            return if (file.isFile) file.length() else null
        }

        override fun listAssets(dir: String): List<String> {
            val sub = File(realAssetsRoot, dir)
            return sub.list()?.filter { "$dir/$it" !in blockedPaths }.orEmpty()
        }
    }

    private fun resolveRealAssetsRoot(): File {
        return File("src/main/assets").takeIf { it.isDirectory }
            ?: File("app/src/main/assets")
    }

    @Test
    fun bundledMinaExtractsAtomicallyWithExactSizeVerificationAndPreventsDuplicateCopies() {
        val tempFilesDir = Files.createTempDirectory("jarvis_vrm_extract_test").toFile()
        try {
            VrmAssetRepository.invalidateCache()
            val access = FakeApkAssetAccess(
                filesDir = tempFilesDir,
                realAssetsRoot = resolveRealAssetsRoot(),
            )

            // 1. First load discovers bundled avatars/f_cloud.vrm via AssetManager.open and extracts atomically.
            val first = VrmAssetRepository.loadAndValidateWithAccess(access, VrmAssetRepository.MINA_CHARACTER_ID)
            assertTrue("Expected Available for Mina, got $first", first is VrmAssetResolution.Available)
            val avail = first as VrmAssetResolution.Available
            assertEquals(VrmModelFormat.Vrm0, avail.metadata.format)
            assertEquals(VrmAssetRepository.MINA_EXPECTED_BYTES, avail.source.byteSize)

            val extractedFile = File(tempFilesDir, "avatars/f_cloud.vrm")
            assertTrue("Extracted physical file must exist at filesDir/avatars/f_cloud.vrm", extractedFile.isFile)
            assertEquals(45_269_136L, extractedFile.length())
            assertTrue(avail.source is VrmAssetSource.SideloadedFile)

            // Verify zero leftover .tmp files and valid direct ByteBuffer read for Filament.
            val tmpLeftovers = File(tempFilesDir, "avatars").listFiles().orEmpty().filter { ".tmp." in it.name }
            assertTrue("No temp files should remain: $tmpLeftovers", tmpLeftovers.isEmpty())

            val directBuf = (avail.source as VrmAssetSource.SideloadedFile).readDirectBufferFromFile()
            assertTrue(directBuf.isDirect)
            assertEquals(45_269_136, directBuf.remaining())
            directBuf.order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(0x46546C67, directBuf.getInt(0)) // "glTF" magic

            val openCountAfterExtract = access.openCounts[VrmAssetRepository.MINA_ASSET_PATH] ?: 0
            assertEquals("Bundled VRM should only be opened once during extraction", 1, openCountAfterExtract)

            // 2. Second load hits verified cache file WITHOUT re-copying from AssetManager.
            val second = VrmAssetRepository.loadAndValidateWithAccess(access, VrmAssetRepository.MINA_CHARACTER_ID)
            assertTrue(second is VrmAssetResolution.Available)
            assertEquals(1, access.openCounts[VrmAssetRepository.MINA_ASSET_PATH] ?: 0)
            assertTrue(VrmAssetRepository.hasReal3DModelWithAccess(access, VrmAssetRepository.MINA_CHARACTER_ID))
        } finally {
            VrmAssetRepository.invalidateCache()
            tempFilesDir.deleteRecursively()
        }
    }

    @Test
    fun corruptedCacheAutoHealsFromApkAssetAndCorruptOrMissingAssetsFailGracefully() {
        val tempFilesDir = Files.createTempDirectory("jarvis_vrm_corrupt_test").toFile()
        try {
            VrmAssetRepository.invalidateCache()
            val avatarsDir = File(tempFilesDir, "avatars").apply { mkdirs() }
            val minaCache = File(avatarsDir, "f_cloud.vrm")

            // 1. Pre-existing truncated/corrupt cache file for Mina must auto-heal from APK assets/avatars/f_cloud.vrm.
            minaCache.writeBytes(ByteArray(512) { 0x42 })
            val healthyAccess = FakeApkAssetAccess(tempFilesDir, resolveRealAssetsRoot())
            val healed = VrmAssetRepository.loadAndValidateWithAccess(healthyAccess, "f_cloud")
            assertTrue("Truncated cache should self-heal from APK asset: $healed", healed is VrmAssetResolution.Available)
            assertEquals(45_269_136L, minaCache.length())

            // 2. Missing asset for another character cleanly reports MissingAsset so 2D cutout fallback activates.
            val missing = VrmAssetRepository.loadAndValidateWithAccess(healthyAccess, "f_cyber")
            assertTrue(missing is VrmAssetResolution.MissingAsset)
            assertFalse(VrmAssetRepository.hasReal3DModelWithAccess(healthyAccess, "f_cyber"))

            // 3. Corrupted bundled asset (bad bytes / wrong size) is rejected as InvalidAsset cleanly.
            val corruptCacheDir = Files.createTempDirectory("jarvis_vrm_bad_bundle").toFile()
            try {
                VrmAssetRepository.invalidateCache()
                val badAccess = FakeApkAssetAccess(
                    filesDir = corruptCacheDir,
                    realAssetsRoot = resolveRealAssetsRoot(),
                    overrides = mapOf("avatars/f_cloud.vrm" to ByteArray(256) { 0x7F }),
                    blockedPaths = setOf("avatars/f_cloud.glb"),
                )
                val badRes = VrmAssetRepository.loadAndValidateWithAccess(badAccess, "f_cloud")
                assertTrue("Corrupt bundled VRM must fail validation, got $badRes", badRes is VrmAssetResolution.InvalidAsset)
                assertFalse(File(corruptCacheDir, "avatars/f_cloud.vrm").exists())
            } finally {
                corruptCacheDir.deleteRecursively()
            }

            // 4. Even if avatar_manifest.json fails to open, Mina fallback manifest still resolves & extracts f_cloud.vrm.
            val noManifestDir = Files.createTempDirectory("jarvis_vrm_nomani").toFile()
            try {
                VrmAssetRepository.invalidateCache()
                val noManifestAccess = FakeApkAssetAccess(
                    filesDir = noManifestDir,
                    realAssetsRoot = resolveRealAssetsRoot(),
                    blockedPaths = setOf("avatars/avatar_manifest.json"),
                )
                val res = VrmAssetRepository.loadAndValidateWithAccess(noManifestAccess, "f_cloud")
                assertTrue("Mina pilot must resolve even without manifest JSON, got $res", res is VrmAssetResolution.Available)
            } finally {
                noManifestDir.deleteRecursively()
            }

            // 5. Corrupted sideloaded file when no bundled asset exists reports InvalidAsset cleanly.
            File(avatarsDir, "f_cyber.vrm").writeBytes(ByteArray(128) { 0x11 })
            VrmAssetRepository.invalidateCache("f_cyber")
            val invalidSideload = VrmAssetRepository.loadAndValidateWithAccess(healthyAccess, "f_cyber")
            assertTrue(invalidSideload is VrmAssetResolution.InvalidAsset)
        } finally {
            VrmAssetRepository.invalidateCache()
            tempFilesDir.deleteRecursively()
        }
    }

    @Test
    fun realMinaBlendshapeMappingsPreserveHonestCountsAndTargetNames() {
        val tempFilesDir = Files.createTempDirectory("jarvis_vrm_expr_audit").toFile()
        try {
            VrmAssetRepository.invalidateCache()
            val access = FakeApkAssetAccess(tempFilesDir, resolveRealAssetsRoot())
            val res = VrmAssetRepository.loadAndValidateWithAccess(access, "f_cloud") as VrmAssetResolution.Available
            val meta = res.metadata
            val map = meta.expressionBindings

            // Real Mina (Jade R6 Green) VRM 0.x preset & Japanese targetName binds:
            assertEquals("Joy + Fun preset binds to Happy", 3, map[VrmExpression.Happy]?.size ?: 0)
            assertEquals(1, map[VrmExpression.Angry]?.size ?: 0)
            assertEquals(2, map[VrmExpression.Sad]?.size ?: 0)
            assertEquals("Japanese なごみ morph target", 1, map[VrmExpression.Relaxed]?.size ?: 0)
            assertEquals("Japanese びっくり morph target", 1, map[VrmExpression.Surprised]?.size ?: 0)
            assertEquals("Neutral rest expression legitimately has 0 morph binds", 0, map[VrmExpression.Neutral]?.size ?: 0)

            // Visemes & eye controls
            listOf(VrmExpression.Aa, VrmExpression.Ih, VrmExpression.Ou, VrmExpression.Ee, VrmExpression.Oh).forEach { v ->
                assertTrue("Expected viseme $v to be bound", (map[v]?.size ?: 0) >= 1)
            }
            listOf(VrmExpression.Blink, VrmExpression.BlinkLeft, VrmExpression.BlinkRight).forEach { b ->
                assertTrue("Expected blink $b to be bound", (map[b]?.size ?: 0) >= 1)
            }
            assertEquals(76, meta.meshMorphTargetNames.size)
            assertTrue("Should honestly report unmapped custom/ARKit groups", meta.unmappedBlendShapeGroups.size >= 50)
        } finally {
            VrmAssetRepository.invalidateCache()
            tempFilesDir.deleteRecursively()
        }
    }

    @Test
    fun preflightRejectsTmpMissingWrongSizeAndCorruptHeadersBeforeFilament() {
        val dir = Files.createTempDirectory("jarvis_vrm_preflight").toFile()
        try {
            // 1. Temporary files must never be handed to Filament.
            val tmp = File(dir, "f_cloud.vrm.tmp.1234").apply { writeBytes(ByteArray(64)) }
            assertTrue(runCatching { VrmAssetPreflight.verifyReadableFile(tmp, 64L) }.isFailure)

            // 2. Nonexistent file fails at FILE_PREFLIGHT.
            val missing = File(dir, "missing.vrm")
            val missErr = runCatching { VrmAssetPreflight.verifyReadableFile(missing, 45_269_136L) }.exceptionOrNull()
            assertTrue(missErr!!.message!!.contains("FILE_PREFLIGHT"))

            // 3. Size mismatch fails at SIZE_VERIFICATION.
            val wrongSize = File(dir, "short.vrm").apply { writeBytes(ByteArray(128)) }
            val sizeErr = runCatching { VrmAssetPreflight.verifyReadableFile(wrongSize, 45_269_136L) }.exceptionOrNull()
            assertTrue(sizeErr!!.message!!.contains("SIZE_VERIFICATION"))

            // 4. Corrupt header bytes fail at HEADER_CHECK.
            val badHdr = File(dir, "badhdr.vrm").apply { writeBytes(ByteArray(64) { 0x55 }) }
            val hdrErr = runCatching { VrmAssetPreflight.verifyReadableFile(badHdr, 64L) }.exceptionOrNull()
            assertTrue(hdrErr!!.message!!.contains("HEADER_CHECK"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun concurrentAsyncExtractionCompletesOnceBeforeRendererReadsBufferAndPreservesOther11Fallbacks() {
        val tempFilesDir = Files.createTempDirectory("jarvis_vrm_concurrent").toFile()
        try {
            VrmAssetRepository.invalidateCache()
            val access = FakeApkAssetAccess(tempFilesDir, resolveRealAssetsRoot())

            // Simulate AnimeTalkingAvatar + VrmDeveloperTestScreen resolving f_cloud concurrently on background threads.
            val results = mutableListOf<VrmAssetResolution>()
            val threads = List(3) {
                Thread {
                    val res = VrmAssetRepository.loadAndValidateWithAccess(access, "f_cloud")
                    synchronized(results) { results += res }
                }.also { it.start() }
            }
            threads.forEach { it.join() }

            assertEquals(3, results.size)
            results.forEach { res ->
                assertTrue("Every concurrent caller must receive verified Available asset", res is VrmAssetResolution.Available)
                val avail = res as VrmAssetResolution.Available
                val src = avail.source as VrmAssetSource.SideloadedFile
                val f = File(src.filePath)
                assertTrue(f.exists() && f.isFile && f.canRead())
                assertEquals(45_269_136L, f.length())
                val direct = src.readDirectBufferFromFile()
                assertTrue(direct.isDirect && direct.remaining() == 45_269_136)
            }
            // Synchronization ensures bundled APK asset is extracted only ONCE!
            assertEquals(1, access.openCounts["avatars/f_cloud.vrm"] ?: 0)

            // All other 11 characters stay on 2D fallback with explicit stage diagnostics and no regression.
            val manifest = VrmAssetRepository.loadManifestWithAccess(access)
            val other11 = manifest.entries.keys.filter { it != "f_cloud" }
            assertEquals(11, other11.size)
            other11.forEach { id ->
                assertFalse(VrmAssetRepository.hasReal3DModelWithAccess(access, id))
                val missing = VrmAssetRepository.loadAndValidateWithAccess(access, id) as VrmAssetResolution.MissingAsset
                assertEquals("ASSET_MANAGER_OPEN", missing.failedStage)
                assertTrue(missing.diagnosticDetail!!.contains("f_cloud.vrm"))
            }
        } finally {
            VrmAssetRepository.invalidateCache()
            tempFilesDir.deleteRecursively()
        }
    }

    @Test
    fun filamentNativeRuntimeInitializesFilamentAndGltfioAndReportsNativeInitStageOnLinkError() {
        try {
            FilamentNativeRuntime.resetForTesting()
            val sequence = mutableListOf<String>()
            FilamentNativeRuntime.ensureLoaded(
                initFilament = { sequence += "filament" },
                initGltfio = { sequence += "gltfio" },
            )
            // Idempotent second call must not reload libraries repeatedly.
            FilamentNativeRuntime.ensureLoaded(
                initFilament = { sequence += "filament-repeat" },
                initGltfio = { sequence += "gltfio-repeat" },
            )
            assertEquals(listOf("filament", "gltfio"), sequence)

            // UnsatisfiedLinkError surfaces clear NATIVE_INIT diagnostic instead of opaque crash.
            FilamentNativeRuntime.resetForTesting()
            val linkErr = runCatching {
                FilamentNativeRuntime.ensureLoaded(
                    initFilament = {},
                    initGltfio = { throw UnsatisfiedLinkError("libgltfio-jni.so missing") },
                )
            }.exceptionOrNull()
            assertTrue(linkErr is IllegalStateException)
            assertTrue(linkErr!!.message!!.contains("NATIVE_INIT"))
            assertTrue(linkErr.message!!.contains("libgltfio-jni.so missing"))
        } finally {
            FilamentNativeRuntime.resetForTesting()
        }
    }
}



