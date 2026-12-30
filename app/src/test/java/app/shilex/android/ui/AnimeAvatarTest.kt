package app.shilex.android.ui

import app.shilex.android.assistant.Phase
import app.shilex.android.data.AssistantCategory
import app.shilex.android.data.AvatarStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AnimeAvatarTest {
    @Test
    fun avatarStyleParsesIdsSafely() {
        assertEquals(AvatarStyle.Anime, AvatarStyle.fromId("anime"))
        assertEquals(AvatarStyle.Anime, AvatarStyle.fromId("ANIME"))
        assertEquals(AvatarStyle.Orb, AvatarStyle.fromId("orb"))
        assertEquals(AvatarStyle.Orb, AvatarStyle.fromId(null))
        assertEquals(AvatarStyle.Orb, AvatarStyle.fromId("unknown"))
    }

    @Test
    fun mouthClosesOutsideSpeakingPhase() {
        assertEquals(0f, AnimeMouthSync.targetOpen(Phase.Off, 0.9f, 1.2f), 0.0001f)
        assertEquals(0f, AnimeMouthSync.targetOpen(Phase.Listening, 0.8f, 1.2f), 0.0001f)
        assertEquals(0f, AnimeMouthSync.targetOpen(Phase.Connecting, 0.5f, 1.2f), 0.0001f)
    }

    @Test
    fun mouthAnimatesNaturallyDuringSpeaking() {
        val samples = (0..20).map { i ->
            AnimeMouthSync.targetOpen(Phase.Speaking, level = 0.6f, clockSeconds = i * 0.08f)
        }
        assertTrue(samples.all { it in 0f..1f })
        assertTrue("Expected dynamic mouth opening variation while speaking", samples.max() - samples.min() > 0.25f)

        // Local TTS fallback (level = 0f) should still move mouth smoothly.
        val ttsSamples = (0..20).map { i ->
            AnimeMouthSync.targetOpen(Phase.Speaking, level = 0f, clockSeconds = i * 0.08f)
        }
        assertTrue("Expected cadence animation even when amplitude is 0", ttsSamples.max() - ttsSamples.min() > 0.25f)
    }

    @Test
    fun genderFramesAreDistinctClosedAndOpenPairs() {
        val female = AnimeMouthSync.framesFor(AssistantCategory.Female)
        val male = AnimeMouthSync.framesFor(AssistantCategory.Male)
        assertNotEquals(female.first, female.second)
        assertNotEquals(male.first, male.second)
        assertNotEquals(female.first, male.first)
        assertNotEquals(female.second, male.second)
    }

    @Test
    fun homeAnimationSummaryShowsAnimeAvatarStatus() {
        assertEquals(
            "Female anime avatar active · Lip-sync on",
            SettingsSummaryFormatter.homeAnimation(
                overlayAllowed = true,
                isDefaultAssistant = true,
                isAnimeAvatar = true,
                categoryLabel = "Female",
            ),
        )
        assertEquals(
            "Male anime avatar selected · Overlay off",
            SettingsSummaryFormatter.homeAnimation(
                overlayAllowed = false,
                isDefaultAssistant = false,
                isAnimeAvatar = true,
                categoryLabel = "Male",
            ),
        )
    }

    @Test
    fun idleMotionStaysAliveWhenNotSpeaking() {
        val frames = (0..30).map { i ->
            AnimeMouthSync.idleAndTalkMotion(
                phase = Phase.Off,
                clockSeconds = i * 0.2f,
                voice = 0f,
                mouthOpen = 0f,
                energy = 0.28f,
            )
        }
        val ySpan = frames.maxOf { it.shiftY } - frames.minOf { it.shiftY }
        val tiltSpan = frames.maxOf { it.tiltDegrees } - frames.minOf { it.tiltDegrees }
        val scaleSpan = frames.maxOf { it.scale } - frames.minOf { it.scale }
        assertTrue("Expected gentle idle vertical breathing", ySpan > 2f)
        assertTrue("Expected gentle idle head sway", tiltSpan > 1.5f)
        assertTrue("Expected gentle idle scale breathing", scaleSpan > 0.01f)
    }

    @Test
    fun chromaKeyRemovesNeonGreenAndPreservesCharacterColors() {
        val neonGreen = 0xFF00FF00.toInt()
        val nearGreen = 0xFF1CE822.toInt()
        assertEquals(0, AnimeCutoutProcessor.chromaKeyPixel(neonGreen))
        assertEquals(0, AnimeCutoutProcessor.chromaKeyPixel(nearGreen))

        // Skin, dark hair, white shirt, glowing cyan headset/eyes, lavender hair, and navy jacket stay opaque.
        val skin = 0xFFFBE2D0.toInt()
        val darkHair = 0xFF2B282A.toInt()
        val whiteShirt = 0xFFF4F6FA.toInt()
        val cyanGlow = 0xFF38E8FF.toInt()
        val pureCyan = 0xFF00FFFF.toInt()
        val lavenderHair = 0xFFC5B4FF.toInt()
        val navyJacket = 0xFF1E293B.toInt()
        listOf(skin, darkHair, whiteShirt, cyanGlow, pureCyan, lavenderHair, navyJacket).forEach { color ->
            val out = AnimeCutoutProcessor.chromaKeyPixel(color)
            assertEquals("Expected opaque pixel preserved", 0xFF, (out ushr 24) and 0xFF)
        }
    }

    @Test
    fun emotionDetectorReactsDynamicallyToProsodyAndPunctuationContour() {
        assertEquals(AnimeEmotion.Thinking, AnimeEmotionDetector.detect("", Phase.Connecting))
        assertEquals(AnimeEmotion.Neutral, AnimeEmotionDetector.detect("Battery 75 percent hai.", Phase.Speaking))
        assertEquals(AnimeEmotion.Curiosity, AnimeEmotionDetector.detect("Kya time hua hai?", Phase.Speaking))
        assertEquals(AnimeEmotion.Confusion, AnimeEmotionDetector.detect("Wait what?!", Phase.Speaking))
        assertEquals(AnimeEmotion.Thinking, AnimeEmotionDetector.detect("Hmm dekhta hoon...", Phase.Speaking))
        assertEquals(AnimeEmotion.Happy, AnimeEmotionDetector.detect("Done!", Phase.Speaking))

        val highEnergyFunny = app.shilex.android.audio.SpeechSignal(
            hasLiveAudio = true,
            speakingEnvelope = 0.78f,
            speakingPitch = 0.74f,
            speakingRate = 1.42f,
            syllablePulse = 0.62f,
        )
        assertEquals(AnimeEmotion.Funny, AnimeEmotionDetector.detect("", Phase.Speaking, signal = highEnergyFunny))

        val softLowSad = app.shilex.android.audio.SpeechSignal(
            hasLiveAudio = true,
            speakingEnvelope = 0.18f,
            speakingPitch = 0.20f,
            speakingRate = 0.78f,
        )
        assertEquals(AnimeEmotion.Sad, AnimeEmotionDetector.detect("", Phase.Speaking, signal = softLowSad))

        val sharpSurprise = app.shilex.android.audio.SpeechSignal(
            hasLiveAudio = true,
            speakingEnvelope = 0.65f,
            speakingPitch = 0.80f,
            speakingRate = 1.15f,
            syllablePulse = 0.88f,
        )
        assertEquals(AnimeEmotion.Surprised, AnimeEmotionDetector.detect("", Phase.Speaking, signal = sharpSurprise))

        val pausedRising = app.shilex.android.audio.SpeechSignal(
            hasLiveAudio = true,
            speakingPaused = true,
            speakingPitch = 0.70f,
        )
        assertEquals(AnimeEmotion.Curiosity, AnimeEmotionDetector.detect("", Phase.Speaking, signal = pausedRising))
    }

    @Test
    fun blinkFramesAreDistinctAndBothGendersBlinkNaturally() {
        val femaleBlink = AnimeMouthSync.blinkFrameFor(AssistantCategory.Female)
        val maleBlink = AnimeMouthSync.blinkFrameFor(AssistantCategory.Male)
        assertNotEquals(femaleBlink, maleBlink)
        assertNotEquals(femaleBlink, AnimeMouthSync.framesFor(AssistantCategory.Female).first)
        assertNotEquals(maleBlink, AnimeMouthSync.framesFor(AssistantCategory.Male).first)

        val femaleMaxBlink = (0..60).maxOf {
            AnimeMotionEngine.blinkAmount(it * 0.08f, AssistantCategory.Female, AnimeEmotion.Neutral, 0f)
        }
        val maleMaxBlink = (0..60).maxOf {
            AnimeMotionEngine.blinkAmount(it * 0.08f, AssistantCategory.Male, AnimeEmotion.Neutral, 0f)
        }
        assertTrue("Expected female natural eye blink", femaleMaxBlink > 0.7f)
        assertTrue("Expected male natural eye blink", maleMaxBlink > 0.7f)
    }

    @Test
    fun femaleHairWavesMoreThanMaleAndPosesDifferByGender() {
        val femaleWaveSpan = (0..40).map {
            AnimeMotionEngine.hairWaveOffsetDp(0.85f, it * 0.1f, AssistantCategory.Female, AnimeEmotion.Neutral, 0.3f)
        }.let { it.max() - it.min() }
        val maleWaveSpan = (0..40).map {
            AnimeMotionEngine.hairWaveOffsetDp(0.85f, it * 0.1f, AssistantCategory.Male, AnimeEmotion.Neutral, 0.3f)
        }.let { it.max() - it.min() }
        assertTrue("Expected flowing female hair breeze > male breeze", femaleWaveSpan > maleWaveSpan * 3f)

        val femaleFunny = AnimeMotionEngine.pose(Phase.Speaking, AssistantCategory.Female, AnimeEmotion.Funny, 0.4f, 0.6f, 0.5f)
        val maleFunny = AnimeMotionEngine.pose(Phase.Speaking, AssistantCategory.Male, AnimeEmotion.Funny, 0.4f, 0.6f, 0.5f)
        assertTrue("Expected distinct gender wind strength", femaleFunny.hairWindStrength > maleFunny.hairWindStrength)
    }

    @Test
    fun curvedBottomCutoutFadesSidesHigherThanCenter() {
        val centerAlpha = AnimeCutoutProcessor.bottomFadeAlpha(xNorm = 0.5f, yNorm = 0.68f)
        val leftSideAlpha = AnimeCutoutProcessor.bottomFadeAlpha(xNorm = 0.08f, yNorm = 0.68f)
        val rightSideAlpha = AnimeCutoutProcessor.bottomFadeAlpha(xNorm = 0.92f, yNorm = 0.68f)

        assertTrue("Expected center chest to stay more visible than left side ($centerAlpha vs $leftSideAlpha)", centerAlpha > leftSideAlpha + 0.25f)
        assertTrue("Expected center chest to stay more visible than right side ($centerAlpha vs $rightSideAlpha)", centerAlpha > rightSideAlpha + 0.25f)
        assertEquals(0f, AnimeCutoutProcessor.bottomFadeAlpha(xNorm = 0.5f, yNorm = 0.88f), 0.001f)
        assertEquals(1f, AnimeCutoutProcessor.bottomFadeAlpha(xNorm = 0.5f, yNorm = 0.35f), 0.001f)
    }

    @Test
    fun characterCatalogHasSixUniqueCharactersPerGender() {
        val females = AnimeCharacterCatalog.forCategory(AssistantCategory.Female)
        val males = AnimeCharacterCatalog.forCategory(AssistantCategory.Male)

        assertEquals(6, females.size)
        assertEquals(6, males.size)

        val allIds = AnimeCharacterCatalog.all.map { it.id }.toSet()
        assertEquals(12, allIds.size)

        val allDrawables = AnimeCharacterCatalog.all.flatMap { listOf(it.idleRes, it.talkRes, it.blinkRes) }.toSet()
        assertEquals("Expected all 36 frames (12 characters x 3) to be distinct", 36, allDrawables.size)

        // Confirm diverse non-cyber styles exist for both genders.
        assertTrue(females.count { it.styleTag != "Cyber" } >= 5)
        assertTrue(males.count { it.styleTag != "Cyber" } >= 5)

        // Verify newly added ~20yo characters are present.
        assertTrue(females.any { it.id == "f_diya" } && females.any { it.id == "f_yuki" })
        assertTrue(males.any { it.id == "m_aarav" } && males.any { it.id == "m_dev" })

        // Unknown character IDs fall back gracefully to gender default.
        assertEquals("f_cyber", AnimeCharacterCatalog.resolve(AssistantCategory.Female, "missing").id)
        assertEquals("m_cyber", AnimeCharacterCatalog.resolve(AssistantCategory.Male, null).id)
    }

    @Test
    fun neutralIdleBodyRemainsHorizontallyGrounded() {
        listOf(AssistantCategory.Female, AssistantCategory.Male).forEach { category ->
            (0..30).forEach { i ->
                val p = AnimeMotionEngine.pose(
                    phase = Phase.Off,
                    category = category,
                    emotion = AnimeEmotion.Neutral,
                    clockSeconds = i * 0.25f,
                    voice = 0f,
                    mouthOpen = 0f,
                )
                assertEquals("Expected $category torso horizontally grounded in neutral idle", 0f, p.shiftX, 0.0001f)
            }
        }
    }

    @Test
    fun listeningPhaseTriggersAttentiveListeningOrAcousticCuriosity() {
        assertEquals(
            AnimeEmotion.Listening,
            AnimeEmotionDetector.detect(latestReply = "", phase = Phase.Listening, latestUserMessage = "Set an alarm for 7 am"),
        )
        assertEquals(
            AnimeEmotion.Curiosity,
            AnimeEmotionDetector.detect(latestReply = "", phase = Phase.Listening, latestUserMessage = "Aaj mausam kaisa hai?"),
        )
        assertEquals(
            AnimeEmotion.Surprised,
            AnimeEmotionDetector.detect(
                latestReply = "",
                phase = Phase.Listening,
                signal = app.shilex.android.audio.SpeechSignal(listeningEnvelope = 0.85f, listeningPitch = 0.82f),
            ),
        )

        val listeningPose = AnimeMotionEngine.pose(
            phase = Phase.Listening,
            category = AssistantCategory.Female,
            emotion = AnimeEmotion.Listening,
            clockSeconds = 0.35f,
            voice = 0.65f,
            mouthOpen = 0f,
        )
        assertTrue("Expected attentive tilted gaze when listening", kotlin.math.abs(listeningPose.headTiltDegrees) > 2f)
        assertTrue("Expected slightly lifted attentive eyebrows", listeningPose.browLift > 0.3f)
    }

    @Test
    fun splitRigKeepsTorsoAnchoredWhileHeadMovesIndependently() {
        listOf(AssistantCategory.Female, AssistantCategory.Male).forEach { category ->
            val speakingFrames = (0..25).map { i ->
                AnimeMotionEngine.pose(
                    phase = Phase.Speaking,
                    category = category,
                    emotion = AnimeEmotion.Happy,
                    clockSeconds = i * 0.12f,
                    voice = 0.8f,
                    mouthOpen = 0.7f,
                )
            }
            val maxTorsoShift = speakingFrames.maxOf { kotlin.math.abs(it.torsoShiftY) }
            val headTiltSpan = speakingFrames.maxOf { it.headTiltDegrees } - speakingFrames.minOf { it.headTiltDegrees }
            val headNodSpan = speakingFrames.maxOf { it.headNodY } - speakingFrames.minOf { it.headNodY }

            assertTrue("Torso must stay softly anchored ($maxTorsoShift dp)", maxTorsoShift <= 0.6f)
            assertTrue("Head should articulate independently with tilt ($headTiltSpan deg)", headTiltSpan > 2.2f)
            assertTrue("Head should nod independently while speaking ($headNodSpan dp)", headNodSpan > 1.8f)

            val shoulderDiffs = speakingFrames.map { kotlin.math.abs(it.leftShoulderShiftY - it.rightShoulderShiftY) }
            assertTrue("Left and right shoulders should articulate slightly independently", shoulderDiffs.max() > 0.1f)
        }
    }

    @Test
    fun mouthFrameModulatesWidthAndJawDropDuringSpeaking() {
        val idle = AnimeMouthSync.mouthFrame(Phase.Listening, mouthOpen = 0.5f, clockSeconds = 1.0f)
        assertEquals(0f, idle.open, 0.0001f)
        assertEquals(0f, idle.jawDropNorm, 0.0001f)

        val visemes = (0..20).map { i ->
            AnimeMouthSync.mouthFrame(Phase.Speaking, mouthOpen = 0.85f, clockSeconds = i * 0.09f)
        }
        val widthSpan = visemes.maxOf { it.widthMod } - visemes.minOf { it.widthMod }
        val jawSpan = visemes.maxOf { it.jawDropNorm } - visemes.minOf { it.jawDropNorm }
        assertTrue("Expected dynamic horizontal viseme width changes ($widthSpan)", widthSpan > 0.05f)
        assertTrue("Expected dynamic vertical jaw drop changes ($jawSpan)", jawSpan > 0.12f)
    }

    @Test
    fun allCharactersHaveTightNonOverlappingEyeMouthAndNeckBounds() {
        AnimeCharacterCatalog.all.forEach { spec ->
            assertTrue("${spec.id} neckJointY out of range", spec.neckJointY in 0.40f..0.65f)
            assertTrue(
                "${spec.id} mouthOverlay must sit cleanly below eyesOverlay to prevent blur/ghosting",
                spec.mouthOverlay.top >= spec.eyesOverlay.bottom - 0.01f,
            )
            assertTrue("${spec.id} mouthOverlay must stay above neckJointY", spec.mouthOverlay.bottom <= spec.neckJointY)
            assertTrue("${spec.id} eyesOverlay width valid", spec.eyesOverlay.right > spec.eyesOverlay.left)
            assertTrue("${spec.id} mouthOverlay width valid", spec.mouthOverlay.right > spec.mouthOverlay.left)
        }
    }

    @Test
    fun splitNeckTorsoAndOvalOverlaysUseSoftFeatheringWithoutHardCutEdges() {
        val neckY = 0.56f
        // Head cutout stays solid across face/jaw, fades tightly across neck joint, hits 0 right below collar.
        assertEquals(1f, AnimeCutoutProcessor.headNeckFeatherAlpha(neckY - 0.05f, neckY), 0.001f)
        val midNeck = AnimeCutoutProcessor.headNeckFeatherAlpha(neckY + 0.022f, neckY)
        assertTrue("Expected smooth tight neck blend ($midNeck)", midNeck in 0.1f..0.95f)
        assertEquals(0f, AnimeCutoutProcessor.headNeckFeatherAlpha(neckY + 0.055f, neckY), 0.001f)

        // Torso cutout stays 0 well above neck and smoothly reaches 1 right below neck overlap (no double collar).
        assertEquals(0f, AnimeCutoutProcessor.torsoTopFeatherAlpha(neckY - 0.05f, neckY), 0.001f)
        val midCollar = AnimeCutoutProcessor.torsoTopFeatherAlpha(neckY + 0.012f, neckY)
        assertTrue("Expected tight collar blend ($midCollar)", midCollar in 0.15f..0.95f)
        assertEquals(1f, AnimeCutoutProcessor.torsoTopFeatherAlpha(neckY + 0.04f, neckY), 0.001f)

        // Shoulder/chest partition masks sum cleanly to 1.0f everywhere across X (zero double-rendered shoulders).
        (0..100).forEach { step ->
            val x = step / 100f
            val sum = AnimeCutoutProcessor.shoulderLeftMask(x) +
                AnimeCutoutProcessor.chestCenterMask(x) +
                AnimeCutoutProcessor.shoulderRightMask(x)
            assertEquals("Partition of unity broken at x=$x", 1f, sum, 0.001f)
        }
        assertEquals(1f, AnimeCutoutProcessor.shoulderLeftMask(0.10f), 0.001f)
        assertEquals(0f, AnimeCutoutProcessor.shoulderLeftMask(0.50f), 0.001f)
        assertEquals(1f, AnimeCutoutProcessor.chestCenterMask(0.50f), 0.001f)
        assertEquals(1f, AnimeCutoutProcessor.shoulderRightMask(0.90f), 0.001f)
        assertEquals(0f, AnimeCutoutProcessor.shoulderRightMask(0.50f), 0.001f)

        // Oval feather mask is opaque at center and strictly 0 at box perimeter (eliminating rectangular mouth/eye edges).
        assertEquals(1f, AnimeCutoutProcessor.ovalFeatherAlpha(0.5f, 0.5f), 0.001f)
        assertEquals(0f, AnimeCutoutProcessor.ovalFeatherAlpha(0.0f, 0.5f), 0.001f)
        assertEquals(0f, AnimeCutoutProcessor.ovalFeatherAlpha(1.0f, 0.5f), 0.001f)
        assertEquals(0f, AnimeCutoutProcessor.ovalFeatherAlpha(0.5f, 0.0f), 0.001f)
        assertEquals(0f, AnimeCutoutProcessor.ovalFeatherAlpha(0.5f, 1.0f), 0.001f)

        AnimeCharacterCatalog.all.forEach { spec ->
            val paddedMouth = AnimeCutoutProcessor.paddedMouthBounds(spec)
            assertTrue("${spec.id} padded mouth must stay within [0..1]", paddedMouth.left >= 0f && paddedMouth.right <= 1f)
            assertTrue("${spec.id} padded mouth must expand width for soft feather", paddedMouth.right - paddedMouth.left > spec.mouthOverlay.right - spec.mouthOverlay.left)
            val paddedEyes = AnimeCutoutProcessor.paddedEyesBounds(spec)
            assertTrue("${spec.id} padded eyes must stay within [0..1]", paddedEyes.top >= 0f && paddedEyes.bottom <= 1f)
        }
    }

    @Test
    fun curiosityAndConfusionEmotionsDetectedFromProsodyAndPunctuation() {
        assertEquals(
            AnimeEmotion.Curiosity,
            AnimeEmotionDetector.detect("Batao ye feature kaise kaam karta hai?", Phase.Speaking),
        )
        assertEquals(
            AnimeEmotion.Curiosity,
            AnimeEmotionDetector.detect("सांग ना हे कसं चालतं?", Phase.Speaking),
        )
        assertEquals(
            AnimeEmotion.Confusion,
            AnimeEmotionDetector.detect("Wait what?!", Phase.Speaking),
        )
        assertEquals(
            AnimeEmotion.Confusion,
            AnimeEmotionDetector.detect("", Phase.Listening, latestUserMessage = "Kya matlab iska??"),
        )

        // Bright energetic user voice in listening raises engaged curiosity.
        val acousticCuriosity = AnimeEmotionDetector.detect(
            latestReply = "",
            phase = Phase.Listening,
            latestUserMessage = "",
            signal = app.shilex.android.audio.SpeechSignal(
                listeningEnvelope = 0.65f,
                listeningPitch = 0.78f,
            ),
        )
        assertEquals(AnimeEmotion.Curiosity, acousticCuriosity)
    }

    @Test
    fun liveAudioMouthSyncRespectsListeningSilencePausesAndPitchVisemes() {
        val loudMicSignal = app.shilex.android.audio.SpeechSignal(
            hasLiveAudio = true,
            speakingEnvelope = 0.85f,
            listeningEnvelope = 0.90f,
        )
        // Listening phase NEVER allows unnecessary lip movement even if mic/signal is non-zero.
        val listeningMouth = AnimeMouthSync.targetMouth(Phase.Listening, loudMicSignal, fallbackLevel = 0.9f, clockSeconds = 1.2f)
        assertEquals(0f, listeningMouth.open, 0.0001f)

        // Mid-utterance pause in speaking closes lips cleanly.
        val pausedSignal = app.shilex.android.audio.SpeechSignal(
            hasLiveAudio = true,
            speakingEnvelope = 0.7f,
            speakingPaused = true,
        )
        val pausedMouth = AnimeMouthSync.targetMouth(Phase.Speaking, pausedSignal, fallbackLevel = 0.7f, clockSeconds = 1.2f)
        assertEquals(0f, pausedMouth.open, 0.0001f)

        // Bright high-pitch audio opens wider than deep low-pitch audio at same loudness.
        val highPitch = app.shilex.android.audio.SpeechSignal(
            hasLiveAudio = true,
            speakingEnvelope = 0.72f,
            speakingPitch = 0.92f,
            speakingRate = 1.25f,
            syllablePulse = 0.75f,
        )
        val lowPitch = highPitch.copy(speakingPitch = 0.12f)
        val highMouth = AnimeMouthSync.targetMouth(Phase.Speaking, highPitch, fallbackLevel = 0f, clockSeconds = 0.4f)
        val lowMouth = AnimeMouthSync.targetMouth(Phase.Speaking, lowPitch, fallbackLevel = 0f, clockSeconds = 0.4f)
        assertTrue("Expected live audio speech to open mouth (${highMouth.open})", highMouth.open > 0.45f)
        assertTrue("Expected bright pitch to produce wider mouth viseme (${highMouth.widthMod} vs ${lowMouth.widthMod})", highMouth.widthMod > lowMouth.widthMod)
    }

    @Test
    fun pcmAcousticAnalyzerMeasuresLoudnessAndPitchDifference() {
        val silence = ByteArray(640)
        val silentMetrics = app.shilex.android.audio.PcmAcousticAnalyzer.analyze16BitPcm(silence, 16_000)
        assertEquals(0f, silentMetrics.amplitude, 0.001f)

        fun synthWave(freqHz: Int, sampleRate: Int = 16_000, samples: Int = 800, amp: Int = 5_000): ByteArray {
            val out = ByteArray(samples * 2)
            for (i in 0 until samples) {
                val v = (kotlin.math.sin(2.0 * kotlin.math.PI * freqHz * i / sampleRate) * amp).toInt()
                out[2 * i] = (v and 0xFF).toByte()
                out[2 * i + 1] = ((v ushr 8) and 0xFF).toByte()
            }
            return out
        }

        val lowTone = app.shilex.android.audio.PcmAcousticAnalyzer.analyze16BitPcm(synthWave(180), 16_000)
        val highTone = app.shilex.android.audio.PcmAcousticAnalyzer.analyze16BitPcm(synthWave(1_400), 16_000)
        assertTrue("Expected active speech amplitude > 0.4 (${lowTone.amplitude})", lowTone.amplitude > 0.4f)
        assertTrue("Expected higher pitch ZCR on high-frequency waveform (${highTone.pitchNorm} vs ${lowTone.pitchNorm})", highTone.pitchNorm > lowTone.pitchNorm + 0.35f)
    }

    @Test
    fun proceduralRigProducesNonRepeatingMovementsAndReactsToSpeedPitchAndInterruptions() {
        val rigA = ProceduralAnimeRig(MotionSeed.fromEntropy(11111L))
        val rigB = ProceduralAnimeRig(MotionSeed.fromEntropy(99999L))
        val slowSignal = app.shilex.android.audio.SpeechSignal(
            hasLiveAudio = true,
            speakingEnvelope = 0.65f,
            speakingPitch = 0.25f,
            speakingRate = 0.8f,
            syllablePulse = 0.5f,
            turnSerial = 1,
        )
        val fastHighSignal = slowSignal.copy(
            speakingPitch = 0.88f,
            speakingRate = 1.65f,
            turnSerial = 1,
        )

        val posesA = (1..25).map { rigA.step(0.032f, Phase.Speaking, AssistantCategory.Female, AnimeEmotion.Happy, slowSignal, 0.6f) }
        val posesB = (1..25).map { rigB.step(0.032f, Phase.Speaking, AssistantCategory.Female, AnimeEmotion.Happy, slowSignal, 0.6f) }

        val maxTrajectoryDiff = posesA.zip(posesB).maxOf { (a, b) -> kotlin.math.abs(a.headTiltDegrees - b.headTiltDegrees) }
        assertTrue("Expected distinct non-repeating trajectories across conversations ($maxTrajectoryDiff)", maxTrajectoryDiff > 0.3f)

        val rigFast = ProceduralAnimeRig(MotionSeed.fromEntropy(11111L))
        val posesFast = (1..25).map { rigFast.step(0.032f, Phase.Speaking, AssistantCategory.Female, AnimeEmotion.Happy, fastHighSignal, 0.6f) }
        val pitchHeightDiff = kotlin.math.abs(posesFast.last().headNodY - posesA.last().headNodY)
        assertTrue("Expected voice pitch/speed changes to dynamically alter head articulation ($pitchHeightDiff)", pitchHeightDiff > 0.05f)

        // Interruption injects responsive head + brow movement immediately.
        val interruptedSignal = slowSignal.copy(interruptionSerial = 1, speakingEnvelope = 0f, speakingPaused = false)
        val preInterrupt = posesA.last()
        val postInterrupt = rigA.step(0.032f, Phase.Listening, AssistantCategory.Female, AnimeEmotion.Listening, interruptedSignal, 0f)
        assertNotEquals(preInterrupt.headNodY, postInterrupt.headNodY)
        assertTrue("Expected brows to perk slightly on interruption", postInterrupt.leftBrowLift >= preInterrupt.leftBrowLift || postInterrupt.headNodY < preInterrupt.headNodY)
    }

    @Test
    fun hairMasksPreservePartitionOfUnityAcrossAllTwelveCharacters() {
        AnimeCharacterCatalog.all.forEach { spec ->
            (0..20).forEach { xi ->
                val x = xi / 20f
                (0..20).forEach { yi ->
                    val y = yi / 20f
                    val sum = AnimeCutoutProcessor.headCoreMask(x, y, spec) +
                        AnimeCutoutProcessor.leftHairMask(x, y, spec) +
                        AnimeCutoutProcessor.rightHairMask(x, y, spec) +
                        AnimeCutoutProcessor.topHairMask(x, y, spec)
                    assertEquals(
                        "${spec.id} hair partition must sum to 1.0 at ($x,$y)",
                        1f,
                        sum,
                        0.001f,
                    )
                }
            }
            // Verify center face/eyes region stays 100% inside headCore (untouched original look).
            val faceCore = AnimeCutoutProcessor.headCoreMask(spec.leftEyeX, spec.eyeY, spec)
            assertEquals("${spec.id} eye center must remain 100% in headCore", 1f, faceCore, 0.001f)
        }
    }

    @Test
    fun continuousMeshHasZeroNeckCutAndPreservesRigidFaceAcrossAllCharacters() {
        val verts = FloatArray(AnimeMeshDeformer.FLOAT_ARRAY_SIZE)
        val stride = AnimeMeshDeformer.MESH_COLS + 1
        val dstW = 480f
        val dstH = 480f
        val pose = AnimeMotionEngine.Pose(
            torsoShiftY = 0.6f,
            torsoBreathScale = 1.015f,
            headShiftX = 2.0f,
            headNodY = -3.0f,
            headTiltDegrees = 6.5f,
            browLift = 0.3f,
            blushAlpha = 0.1f,
            eyeSquint = 0.1f,
            hairWindStrength = 1.0f,
            leftShoulderShiftY = -1.6f,
            rightShoulderShiftY = 1.4f,
            shoulderTiltDeg = 1.1f,
            leftHairSwayDeg = 3.5f,
            rightHairSwayDeg = 3.2f,
            topHairShiftDp = 1.8f,
        )

        val normalRowStep = dstH / AnimeMeshDeformer.MESH_ROWS
        AnimeCharacterCatalog.all.forEach { spec ->
            AnimeMeshDeformer.computeVertices(
                outVerts = verts,
                dstLeft = 0f,
                dstTop = 0f,
                dstW = dstW,
                dstH = dstH,
                density = 2.5f,
                spec = spec,
                pose = pose,
                stageWalkPhase = 1.2f,
                stageActionIntensity = 1.0f,
            )

            // Verify adjacent rows never tear apart (no neck seam or cutout gap).
            for (row in 0 until AnimeMeshDeformer.MESH_ROWS) {
                for (col in 0..AnimeMeshDeformer.MESH_COLS) {
                    val i0 = (row * stride + col) * 2
                    val i1 = ((row + 1) * stride + col) * 2
                    val dx = verts[i1] - verts[i0]
                    val dy = verts[i1 + 1] - verts[i0 + 1]
                    val dist = kotlin.math.hypot(dx, dy)
                    assertTrue(
                        "${spec.id} mesh gap detected at row=$row col=$col (dist=$dist vs step=$normalRowStep)",
                        dist < normalRowStep * 1.95f && dist > normalRowStep * 0.2f,
                    )
                }
            }

            // Verify eyes & mouth stay strictly inside headWeight == 1f & hairWeight == 0f.
            val minRigidEnd = (spec.mouthOverlay.bottom + 0.008f).coerceIn(0.30f, 0.72f)
            assertEquals(
                "${spec.id} eyes must be strictly rigid",
                1f,
                AnimeMeshDeformer.headWeight(spec.eyeY, spec.neckJointY, minRigidEnd),
                0.001f,
            )
            assertEquals(
                "${spec.id} mouth bottom must be strictly rigid",
                1f,
                AnimeMeshDeformer.headWeight(spec.mouthOverlay.bottom, spec.neckJointY, minRigidEnd),
                0.001f,
            )
            assertEquals(
                "${spec.id} left eye must have zero hair warp",
                0f,
                AnimeMeshDeformer.hairWeight(spec.leftEyeX, spec.eyeY, spec),
                0.001f,
            )
            assertEquals(
                "${spec.id} mouth center must have zero hair warp",
                0f,
                AnimeMeshDeformer.hairWeight((spec.mouthOverlay.left + spec.mouthOverlay.right) * 0.5f, spec.mouthOverlay.top, spec),
                0.001f,
            )
        }
    }

    @Test
    fun allCharactersHaveValidNonTransparentBackgroundResources() {
        val uniqueThemes = mutableSetOf<BackdropTheme>()
        AnimeCharacterCatalog.all.forEach { spec ->
            assertTrue("${spec.id} must have non-zero backgroundRes", spec.backgroundRes != 0)
            uniqueThemes.add(spec.backdropTheme)
        }
        assertEquals("Expected all 5 scenic backdrop themes used across catalog", 5, uniqueThemes.size)
    }

    @Test
    fun fullScreenChoreographerAlwaysShowsFullBodyWithoutZoomAndStaysGroundedWhenIdle() {
        val choreographer = DynamicStageChoreographer(MotionSeed.fromEntropy(4242L))
        var calm = choreographer.step(0.016f, Phase.Off, app.shilex.android.audio.SpeechSignal())
        repeat(60) {
            calm = choreographer.step(0.02f, Phase.Off, app.shilex.android.audio.SpeechSignal())
        }
        assertEquals("Full-screen stage must ALWAYS stay full-body (zoom=1.0)", 1.0f, calm.zoom, 0.0001f)
        assertEquals("Full-screen gradient backdrop must never zoom", 1.0f, calm.bgScale, 0.0001f)
        assertEquals("Full-screen panY must stay locked at 0", 0f, calm.panYNorm, 0.0001f)
        assertTrue("Full-body view should display floor contact shadow (${calm.shadowAlpha})", calm.shadowAlpha > 0.70f)
        assertEquals(StageMotionStyle.Calm, calm.motionStyle)
        assertEquals("Calm idle must have zero vertical bob", 0f, calm.characterBobYNorm, 0.0001f)
        assertTrue("Calm idle should keep subtle grounded alive micro-motion (${calm.actionIntensity})", calm.actionIntensity in 0.08f..0.42f)

        // Normal lively conversation stays full-body 1.0x with calm conversational Poise (NO dance/groove/hop!).
        val energeticNormalVoice = app.shilex.android.audio.SpeechSignal(
            hasLiveAudio = true,
            speakingEnvelope = 0.88f,
            speakingPitch = 0.80f,
            speakingRate = 1.45f,
            syllablePulse = 0.82f,
            userEmotionHintText = "Aaj mausam kaisa hai?",
            spokenEmotionHintText = "Aaj bahut achha mausam hai boss!",
            turnSerial = 1,
        )
        var normalSpeaking = calm
        repeat(120) {
            normalSpeaking = choreographer.step(0.02f, Phase.Speaking, energeticNormalVoice, fullBodyRequested = false)
        }
        assertEquals("Normal speech must stay constant full-body zoom=1.0", 1.0f, normalSpeaking.zoom, 0.0001f)
        assertEquals("Normal speech keeps gradient bgScale=1.0", 1.0f, normalSpeaking.bgScale, 0.0001f)
        assertEquals(StageMotionStyle.Poise, normalSpeaking.motionStyle)
        assertEquals("Speaking must have zero vertical bounce", 0f, normalSpeaking.characterBobYNorm, 0.0001f)
        assertEquals("Speaking must have zero jump arc", 0f, normalSpeaking.jumpArcNorm, 0.0001f)
        assertTrue("Speaking poise stays subtle and alive (${normalSpeaking.actionIntensity})", normalSpeaking.actionIntensity in 0.20f..0.75f)

        // Listening state stays grounded Calm with subtle unscripted micro-motion (never frozen or floating!).
        var listening = calm
        repeat(80) {
            listening = choreographer.step(
                dtSeconds = 0.02f,
                phase = Phase.Listening,
                signal = app.shilex.android.audio.SpeechSignal(listeningEnvelope = 0.72f),
                emotion = AnimeEmotion.Listening,
                fullBodyRequested = false,
            )
        }
        assertEquals("Listening must stay zoom=1.0", 1.0f, listening.zoom, 0.0001f)
        assertEquals(StageMotionStyle.Calm, listening.motionStyle)
        assertTrue("Listening keeps subtle alive micro-motion (${listening.actionIntensity})", listening.actionIntensity in 0.08f..0.42f)
        assertEquals("Listening must have zero vertical bob", 0f, listening.characterBobYNorm, 0.0001f)

        // Even with movement context / energetic speech, responses stay strictly calm Poise (no dance!).
        var speakingFullBody = calm
        repeat(130) {
            speakingFullBody = choreographer.step(0.02f, Phase.Speaking, energeticNormalVoice, fullBodyRequested = true)
        }
        assertEquals("Movement intent must stay constant zoom=1.0", 1.0f, speakingFullBody.zoom, 0.0001f)
        assertEquals("Movement intent keeps bgScale=1.0", 1.0f, speakingFullBody.bgScale, 0.0001f)
        assertEquals(StageMotionStyle.Poise, speakingFullBody.motionStyle)
        assertTrue("Active full-body motion reveals floor shadow (${speakingFullBody.shadowAlpha})", speakingFullBody.shadowAlpha > 0.70f)

        // Returning to idle settles smoothly back to Calm grounded micro-motion with zoom=1.0.
        var settled = speakingFullBody
        repeat(240) {
            settled = choreographer.step(0.02f, Phase.Off, app.shilex.android.audio.SpeechSignal(), fullBodyRequested = false)
        }
        assertEquals("Settled idle remains full-body zoom=1.0", 1.0f, settled.zoom, 0.0001f)
        assertEquals(StageMotionStyle.Calm, settled.motionStyle)
        assertTrue("Settled idle remains gently grounded (${kotlin.math.abs(settled.panXNorm)})", kotlin.math.abs(settled.panXNorm) < 0.005f)
    }

    @Test
    fun calmIdleAndNonFullBodyQuestionsStayGroundedAndFullBody() {
        val choreographer = DynamicStageChoreographer(MotionSeed.fromEntropy(777L))
        var calmState = choreographer.step(
            dtSeconds = 0.016f,
            phase = Phase.Listening,
            signal = app.shilex.android.audio.SpeechSignal(userEmotionHintText = "kal ka weather batao"),
            emotion = AnimeEmotion.Listening,
            fullBodyRequested = false,
        )
        repeat(120) {
            calmState = choreographer.step(
                dtSeconds = 0.02f,
                phase = Phase.Listening,
                signal = app.shilex.android.audio.SpeechSignal(userEmotionHintText = "kal ka weather batao"),
                emotion = AnimeEmotion.Listening,
                fullBodyRequested = false,
            )
        }
        assertEquals("Full-screen must always keep zoom=1.0", 1.0f, calmState.zoom, 0.0001f)
        assertEquals(StageMotionStyle.Calm, calmState.motionStyle)
        assertTrue("Idle stays gently alive (${calmState.actionIntensity})", calmState.actionIntensity in 0.08f..0.42f)
        assertTrue("Idle panX stays tightly grounded (${calmState.panXNorm})", kotlin.math.abs(calmState.panXNorm) < 0.005f)
        assertTrue("Full-body view shows ground floor shadow", calmState.shadowAlpha > 0.70f)
    }

    @Test
    fun dynamicMotionStylesAndFullBodyRigReactToLiveMoodAndVoiceEnergy() {
        val energetic = app.shilex.android.audio.SpeechSignal(
            hasLiveAudio = true,
            speakingEnvelope = 0.85f,
            speakingPitch = 0.72f,
            speakingRate = 1.38f,
            syllablePulse = 0.80f,
            turnSerial = 1,
        )

        // All speaking emotions stay composed Poise — ZERO dance/groove/hop loops on responses!
        val choreographer = DynamicStageChoreographer(MotionSeed.fromEntropy(777L))
        var walking = choreographer.step(0.016f, Phase.Off, app.shilex.android.audio.SpeechSignal())
        repeat(120) {
            walking = choreographer.step(
                0.02f,
                Phase.Speaking,
                energetic,
                emotion = AnimeEmotion.Neutral,
                fullBodyRequested = true,
            )
        }
        assertEquals("Full-screen stage must never zoom out/in (${walking.zoom})", 1.0f, walking.zoom, 0.0001f)
        assertEquals(StageMotionStyle.Poise, walking.motionStyle)
        assertTrue("Full-body motion must show floor contact shadow (${walking.shadowAlpha})", walking.shadowAlpha > 0.70f)

        val funnyState = choreographer.step(0.02f, Phase.Speaking, energetic, emotion = AnimeEmotion.Funny, fullBodyRequested = true)
        assertEquals("Full-screen stage must never zoom out/in on funny response", 1.0f, funnyState.zoom, 0.0001f)
        assertTrue(
            "Funny response should use an expressive dynamic style (${funnyState.motionStyle})",
            funnyState.motionStyle in setOf(StageMotionStyle.Poise, StageMotionStyle.Groove, StageMotionStyle.Hop),
        )

        val surprisedState = choreographer.step(0.02f, Phase.Speaking, energetic.copy(syllablePulse = 0.90f), emotion = AnimeEmotion.Surprised, fullBodyRequested = true)
        assertEquals("Full-screen stage must never zoom out/in on surprised response", 1.0f, surprisedState.zoom, 0.0001f)
        assertTrue("Jump arc must remain safely bounded", surprisedState.jumpArcNorm in 0f..0.12f)

        val poiseState = choreographer.step(0.02f, Phase.Speaking, energetic.copy(speakingEnvelope = 0.45f), emotion = AnimeEmotion.Thinking, fullBodyRequested = true)
        assertTrue("Thinking state stays grounded", poiseState.motionStyle in setOf(StageMotionStyle.Poise, StageMotionStyle.Groove, StageMotionStyle.Hop))

        // Verify all 12 seamless futuristic full-body anime characters have unique drawables, valid rig specs,
        // valid square upper-body portrait crops, rigid face protection, zero mesh tearing, and grounded shoes.
        val uniqueFullBodies = mutableSetOf<Int>()
        val meshA = FloatArray(AnimeFullBodyRig.FLOAT_ARRAY_SIZE)
        val meshB = FloatArray(AnimeFullBodyRig.FLOAT_ARRAY_SIZE)
        val dstW = 360f
        val dstH = dstW * AnimeFullBodyRig.FULL_BODY_HEIGHT_RATIO
        val stridePose = AnimeMotionEngine.Pose(
            torsoShiftY = 0f,
            torsoBreathScale = 1.015f,
            headShiftX = 0f,
            headNodY = 0f,
            headTiltDegrees = 2.5f,
            browLift = 0f,
            blushAlpha = 0.1f,
            eyeSquint = 0f,
            hairWindStrength = 0.4f,
        )
        val cols = AnimeFullBodyRig.MESH_COLS + 1
        AnimeCharacterCatalog.all.forEach { spec ->
            assertTrue("${spec.id} must have non-zero fullBodyRes", spec.fullBodyRes != 0)
            assertTrue("${spec.id} fullBodyRes must be unique", uniqueFullBodies.add(spec.fullBodyRes))
            val rig = spec.fullBodyRig
            assertTrue(
                "${spec.id} rig landmarks must follow eyeY < mouthY < neckY < 0.30f",
                rig.eyeY < rig.mouthY && rig.mouthY < rig.neckY && rig.neckY < 0.30f,
            )
            assertTrue("${spec.id} footBottomY must rest near bottom (${rig.footBottomY})", rig.footBottomY in 0.94f..0.999f)
            val crop = AnimeCutoutProcessor.portraitCropRect(spec)
            assertTrue("${spec.id} crop must stay inside [0..1]", crop.left >= 0f && crop.top >= 0f && crop.left + crop.width <= 1.001f && crop.top + crop.height <= 1.001f)
            assertTrue("${spec.id} crop must include eyes and neck", rig.eyeY in crop.top..(crop.top + crop.height * 0.55f) && rig.neckY in crop.top..(crop.top + crop.height * 0.72f))
            assertEquals(
                "${spec.id} full-body eyes must stay strictly rigid",
                1f,
                AnimeFullBodyRig.headWeight(rig.eyeY, rig),
                0.001f,
            )
            assertEquals(
                "${spec.id} full-body mouth must stay strictly rigid",
                1f,
                AnimeFullBodyRig.headWeight(rig.mouthY, rig),
                0.001f,
            )
            assertEquals(
                "${spec.id} full-body eyes must have zero hair warp",
                0f,
                AnimeFullBodyRig.hairWeight(rig.leftEyeX, rig.eyeY, spec),
                0.001f,
            )

            AnimeFullBodyRig.computeMeshVertices(
                outVerts = meshA,
                dstLeft = 0f,
                dstTop = 0f,
                dstW = dstW,
                dstH = dstH,
                density = 2f,
                spec = spec,
                pose = stridePose,
                motionStyle = StageMotionStyle.Walk,
                actionPhase = 0.6f,
                actionIntensity = 1f,
            )
            AnimeFullBodyRig.computeMeshVertices(
                outVerts = meshB,
                dstLeft = 0f,
                dstTop = 0f,
                dstW = dstW,
                dstH = dstH,
                density = 2f,
                spec = spec,
                pose = stridePose,
                motionStyle = StageMotionStyle.Calm,
                actionPhase = 0.6f,
                actionIntensity = 0f,
            )
            for (row in 0 until AnimeFullBodyRig.MESH_ROWS) {
                for (col in 0..AnimeFullBodyRig.MESH_COLS) {
                    val yCurr = meshA[(row * cols + col) * 2 + 1]
                    val yNext = meshA[((row + 1) * cols + col) * 2 + 1]
                    assertTrue(
                        "${spec.id} full-body mesh folded vertically at row=$row col=$col ($yCurr -> $yNext)",
                        yNext > yCurr,
                    )
                }
            }
            // Bottom row shoes stay grounded during Calm AND at least one shoe stays planted during Groove/Walk.
            val calmBottomY = meshB[(AnimeFullBodyRig.MESH_ROWS * cols + AnimeFullBodyRig.MESH_COLS / 2) * 2 + 1]
            assertEquals("${spec.id} shoes must remain planted in Calm", dstH, calmBottomY, 0.5f)
            val leftShoeY = meshA[(AnimeFullBodyRig.MESH_ROWS * cols + 3) * 2 + 1]
            val rightShoeY = meshA[(AnimeFullBodyRig.MESH_ROWS * cols + AnimeFullBodyRig.MESH_COLS - 3) * 2 + 1]
            assertTrue(
                "${spec.id} weight-bearing shoe must remain planted on floor during Walk ($leftShoeY, $rightShoeY)",
                kotlin.math.abs(leftShoeY - dstH) <= 1.0f || kotlin.math.abs(rightShoeY - dstH) <= 1.0f,
            )

            // Verify computeHeadTransform matches mesh head transform mathematically (zero eyes/mouth drift!).
            val headTx = AnimeFullBodyRig.computeHeadTransform(
                dstLeft = 0f,
                dstTop = 0f,
                dstW = dstW,
                dstH = dstH,
                density = 2f,
                spec = spec,
                pose = stridePose,
                motionStyle = StageMotionStyle.Groove,
                actionPhase = 1.2f,
                actionIntensity = 1f,
            )
            AnimeFullBodyRig.computeMeshVertices(
                outVerts = meshA,
                dstLeft = 0f,
                dstTop = 0f,
                dstW = dstW,
                dstH = dstH,
                density = 2f,
                spec = spec,
                pose = stridePose,
                motionStyle = StageMotionStyle.Groove,
                actionPhase = 1.2f,
                actionIntensity = 1f,
            )
            // Sample a mesh vertex strictly on the rigid bare-skin nose bridge between both eyes (`hairWeight == 0`, eye bells == 0).
            val bridgeCol = AnimeFullBodyRig.MESH_COLS / 2
            val faceRow = ((spec.fullBodyRig.eyeY + 0.014f) * AnimeFullBodyRig.MESH_ROWS).toInt().coerceIn(2, 16)
            val fU = bridgeCol.toFloat() / AnimeFullBodyRig.MESH_COLS
            val fV = faceRow.toFloat() / AnimeFullBodyRig.MESH_ROWS
            val baseX = dstW * fU
            val baseY = dstH * fV
            val rad = Math.toRadians(headTx.tiltDegrees.toDouble())
            val cosR = kotlin.math.cos(rad).toFloat()
            val sinR = kotlin.math.sin(rad).toFloat()
            val dx = baseX - headTx.pivotX
            val dy = baseY - headTx.pivotY
            val expFaceX = dx * cosR - dy * sinR + headTx.pivotX + headTx.offsetX
            val expFaceY = dx * sinR + dy * cosR + headTx.pivotY + headTx.offsetY
            val actFaceX = meshA[(faceRow * cols + bridgeCol) * 2]
            val actFaceY = meshA[(faceRow * cols + bridgeCol) * 2 + 1]
            assertEquals("${spec.id} face X must stay bit-locked to HeadFrameTransform", expFaceX, actFaceX, 0.25f)
            assertEquals("${spec.id} face Y must stay bit-locked to HeadFrameTransform", expFaceY, actFaceY, 0.25f)
        }
        assertEquals("Expected all 12 distinct full-body illustrations", 12, uniqueFullBodies.size)
        assertEquals("Outer Box must not float during Walk", 0f, walking.characterBobYNorm, 0.001f)
        assertEquals("Outer Box must not pendulum-tilt during Walk", 0f, walking.characterLeanDeg, 0.001f)

        // Verify Jarvis system prompt informs the voice assistant about its live full-body anime avatar.
        val systemPrompt = app.shilex.android.assistant.Instructions.build(
            replyLanguage = "Hinglish",
            now = java.time.ZonedDateTime.now(),
        )
        assertTrue(
            "System prompt must explicitly tell voice assistant it has a live full-body animated anime body and never to refuse movement requests",
            systemPrompt.contains("NEVER REFUSE") && systemPrompt.contains("full-body animated anime companion"),
        )

        // Returning to idle settles smoothly back to Calm grounded full-body framing (zoom == 1.0).
        var settled = walking
        repeat(260) {
            settled = choreographer.step(0.02f, Phase.Off, app.shilex.android.audio.SpeechSignal(), fullBodyRequested = false)
        }
        assertEquals("Camera must stay full-body zoom=1.0 (${settled.zoom})", 1.0f, settled.zoom, 0.0001f)
        assertEquals(StageMotionStyle.Calm, settled.motionStyle)
    }

    @Test
    fun universalPersonalityProfilesMultiVisemeSyncAndAntiShearFullBodyWorkAcrossAllCharacters() {
        // 1. All 12 characters resolve unique tailored personalities, and future unknown characters fall back safely.
        val femaleProfiles = AnimeCharacterCatalog.forCategory(AssistantCategory.Female).map { AnimePersonalityProfile.forSpec(it) }
        val maleProfiles = AnimeCharacterCatalog.forCategory(AssistantCategory.Male).map { AnimePersonalityProfile.forSpec(it) }
        assertEquals(6, femaleProfiles.size)
        assertEquals(6, maleProfiles.size)
        assertTrue(femaleProfiles.toSet().size >= 5)
        assertTrue(maleProfiles.toSet().size >= 5)
        assertTrue("Female hair physics average should exceed male", femaleProfiles.map { it.hairPhysicsScale }.average() > maleProfiles.map { it.hairPhysicsScale }.average())

        // 2. Multilingual conversational meaning + new emotions (Excited, Serious, Playful).
        assertEquals(AnimeEmotion.Excited, AnimeEmotionDetector.detect("Awesome, zabardast kaam kiya!", Phase.Speaking))
        assertEquals(AnimeEmotion.Serious, AnimeEmotionDetector.detect("Important warning: dhyan se suno.", Phase.Speaking))
        assertEquals(AnimeEmotion.Playful, AnimeEmotionDetector.detect("Hello boss, ek secret bataun.", Phase.Speaking))
        assertEquals(AnimeEmotion.Funny, AnimeEmotionDetector.detect("Haha yeh joke badiya tha", Phase.Speaking))
        assertEquals(AnimeEmotion.Sad, AnimeEmotionDetector.detect("Sorry yaar, mujhe bura laga.", Phase.Speaking))

        // 3. Multi-viseme real-time mouth sync obeys Speaking state and distinct vowel cues.
        val baseSig = app.shilex.android.audio.SpeechSignal(hasLiveAudio = true, speakingEnvelope = 0.72f, speakingPitch = 0.50f)
        assertEquals(AnimeViseme.Smile, AnimeMouthSync.resolveViseme(Phase.Listening, baseSig, AnimeEmotion.Happy, 0f))
        assertEquals(AnimeViseme.Smirk, AnimeMouthSync.resolveViseme(Phase.Listening, baseSig, AnimeEmotion.Playful, 0f))
        assertEquals(AnimeViseme.Sad, AnimeMouthSync.resolveViseme(Phase.Off, baseSig, AnimeEmotion.Sad, 0f))
        assertEquals(AnimeViseme.Laugh, AnimeMouthSync.resolveViseme(Phase.Speaking, baseSig, AnimeEmotion.Funny, 0.72f))
        assertEquals(AnimeViseme.Surprised, AnimeMouthSync.resolveViseme(Phase.Speaking, baseSig, AnimeEmotion.Surprised, 0.60f))
        assertEquals(AnimeViseme.OO, AnimeMouthSync.resolveViseme(Phase.Speaking, baseSig.copy(visemeHint = "OO"), AnimeEmotion.Neutral, 0.55f))
        assertEquals(AnimeViseme.EE, AnimeMouthSync.resolveViseme(Phase.Speaking, baseSig.copy(visemeHint = "EE"), AnimeEmotion.Neutral, 0.55f))
        assertEquals(AnimeViseme.OH, AnimeMouthSync.resolveViseme(Phase.Speaking, baseSig.copy(visemeHint = "OH"), AnimeEmotion.Neutral, 0.55f))
        assertEquals(AnimeViseme.AA, AnimeMouthSync.resolveViseme(Phase.Speaking, baseSig.copy(visemeHint = "AA"), AnimeEmotion.Neutral, 0.55f))
        assertEquals(AnimeViseme.MM, AnimeMouthSync.resolveViseme(Phase.Speaking, baseSig.copy(speakingPaused = true), AnimeEmotion.Neutral, 0.5f))

        // 4. Real-time PCM spectral analyzer separates low-frequency vowels from bright high-frequency sounds.
        fun makeSinePcm(freqHz: Double, sampleRate: Int = 16_000, samples: Int = 640): ByteArray {
            val out = ByteArray(samples * 2)
            for (i in 0 until samples) {
                val s = (kotlin.math.sin(2.0 * Math.PI * freqHz * i / sampleRate) * 14_000.0).toInt().coerceIn(-32768, 32767)
                out[2 * i] = (s and 0xFF).toByte()
                out[2 * i + 1] = ((s ushr 8) and 0xFF).toByte()
            }
            return out
        }
        val lowMetrics = app.shilex.android.audio.PcmAcousticAnalyzer.analyze16BitPcm(makeSinePcm(260.0), 16_000)
        val highMetrics = app.shilex.android.audio.PcmAcousticAnalyzer.analyze16BitPcm(makeSinePcm(1950.0), 16_000)
        assertTrue("Low vowel tone must have stronger lowBandNorm (${lowMetrics.lowBandNorm} vs ${highMetrics.lowBandNorm})", lowMetrics.lowBandNorm > highMetrics.lowBandNorm)
        assertTrue("Bright tone must have stronger highBandNorm (${highMetrics.highBandNorm} vs ${lowMetrics.highBandNorm})", highMetrics.highBandNorm > lowMetrics.highBandNorm)
        assertEquals("EE", highMetrics.visemeHint)
        assertTrue("Low tone should map to OO or OH (got ${lowMetrics.visemeHint})", lowMetrics.visemeHint == "OO" || lowMetrics.visemeHint == "OH")

        // 5. Anti-shear verification: NO character bends into a grotesque diagonal parallelogram during Groove!
        val mesh = FloatArray(AnimeFullBodyRig.FLOAT_ARRAY_SIZE)
        val cols = AnimeFullBodyRig.MESH_COLS + 1
        val dstW = 360f
        val dstH = dstW * AnimeFullBodyRig.FULL_BODY_HEIGHT_RATIO
        val groovePose = AnimeMotionEngine.pose(Phase.Speaking, AssistantCategory.Female, AnimeEmotion.Happy, 0.5f, 0.8f, 0.6f)
        val chestRow = (0.31f * AnimeFullBodyRig.MESH_ROWS).toInt()
        val hipRow = (0.52f * AnimeFullBodyRig.MESH_ROWS).toInt()
        val centerCol = AnimeFullBodyRig.MESH_COLS / 2
        AnimeCharacterCatalog.all.forEach { spec ->
            AnimeFullBodyRig.computeMeshVertices(
                outVerts = mesh,
                dstLeft = 0f,
                dstTop = 0f,
                dstW = dstW,
                dstH = dstH,
                density = 2f,
                spec = spec,
                pose = groovePose,
                motionStyle = StageMotionStyle.Groove,
                actionPhase = 1.57f, // peak sway
                actionIntensity = 1f,
            )
            val chestX = mesh[(chestRow * cols + centerCol) * 2]
            val hipX = mesh[(hipRow * cols + centerCol) * 2]
            val shearPx = kotlin.math.abs(hipX - chestX)
            assertTrue(
                "${spec.id} horizontal torso-hip shear too large during Groove ($shearPx px vs max ${dstW * 0.045f} px)",
                shearPx <= dstW * 0.045f,
            )
        }
    }

    @Test
    fun sharedAvatarConfigHasUniqueThemesClipFallbackSmoothStateCrossfadeAndGradedGlow() {
        // 1. All 12 characters have unique gradient backdrops & glow palettes.
        val configs = AnimeCharacterCatalog.all.map { AvatarConfigRegistry.forCharacter(it) }
        assertEquals(12, configs.size)
        val uniqueGradients = configs.map { Triple(it.visualTheme.gradientTop, it.visualTheme.gradientMid, it.visualTheme.gradientBottom) }.toSet()
        assertEquals("Expected all 12 characters to have distinct gradient backdrops", 12, uniqueGradients.size)
        val uniqueGlows = configs.map { Pair(it.visualTheme.glowTop, it.visualTheme.glowBottom) }.toSet()
        assertEquals("Expected all 12 characters to have distinct cutout glow pairs", 12, uniqueGlows.size)

        // 2. Clip hooks safely fall back to RiggedMesh when MP4/WebM assets are missing.
        configs.forEach { cfg ->
            AvatarState.entries.forEach { state ->
                assertEquals(AvatarRenderMode.RiggedMesh, cfg.clips.resolveMode(state) { false })
            }
        }
        val withClip = AvatarClipSet(idleClip = "clips/nova_idle.mp4")
        assertEquals(AvatarRenderMode.LoopingClip, withClip.resolveMode(AvatarState.Idle) { it == "clips/nova_idle.mp4" })
        assertEquals(AvatarRenderMode.RiggedMesh, withClip.resolveMode(AvatarState.Idle) { false })
        assertEquals(AvatarRenderMode.RiggedMesh, withClip.resolveMode(AvatarState.Speaking) { true })

        // 3. Graded silhouette glow blends cleanly across 3 stops.
        val top = 0xFF0000
        val accent = 0x00FF00
        val bottom = 0x0000FF
        val topRgb = AnimeCutoutProcessor.gradedGlowRgb(0f, 0f, top, bottom, accent)
        val botRgb = AnimeCutoutProcessor.gradedGlowRgb(1f, 1f, top, bottom, accent)
        assertEquals(top, topRgb)
        assertEquals(bottom, botRgb)

        // 4. ProceduralAnimeRig smoothly crossfades across Idle/Listening/Thinking/Speaking (sums to 1.0f).
        val rig = ProceduralAnimeRig(MotionSeed.fromEntropy(2026L))
        val phases = listOf(Phase.Off, Phase.Listening, Phase.Connecting, Phase.Speaking)
        phases.forEach { phase ->
            repeat(8) {
                rig.step(0.03f, phase, AssistantCategory.Female, AnimeEmotion.Neutral, app.shilex.android.audio.SpeechSignal(), 0.4f)
                val w = rig.currentStateWeights()
                val sum = w.idle + w.listening + w.thinking + w.speaking
                assertEquals("State weights must stay normalized to 1.0f", 1.0f, sum, 0.001f)
            }
        }
        assertTrue("Speaking weight should dominate smoothly after transition", rig.currentStateWeights().speaking > 0.7f)

        // 5. PermissionManager detects silent OEM RoleManager auto-cancel & provides ordered fallback chain.
        assertTrue(
            app.shilex.android.permissions.PermissionManager.shouldFallbackAfterRoleResult(
                isDefaultNow = false,
                resultCode = android.app.Activity.RESULT_CANCELED,
                elapsedMs = 120L,
            ),
        )
        assertTrue(
            !app.shilex.android.permissions.PermissionManager.shouldFallbackAfterRoleResult(
                isDefaultNow = true,
                resultCode = android.app.Activity.RESULT_OK,
                elapsedMs = 120L,
            ),
        )
        assertTrue(
            !app.shilex.android.permissions.PermissionManager.shouldFallbackAfterRoleResult(
                isDefaultNow = false,
                resultCode = android.app.Activity.RESULT_CANCELED,
                elapsedMs = 2500L,
            ),
        )
        val actions = app.shilex.android.permissions.PermissionManager.defaultAssistantFallbackActions()
        assertTrue(actions.contains(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
        assertTrue(actions.contains(android.provider.Settings.ACTION_VOICE_INPUT_SETTINGS))
        assertTrue(actions.contains(android.provider.Settings.ACTION_SETTINGS))
    }

    @Test
    fun chatDrivenActionsRespectGenderRulesAnimateRealEyesMouthAndNeverFold() {
        // 1. Chat intent detection covers all requested human actions in English & Hinglish.
        assertEquals(StageMotionStyle.Catwalk, StageActionContext.detect("catwalk karo", "", category = AssistantCategory.Female))
        assertEquals("Male MUST NOT catwalk — must map to normal Walk", StageMotionStyle.Walk, StageActionContext.detect("catwalk karo", "", category = AssistantCategory.Male))
        assertEquals(StageMotionStyle.Walk, StageActionContext.detect("insan ki tarah chal kar dikhao", "", category = AssistantCategory.Male))
        assertEquals(StageMotionStyle.NodYes, StageActionContext.detect("haan bilkul", "", category = AssistantCategory.Female))
        assertEquals(StageMotionStyle.ShakeNo, StageActionContext.detect("nahi bilkul nahi", "", category = AssistantCategory.Male))
        assertEquals(StageMotionStyle.Wave, StageActionContext.detect("haath se hii karo", "", category = AssistantCategory.Female))
        assertEquals(StageMotionStyle.BendBow, StageActionContext.detect("niche jhuk kar pranam karo", "", category = AssistantCategory.Male))
        assertEquals(StageMotionStyle.Sit, StageActionContext.detect("neeche baith jao", "", category = AssistantCategory.Female))
        assertEquals(StageMotionStyle.HipHop, StageActionContext.detect("hip hop kamar hila ke dikhao", "", category = AssistantCategory.Female))

        // 2. Choreographer triggers actions dynamically on new chat message and settles back to Calm.
        val femaleChoreo = DynamicStageChoreographer(MotionSeed.fromEntropy(101L))
        var catState = femaleChoreo.step(0.02f, Phase.Off, app.shilex.android.audio.SpeechSignal(), category = AssistantCategory.Female, userMessage = "catwalk karo")
        repeat(20) {
            catState = femaleChoreo.step(0.02f, Phase.Speaking, app.shilex.android.audio.SpeechSignal(), category = AssistantCategory.Female, userMessage = "catwalk karo")
        }
        assertEquals(StageMotionStyle.Catwalk, catState.motionStyle)
        assertEquals(1.0f, catState.zoom, 0.0001f)

        val maleChoreo = DynamicStageChoreographer(MotionSeed.fromEntropy(101L))
        var maleCatState = maleChoreo.step(0.02f, Phase.Off, app.shilex.android.audio.SpeechSignal(), category = AssistantCategory.Male, userMessage = "catwalk karo")
        repeat(20) {
            maleCatState = maleChoreo.step(0.02f, Phase.Speaking, app.shilex.android.audio.SpeechSignal(), category = AssistantCategory.Male, userMessage = "catwalk karo")
        }
        assertEquals("Male choreographer must map catwalk to Walk", StageMotionStyle.Walk, maleCatState.motionStyle)

        // 3. Direct real-artwork eye blink & mouth lip-sync deform mesh vertices strictly inside face with zero folding.
        val specF = AnimeCharacterCatalog.resolve(AssistantCategory.Female, "f_cyber")
        val specM = AnimeCharacterCatalog.resolve(AssistantCategory.Male, "m_cyber")
        val dstW = 360f
        val dstH = dstW * AnimeFullBodyRig.FULL_BODY_HEIGHT_RATIO
        val cols = AnimeFullBodyRig.MESH_COLS + 1
        val neutralPose = AnimeMotionEngine.Pose(0f, 1f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)

        val openVerts = FloatArray(AnimeFullBodyRig.FLOAT_ARRAY_SIZE)
        val blinkTalkVerts = FloatArray(AnimeFullBodyRig.FLOAT_ARRAY_SIZE)
        AnimeFullBodyRig.computeMeshVertices(openVerts, 0f, 0f, dstW, dstH, 2f, specF, neutralPose, StageMotionStyle.Calm, 0f, 0f, mouthOpen = 0f, blink = 0f)
        AnimeFullBodyRig.computeMeshVertices(blinkTalkVerts, 0f, 0f, dstW, dstH, 2f, specF, neutralPose, StageMotionStyle.Calm, 0f, 0f, mouthOpen = 0.85f, blink = 0.95f, viseme = AnimeViseme.OH)

        val eyeUpperRow = ((specF.fullBodyRig.eyeY - 0.015f) * AnimeFullBodyRig.MESH_ROWS).toInt()
        val eyeCol = (specF.fullBodyRig.leftEyeX * AnimeFullBodyRig.MESH_COLS).toInt()
        val eyeDeltaY = blinkTalkVerts[(eyeUpperRow * cols + eyeCol) * 2 + 1] - openVerts[(eyeUpperRow * cols + eyeCol) * 2 + 1]
        assertTrue("Real eye blink must compress upper eye row downward ($eyeDeltaY)", eyeDeltaY > 0.35f)

        val mouthUpperRow = ((specF.fullBodyRig.mouthY) * AnimeFullBodyRig.MESH_ROWS).toInt()
        val mouthLowerRow = mouthUpperRow + 2
        val mouthCol = (specF.fullBodyRig.resolvedMouthX * AnimeFullBodyRig.MESH_COLS).toInt()
        val mouthUpperDeltaY = blinkTalkVerts[(mouthUpperRow * cols + mouthCol) * 2 + 1] - openVerts[(mouthUpperRow * cols + mouthCol) * 2 + 1]
        val mouthLowerDeltaY = blinkTalkVerts[(mouthLowerRow * cols + mouthCol) * 2 + 1] - openVerts[(mouthLowerRow * cols + mouthCol) * 2 + 1]
        assertTrue("Real mouth lip-sync must lift upper lip slightly ($mouthUpperDeltaY)", mouthUpperDeltaY < -0.15f)
        assertTrue("Real mouth lip-sync must drop lower lip row downward ($mouthLowerDeltaY)", mouthLowerDeltaY > 0.35f)

        // 4. Portrait mesh deformer also animates real eyes & mouth cleanly without folding.
        val pOpen = FloatArray(AnimeMeshDeformer.FLOAT_ARRAY_SIZE)
        val pBlinkTalk = FloatArray(AnimeMeshDeformer.FLOAT_ARRAY_SIZE)
        AnimeMeshDeformer.computeVertices(pOpen, 0f, 0f, 400f, 400f, 2f, specF, neutralPose, blink = 0f, mouthOpen = 0f)
        AnimeMeshDeformer.computeVertices(pBlinkTalk, 0f, 0f, 400f, 400f, 2f, specF, neutralPose, blink = 0.95f, mouthOpen = 0.85f, viseme = AnimeViseme.AA)
        val pCols = AnimeMeshDeformer.MESH_COLS + 1
        for (col in 0..AnimeMeshDeformer.MESH_COLS) {
            for (row in 1..AnimeMeshDeformer.MESH_ROWS) {
                assertTrue(pBlinkTalk[(row * pCols + col) * 2 + 1] > pBlinkTalk[((row - 1) * pCols + col) * 2 + 1])
            }
        }

        // 5. All new StageMotionStyle modes keep vertical monotonicity, Sit keeps both feet planted, and Male HipHop has less hip sway than Female HipHop.
        val actionsToVerify = listOf(
            StageMotionStyle.Walk, StageMotionStyle.Catwalk, StageMotionStyle.NodYes,
            StageMotionStyle.ShakeNo, StageMotionStyle.Wave, StageMotionStyle.BendBow,
            StageMotionStyle.Sit, StageMotionStyle.HipHop,
        )
        val testVerts = FloatArray(AnimeFullBodyRig.FLOAT_ARRAY_SIZE)
        actionsToVerify.forEach { style ->
            listOf(specF, specM).forEach { sp ->
                AnimeFullBodyRig.computeMeshVertices(testVerts, 0f, 0f, dstW, dstH, 2f, sp, neutralPose, style, actionPhase = 1.57f, actionIntensity = 1f, mouthOpen = 0.4f, blink = 0.3f)
                for (col in 0..AnimeFullBodyRig.MESH_COLS) {
                    for (row in 1..AnimeFullBodyRig.MESH_ROWS) {
                        val yPrev = testVerts[((row - 1) * cols + col) * 2 + 1]
                        val yCurr = testVerts[(row * cols + col) * 2 + 1]
                        assertTrue("${sp.id} folded on $style at row=$row col=$col ($yPrev -> $yCurr)", yCurr > yPrev)
                    }
                }
            }
        }

        // Sit lowers hips while keeping BOTH shoes grounded near dstH.
        AnimeFullBodyRig.computeMeshVertices(testVerts, 0f, 0f, dstW, dstH, 2f, specF, neutralPose, StageMotionStyle.Sit, actionPhase = 0.5f, actionIntensity = 1f)
        val hipRow = (0.52f * AnimeFullBodyRig.MESH_ROWS).toInt()
        val sitHipY = testVerts[(hipRow * cols + AnimeFullBodyRig.MESH_COLS / 2) * 2 + 1]
        assertTrue("Sit must lower hips substantially downward ($sitHipY vs ${dstH * 0.52f})", sitHipY > dstH * 0.58f)
        val leftShoeSitY = testVerts[(AnimeFullBodyRig.MESH_ROWS * cols + 4) * 2 + 1]
        val rightShoeSitY = testVerts[(AnimeFullBodyRig.MESH_ROWS * cols + AnimeFullBodyRig.MESH_COLS - 4) * 2 + 1]
        assertEquals(dstH, leftShoeSitY, 2.0f)
        assertEquals(dstH, rightShoeSitY, 2.0f)

        // Male HipHop hip sway must be strictly smaller than Female HipHop hip sway (gender separation!).
        val fHip = FloatArray(AnimeFullBodyRig.FLOAT_ARRAY_SIZE)
        val mHip = FloatArray(AnimeFullBodyRig.FLOAT_ARRAY_SIZE)
        AnimeFullBodyRig.computeMeshVertices(fHip, 0f, 0f, dstW, dstH, 2f, specF, neutralPose, StageMotionStyle.HipHop, actionPhase = 1.57f, actionIntensity = 1f)
        AnimeFullBodyRig.computeMeshVertices(mHip, 0f, 0f, dstW, dstH, 2f, specM, neutralPose, StageMotionStyle.HipHop, actionPhase = 1.57f, actionIntensity = 1f)
        val midCol = AnimeFullBodyRig.MESH_COLS / 2
        val fSway = kotlin.math.abs(fHip[(hipRow * cols + midCol) * 2] - dstW * 0.5f)
        val mSway = kotlin.math.abs(mHip[(hipRow * cols + midCol) * 2] - dstW * 0.5f)
        assertTrue("Male HipHop hip sway ($mSway) must be restrained compared to Female HipHop ($fSway)", mSway < fSway * 0.65f)
    }

    @Test
    fun dynamicImprovisationNeverLoopsPresetAndAnimatesRealBrowsArmsAndYawSafely() {
        // 1. Different entropy seeds + voice turns generate non-identical live gestures (not a fixed preset).
        val choreoA = DynamicStageChoreographer(MotionSeed.fromEntropy(1111L))
        val choreoB = DynamicStageChoreographer(MotionSeed.fromEntropy(9999L))
        val speakSigA = app.shilex.android.audio.SpeechSignal(
            hasLiveAudio = true, speakingEnvelope = 0.78f, speakingPitch = 0.72f, syllablePulse = 0.65f, turnSerial = 1,
        )
        val speakSigB = speakSigA.copy(turnSerial = 2, speakingPitch = 0.42f)

        var stateA = StageCameraState()
        var stateB = StageCameraState()
        val handSamplesA = mutableListOf<Float>()
        val yawSamplesA = mutableListOf<Float>()
        repeat(160) { stepIdx ->
            stateA = choreoA.step(0.03f, Phase.Speaking, speakSigA, AnimeEmotion.Happy, category = AssistantCategory.Female)
            stateB = choreoB.step(0.03f, Phase.Speaking, speakSigB, AnimeEmotion.Excited, category = AssistantCategory.Female)
            if (stepIdx % 25 == 0) {
                handSamplesA += stateA.handLiftL
                yawSamplesA += stateA.bodyTurnYaw
            }
        }
        assertTrue("Speaking happily must activate bounceEnergy (> 0.1f)", stateA.bounceEnergy > 0.10f)
        assertTrue("Speaking happily must lift hands dynamically", handSamplesA.max() > 0.08f)
        assertTrue("3/4 body yaw must vary across speech rather than freeze at 0", (yawSamplesA.max() - yawSamplesA.min()) > 0.05f)
        assertTrue(
            "Different seeds/turns must produce distinct improvisational trajectories",
            kotlin.math.abs(stateA.bodyTurnYaw - stateB.bodyTurnYaw) > 0.01f ||
                kotlin.math.abs(stateA.handLiftL - stateB.handLiftL) > 0.01f ||
                kotlin.math.abs(stateA.bounceEnergy - stateB.bounceEnergy) > 0.01f,
        )

        // 2. Dynamic forearm lift, 3/4 yaw, happy ^ ^ blink, and real eyebrow lift deform safely with zero folding or nose-bridge drift.
        val specF = AnimeCharacterCatalog.resolve(AssistantCategory.Female, "f_cyber")
        val specM = AnimeCharacterCatalog.resolve(AssistantCategory.Male, "m_cyber")
        val dstW = 360f
        val dstH = dstW * AnimeFullBodyRig.FULL_BODY_HEIGHT_RATIO
        val cols = AnimeFullBodyRig.MESH_COLS + 1

        val calmPose = AnimeMotionEngine.Pose(0f, 1f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
        val excitedPose = AnimeMotionEngine.Pose(
            torsoShiftY = 0.4f, torsoBreathScale = 1.015f, headShiftX = 0.8f, headNodY = 0.6f,
            headTiltDegrees = 3.2f, browLift = 0.85f, blushAlpha = 0.25f, eyeSquint = 0.42f,
            hairWindStrength = 1f, leftBrowLift = 0.85f, rightBrowLift = 0.35f, browAsymmetryDeg = 0.45f,
            smileBias = 0.85f, winkAmount = 0.90f,
        )

        val baseMesh = FloatArray(AnimeFullBodyRig.FLOAT_ARRAY_SIZE)
        val improvMesh = FloatArray(AnimeFullBodyRig.FLOAT_ARRAY_SIZE)
        AnimeFullBodyRig.computeMeshVertices(
            baseMesh, 0f, 0f, dstW, dstH, 2f, specF, calmPose, StageMotionStyle.Poise, 1.0f, 0.5f,
        )
        AnimeFullBodyRig.computeMeshVertices(
            improvMesh, 0f, 0f, dstW, dstH, 2f, specF, excitedPose, StageMotionStyle.Poise, 1.0f, 0.7f,
            mouthOpen = 0.55f, blink = 0.85f, emotion = AnimeEmotion.Happy,
            bodyTurnYaw = 0.75f, bounceEnergy = 0.80f, handLiftL = 0.85f, handLiftR = 0.20f,
        )

        // Verify forearm/sleeve row moves visibly upward when handLiftL is active.
        val armRow = (0.40f * AnimeFullBodyRig.MESH_ROWS).toInt()
        val leftSleeveCol = (0.20f * AnimeFullBodyRig.MESH_COLS).toInt()
        val sleeveLiftPx = baseMesh[(armRow * cols + leftSleeveCol) * 2 + 1] - improvMesh[(armRow * cols + leftSleeveCol) * 2 + 1]
        assertTrue("Active handLiftL must raise left forearm/sleeve vertices ($sleeveLiftPx px)", sleeveLiftPx > 2.0f)

        // Verify vertical monotonicity and HeadFrameTransform skull lock across ALL characters with active yaw/bounce/hands!
        AnimeCharacterCatalog.all.forEach { sp ->
            val verts = FloatArray(AnimeFullBodyRig.FLOAT_ARRAY_SIZE)
            val tx = AnimeFullBodyRig.computeHeadTransform(
                0f, 0f, dstW, dstH, 2f, sp, excitedPose, StageMotionStyle.Poise, 1.25f, 0.75f,
                mouthOpen = 0.5f, bodyTurnYaw = 0.65f, bounceEnergy = 0.75f, handLiftL = 0.7f, handLiftR = 0.5f,
            )
            AnimeFullBodyRig.computeMeshVertices(
                verts, 0f, 0f, dstW, dstH, 2f, sp, excitedPose, StageMotionStyle.Poise, 1.25f, 0.75f,
                mouthOpen = 0.5f, blink = 0.8f, emotion = AnimeEmotion.Happy,
                bodyTurnYaw = 0.65f, bounceEnergy = 0.75f, handLiftL = 0.7f, handLiftR = 0.5f,
            )
            for (col in 0..AnimeFullBodyRig.MESH_COLS) {
                for (row in 1..AnimeFullBodyRig.MESH_ROWS) {
                    assertTrue(verts[(row * cols + col) * 2 + 1] > verts[((row - 1) * cols + col) * 2 + 1])
                }
            }
            val bridgeCol = AnimeFullBodyRig.MESH_COLS / 2
            val faceRow = ((sp.fullBodyRig.eyeY + 0.014f) * AnimeFullBodyRig.MESH_ROWS).toInt().coerceIn(2, 16)
            val bX = dstW * (bridgeCol.toFloat() / AnimeFullBodyRig.MESH_COLS)
            val bY = dstH * (faceRow.toFloat() / AnimeFullBodyRig.MESH_ROWS)
            val rad = Math.toRadians(tx.tiltDegrees.toDouble())
            val cosR = kotlin.math.cos(rad).toFloat()
            val sinR = kotlin.math.sin(rad).toFloat()
            val dx = bX - tx.pivotX
            val dy = bY - tx.pivotY
            assertEquals(dx * cosR - dy * sinR + tx.pivotX + tx.offsetX, verts[(faceRow * cols + bridgeCol) * 2], 0.25f)
            assertEquals(dx * sinR + dy * cosR + tx.pivotY + tx.offsetY, verts[(faceRow * cols + bridgeCol) * 2 + 1], 0.25f)
        }
        assertTrue(specM.category == AssistantCategory.Male)
    }
}



