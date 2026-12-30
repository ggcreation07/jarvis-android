package app.shilex.android.ui

import app.shilex.android.assistant.Phase
import app.shilex.android.audio.AvatarAiIntent
import app.shilex.android.audio.SpeechExpressionBus
import app.shilex.android.audio.SpeechSignal
import app.shilex.android.data.AssistantCategory
import app.shilex.android.tools.AvatarExpressionTools
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AnimeDecisionEngineTest {

    @After
    fun tearDown() {
        SpeechExpressionBus.resetForTest()
    }

    @Test
    fun allTwelveCharactersPlusSyntheticFutureCharacterProduceValidMonotonicMeshesAndLockedHeads() {
        val futureCharacter = AnimeCharacterCatalog.resolve(AssistantCategory.Female, null).copy(
            id = "f_future_hero_99",
            name = "Zara",
            styleTag = "Future",
        )
        val roster = AnimeCharacterCatalog.all + futureCharacter
        assertEquals(13, roster.size)

        val dstW = 768f
        val dstH = 1376f
        val density = 2.0f
        val verts = FloatArray(AnimeFullBodyRig.FLOAT_ARRAY_SIZE)

        roster.forEachIndexed { idx, spec ->
            val engine = AnimeDecisionEngine(MotionSeed.fromEntropy(101L + idx * 97L))
            val decision = engine.decide(
                phase = Phase.Speaking,
                spec = spec,
                emotion = if (idx % 2 == 0) AnimeEmotion.Excited else AnimeEmotion.Playful,
                signal = SpeechSignal(
                    hasLiveAudio = true,
                    speakingEnvelope = 0.72f,
                    speakingRate = 1.12f,
                    turnSerial = idx + 1,
                ),
                userMessage = "Hey tell me something fun!",
                reply = "Haha yes, let's celebrate this awesome moment!",
            )
            assertTrue("armLiftL finite for ${spec.id}", decision.armLiftL in -0.25f..1.0f)
            assertTrue("armLiftR finite for ${spec.id}", decision.armLiftR in -0.25f..1.0f)
            assertTrue("armInwardL bounded for ${spec.id}", decision.armInwardL in -0.35f..1.0f)
            assertTrue("armInwardR bounded for ${spec.id}", decision.armInwardR in -0.35f..1.0f)
            assertTrue("flutter bounded for ${spec.id}", decision.fingerFlutter in 0f..1.0f)

            val pose = AnimeMotionEngine.pose(
                phase = Phase.Speaking,
                category = spec.category,
                emotion = decision.emotion,
                clockSeconds = 1.4f,
                voice = 0.65f,
                mouthOpen = 0.55f,
            )
            val style = decision.recommendedStyle ?: StageMotionStyle.Poise
            val jump = if (style == StageMotionStyle.Hop) 0.045f else 0f

            AnimeFullBodyRig.computeMeshVertices(
                outVerts = verts,
                dstLeft = 0f,
                dstTop = 0f,
                dstW = dstW,
                dstH = dstH,
                density = density,
                spec = spec,
                pose = pose,
                motionStyle = style,
                actionPhase = 1.1f,
                actionIntensity = 0.85f,
                jumpArcNorm = jump,
                mouthOpen = 0.55f,
                blink = 0.0f,
                emotion = decision.emotion,
                bodyTurnYaw = decision.bodyTurnYaw,
                bounceEnergy = decision.bounceEnergy,
                handLiftL = decision.armLiftL,
                handLiftR = decision.armLiftR,
                armInwardL = decision.armInwardL,
                armInwardR = decision.armInwardR,
                fingerFlutter = decision.fingerFlutter,
                bodyLeanX = decision.bodyLeanX,
                bodyLeanY = decision.bodyLeanY,
                shoulderPopL = decision.shoulderPopL,
                shoulderPopR = decision.shoulderPopR,
            )
            val tx = AnimeFullBodyRig.computeHeadTransform(
                dstLeft = 0f,
                dstTop = 0f,
                dstW = dstW,
                dstH = dstH,
                density = density,
                spec = spec,
                pose = pose,
                motionStyle = style,
                actionPhase = 1.1f,
                actionIntensity = 0.85f,
                jumpArcNorm = jump,
                mouthOpen = 0.55f,
                bodyTurnYaw = decision.bodyTurnYaw,
                bounceEnergy = decision.bounceEnergy,
                handLiftL = decision.armLiftL,
                handLiftR = decision.armLiftR,
                armInwardL = decision.armInwardL,
                armInwardR = decision.armInwardR,
                fingerFlutter = decision.fingerFlutter,
                bodyLeanX = decision.bodyLeanX,
                bodyLeanY = decision.bodyLeanY,
                shoulderPopL = decision.shoulderPopL,
                shoulderPopR = decision.shoulderPopR,
            )

            // Verify zero NaN/Inf and strict vertical monotonicity across every column (zero mesh fold).
            val cols = AnimeFullBodyRig.MESH_COLS + 1
            for (c in 0..AnimeFullBodyRig.MESH_COLS) {
                var prevY = Float.NEGATIVE_INFINITY
                for (r in 0..AnimeFullBodyRig.MESH_ROWS) {
                    val i = (r * cols + c) * 2
                    val vx = verts[i]
                    val vy = verts[i + 1]
                    assertTrue("Finite X for ${spec.id}", vx.isFinite())
                    assertTrue("Finite Y for ${spec.id}", vy.isFinite())
                    assertTrue("Vertical monotonicity broken for ${spec.id} at c=$c r=$r ($vy < $prevY)", vy >= prevY - 0.01f)
                    prevY = vy
                }
            }

            // Verify HeadFrameTransform tilt is safely bounded and finite for every character.
            assertTrue("Head tilt bounded for ${spec.id}", tx.tiltDegrees in -15.5f..15.5f)
            assertTrue("Head offset finite for ${spec.id}", tx.offsetX.isFinite() && tx.offsetY.isFinite())
        }
    }

    @Test
    fun conversationContextDrivesDistinctModesAndKinematics() {
        val spec = AnimeCharacterCatalog.resolve(AssistantCategory.Female, "f_cloud")
        val engine = AnimeDecisionEngine(MotionSeed.fromEntropy(42L))

        val greeting = engine.decide(
            phase = Phase.Speaking,
            spec = spec,
            emotion = AnimeEmotion.Happy,
            signal = SpeechSignal(turnSerial = 1),
            userMessage = "Namaste kaisi ho?",
            reply = "Hello! Good morning!",
        )
        val explaining = engine.decide(
            phase = Phase.Speaking,
            spec = spec,
            emotion = AnimeEmotion.Neutral,
            signal = SpeechSignal(turnSerial = 2),
            userMessage = "Explain gravity",
            reply = "Because mass curves spacetime, for example planets orbit the sun.",
        )
        val funny = engine.decide(
            phase = Phase.Speaking,
            spec = spec,
            emotion = AnimeEmotion.Funny,
            signal = SpeechSignal(hasLiveAudio = true, speakingEnvelope = 0.85f, turnSerial = 3),
            userMessage = "Tell me a joke",
            reply = "Haha that was hilarious!",
        )
        val serious = engine.decide(
            phase = Phase.Speaking,
            spec = spec,
            emotion = AnimeEmotion.Serious,
            signal = SpeechSignal(hasLiveAudio = true, speakingEnvelope = 0.35f, turnSerial = 4),
            userMessage = "This is urgent",
            reply = "Please pay close attention to this safety warning.",
        )
        val comforting = engine.decide(
            phase = Phase.Speaking,
            spec = spec,
            emotion = AnimeEmotion.Sad,
            signal = SpeechSignal(turnSerial = 5),
            userMessage = "I feel sad today",
            reply = "Don't worry, I am here for you and it will be okay.",
        )
        val thinking = engine.decide(
            phase = Phase.Connecting,
            spec = spec,
            emotion = AnimeEmotion.Thinking,
            signal = SpeechSignal(turnSerial = 6),
            userMessage = "Let me check",
            reply = "",
        )

        assertEquals(ConversationMode.Greeting, greeting.conversationMode)
        assertEquals(ConversationMode.Explaining, explaining.conversationMode)
        assertEquals(ConversationMode.Funny, funny.conversationMode)
        assertEquals(ConversationMode.Serious, serious.conversationMode)
        assertEquals(ConversationMode.Comforting, comforting.conversationMode)
        assertEquals(ConversationMode.Thinking, thinking.conversationMode)

        assertTrue("Funny bounce must exceed serious bounce", funny.bounceEnergy > serious.bounceEnergy)
        assertTrue("Comforting should lean forward more than funny", comforting.bodyLeanY > funny.bodyLeanY)
    }

    @Test
    fun repeatingSameSentenceProducesVariedNonLoopingGestures() {
        val spec = AnimeCharacterCatalog.resolve(AssistantCategory.Female, "f_sakura")
        val engine = AnimeDecisionEngine(MotionSeed.fromEntropy(777L))
        val sigs = mutableSetOf<String>()
        repeat(6) { idx ->
            val decision = engine.decide(
                phase = Phase.Speaking,
                spec = spec,
                emotion = AnimeEmotion.Playful,
                signal = SpeechSignal(hasLiveAudio = true, speakingEnvelope = 0.6f, turnSerial = idx + 1),
                userMessage = "Hey tell me something cool",
                reply = "Sure, let's do something fun right now!",
                forceNovelty = true,
            )
            sigs.add(decision.decisionTag)
        }
        assertTrue("Expected at least 3 distinct gesture variations across 6 repeats, got $sigs", sigs.size >= 3)
    }

    @Test
    fun differentCharactersReactWithDistinctPersonalityValues() {
        val mina = AnimeCharacterCatalog.resolve(AssistantCategory.Female, "f_cloud")
        val yuki = AnimeCharacterCatalog.resolve(AssistantCategory.Female, "f_yuki")
        val ren = AnimeCharacterCatalog.resolve(AssistantCategory.Male, "m_ren")
        val dev = AnimeCharacterCatalog.resolve(AssistantCategory.Male, "m_dev")

        val signal = SpeechSignal(hasLiveAudio = true, speakingEnvelope = 0.72f, turnSerial = 10)
        val minaDec = AnimeDecisionEngine(MotionSeed.fromEntropy(55L)).decide(
            Phase.Speaking, mina, AnimeEmotion.Excited, signal, "Yay!", "Awesome news!",
        )
        val yukiDec = AnimeDecisionEngine(MotionSeed.fromEntropy(55L)).decide(
            Phase.Speaking, yuki, AnimeEmotion.Excited, signal, "Yay!", "Awesome news!",
        )
        val renDec = AnimeDecisionEngine(MotionSeed.fromEntropy(55L)).decide(
            Phase.Speaking, ren, AnimeEmotion.Excited, signal, "Yay!", "Awesome news!",
        )
        val devDec = AnimeDecisionEngine(MotionSeed.fromEntropy(55L)).decide(
            Phase.Speaking, dev, AnimeEmotion.Excited, signal, "Yay!", "Awesome news!",
        )

        assertTrue(
            "Characters should produce distinct energy/kinematic responses",
            abs(minaDec.energyScale - yukiDec.energyScale) > 0.01f ||
                abs(minaDec.armLiftL - yukiDec.armLiftL) > 0.01f ||
                minaDec.decisionTag != yukiDec.decisionTag,
        )
        assertTrue(
            "Male characters should differ in personality response",
            abs(renDec.energyScale - devDec.energyScale) > 0.01f ||
                abs(renDec.armLiftR - devDec.armLiftR) > 0.01f ||
                renDec.decisionTag != devDec.decisionTag,
        )
    }

    @Test
    fun maleCharactersStrictlyBlockCatwalkAndFeminineCheekGestures() {
        val males = AnimeCharacterCatalog.all.filter { it.category == AssistantCategory.Male }
        assertEquals(6, males.size)

        males.forEach { male ->
            val engine = AnimeDecisionEngine(MotionSeed.fromEntropy(99L))
            val aiSignal = SpeechSignal(
                turnSerial = 1,
                avatarAiIntent = AvatarAiIntent(
                    mood = "Playful",
                    conversationMode = "Playful",
                    stance = "Catwalk",
                    gestureL = "HandNearFace",
                    gestureR = "HandNearFace",
                    energy = 0.9f,
                    serial = 1,
                ),
            )
            val dec = engine.decide(
                phase = Phase.Speaking,
                spec = male,
                emotion = AnimeEmotion.Playful,
                signal = aiSignal,
                userMessage = "catwalk karo",
                reply = "Sure!",
            )
            assertNotEquals("Male ${male.id} must never catwalk", StageMotionStyle.Catwalk, dec.recommendedStyle)
            assertNotEquals("Male ${male.id} must never do HandNearFace L", ArmGesture.HandNearFace, dec.armGestureL)
            assertNotEquals("Male ${male.id} must never do HandNearFace R", ArmGesture.HandNearFace, dec.armGestureR)
            assertTrue("Male ${male.id} cheekGestureAffinity must be 0", AnimePersonalityProfile.forSpec(male).cheekGestureAffinity == 0f)
        }
    }

    @Test
    fun speechExpressionBusCoalescesHistoryCapsAtEightAndTracksAiIntent() {
        SpeechExpressionBus.resetForTest()
        repeat(10) { i ->
            SpeechExpressionBus.onUserText("user turn $i")
            SpeechExpressionBus.onAssistantText("reply turn $i")
        }
        val hist = SpeechExpressionBus.signal.value.conversationHistory
        assertEquals(8, hist.size)
        assertTrue(hist.last().text.contains("reply turn 9"))

        // Streaming chunks from same speaker coalesce into one turn.
        SpeechExpressionBus.onUserText("hello")
        val sizeAfterFirstChunk = SpeechExpressionBus.signal.value.conversationHistory.size
        SpeechExpressionBus.onUserText("world")
        val histAfterSecond = SpeechExpressionBus.signal.value.conversationHistory
        assertEquals(sizeAfterFirstChunk, histAfterSecond.size)
        assertEquals("hello world", histAfterSecond.last().text)

        SpeechExpressionBus.onAvatarIntent(
            mood = "Funny",
            conversationMode = "Funny",
            stance = "Hop",
            gestureL = "WaveArc",
            gestureR = "OpenExpress",
            energy = 0.88f,
            hop = true,
        )
        val intent = SpeechExpressionBus.signal.value.avatarAiIntent
        assertNotNull(intent)
        assertEquals("Funny", intent?.mood)
        assertEquals("Hop", intent?.stance)
        assertEquals(true, intent?.hop)

        val tools = AvatarExpressionTools.all()
        assertEquals(1, tools.size)
        assertEquals("avatar_express", tools.first().name)
    }

    @Test
    fun fullBodyChannelsMoveArmsFlutterLeansHopAndKeepSitGrounded() {
        val spec = AnimeCharacterCatalog.resolve(AssistantCategory.Female, "f_cloud")
        val pose = AnimeMotionEngine.pose(Phase.Speaking, spec.category, AnimeEmotion.Happy, 1.0f, 0.5f, 0.4f)
        val dstW = 768f
        val dstH = 1376f
        val baseVerts = FloatArray(AnimeFullBodyRig.FLOAT_ARRAY_SIZE)
        val cheekVerts = FloatArray(AnimeFullBodyRig.FLOAT_ARRAY_SIZE)
        val wideVerts = FloatArray(AnimeFullBodyRig.FLOAT_ARRAY_SIZE)
        val hopVerts = FloatArray(AnimeFullBodyRig.FLOAT_ARRAY_SIZE)
        val sitVerts = FloatArray(AnimeFullBodyRig.FLOAT_ARRAY_SIZE)

        AnimeFullBodyRig.computeMeshVertices(
            baseVerts, 0f, 0f, dstW, dstH, 2f, spec, pose,
            StageMotionStyle.Poise, 1.0f, 0.7f,
        )
        AnimeFullBodyRig.computeMeshVertices(
            cheekVerts, 0f, 0f, dstW, dstH, 2f, spec, pose,
            StageMotionStyle.Poise, 1.0f, 0.7f,
            handLiftL = 0.9f, handLiftR = 0.9f, armInwardL = 0.9f, armInwardR = 0.9f, fingerFlutter = 0.8f,
        )
        AnimeFullBodyRig.computeMeshVertices(
            wideVerts, 0f, 0f, dstW, dstH, 2f, spec, pose,
            StageMotionStyle.Poise, 1.0f, 0.7f,
            handLiftL = 0.9f, handLiftR = 0.9f, armInwardL = -0.35f, armInwardR = -0.35f, fingerFlutter = 0.8f,
        )
        AnimeFullBodyRig.computeMeshVertices(
            hopVerts, 0f, 0f, dstW, dstH, 2f, spec, pose,
            StageMotionStyle.Hop, 1.2f, 1.0f, jumpArcNorm = 0.06f,
        )
        AnimeFullBodyRig.computeMeshVertices(
            sitVerts, 0f, 0f, dstW, dstH, 2f, spec, pose,
            StageMotionStyle.Sit, 1.0f, 1.0f,
        )

        val cols = AnimeFullBodyRig.MESH_COLS + 1
        // Mid-torso outer left cuff vertex should pull closer to center when armInward > 0 vs wide open < 0.
        val cuffRow = (AnimeFullBodyRig.MESH_ROWS * 0.45f).toInt()
        val leftIdx = (cuffRow * cols + 2) * 2
        val rightIdx = (cuffRow * cols + (AnimeFullBodyRig.MESH_COLS - 2)) * 2
        assertTrue(
            "Inward arm gesture should move left cuff closer to center than wide open",
            cheekVerts[leftIdx] > wideVerts[leftIdx],
        )
        assertTrue(
            "Inward arm gesture should move right cuff closer to center than wide open",
            cheekVerts[rightIdx] < wideVerts[rightIdx],
        )

        // Hop lifts entire character cleanly above grounded baseline.
        val bottomRow = AnimeFullBodyRig.MESH_ROWS
        val centerFootYBase = baseVerts[(bottomRow * cols + AnimeFullBodyRig.MESH_COLS / 2) * 2 + 1]
        val centerFootYHop = hopVerts[(bottomRow * cols + AnimeFullBodyRig.MESH_COLS / 2) * 2 + 1]
        assertTrue("Hop should lift foot upward ($centerFootYHop < $centerFootYBase)", centerFootYHop < centerFootYBase - 20f)

        // Sit keeps feet planted near dstH while lowering upper head.
        val centerFootYSit = sitVerts[(bottomRow * cols + AnimeFullBodyRig.MESH_COLS / 2) * 2 + 1]
        val topHeadYBase = baseVerts[(2 * cols + AnimeFullBodyRig.MESH_COLS / 2) * 2 + 1]
        val topHeadYSit = sitVerts[(2 * cols + AnimeFullBodyRig.MESH_COLS / 2) * 2 + 1]
        assertTrue("Sit must keep bottom feet grounded near dstH", abs(centerFootYSit - dstH) < 40f)
        assertTrue("Sit must lower head height relative to standing", topHeadYSit > topHeadYBase + 60f)

        // DynamicStageChoreographer keeps zoom==1.0f and produces airborne shadow shrink during Hop.
        val choreo = DynamicStageChoreographer()
        var sawHopAir = false
        val aiHopSignal = SpeechSignal(
            hasLiveAudio = true,
            speakingEnvelope = 0.85f,
            turnSerial = 1,
            avatarAiIntent = AvatarAiIntent(mood = "Excited", stance = "Hop", hop = true, energy = 0.95f, serial = 1),
        )
        repeat(45) {
            val state = choreo.step(
                dtSeconds = 0.02f,
                phase = Phase.Speaking,
                signal = aiHopSignal,
                emotion = AnimeEmotion.Excited,
                category = AssistantCategory.Female,
                userMessage = "jump karo!",
                reply = "Yay!",
                spec = spec,
            )
            assertEquals(1.0f, state.zoom, 0.001f)
            if (state.jumpArcNorm > 0.01f && state.shadowScale < 0.99f && state.shadowAlpha < StageCameraState.FULL_BODY_SHADOW_ALPHA) {
                sawHopAir = true
            }
        }
        assertTrue("Expected airborne hop arc with shrinking/softening shadow", sawHopAir)
    }
}
