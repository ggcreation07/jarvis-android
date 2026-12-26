package app.shilex.android.speaker

import app.shilex.android.assistant.Transcript
import app.shilex.android.memory.ChatMemory
import app.shilex.android.memory.ConversationMemoryRules
import app.shilex.android.memory.MemoryRules
import app.shilex.android.memory.Note
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

class SpeakerRecognitionTest {

    /**
     * Synthesizes realistic voiced human speech waveforms using harmonic pulse-train excitation
     * shaped by speaker-specific vocal-tract formants (F1, F2, F3) and natural prosody vibrato.
     * Changing cadence/phrase contour simulates speaking different sentences/languages with the same voice.
     */
    private fun synthVoice(
        durationSec: Float,
        f0Hz: Float,
        formantsHz: Triple<Float, Float, Float>,
        variantSeed: Int = 0,
        amplitude: Float = 0.55f,
    ): ShortArray {
        val sr = SpeakerEmbeddingExtractor.SAMPLE_RATE
        val n = (sr * durationSec).toInt()
        val out = ShortArray(n)
        val rng = Random(variantSeed + 1337)
        var phase = 0.0
        val f1 = formantsHz.first
        val f2 = formantsHz.second
        val f3 = formantsHz.third
        val maxHarmonic = 26

        // Precompute formant spectral gains per harmonic
        for (i in 0 until n) {
            val t = i.toDouble() / sr
            // Different phrase intonation & syllable amplitude modulation per variant (simulates diff words/languages)
            val phraseContour = 1.0 + 0.04 * sin(2.0 * PI * (1.7 + 0.4 * variantSeed) * t + variantSeed)
            val f0 = f0Hz * phraseContour
            phase += 2.0 * PI * f0 / sr
            var sample = 0.0
            for (h in 1..maxHarmonic) {
                val freq = f0 * h
                if (freq >= sr * 0.45) break
                val tilt = 1.0 / h.toDouble().pow(0.85)
                val g1 = gaussianPeak(freq, f1.toDouble(), 110.0) * 1.4
                val g2 = gaussianPeak(freq, f2.toDouble(), 190.0) * 1.1
                val g3 = gaussianPeak(freq, f3.toDouble(), 280.0) * 0.75
                val gain = tilt * (0.35 + g1 + g2 + g3)
                sample += gain * sin(h * phase)
            }
            // Syllable envelope so VAD sees natural speech rhythm
            val env = 0.65 + 0.35 * abs(sin(2.0 * PI * (2.6 + 0.3 * variantSeed) * t))
            val breath = (rng.nextFloat() - 0.5f) * 0.015
            val v = ((sample * 0.16 * env + breath) * amplitude).coerceIn(-0.98, 0.98)
            out[i] = (v * 32767.0).toInt().toShort()
        }
        return out
    }

    private fun gaussianPeak(x: Double, center: Double, bw: Double): Double {
        val d = (x - center) / bw
        return exp(-0.5 * d * d)
    }

    private fun silence(durationSec: Float): ShortArray =
        ShortArray((SpeakerEmbeddingExtractor.SAMPLE_RATE * durationSec).toInt())

    private fun whiteNoise(durationSec: Float, level: Float = 0.28f): ShortArray {
        val rng = Random(42)
        return ShortArray((SpeakerEmbeddingExtractor.SAMPLE_RATE * durationSec).toInt()) {
            (((rng.nextFloat() * 2f - 1f) * level).coerceIn(-0.98f, 0.98f) * 32767f).toInt().toShort()
        }
    }

    private fun mix(a: ShortArray, b: ShortArray): ShortArray {
        val len = minOf(a.size, b.size)
        return ShortArray(len) { i ->
            ((a[i] + b[i]) / 2).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    private fun enrollSpeaker(
        id: String,
        name: String,
        f0: Float,
        formants: Triple<Float, Float, Float>,
        relationshipLabel: String = "",
        addressStyle: String = name,
        tone: String = "",
        instructions: String = "",
        scope: SpeakerMemoryScope = SpeakerMemoryScope.PERSONAL_AND_SHARED,
    ): SpeakerProfile {
        val extracted = (1..3).map { v ->
            val audio = synthVoice(durationSec = 2.0f, f0Hz = f0, formantsHz = formants, variantSeed = v)
            val ext = SpeakerEmbeddingExtractor.extract(audio)
            assertEquals(UtteranceQuality.CLEAR, ext.quality)
            assertNotNull(ext.embedding)
            ext
        }
        val avgPitch = extracted.map { it.pitchHzMedian }.filter { it > 0f }.average().toFloat()
        return SpeakerProfileCodec.createProfile(
            id = id,
            displayName = name,
            relationshipLabel = relationshipLabel,
            addressStyle = addressStyle,
            tonePersonality = tone,
            customInstructions = instructions,
            memoryScope = scope,
            consentGranted = true,
            sampleEmbeddings = extracted.map { it.embedding!! },
            pitchHzMedian = avgPitch,
        )
    }

    @Test
    fun multiSpeakerIdentificationSeparatesThreeVoicesAcrossPhrases() {
        val aarav = enrollSpeaker("spk_aarav", "Aarav", 108f, Triple(480f, 1180f, 2450f), relationshipLabel = "Primary User")
        val sneha = enrollSpeaker("spk_sneha", "Sneha", 224f, Triple(740f, 1980f, 2950f), relationshipLabel = "Co-Owner")
        val kabir = enrollSpeaker("spk_kabir", "Kabir", 152f, Triple(590f, 1520f, 2650f), relationshipLabel = "Roommate")
        val profiles = listOf(aarav, sneha, kabir)

        val matcher = SpeakerMatcher()
        // New unseen phrase contour & volume for each speaker
        val probeAarav = synthVoice(1.8f, 109f, Triple(485f, 1190f, 2460f), variantSeed = 11, amplitude = 0.35f)
        val probeSneha = synthVoice(1.8f, 222f, Triple(735f, 1970f, 2940f), variantSeed = 14, amplitude = 0.65f)
        val probeKabir = synthVoice(1.8f, 153f, Triple(595f, 1530f, 2660f), variantSeed = 17, amplitude = 0.50f)

        val resA = matcher.identifyAudio(probeAarav, profiles)
        val resS = matcher.identifyAudio(probeSneha, profiles)
        val resK = matcher.identifyAudio(probeKabir, profiles)

        assertEquals(RecognitionStatus.IDENTIFIED, resA.status)
        assertEquals("Aarav", resA.speaker?.displayName)
        assertEquals(RecognitionStatus.IDENTIFIED, resS.status)
        assertEquals("Sneha", resS.speaker?.displayName)
        assertEquals(RecognitionStatus.IDENTIFIED, resK.status)
        assertEquals("Kabir", resK.speaker?.displayName)
        println("Offline latencies ms: A=${resA.processingTimeMs}, S=${resS.processingTimeMs}, K=${resK.processingTimeMs}")
    }

    @Test
    fun unknownSpeakerIsNeverGuessed() {
        val aarav = enrollSpeaker("spk_aarav", "Aarav", 108f, Triple(480f, 1180f, 2450f))
        val sneha = enrollSpeaker("spk_sneha", "Sneha", 224f, Triple(740f, 1980f, 2950f))

        // Distinct unenrolled 4th voice
        val stranger = synthVoice(1.8f, 180f, Triple(660f, 1740f, 2820f), variantSeed = 99)
        val result = SpeakerMatcher().identifyAudio(stranger, listOf(aarav, sneha))

        assertTrue(
            "Expected UNKNOWN_SPEAKER or LOW_CONFIDENCE, got ${result.status}",
            result.status == RecognitionStatus.UNKNOWN_SPEAKER || result.status == RecognitionStatus.LOW_CONFIDENCE,
        )
        assertNull(result.speaker)
        assertTrue(result.shouldAskWho)
        assertTrue(result.isPrivacyLocked)
        assertEquals("Unknown Speaker", result.tagLabel)
    }

    @Test
    fun falseMatchRejectedWhenTwoProfilesAreBorderlineClose() {
        val aarav = enrollSpeaker("spk_a", "Aarav", 118f, Triple(510f, 1320f, 2500f))
        val nearTwin = enrollSpeaker("spk_b", "Rohan", 121f, Triple(515f, 1335f, 2515f))
        val probe = synthVoice(1.8f, 119.5f, Triple(512f, 1328f, 2508f), variantSeed = 25)

        val result = SpeakerMatcher().identifyAudio(probe, listOf(aarav, nearTwin))
        // Margin between Aarav & Rohan is razor thin -> matcher must reject guessing
        assertEquals(RecognitionStatus.LOW_CONFIDENCE, result.status)
        assertNull(result.speaker)
        assertTrue(result.isPrivacyLocked)
        assertTrue(result.shouldAskWho)
    }

    @Test
    fun speakerSwitchDetectedInMultiSpeakerStreamAndTagsTranscript() {
        val aarav = enrollSpeaker(
            id = "spk_aarav",
            name = "Aarav",
            f0 = 108f,
            formants = Triple(480f, 1180f, 2450f),
            relationshipLabel = "Engineer",
            addressStyle = "Aarav bhai",
            tone = "Crisp technical Hinglish",
            instructions = "Give direct concise answers.",
            scope = SpeakerMemoryScope.PERSONAL_ONLY,
        )
        val sneha = enrollSpeaker(
            id = "spk_sneha",
            name = "Sneha",
            f0 = 224f,
            formants = Triple(740f, 1980f, 2950f),
            relationshipLabel = "Designer",
            addressStyle = "Sneha ji",
            tone = "Warm calm Marathi/English",
            instructions = "Respond gently and politely.",
            scope = SpeakerMemoryScope.PERSONAL_AND_SHARED,
        )
        val profiles = listOf(aarav, sneha)
        val tracker = SpeakerSessionTracker()

        val stream = buildList {
            // Turn 1: Aarav speaks 1.5s then 0.5s pause
            val a = synthVoice(1.5f, 108f, Triple(480f, 1180f, 2450f), variantSeed = 3)
            for (offset in a.indices step 1600) add(a.copyOfRange(offset, minOf(offset + 1600, a.size)))
            repeat(5) { add(ShortArray(1600)) }
            // Turn 2: Sneha speaks 1.5s then 0.5s pause
            val s = synthVoice(1.5f, 224f, Triple(740f, 1980f, 2950f), variantSeed = 4)
            for (offset in s.indices step 1600) add(s.copyOfRange(offset, minOf(offset + 1600, s.size)))
            repeat(5) { add(ShortArray(1600)) }
        }

        val emitted = mutableListOf<SpeakerMatchResult>()
        stream.forEach { chunk ->
            tracker.feedChunk(chunk, profiles, enabled = true)?.let { emitted += it }
        }
        assertTrue("Expected at least 2 turn events, got ${emitted.size}", emitted.size >= 2)
        val firstId = emitted.firstOrNull { it.status == RecognitionStatus.IDENTIFIED }
        val switchedToSneha = emitted.firstOrNull { it.speaker?.id == "spk_sneha" }
        val finalId = emitted.lastOrNull { it.status == RecognitionStatus.IDENTIFIED }
        assertEquals("spk_aarav", firstId?.speaker?.id)
        assertEquals("spk_sneha", switchedToSneha?.speaker?.id)
        assertEquals("spk_sneha", finalId?.speaker?.id)
        assertTrue(switchedToSneha?.speakerSwitched == true)

        // Verify switch instruction updates tone/address/instructions
        val switchNote = SpeakerContextBuilder.speakerSwitchNote(switchedToSneha!!, "Saved note: design review at 4pm")
        assertTrue(switchNote.contains("Sneha ji"))
        assertTrue(switchNote.contains("Warm calm Marathi/English"))
        assertTrue(switchNote.contains("Respond gently and politely"))
        assertTrue(switchNote.contains("design review at 4pm"))

        // Verify Transcript splits consecutive user utterances when active speaker changes
        val transcript = Transcript()
        transcript.add(fromUser = true, "Jarvis open terminal", speakerId = firstId?.activeSpeakerId, speakerLabel = firstId?.tagLabel)
        val lines = transcript.add(fromUser = true, "Jarvis remind me about the studio call", speakerId = switchedToSneha.activeSpeakerId, speakerLabel = switchedToSneha.tagLabel)
        assertEquals(2, lines.size)
        assertEquals("Aarav", lines[0].speakerLabel)
        assertEquals("Sneha", lines[1].speakerLabel)
    }

    @Test
    fun consentRequiredForEnrollmentAndCodecRoundTripPreservesCustomFields() {
        val sample = SpeakerEmbeddingExtractor.extract(
            synthVoice(1.8f, 140f, Triple(550f, 1450f, 2600f), variantSeed = 2),
        ).embedding!!

        // Must fail without explicit consent
        var rejected = false
        try {
            SpeakerProfileCodec.createProfile(
                displayName = "NoConsentUser",
                consentGranted = false,
                sampleEmbeddings = listOf(sample),
            )
        } catch (_: IllegalArgumentException) {
            rejected = true
        }
        assertTrue("Enrollment without consent must throw", rejected)

        val valid = SpeakerProfileCodec.createProfile(
            id = "custom_1",
            displayName = "Riya",
            relationshipLabel = "Colleague",
            addressStyle = "Riya",
            tonePersonality = "Friendly Marathi",
            customInstructions = "Keep calendar private",
            memoryScope = SpeakerMemoryScope.NONE,
            consentGranted = true,
            sampleEmbeddings = listOf(sample),
        )
        val encoded = SpeakerProfileCodec.encode(listOf(valid))
        val decoded = SpeakerProfileCodec.decode(encoded)
        assertEquals(1, decoded.size)
        assertEquals("Riya", decoded[0].displayName)
        assertEquals("Colleague", decoded[0].relationshipLabel)
        assertEquals(SpeakerMemoryScope.NONE, decoded[0].memoryScope)
        assertEquals("Keep calendar private", decoded[0].customInstructions)
        assertTrue(decoded[0].consentGranted)
    }

    @Test
    fun noiseRejectedAndMultipleCrowdVoicesFocusOnlyOnLoudestDominantSpeaker() {
        val aarav = enrollSpeaker("spk_aarav", "Aarav", 108f, Triple(480f, 1180f, 2450f))
        val sneha = enrollSpeaker("spk_sneha", "Sneha", 224f, Triple(740f, 1980f, 2950f))
        val profiles = listOf(aarav, sneha)
        val matcher = SpeakerMatcher()

        // Heavy broadband noise
        val noisyRes = matcher.identifyAudio(whiteNoise(1.8f, level = 0.45f), profiles)
        assertEquals(RecognitionStatus.UNCERTAIN_NOISE, noisyRes.status)
        assertNull(noisyRes.speaker)
        assertTrue(noisyRes.isPrivacyLocked)

        // Multiple boy & girl voices together where Sneha speaks much louder/closer into mic than Aarav in background
        val loudSneha = synthVoice(2.0f, 224f, Triple(740f, 1980f, 2950f), variantSeed = 6, amplitude = 0.85f)
        val quietAarav = synthVoice(2.0f, 108f, Triple(480f, 1180f, 2450f), variantSeed = 5, amplitude = 0.14f)
        val multiCrowd = mix(loudSneha, quietAarav)
        val crowdRes = matcher.identifyAudio(multiCrowd, profiles)
        // Must lock onto the dominant louder speaker (Sneha), NOT Aarav
        assertEquals(RecognitionStatus.IDENTIFIED, crowdRes.status)
        assertEquals("Sneha", crowdRes.speaker?.displayName)
    }

    @Test
    fun offlinePersonalizationAndPerSpeakerMemoryIsolationWorkWithoutNetwork() {
        val aarav = enrollSpeaker(
            id = "spk_aarav",
            name = "Aarav",
            f0 = 108f,
            formants = Triple(480f, 1180f, 2450f),
            addressStyle = "Aarav",
            tone = "Calm & crisp",
            scope = SpeakerMemoryScope.PERSONAL_ONLY,
        )
        val notes = listOf(
            Note("Aarav parked bike at pillar C3", 1_000L, speakerId = "spk_aarav"),
            Note("Sneha diary locker code location", 2_000L, speakerId = "spk_sneha"),
            Note("Wi-Fi hall router guest passwordless", 3_000L, speakerId = ""),
        )
        val chats = listOf(
            ChatMemory("Aarav dentist at 5 PM", fromUser = true, atMillis = 1_000L, speakerId = "spk_aarav"),
            ChatMemory("Sneha flight to Pune", fromUser = true, atMillis = 2_000L, speakerId = "spk_sneha"),
        )

        // PERSONAL_ONLY sees only Aarav's own notes & chats
        val aaravCtx = ConversationMemoryRules.buildScopedPromptContext(
            notes = notes,
            calls = emptyList(),
            highlights = chats,
            speakerId = aarav.id,
            scope = SpeakerMemoryScope.PERSONAL_ONLY,
        )
        assertTrue(aaravCtx.contains("pillar C3"))
        assertTrue(aaravCtx.contains("dentist"))
        assertFalse(aaravCtx.contains("Sneha diary"))
        assertFalse(aaravCtx.contains("Pune"))
        assertFalse(aaravCtx.contains("Wi-Fi hall"))

        // PERSONAL_AND_SHARED for Sneha sees Sneha + shared ("") but NEVER Aarav's private notes
        val snehaCtx = ConversationMemoryRules.buildScopedPromptContext(
            notes = notes,
            calls = emptyList(),
            highlights = chats,
            speakerId = "spk_sneha",
            scope = SpeakerMemoryScope.PERSONAL_AND_SHARED,
        )
        assertTrue(snehaCtx.contains("Sneha diary"))
        assertTrue(snehaCtx.contains("Wi-Fi hall"))
        assertFalse(snehaCtx.contains("pillar C3"))

        // NONE scope exposes nothing
        assertEquals(0, MemoryRules.filterForSpeaker(notes, "spk_aarav", SpeakerMemoryScope.NONE).size)

        // Offline local TTS reply personalization & unknown-speaker refusal
        val matchAarav = SpeakerMatcher().identifyAudio(
            synthVoice(1.8f, 108f, Triple(480f, 1180f, 2450f), variantSeed = 7),
            listOf(aarav),
        )
        assertEquals(0.94f, SpeakerReplyFormatter.speechRateFor(matchAarav), 0.001f)
        val unknownMatch = SpeakerMatchResult(RecognitionStatus.UNKNOWN_SPEAKER, shouldAskWho = true)
        val blockedReply = SpeakerReplyFormatter.personalizeLocalReply(
            rawReply = "Reading notifications",
            match = unknownMatch,
            recognitionEnabled = true,
            enrolledCount = 1,
            isPersonalQuery = true,
        )
        assertTrue(blockedReply.contains("naam", ignoreCase = true))
    }

    @Test
    fun backendSessionCapturesEmbeddingBeforeProfilesExistForZeroUiEnrollment() {
        val tracker = SpeakerSessionTracker()
        val voice = synthVoice(1.5f, 118f, Triple(500f, 1280f, 2480f), variantSeed = 21)
        for (offset in voice.indices step 1600) {
            // No profiles enrolled yet; stream still yields nothing while capturing clean embedding in RAM
            val res = tracker.feedChunk(voice.copyOfRange(offset, minOf(offset + 1600, voice.size)), emptyList(), enabled = true)
            assertNull(res)
        }
        val (quality, captured) = tracker.captureRecentEmbeddings()
        assertEquals(UtteranceQuality.CLEAR, quality)
        assertTrue("Expected captured backend embeddings in RAM", captured.isNotEmpty())

        val enrolled = SpeakerProfileCodec.createProfile(
            displayName = "Rahul",
            relationshipLabel = "Friend",
            addressStyle = "Rahul bhai",
            tonePersonality = "Crisp Hinglish",
            customInstructions = "Keep reminders short",
            consentGranted = true,
            sampleEmbeddings = captured,
        )
        val probe = synthVoice(1.5f, 118f, Triple(500f, 1280f, 2480f), variantSeed = 22)
        val verified = SpeakerMatcher().identifyAudio(probe, listOf(enrolled))
        assertEquals(RecognitionStatus.IDENTIFIED, verified.status)
        assertEquals("Rahul", verified.speaker?.displayName)
    }

    @Test
    fun autoPrimaryAnchorUnexpectedOtherAskNameOnceAndDynamicHandoffWithoutBoss() {
        val autoEngine = SpeakerAutoEngine()
        val storeList = mutableListOf<SpeakerProfile>()
        var lastResult: SpeakerMatchResult? = null

        val onCreatePrimary: (FloatArray, String) -> SpeakerProfile = { emb, name ->
            val p = SpeakerProfileCodec.createProfile(
                id = "primary_owner",
                displayName = name,
                relationshipLabel = "Primary Owner",
                consentGranted = true,
                sampleEmbeddings = listOf(emb),
                isPrimary = true,
                pitchHzMedian = autoEngine.recentPitchHz(),
            )
            storeList += p
            p
        }
        val onReinforcePrimary: (SpeakerProfile, FloatArray) -> SpeakerProfile = { p, emb ->
            val updated = p.copy(embeddings = (p.embeddings + emb).takeLast(6))
            val idx = storeList.indexOfFirst { it.id == p.id }
            if (idx >= 0) storeList[idx] = updated
            updated
        }
        val onBindHandoff: (PendingSpeakerHandoff, List<FloatArray>, SpeakerProfile?) -> SpeakerProfile = { handoff, embs, existing ->
            val p = SpeakerProfileCodec.createProfile(
                id = existing?.id ?: "guest_${storeList.size}",
                displayName = handoff.displayName.ifBlank { "Guest" },
                relationshipLabel = handoff.relationshipLabel,
                addressStyle = handoff.addressStyle.ifBlank { handoff.displayName },
                tonePersonality = handoff.tonePersonality,
                customInstructions = handoff.customInstructions,
                memoryScope = handoff.memoryScope,
                consentGranted = true,
                sampleEmbeddings = embs,
                isPrimary = false,
                pitchHzMedian = autoEngine.recentPitchHz(),
            )
            storeList.removeAll { it.id == p.id }
            storeList += p
            p
        }

        fun streamUtterance(audio: ShortArray): List<SpeakerMatchResult> {
            val events = mutableListOf<SpeakerMatchResult>()
            val chunks = buildList {
                for (offset in audio.indices step 1600) add(audio.copyOfRange(offset, minOf(offset + 1600, audio.size)))
                repeat(4) { add(ShortArray(1600)) }
            }
            for (c in chunks) {
                val res = autoEngine.processAudioChunk(
                    chunk = c,
                    profiles = storeList,
                    primaryDisplayName = "Ganesh",
                    enabled = true,
                    previousResult = lastResult,
                    onCreatePrimary = onCreatePrimary,
                    onReinforcePrimary = onReinforcePrimary,
                    onBindHandoffProfile = onBindHandoff,
                )
                if (res != null) {
                    lastResult = res
                    events += res
                }
            }
            return events
        }

        // 1. Owner talks normally -> silently anchored as Primary Owner, NEVER asks "Who is speaking?"
        val ownerVoice1 = synthVoice(1.4f, 108f, Triple(480f, 1180f, 2450f), variantSeed = 31)
        val ownerEvents = streamUtterance(ownerVoice1)
        assertTrue(ownerEvents.any { it.isPrimarySpeaker && !it.shouldAskWho })
        assertEquals(1, storeList.size)
        assertTrue(storeList[0].isPrimary)
        // Ensure zero annoying switch note on normal first anchor
        assertEquals("", SpeakerContextBuilder.speakerSwitchNote(ownerEvents.first()))

        // 2. Unexpected other person speaks -> detects unknown voice & asks name ONCE, locks out Boss/owner
        val strangerVoice = synthVoice(1.4f, 224f, Triple(740f, 1980f, 2950f), variantSeed = 32)
        val strangerEvents = streamUtterance(strangerVoice)
        val firstMismatch = strangerEvents.first { it.isPrivacyLocked }
        assertTrue(firstMismatch.shouldAskWho)
        val mismatchNote = SpeakerContextBuilder.speakerSwitchNote(firstMismatch)
        assertTrue(mismatchNote.contains("NEVER") || mismatchNote.contains("Do NOT call them \"Boss\""))
        assertTrue(mismatchNote.contains("ask their name ONCE"))

        // 3. Owner arms a dynamic handoff with custom persona/instructions before another person speaks
        lastResult = streamUtterance(synthVoice(1.4f, 108f, Triple(480f, 1180f, 2450f), variantSeed = 33)).last()
        autoEngine.armHandoff(
            PendingSpeakerHandoff(
                displayName = "Sneha",
                relationshipLabel = "Special Companion",
                addressStyle = "Sneha",
                tonePersonality = "Playful sweet romantic",
                customInstructions = "Talk softly as requested without calling her Boss.",
                memoryScope = SpeakerMemoryScope.NONE,
            ),
        )
        val snehaVoice = synthVoice(1.4f, 224f, Triple(740f, 1980f, 2950f), variantSeed = 34)
        val handoffEvents = streamUtterance(snehaVoice)
        val boundEvent = handoffEvents.first { it.status == RecognitionStatus.IDENTIFIED && it.speaker?.displayName == "Sneha" }
        assertFalse(boundEvent.isPrimarySpeaker)
        assertFalse(boundEvent.shouldAskWho)
        assertTrue(boundEvent.speakerSwitched)
        val handoffNote = SpeakerContextBuilder.speakerSwitchNote(boundEvent)
        assertTrue(handoffNote.contains("NEVER call them \"Boss\""))
        assertTrue(handoffNote.contains("Playful sweet romantic"))

        // 4. Primary owner speaks again -> switches smoothly back to Primary Owner
        val ownerReturn = streamUtterance(synthVoice(1.4f, 108f, Triple(480f, 1180f, 2450f), variantSeed = 35))
        assertTrue(ownerReturn.any { it.isPrimarySpeaker && it.speakerSwitched })
    }

    @Test
    fun distinctVoicesWithSimilarPitchOrFormantsNeverCollideAndCodecPreservesPitch() {
        val ownerMale = enrollSpeaker("spk_owner", "Owner", 108f, Triple(470f, 1180f, 2450f))
        val friendMaleDiffPitch = synthVoice(1.8f, 146f, Triple(480f, 1210f, 2470f), variantSeed = 41)
        val friendMaleSamePitchDiffTimbre = synthVoice(1.8f, 109f, Triple(690f, 1850f, 2900f), variantSeed = 42)
        val female1 = enrollSpeaker("spk_f1", "Priya", 204f, Triple(710f, 1920f, 2920f))
        val female2DiffPitch = synthVoice(1.8f, 260f, Triple(760f, 2080f, 3050f), variantSeed = 43)

        val matcher = SpeakerMatcher()

        // Different male pitch register (> 4 semitones) must NOT match owner
        val resDiffPitch = matcher.identifyAudio(friendMaleDiffPitch, listOf(ownerMale))
        assertNotEqualsOrNull(ownerMale.id, resDiffPitch)

        // Same pitch (~109 Hz) but different vocal-tract formants must NOT match owner
        val resDiffTimbre = matcher.identifyAudio(friendMaleSamePitchDiffTimbre, listOf(ownerMale))
        assertNotEqualsOrNull(ownerMale.id, resDiffTimbre)

        // Different female speaker must NOT match Priya
        val resFemale2 = matcher.identifyAudio(female2DiffPitch, listOf(female1))
        assertNotEqualsOrNull(female1.id, resFemale2)

        // Pitch semitone math check
        assertEquals(12.0f, SpeakerEmbeddingExtractor.semitoneDifference(110f, 220f), 0.1f)
        assertTrue(SpeakerEmbeddingExtractor.semitoneDifference(108f, 146f) > 4.0f)

        // Codec round-trip preserves pitchHzMedian & featureVersion
        val encoded = SpeakerProfileCodec.encode(listOf(ownerMale))
        val decoded = SpeakerProfileCodec.decode(encoded)
        assertEquals(ownerMale.pitchHzMedian, decoded[0].pitchHzMedian, 0.5f)
        assertEquals(SpeakerEmbeddingExtractor.FEATURE_VERSION, decoded[0].featureVersion)
    }

    private fun assertNotEqualsOrNull(forbiddenId: String, result: SpeakerMatchResult) {
        assertTrue(
            "Expected speaker NOT to match $forbiddenId, got ${result.status} (${result.speaker?.id}, conf=${result.confidence})",
            result.status != RecognitionStatus.IDENTIFIED && result.speaker?.id != forbiddenId,
        )
    }
}
