package app.shilex.android.assistant

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LatencyTrackerTest {

    @Before
    fun setUp() {
        LatencyTracker.resetForTest()
    }

    @After
    fun tearDown() {
        LatencyTracker.resetForTest()
    }

    @Test
    fun zeroSamplesShowsWaitingForRealDeviceData() {
        val stats = LatencyTracker.computeStats()
        assertEquals(0, stats.sampleCount)
        val report = LatencyTracker.generateAggregateReport()
        assertTrue(report.startsWith("Waiting for real-device data"))
    }

    @Test
    fun latencyTrackerRecordsStagesAndComputesStatsCorrectly() {
        LatencyTracker.startNewTurn(isBluetooth = false, networkQuality = "Good")
        val start = LatencyTracker.currentTurn()?.get(LatencyTracker.Stage.SPEECH_START) ?: System.currentTimeMillis()

        LatencyTracker.record(LatencyTracker.Stage.SPEECH_END, start + 300)
        LatencyTracker.record(LatencyTracker.Stage.AUDIO_CAPTURE, start + 140)
        LatencyTracker.record(LatencyTracker.Stage.AUDIO_TRANSMISSION, start + 200)
        LatencyTracker.record(LatencyTracker.Stage.FIRST_RESPONSE, start + 500)
        LatencyTracker.record(LatencyTracker.Stage.FIRST_AUDIO_CHUNK, start + 550)
        LatencyTracker.record(LatencyTracker.Stage.FIRST_AUDIBLE_PLAYBACK, start + 650)
        LatencyTracker.record(LatencyTracker.Stage.COMPLETE_PLAYBACK, start + 1200)

        val stats = LatencyTracker.computeStats()
        assertEquals(1, stats.sampleCount)
        assertTrue(stats.p50Ms > 0)
        assertTrue(stats.avgSpeechStartToEndMs > 0)
        assertTrue(stats.avgSpeechEndToFirstResponseMs > 0)
        assertTrue(stats.avgSpeechEndToFirstAudioMs > 0)
        assertTrue(stats.avgSpeechEndToFirstPlaybackMs > 0)
        assertEquals(1, stats.phoneMicSampleCount)
        assertEquals(0, stats.btMicSampleCount)
        assertEquals(1, stats.fastNetSampleCount)
        assertEquals(0, stats.weakNetSampleCount)
        assertNotNull(stats.primaryBottleneck)

        val report = LatencyTracker.generateAggregateReport()
        assertNotNull(report)
        assertTrue("=== LATENCY PERFORMANCE REPORT ===" in report)
        assertTrue("Phone Mic" in report)
        assertTrue("Bluetooth Earbuds" in report)
    }

    @Test
    fun tracksBluetoothAndPhoneMicSeparately() {
        // Turn 1: Bluetooth mic
        LatencyTracker.startNewTurn(isBluetooth = true, networkQuality = "Poor")
        val start1 = LatencyTracker.currentTurn()?.get(LatencyTracker.Stage.SPEECH_START) ?: System.currentTimeMillis()
        LatencyTracker.record(LatencyTracker.Stage.SPEECH_END, start1 + 400)
        LatencyTracker.record(LatencyTracker.Stage.COMPLETE_PLAYBACK, start1 + 1000)

        // Turn 2: Phone mic
        LatencyTracker.startNewTurn(isBluetooth = false, networkQuality = "Good")
        val start2 = LatencyTracker.currentTurn()?.get(LatencyTracker.Stage.SPEECH_START) ?: System.currentTimeMillis()
        LatencyTracker.record(LatencyTracker.Stage.SPEECH_END, start2 + 300)
        LatencyTracker.record(LatencyTracker.Stage.COMPLETE_PLAYBACK, start2 + 900)

        val stats = LatencyTracker.computeStats()
        assertEquals(2, stats.sampleCount)
        assertEquals(1, stats.btMicSampleCount)
        assertEquals(1, stats.phoneMicSampleCount)
        assertEquals(1, stats.fastNetSampleCount)
        assertEquals(1, stats.weakNetSampleCount)
        assertTrue(stats.btMicP50Ms > 0)
        assertTrue(stats.phoneMicP50Ms > 0)
    }

    @Test
    fun tracksTransmissionFailuresAndInterruptions() {
        LatencyTracker.startNewTurn(isBluetooth = false, networkQuality = "Good")
        LatencyTracker.recordTransmissionFailure()
        LatencyTracker.recordPlaybackInterruption()
        val start = LatencyTracker.currentTurn()?.get(LatencyTracker.Stage.SPEECH_START) ?: System.currentTimeMillis()
        LatencyTracker.record(LatencyTracker.Stage.COMPLETE_PLAYBACK, start + 800)

        val stats = LatencyTracker.computeStats()
        assertEquals(1, stats.totalTransmissionFailures)
        assertEquals(1, stats.totalPlaybackInterruptions)
    }

    @Test
    fun csvSerializationRestoresTurnAccurately() {
        val original = LatencyTracker.TurnRecord(42L, isBluetooth = true, networkQuality = "Good")
        original.record(LatencyTracker.Stage.SPEECH_START, 1000L)
        original.record(LatencyTracker.Stage.SPEECH_END, 1400L)
        original.record(LatencyTracker.Stage.COMPLETE_PLAYBACK, 2200L)
        original.transmissionFailures = 2
        original.playbackInterruptions = 1

        val csv = original.toCsvLine()
        val restored = LatencyTracker.TurnRecord.fromCsvLine(csv)
        assertNotNull(restored)
        assertEquals(42L, restored!!.turnId)
        assertTrue(restored.isBluetooth)
        assertEquals("Good", restored.networkQuality)
        assertEquals(1000L, restored.get(LatencyTracker.Stage.SPEECH_START))
        assertEquals(1400L, restored.get(LatencyTracker.Stage.SPEECH_END))
        assertEquals(2200L, restored.get(LatencyTracker.Stage.COMPLETE_PLAYBACK))
        assertEquals(2, restored.transmissionFailures)
        assertEquals(1, restored.playbackInterruptions)
    }
}
