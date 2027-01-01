package app.shilex.android.ui.vrm

import app.shilex.android.assistant.Phase
import app.shilex.android.audio.SpeechSignal
import app.shilex.android.data.AssistantAvatarSize
import app.shilex.android.data.AssistantCategory
import app.shilex.android.ui.AnimeCharacterCatalog
import app.shilex.android.ui.AnimeEmotion
import app.shilex.android.ui.AnimePersonalityProfile
import app.shilex.android.ui.AssistantOverlayFraming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt

class VrmUpgradeRegressionTest {

    @Test
    fun skirtSpringIgnoresHeadNodAndClearsForwardThighsWithoutNaN() {
        val skirtFront = VrmSpringChain(
            name = "Skirt_Front_L",
            jointNodeIndices = listOf(10, 11),
            stiffness = 0.6f,
            gravityPower = 0.1f,
            dragForce = 0.45f,
            role = VrmSpringRole.Skirt,
            radialDirX = -0.35f,
            radialDirZ = 0.94f,
        )

        val physicsA = VrmSpringPhysics()
        val physicsB = VrmSpringPhysics()
        var rotA: Map<Int, Quat> = emptyMap()
        var rotB: Map<Int, Quat> = emptyMap()
        repeat(24) {
            rotA = physicsA.step(
                dtSeconds = 1f / 60f,
                chains = listOf(skirtFront),
                rootAccel = Vec3.ZERO,
                bodyTurnAngularVel = 0f,
                headYawDeg = 0f,
                headPitchDeg = 0f,
                bounceEnergy = 0f,
                isFemale = true,
            )
            rotB = physicsB.step(
                dtSeconds = 1f / 60f,
                chains = listOf(skirtFront),
                rootAccel = Vec3.ZERO,
                bodyTurnAngularVel = 0f,
                headYawDeg = 28f,
                headPitchDeg = -25f,
                bounceEnergy = 0f,
                isFemale = true,
            )
        }
        assertEquals(
            "Skirt rotation must not react to head yaw/pitch nods",
            rotA.getValue(10).x,
            rotB.getValue(10).x,
            0.0005f,
        )
        assertEquals(rotA.getValue(10).z, rotB.getValue(10).z, 0.0005f)

        // Raising the left thigh forward (Sit/Walk) flares the front-left skirt panel outward (-pitchX).
        val sitPhysics = VrmSpringPhysics()
        var sitRot: Map<Int, Quat> = emptyMap()
        repeat(36) {
            sitRot = sitPhysics.step(
                dtSeconds = 1f / 60f,
                chains = listOf(skirtFront),
                rootAccel = Vec3.ZERO,
                bodyTurnAngularVel = 0f,
                headYawDeg = 0f,
                headPitchDeg = 0f,
                bounceEnergy = 0f,
                isFemale = true,
                leftThighForwardDeg = 65f,
                rightThighForwardDeg = 65f,
                pelvisPitchDeg = 4f,
            )
        }
        val sitQ = sitRot.getValue(11)
        val idleQ = rotA.getValue(11)
        assertTrue(
            "Front skirt panel must pitch further outward when thighs lift forward (sit=${sitQ.x}, idle=${idleQ.x})",
            sitQ.x < idleQ.x - 0.05f,
        )

        // Extreme frame spikes & huge acceleration must stay bounded and finite.
        var spikeRot: Map<Int, Quat> = emptyMap()
        repeat(20) {
            spikeRot = sitPhysics.step(
                dtSeconds = 5.0f,
                chains = listOf(skirtFront),
                rootAccel = Vec3(500f, -500f, 500f),
                bodyTurnAngularVel = 12_000f,
                headYawDeg = 90f,
                headPitchDeg = 90f,
                bounceEnergy = 10f,
                isFemale = true,
                leftThighForwardDeg = 120f,
                rightThighForwardDeg = -90f,
            )
        }
        spikeRot.values.forEach { q ->
            assertFalse(q.x.isNaN() || q.y.isNaN() || q.z.isNaN() || q.w.isNaN())
            val len = sqrt(q.x * q.x + q.y * q.y + q.z * q.z + q.w * q.w)
            assertEquals(1f, len, 0.01f)
        }
    }

    @Test
    fun expressionSolverKeepsEyesOpenOnHappyFunnyAndBoundsAutoGaze() {
        val solver = VrmExpressionSolver()
        val mina = AnimeCharacterCatalog.resolve(AssistantCategory.Female, "f_cloud")
        val personality = AnimePersonalityProfile.forSpec(mina)

        val funnyBlinkSamples = mutableListOf<Float>()
        repeat(180) {
            val out = solver.solve(
                dtSeconds = 1f / 60f,
                phase = Phase.Speaking,
                emotion = AnimeEmotion.Funny,
                signal = SpeechSignal(hasLiveAudio = true, speakingEnvelope = 0.55f),
                fallbackLevel = 0.55f,
                userMessage = "koi joke sunao",
                reply = "haha suno ek mast joke!",
                personality = personality,
            )
            funnyBlinkSamples += (out.weights[VrmExpression.Blink] ?: 0f)
            assertTrue(
                "Funny Happy weight should remain balanced (< 0.70f), got ${out.weights[VrmExpression.Happy]}",
                (out.weights[VrmExpression.Happy] ?: 0f) <= 0.70f,
            )
            assertTrue(
                "Auto gaze yaw must stay bounded",
                abs(out.eyeYawDeg) <= VrmExpressionSolver.MAX_AUTO_GAZE_YAW + 0.01f,
            )
            assertTrue(
                "Auto gaze pitch must stay bounded",
                abs(out.eyePitchDeg) <= VrmExpressionSolver.MAX_AUTO_GAZE_PITCH + 0.01f,
            )
        }
        // Majority of frames on Funny must have eyes wide open (< 0.15f blink), never stuck >= 0.35f.
        val openFrames = funnyBlinkSamples.count { it < 0.15f }
        assertTrue("Eyes must remain open on most Funny frames ($openFrames/180)", openFrames >= 120)
    }

    @Test
    fun glbParserCapsVrm0JoyEyeShutAndAssignsSkirtRadialDirection() {
        val glb = buildSyntheticVrm0Glb()
        val meta = GlbVrmParser.parseAndValidate(glb)
        assertTrue("Synthetic VRM 0.x should validate cleanly: ${meta.validation.errorMessage}", meta.validation.isValid)
        assertEquals(VrmModelFormat.Vrm0, meta.format)

        val happyBindings = meta.expressionBindings[VrmExpression.Happy].orEmpty()
        assertEquals("Expected both grin (0) and joy-eye-shut (1) binds", 2, happyBindings.size)
        val grin = happyBindings.first { it.morphIndex == 0 }
        val eyeShut = happyBindings.first { it.morphIndex == 1 }
        assertEquals(1.0f, grin.weightMultiplier, 0.001f)
        assertTrue(
            "笑い / joy_eye_close inside multi-bind VRM0 Happy must be capped <= 0.34f, got ${eyeShut.weightMultiplier}",
            eyeShut.weightMultiplier <= 0.341f,
        )

        val skirtChain = meta.springChains.firstOrNull { it.role == VrmSpringRole.Skirt }
        assertTrue("Skirt spring chain must be classified as VrmSpringRole.Skirt", skirtChain != null)
        // Node translation in VRM 0.x faces -Z, so model Z = -0.15 flips to controller +Z (front).
        assertTrue(
            "Front skirt chain on VRM 0.x (-Z face) must map to positive controller radialDirZ, got ${skirtChain!!.radialDirZ}",
            skirtChain.radialDirZ > 0.5f,
        )
    }

    @Test
    fun motionControllerAlignsEyeBonePitchWithLookUpMorphAndTransitionsSmoothly() {
        val controller = VrmMotionController()
        val mina = AnimeCharacterCatalog.resolve(AssistantCategory.Female, "f_cloud")

        // Verify gaze pitch sign: when LookUp morph > 0 (gaze up), LeftEye bone pitchX MUST be negative.
        var sawLookUp = false
        repeat(180) {
            val pose = controller.step(
                dtSeconds = 1f / 60f,
                phase = Phase.Listening,
                spec = mina,
                emotion = AnimeEmotion.Thinking,
                signal = SpeechSignal(),
                userMessage = "soch ke batao",
            )
            val lookUp = pose.expressions[VrmExpression.LookUp] ?: 0f
            val eyeQ = pose.boneRotations[VrmBone.LeftEye]
            if (lookUp > 0.08f && eyeQ != null) {
                sawLookUp = true
                assertTrue(
                    "LeftEye bone must pitch negative X when LookUp morph is positive (lookUp=$lookUp, q.x=${eyeQ.x})",
                    eyeQ.x < 0f,
                )
            }
        }
        assertTrue("Expected Thinking pose to drive upward eye gaze", sawLookUp)

        // Smooth transition continuity across full action sequence.
        val actions = listOf(
            VrmActionMode.Idle,
            VrmActionMode.Walk,
            VrmActionMode.Catwalk,
            VrmActionMode.Wave,
            VrmActionMode.Sit,
            VrmActionMode.Stand,
        )
        var prevHips: Vec3? = null
        var maxSingleFrameHipsStep = 0f
        actions.forEach { action ->
            repeat(45) {
                val pose = controller.step(
                    dtSeconds = 1f / 60f,
                    phase = Phase.Speaking,
                    spec = mina,
                    emotion = AnimeEmotion.Happy,
                    signal = SpeechSignal(hasLiveAudio = true, speakingEnvelope = 0.5f),
                    explicitActionOverride = action,
                )
                prevHips?.let { prev ->
                    val dx = pose.hipsOffset.x - prev.x
                    val dy = pose.hipsOffset.y - prev.y
                    val dz = pose.hipsOffset.z - prev.z
                    val dist = sqrt(dx * dx + dy * dy + dz * dz)
                    if (dist > maxSingleFrameHipsStep) maxSingleFrameHipsStep = dist
                }
                prevHips = pose.hipsOffset
                pose.boneRotations.values.forEach { q ->
                    assertFalse(q.x.isNaN() || q.y.isNaN() || q.z.isNaN() || q.w.isNaN())
                    val len = sqrt(q.x * q.x + q.y * q.y + q.z * q.z + q.w * q.w)
                    assertEquals(1f, len, 0.02f)
                }
            }
        }
        assertTrue(
            "Hips transitions must remain smooth without teleports (max step=$maxSingleFrameHipsStep m)",
            maxSingleFrameHipsStep < 0.08f,
        )
    }

    @Test
    fun assistantOverlayFramingUsesPortraitRatioAndSafeMarginsAcrossScreens() {
        val screens = listOf(
            360f to 640f,
            412f to 915f,
            840f to 390f,
            1024f to 1366f,
        )
        screens.forEach { (w, h) ->
            val small = AssistantOverlayFraming.computeFloatingOverlay(w, h, AssistantAvatarSize.Compact, isAnime = true, isActive = true)
            val medium = AssistantOverlayFraming.computeFloatingOverlay(w, h, AssistantAvatarSize.Medium, isAnime = true, isActive = true)
            val large = AssistantOverlayFraming.computeFloatingOverlay(w, h, AssistantAvatarSize.Large, isAnime = true, isActive = true)

            listOf(small, medium, large).forEach { frame ->
                assertEquals(AssistantOverlayFraming.ANIME_PORTRAIT_ASPECT, frame.widthDp / frame.heightDp, 0.01f)
                assertTrue("Horizontal safe margin violated on ${w}x$h", frame.widthDp + frame.safeMarginHorizontalDp * 2f <= w + 0.5f)
                assertTrue("Vertical safe margin violated on ${w}x$h", frame.heightDp + frame.safeMarginTopDp + frame.safeMarginBottomDp <= h + 0.5f)
            }
            assertTrue("Compact must be <= Medium on ${w}x$h", small.heightDp <= medium.heightDp + 0.1f)
            assertTrue("Medium must be <= Large on ${w}x$h", medium.heightDp <= large.heightDp + 0.1f)

            val dock = AssistantOverlayFraming.computeAssistDock(w, h, AssistantAvatarSize.Medium, isAnime = true)
            assertEquals(AssistantOverlayFraming.ANIME_PORTRAIT_ASPECT, dock.widthDp / dock.heightDp, 0.01f)

            val orb = AssistantOverlayFraming.computeFloatingOverlay(w, h, AssistantAvatarSize.Large, isAnime = false, isActive = true)
            assertEquals("Classic 4:4 Orb must stay square", 1f, orb.widthDp / orb.heightDp, 0.001f)
        }
        assertTrue(
            "Default camera near plane must be >= 0.12f for close eye depth precision",
            VrmCameraFraming.DEFAULT_NEAR >= 0.12f,
        )
    }

    @Test
    fun idleAndListeningStayCalmWithoutLoopingAndWaveCuePlaysOnce() {
        val controller = VrmMotionController()
        val mina = AnimeCharacterCatalog.resolve(AssistantCategory.Female, "f_cloud")

        // Word-boundary safety: substrings like "nahi", "this", "which" must NOT trigger Wave!
        assertEquals(null, VrmActionMode.detectActionCue("nahi samajh aaya", AssistantCategory.Female))
        assertEquals(null, VrmActionMode.detectActionCue("which one is this", AssistantCategory.Female))
        assertEquals(VrmActionMode.Wave, VrmActionMode.detectActionCue("hello mina wave", AssistantCategory.Female))

        // 15 seconds in Phase.Off must stay calm Idle (zero looping gestures).
        repeat(900) {
            val pose = controller.step(
                dtSeconds = 1f / 60f,
                phase = Phase.Off,
                spec = mina,
                emotion = AnimeEmotion.Happy,
                signal = SpeechSignal(),
            )
            assertEquals("Phase.Off must stay calm Idle without looping", VrmActionMode.Idle, pose.activeAction)
        }

        // 15 seconds in Phase.Listening with plain question must stay attentive Poise.
        repeat(900) {
            val pose = controller.step(
                dtSeconds = 1f / 60f,
                phase = Phase.Listening,
                spec = mina,
                emotion = AnimeEmotion.Listening,
                signal = SpeechSignal(turnSerial = 1),
                userMessage = "nahi mujhe weather batao",
            )
            assertEquals("Phase.Listening must stay Poise without random loops", VrmActionMode.Poise, pose.activeAction)
        }

        // Explicit greeting triggers Wave ONCE, then returns cleanly to Idle after ~2.1s.
        var sawWave = false
        var settledBackToIdle = false
        repeat(240) { i ->
            val pose = controller.step(
                dtSeconds = 1f / 60f,
                phase = Phase.Speaking,
                spec = mina,
                emotion = AnimeEmotion.Happy,
                signal = SpeechSignal(turnSerial = 2, hasLiveAudio = true, speakingEnvelope = 0.45f),
                reply = "Hello! Kaise madad karu?",
            )
            if (pose.activeAction == VrmActionMode.Wave) sawWave = true
            if (i > 180 && pose.activeAction == VrmActionMode.Idle) settledBackToIdle = true
        }
        assertTrue("Greeting cue should trigger Wave", sawWave)
        assertTrue("One-shot Wave cue must settle back to Idle instead of looping forever", settledBackToIdle)
    }

    @Test
    fun lipSyncTracksRealEnvelopeClosesOnSilenceAndDucksEmotionMouth() {
        val solver = VrmExpressionSolver()
        val mina = AnimeCharacterCatalog.resolve(AssistantCategory.Female, "f_cloud")
        val personality = AnimePersonalityProfile.forSpec(mina)

        val steadySignal = SpeechSignal(
            hasLiveAudio = true,
            speakingEnvelope = 0.65f,
            syllablePulse = 0.1f,
            speakingPaused = false,
            visemeHint = "AA",
        )
        // Warm up to steady state.
        var steadyAa = 0f
        var happyDuringSpeech = 0f
        repeat(30) {
            val out = solver.solve(
                dtSeconds = 1f / 60f,
                phase = Phase.Speaking,
                emotion = AnimeEmotion.Happy,
                signal = steadySignal,
                fallbackLevel = 0f,
                userMessage = "",
                reply = "Aaj mausam bahut accha hai",
                personality = personality,
            )
            steadyAa = out.weights[VrmExpression.Aa] ?: 0f
            happyDuringSpeech = out.weights[VrmExpression.Happy] ?: 0f
        }
        val samples = mutableListOf<Float>()
        repeat(30) {
            val out = solver.solve(
                dtSeconds = 1f / 60f,
                phase = Phase.Speaking,
                emotion = AnimeEmotion.Happy,
                signal = steadySignal,
                fallbackLevel = 0f,
                userMessage = "",
                reply = "Aaj mausam bahut accha hai",
                personality = personality,
            )
            samples += (out.weights[VrmExpression.Aa] ?: 0f)
        }
        val spread = (samples.maxOrNull() ?: 0f) - (samples.minOrNull() ?: 0f)
        assertTrue("Steady audio envelope must NOT bounce with a fake oscillator (spread=$spread)", spread < 0.02f)
        assertTrue("Open Aa vowel should be strong during live speech (got $steadyAa)", steadyAa > 0.50f)
        assertTrue("Happy smile morph should duck during open Aa vowel (got $happyDuringSpeech)", happyDuringSpeech < 0.42f)

        // Pause must close mouth cleanly within 150ms (9 frames at 60Hz).
        val pausedSignal = steadySignal.copy(speakingPaused = true, speakingEnvelope = 0f, visemeHint = "MM")
        var afterPauseAa = 1f
        repeat(9) {
            val out = solver.solve(
                dtSeconds = 1f / 60f,
                phase = Phase.Speaking,
                emotion = AnimeEmotion.Happy,
                signal = pausedSignal,
                fallbackLevel = 0f,
                userMessage = "",
                reply = "",
                personality = personality,
            )
            afterPauseAa = out.weights[VrmExpression.Aa] ?: 0f
        }
        assertTrue("Mouth must close cleanly on pause (got $afterPauseAa)", afterPauseAa < 0.08f)
    }

    @Test
    fun walkAndRunBendKneesRealisticallyWithoutStraightLegLock() {
        val mina = AnimeCharacterCatalog.resolve(AssistantCategory.Female, "f_cloud")

        fun quatAngleDeg(q: Quat): Float {
            val w = q.w.coerceIn(-1f, 1f)
            return Math.toDegrees(2.0 * kotlin.math.acos(w.toDouble())).toFloat()
        }

        // WALK cycle: peak knee flexion >= 45° and stance leg keeps soft bend >= 6°
        val walkCtrl = VrmMotionController()
        var walkPeakDeg = 0f
        var walkMinDeg = 180f
        repeat(150) { i ->
            val pose = walkCtrl.step(
                dtSeconds = 1f / 60f,
                phase = Phase.Off,
                spec = mina,
                emotion = AnimeEmotion.Neutral,
                signal = SpeechSignal(),
                explicitActionOverride = VrmActionMode.Walk,
            )
            if (i >= 45) {
                val leftKnee = pose.boneRotations[VrmBone.LeftLowerLeg]?.let(::quatAngleDeg) ?: 0f
                val rightKnee = pose.boneRotations[VrmBone.RightLowerLeg]?.let(::quatAngleDeg) ?: 0f
                walkPeakDeg = maxOf(walkPeakDeg, leftKnee, rightKnee)
                walkMinDeg = minOf(walkMinDeg, leftKnee, rightKnee)
            }
        }
        assertTrue("Walk swing knee must visibly bend >= 45° (peak=$walkPeakDeg°)", walkPeakDeg >= 45f)
        assertTrue("Walk stance knee must keep soft cushion >= 6° (min=$walkMinDeg°)", walkMinDeg >= 6f)

        // RUN cycle: peak knee flexion >= 65°
        val runCtrl = VrmMotionController()
        var runPeakDeg = 0f
        repeat(120) { i ->
            val pose = runCtrl.step(
                dtSeconds = 1f / 60f,
                phase = Phase.Off,
                spec = mina,
                emotion = AnimeEmotion.Neutral,
                signal = SpeechSignal(),
                explicitActionOverride = VrmActionMode.Run,
            )
            if (i >= 45) {
                val leftKnee = pose.boneRotations[VrmBone.LeftLowerLeg]?.let(::quatAngleDeg) ?: 0f
                val rightKnee = pose.boneRotations[VrmBone.RightLowerLeg]?.let(::quatAngleDeg) ?: 0f
                runPeakDeg = maxOf(runPeakDeg, leftKnee, rightKnee)
            }
        }
        assertTrue("Run swing knee must bend deeply >= 65° (peak=$runPeakDeg°)", runPeakDeg >= 65f)
    }

    private fun buildSyntheticVrm0Glb(): ByteArray {
        val boneNames = listOf(
            "hips", "spine", "chest", "neck", "head", "leftEye",
            "leftUpperArm", "leftLowerArm", "leftHand",
            "rightUpperArm", "rightLowerArm", "rightHand",
            "leftUpperLeg", "leftLowerLeg", "leftFoot",
            "rightUpperLeg", "rightLowerLeg", "rightFoot",
        )
        val nodesJson = StringBuilder("[")
        boneNames.forEachIndexed { idx, name ->
            if (idx > 0) nodesJson.append(",")
            val tr = when (name) {
                "head" -> ",\"translation\":[0.0,1.45,0.0]"
                "leftEye" -> ",\"translation\":[-0.03,1.48,-0.04]"
                else -> ""
            }
            nodesJson.append("{\"name\":\"$name\"$tr}")
        }
        // Node 18: mesh face node with 2 morph targets ("にやり", "笑い")
        nodesJson.append(",{\"name\":\"Face\",\"mesh\":0}")
        // Node 19..20: front skirt chain (VRM 0.x faces -Z, so z = -0.15 is FRONT)
        nodesJson.append(",{\"name\":\"Skirt_Front_01\",\"translation\":[0.0,0.92,-0.15],\"children\":[20]}")
        nodesJson.append(",{\"name\":\"Skirt_Front_02\",\"translation\":[0.0,-0.12,0.0]}")
        nodesJson.append("]")

        val humanBonesJson = boneNames.mapIndexed { idx, name ->
            "{\"bone\":\"$name\",\"node\":$idx}"
        }.joinToString(",")

        val json = """
            {
              "asset": { "version": "2.0" },
              "nodes": $nodesJson,
              "meshes": [
                {
                  "name": "FaceMesh",
                  "primitives": [ { "attributes": { "POSITION": 0 }, "targets": [ {}, {} ] } ],
                  "extras": { "targetNames": ["にやり", "笑い"] }
                }
              ],
              "extensions": {
                "VRM": {
                  "meta": { "title": "SyntheticMinaTest" },
                  "humanoid": { "humanBones": [ $humanBonesJson ] },
                  "blendShapeMaster": {
                    "blendShapeGroups": [
                      {
                        "name": "Joy",
                        "presetName": "joy",
                        "binds": [
                          { "mesh": 0, "index": 0, "weight": 100.0 },
                          { "mesh": 0, "index": 1, "weight": 100.0 }
                        ]
                      }
                    ]
                  },
                  "secondaryAnimation": {
                    "boneGroups": [
                      {
                        "comment": "Skirt_Front",
                        "stiffiness": 0.65,
                        "gravityPower": 0.1,
                        "dragForce": 0.45,
                        "hitRadius": 0.02,
                        "bones": [ 19, 20 ]
                      }
                    ]
                  }
                }
              }
            }
        """.trimIndent()

        val rawJson = json.toByteArray(Charsets.UTF_8)
        val paddedLen = (rawJson.size + 3) and 3.inv()
        val totalLen = 12 + 8 + paddedLen
        val buf = ByteBuffer.allocate(totalLen).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(0x46546C67) // glTF magic
        buf.putInt(2)          // version 2
        buf.putInt(totalLen)
        buf.putInt(paddedLen)
        buf.putInt(0x4E4F534A) // JSON chunk
        buf.put(rawJson)
        repeat(paddedLen - rawJson.size) { buf.put(0x20.toByte()) }
        return buf.array()
    }

    @Test
    fun relaxedFingersCurlPalmInwardAndKeepFriendlyRestingMouth() {
        val controller = VrmMotionController()
        val mina = AnimeCharacterCatalog.resolve(AssistantCategory.Female, "f_cloud")
        var lastPose: VrmHumanoidPose? = null
        repeat(60) {
            lastPose = controller.step(
                dtSeconds = 1f / 60f,
                phase = Phase.Off,
                spec = mina,
                emotion = AnimeEmotion.Neutral,
                signal = SpeechSignal(),
            )
        }
        val pose = lastPose!!
        // Matches FilamentVrmView.toAssetFrame for VRM 0.x facing -Z.
        fun toAssetFrame(q: Quat): Quat = Quat(-q.x, -q.y, q.z, q.w)

        val leftIndexQ = toAssetFrame(pose.boneRotations.getValue(VrmBone.LeftIndexProximal))
        val leftIndexDir = leftIndexQ.rotate(Vec3(-1f, 0f, 0f))
        assertTrue(
            "Left index finger must curl DOWN toward palm (-Y), got $leftIndexDir",
            leftIndexDir.y < -0.15f,
        )
        assertTrue(
            "Left index splay must remain soft and natural, got z=${leftIndexDir.z}",
            abs(leftIndexDir.z) < 0.12f,
        )

        val rightIndexQ = toAssetFrame(pose.boneRotations.getValue(VrmBone.RightIndexProximal))
        val rightIndexDir = rightIndexQ.rotate(Vec3(1f, 0f, 0f))
        assertTrue(
            "Right index finger must curl DOWN toward palm (-Y), got $rightIndexDir",
            rightIndexDir.y < -0.15f,
        )
        assertTrue(
            "Right index splay must remain soft and natural, got z=${rightIndexDir.z}",
            abs(rightIndexDir.z) < 0.12f,
        )

        val relaxedWeight = pose.expressions[VrmExpression.Relaxed] ?: 0f
        assertTrue(
            "Neutral standing pose should keep a gentle friendly mouth curve (Relaxed >= 0.18f), got $relaxedWeight",
            relaxedWeight >= 0.18f,
        )
    }

    @Test
    fun idleAndSpeakingShowOrganicHumanMovementWithoutFreezing() {
        val mina = AnimeCharacterCatalog.resolve(AssistantCategory.Female, "f_cloud")
        val idleCtrl = VrmMotionController()
        var minHipsX = Float.MAX_VALUE
        var maxHipsX = -Float.MAX_VALUE
        var minSpineX = Float.MAX_VALUE
        var maxSpineX = -Float.MAX_VALUE
        var minHeadYaw = Float.MAX_VALUE
        var maxHeadYaw = -Float.MAX_VALUE
        var minRightArmZ = Float.MAX_VALUE
        var maxRightArmZ = -Float.MAX_VALUE

        // Warm up 1s, then sample 6s of idle breathing & contrapposto weight shifting.
        repeat(60) {
            idleCtrl.step(1f / 60f, Phase.Off, mina, AnimeEmotion.Neutral, SpeechSignal())
        }
        repeat(360) {
            val p = idleCtrl.step(1f / 60f, Phase.Off, mina, AnimeEmotion.Neutral, SpeechSignal())
            minHipsX = minOf(minHipsX, p.hipsOffset.x)
            maxHipsX = maxOf(maxHipsX, p.hipsOffset.x)
            val spine = p.boneRotations.getValue(VrmBone.Spine)
            minSpineX = minOf(minSpineX, spine.x)
            maxSpineX = maxOf(maxSpineX, spine.x)
            val head = p.boneRotations.getValue(VrmBone.Head)
            minHeadYaw = minOf(minHeadYaw, head.y)
            maxHeadYaw = maxOf(maxHeadYaw, head.y)
            val rArm = p.boneRotations.getValue(VrmBone.RightUpperArm)
            minRightArmZ = minOf(minRightArmZ, rArm.z)
            maxRightArmZ = maxOf(maxRightArmZ, rArm.z)
        }
        assertTrue("Idle hips must sway naturally (range=${maxHipsX - minHipsX})", (maxHipsX - minHipsX) >= 0.025f)
        assertTrue("Idle spine must breathe visibly (range=${maxSpineX - minSpineX})", (maxSpineX - minSpineX) >= 0.008f)
        assertTrue("Idle head must glance subtly (range=${maxHeadYaw - minHeadYaw})", (maxHeadYaw - minHeadYaw) >= 0.018f)
        assertTrue("Idle right arm must drift subtly with breathing (range=${maxRightArmZ - minRightArmZ})", (maxRightArmZ - minRightArmZ) >= 0.006f)

        // Speaking mode must lift and articulate arms clearly above idle resting pose.
        val speakCtrl = VrmMotionController()
        var maxSpeakingArmDelta = 0f
        var baselineArm = Quat.IDENTITY
        repeat(60) {
            val p = speakCtrl.step(1f / 60f, Phase.Off, mina, AnimeEmotion.Happy, SpeechSignal())
            baselineArm = p.boneRotations.getValue(VrmBone.RightLowerArm)
        }
        repeat(150) {
            val p = speakCtrl.step(
                dtSeconds = 1f / 60f,
                phase = Phase.Speaking,
                spec = mina,
                emotion = AnimeEmotion.Happy,
                signal = SpeechSignal(turnSerial = 1, hasLiveAudio = true, speakingEnvelope = 0.72f),
                reply = "Dekho ye bahut cool hai, main explain karti hoon!",
            )
            val cur = p.boneRotations.getValue(VrmBone.RightLowerArm)
            val dot = (baselineArm.x * cur.x + baselineArm.y * cur.y + baselineArm.z * cur.z + baselineArm.w * cur.w).coerceIn(-1f, 1f)
            val deltaDeg = Math.toDegrees(2.0 * kotlin.math.acos(abs(dot).toDouble())).toFloat()
            if (deltaDeg > maxSpeakingArmDelta) maxSpeakingArmDelta = deltaDeg
        }
        assertTrue("Speaking gestures must animate forearm visibly (maxDelta=$maxSpeakingArmDelta°)", maxSpeakingArmDelta >= 12f)
    }

    @Test
    fun idleArmsHangNaturallyCloseToBodyWithoutTposeSpread() {
        val mina = AnimeCharacterCatalog.resolve(AssistantCategory.Female, "f_cloud")
        val controller = VrmMotionController()

        // Matches FilamentVrmView.toAssetFrame for VRM 0.x facing -Z.
        fun toAssetFrame(q: Quat): Quat = Quat(-q.x, -q.y, q.z, q.w)

        // Warm up 1s, then sample 3s of relaxed Idle standing.
        repeat(60) {
            controller.step(1f / 60f, Phase.Off, mina, AnimeEmotion.Neutral, SpeechSignal())
        }
        var maxLeftLateral = 0f
        var maxRightLateral = 0f
        var worstLeftDownY = -1f
        var worstRightDownY = -1f
        var minLeftShoulderZ = Float.MAX_VALUE
        var maxRightShoulderZ = -Float.MAX_VALUE

        repeat(180) {
            val pose = controller.step(1f / 60f, Phase.Off, mina, AnimeEmotion.Neutral, SpeechSignal())
            val lShoulder = toAssetFrame(pose.boneRotations.getValue(VrmBone.LeftShoulder))
            val rShoulder = toAssetFrame(pose.boneRotations.getValue(VrmBone.RightShoulder))
            minLeftShoulderZ = minOf(minLeftShoulderZ, lShoulder.z)
            maxRightShoulderZ = maxOf(maxRightShoulderZ, rShoulder.z)

            val lUpper = toAssetFrame(pose.boneRotations.getValue(VrmBone.LeftUpperArm))
            val rUpper = toAssetFrame(pose.boneRotations.getValue(VrmBone.RightUpperArm))
            val lDir = lUpper.rotate(Vec3(-1f, 0f, 0f))
            val rDir = rUpper.rotate(Vec3(1f, 0f, 0f))

            maxLeftLateral = maxOf(maxLeftLateral, abs(lDir.x))
            maxRightLateral = maxOf(maxRightLateral, abs(rDir.x))
            worstLeftDownY = maxOf(worstLeftDownY, lDir.y)
            worstRightDownY = maxOf(worstRightDownY, rDir.y)
        }

        // Clavicles must slope gently downward at rest (left +Z, right -Z drops glTF -X/+X arms down).
        assertTrue("LeftShoulder must slope downward at rest (minZ=$minLeftShoulderZ)", minLeftShoulderZ > 0.01f)
        assertTrue("RightShoulder must slope downward at rest (maxZ=$maxRightShoulderZ)", maxRightShoulderZ < -0.01f)

        // Upper arms must hang strongly downward (< 20 deg sideways flare, abs(dir.x) < 0.34f, no chicken-wing bend).
        assertTrue("Left upper arm must point downward in Idle (worstY=$worstLeftDownY)", worstLeftDownY < -0.82f)
        assertTrue("Right upper arm must point downward in Idle (worstY=$worstRightDownY)", worstRightDownY < -0.82f)
        assertTrue("Left upper arm must NOT flare out like T-pose in Idle (max|x|=$maxLeftLateral)", maxLeftLateral < 0.34f)
        assertTrue("Right upper arm must NOT flare out like T-pose in Idle (max|x|=$maxRightLateral)", maxRightLateral < 0.34f)

        // Listening Poise must also stay relaxed beside the torso.
        var poiseMaxLeftLat = 0f
        var poiseMaxRightLat = 0f
        var poiseWorstLeftY = -1f
        var poiseWorstRightY = -1f
        repeat(120) { i ->
            val pose = controller.step(
                dtSeconds = 1f / 60f,
                phase = Phase.Listening,
                spec = mina,
                emotion = AnimeEmotion.Listening,
                signal = SpeechSignal(turnSerial = 1),
                userMessage = "sun rahe ho",
            )
            if (i >= 45) {
                val lDir = toAssetFrame(pose.boneRotations.getValue(VrmBone.LeftUpperArm)).rotate(Vec3(-1f, 0f, 0f))
                val rDir = toAssetFrame(pose.boneRotations.getValue(VrmBone.RightUpperArm)).rotate(Vec3(1f, 0f, 0f))
                poiseMaxLeftLat = maxOf(poiseMaxLeftLat, abs(lDir.x))
                poiseMaxRightLat = maxOf(poiseMaxRightLat, abs(rDir.x))
                poiseWorstLeftY = maxOf(poiseWorstLeftY, lDir.y)
                poiseWorstRightY = maxOf(poiseWorstRightY, rDir.y)
            }
        }
        assertTrue("Left upper arm must hang downward in Poise (worstY=$poiseWorstLeftY)", poiseWorstLeftY < -0.80f)
        assertTrue("Right upper arm must hang downward in Poise (worstY=$poiseWorstRightY)", poiseWorstRightY < -0.80f)
        assertTrue("Left upper arm must stay tucked in Poise (max|x|=$poiseMaxLeftLat)", poiseMaxLeftLat < 0.36f)
        assertTrue("Right upper arm must stay tucked in Poise (max|x|=$poiseMaxRightLat)", poiseMaxRightLat < 0.36f)
    }
}

