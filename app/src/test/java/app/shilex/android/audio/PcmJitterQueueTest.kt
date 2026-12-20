package app.shilex.android.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PcmJitterQueueTest {
    private val sampleRate = 24_000
    // 100 ms of 24 kHz mono 16-bit PCM = 24000 * 0.1 * 2 = 4800 bytes
    private fun pcmMs(ms: Int, fill: Byte = 1): ByteArray =
        ByteArray((sampleRate * ms / 1000) * 2) { fill }

    @Test
    fun prebuffersBeforeStartingAndCoalescesSmallChunks() {
        val queue = PcmJitterQueue(prebufferMs = 320L, rebufferMs = 220L, maxWriteBytes = 8_192)

        assertTrue(queue.enqueue(pcmMs(100, 1), sampleRate))
        assertNull(queue.pollReadyBatch())

        assertFalse(queue.enqueue(pcmMs(100, 2), sampleRate))
        assertNull(queue.pollReadyBatch())

        assertFalse(queue.enqueue(pcmMs(100, 3), sampleRate))
        assertNull(queue.pollReadyBatch())

        assertFalse(queue.enqueue(pcmMs(100, 4), sampleRate))
        val first = queue.pollReadyBatch()
        assertNotNull(first)
        assertTrue(first!!.firstOfReply)
        assertEquals(sampleRate, first.sampleRate)
        // 4800 bytes per 100 ms -> second chunk would exceed 8192 bytes, so batch stops at 4800 bytes.
        assertEquals(4_800, first.pcm.size)
        assertEquals(300L, queue.bufferedMs())

        // Once started, subsequent batches drain immediately without waiting for prebufferMs.
        val second = queue.pollReadyBatch()
        assertNotNull(second)
        assertFalse(second!!.firstOfReply)
        assertEquals(4_800, second.pcm.size)
    }

    @Test
    fun coalescesTinyChunksUpToMaxWriteBytes() {
        val queue = PcmJitterQueue(prebufferMs = 100L, rebufferMs = 100L, maxWriteBytes = 8_192)
        // 20 ms chunks = 960 bytes each -> 8 chunks = 7680 bytes <= 8192
        repeat(10) { i -> queue.enqueue(pcmMs(20, i.toByte()), sampleRate) }

        val batch = queue.pollReadyBatch()
        assertNotNull(batch)
        assertEquals(8 * 960, batch!!.pcm.size)
        assertEquals(40L, queue.bufferedMs())
    }

    @Test
    fun flushesShortReplyImmediatelyOnEndOfReply() {
        val queue = PcmJitterQueue(prebufferMs = 320L, rebufferMs = 220L, maxWriteBytes = 8_192)
        queue.enqueue(pcmMs(80, 5), sampleRate)
        assertNull(queue.pollReadyBatch())

        queue.markEndOfReply()
        val tail = queue.pollReadyBatch()
        assertNotNull(tail)
        assertTrue(tail!!.firstOfReply)
        assertEquals(pcmMs(80).size, tail.pcm.size)
        assertTrue(queue.isEmpty)
    }

    @Test
    fun rebuffersMidReplyUntilThresholdThenResumes() {
        val queue = PcmJitterQueue(prebufferMs = 200L, rebufferMs = 220L, maxWriteBytes = 16_384)
        queue.enqueue(pcmMs(200, 1), sampleRate)
        assertNotNull(queue.pollReadyBatch())

        queue.triggerRebuffer()
        queue.enqueue(pcmMs(100, 2), sampleRate)
        assertNull(queue.pollReadyBatch())

        queue.enqueue(pcmMs(150, 3), sampleRate)
        val resumed = queue.pollReadyBatch()
        assertNotNull(resumed)
        assertFalse(resumed!!.firstOfReply)
        assertEquals(pcmMs(250).size, resumed.pcm.size)
    }

    @Test
    fun clearResetsState() {
        val queue = PcmJitterQueue(prebufferMs = 320L, rebufferMs = 220L, maxWriteBytes = 8_192)
        queue.enqueue(pcmMs(100, 1), sampleRate)
        queue.clear()
        assertTrue(queue.isEmpty)
        assertEquals(0L, queue.bufferedMs())
        assertNull(queue.pollReadyBatch())
        assertTrue(queue.enqueue(pcmMs(100, 2), sampleRate))
    }
}
