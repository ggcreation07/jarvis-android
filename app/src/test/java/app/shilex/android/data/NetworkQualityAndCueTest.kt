package app.shilex.android.data

import app.shilex.android.audio.NetworkCue
import app.shilex.android.audio.PcmJitterQueue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class NetworkQualityAndCueTest {

    @Test
    fun classifyHandlesOfflinePoorAndGoodLinks() {
        assertEquals(NetworkQuality.Offline, Network.classify(hasInternet = false, validated = false))
        assertEquals(NetworkQuality.Offline, Network.classify(hasInternet = true, validated = true, notSuspended = false))
        assertEquals(NetworkQuality.Poor, Network.classify(hasInternet = true, validated = false))
        assertEquals(NetworkQuality.Poor, Network.classify(hasInternet = true, validated = true, downstreamKbps = 180))
        assertEquals(NetworkQuality.Poor, Network.classify(hasInternet = true, validated = true, upstreamKbps = 64))
        assertEquals(NetworkQuality.Good, Network.classify(hasInternet = true, validated = true, downstreamKbps = 12_000, upstreamKbps = 3_000))
        // Unknown (0) reported bandwidth with validated internet shouldn't falsely trigger Poor.
        assertEquals(NetworkQuality.Good, Network.classify(hasInternet = true, validated = true, downstreamKbps = 0, upstreamKbps = 0))
    }

    @Test
    fun schedulerRateLimitsAutoAndUserActionCuesWithoutSpam() {
        val scheduler = NetworkCueScheduler(
            autoCooldownMs = 18_000L,
            userActionCooldownMs = 5_000L,
            minFlapGapMs = 1_500L,
        )

        // Good never plays a warning cue.
        assertFalse(scheduler.shouldPlay(NetworkQuality.Good, nowMs = 1_000L))

        // First Poor triggers immediately.
        assertTrue(scheduler.shouldPlay(NetworkQuality.Poor, nowMs = 2_000L))
        // Too soon for automatic retry, even if switching rapidly (< minFlapGapMs).
        assertFalse(scheduler.shouldPlay(NetworkQuality.Offline, nowMs = 2_800L))
        // After minFlapGapMs, escalating to Offline is allowed.
        assertTrue(scheduler.shouldPlay(NetworkQuality.Offline, nowMs = 4_000L))
        // Repeated Offline within userActionCooldown (5s) is suppressed.
        assertFalse(scheduler.shouldPlay(NetworkQuality.Offline, nowMs = 7_500L, fromUserAction = true))
        // Explicit user action past 5s plays right away.
        assertTrue(scheduler.shouldPlay(NetworkQuality.Offline, nowMs = 9_200L, fromUserAction = true))
        // Auto cue still obeys 18s cooldown from last cue (9200 + 18000 = 27200).
        assertFalse(scheduler.shouldPlay(NetworkQuality.Offline, nowMs = 20_000L, fromUserAction = false))
        assertTrue(scheduler.shouldPlay(NetworkQuality.Offline, nowMs = 27_300L, fromUserAction = false))

        // Recovery clears prior signalled quality so next drop cues cleanly after flap gap.
        assertFalse(scheduler.shouldPlay(NetworkQuality.Good, nowMs = 28_000L))
        assertTrue(scheduler.shouldPlay(NetworkQuality.Poor, nowMs = 29_500L))
    }

    @Test
    fun networkCueBuildPcmProducesSoftBoundedWaveform() {
        assertEquals(0, NetworkCue.buildPcm(NetworkQuality.Good).size)

        val poorPcm = NetworkCue.buildPcm(NetworkQuality.Poor)
        val offlinePcm = NetworkCue.buildPcm(NetworkQuality.Offline)
        assertTrue(poorPcm.isNotEmpty())
        assertTrue(offlinePcm.size > poorPcm.size)

        // Subtle amplitude cap (should stay below ~25% of full-scale 16-bit PCM).
        val maxAbsPoor = poorPcm.maxOf { abs(it.toInt()) }
        val maxAbsOffline = offlinePcm.maxOf { abs(it.toInt()) }
        assertTrue(maxAbsPoor in 100..8_000)
        assertTrue(maxAbsOffline in 100..8_000)
        // Cosine fade starts and ends at 0 to prevent speaker clicks.
        assertEquals(0, poorPcm.first().toInt())
        assertEquals(0, offlinePcm.first().toInt())
    }

    @Test
    fun jitterQueueAdaptsPrebufferForLowNetworkMode() {
        val queue = PcmJitterQueue()
        // 300ms @ 24kHz mono 16-bit = 14,400 bytes
        val chunk300ms = ByteArray(24_000 * 2 * 300 / 1000)

        // Fast mode: 200ms threshold -> 300ms chunk drains immediately.
        queue.setLowNetworkMode(false)
        queue.enqueue(chunk300ms, 24_000)
        assertNotNull(queue.pollReadyBatch())

        // Low-network mode: 440ms threshold -> 300ms waits until another chunk arrives.
        queue.clear()
        queue.setLowNetworkMode(true)
        queue.enqueue(chunk300ms, 24_000)
        assertNull(queue.pollReadyBatch())

        // 200ms more reaches 500ms >= 440ms and drains cleanly.
        val chunk200ms = ByteArray(24_000 * 2 * 200 / 1000)
        queue.enqueue(chunk200ms, 24_000)
        val firstBatch = queue.pollReadyBatch()
        assertNotNull(firstBatch)
        assertEquals(chunk300ms.size, firstBatch!!.pcm.size)
        val secondBatch = queue.pollReadyBatch()
        assertNotNull(secondBatch)
        assertEquals(chunk200ms.size, secondBatch!!.pcm.size)
    }

    @Test
    fun switchTrackerDistinguishesRealHandoverFromFlapsAndSecondaryDrops() {
        val tracker = NetworkSwitchTracker(initialNetworkId = null)
        // First observed network is initial baseline, not a handover.
        assertFalse(tracker.onAvailable("wifi-1"))
        // Repeated capability updates on same active network never trigger reconnect.
        assertFalse(tracker.onCapabilitiesChanged("wifi-1"))
        // Dropping an unrelated secondary network is ignored.
        assertFalse(tracker.onLost("cell-old"))
        // Switching to a genuinely different default transport triggers handover reconnect.
        assertTrue(tracker.onAvailable("cell-5g"))
        // Losing the old Wi-Fi after handover is ignored.
        assertFalse(tracker.onLost("wifi-1"))
        // Losing the active network notifies the caller.
        assertTrue(tracker.onLost("cell-5g"))
        // Re-acquiring after loss sets baseline cleanly without double-switching.
        assertFalse(tracker.onAvailable("wifi-2"))
    }

    @Test
    fun retryResetOnlyHappensAfterStableSession() {
        assertFalse(app.shilex.android.assistant.VoiceSession.shouldResetRetries(0L))
        assertFalse(app.shilex.android.assistant.VoiceSession.shouldResetRetries(2_000L))
        assertFalse(app.shilex.android.assistant.VoiceSession.shouldResetRetries(7_999L))
        assertTrue(app.shilex.android.assistant.VoiceSession.shouldResetRetries(8_000L))
        assertTrue(app.shilex.android.assistant.VoiceSession.shouldResetRetries(60_000L))
    }
}
