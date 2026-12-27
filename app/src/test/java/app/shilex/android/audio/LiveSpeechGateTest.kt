package app.shilex.android.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveSpeechGateTest {
    private fun chunk(rms: Int): ByteArray = ByteArray(3_200).also { b ->
        for (i in 0 until 1_600) {
            val v = if (i % 2 == 0) rms else -rms
            b[2 * i] = (v and 0xFF).toByte()
            b[2 * i + 1] = (v shr 8).toByte()
        }
    }

    @Test
    fun silenceAndSteadyRoomNoiseNeverOpenStream() {
        val gate = LiveSpeechGate()
        repeat(50) {
            assertEquals(LiveSpeechGate.Action.Drop, gate.evaluate(chunk(40)))
        }
        // Steady 180 RMS fan/room noise adapts the floor upward and stays dropped.
        repeat(60) {
            assertEquals(LiveSpeechGate.Action.Drop, gate.evaluate(chunk(180)))
        }
        assertFalse(gate.isOpen)
    }

    @Test
    fun singleImpulseClickIsRejectedWhileTwoFrameSpeechOpensWithPreRoll() {
        val gate = LiveSpeechGate(preRollChunks = 3, hangoverChunks = 4)
        // Warm floor with room quiet
        repeat(10) { assertEquals(LiveSpeechGate.Action.Drop, gate.evaluate(chunk(50))) }

        // Single 100ms desk tap followed by silence -> must be dropped
        assertEquals(LiveSpeechGate.Action.Drop, gate.evaluate(chunk(1_200)))
        assertEquals(LiveSpeechGate.Action.Drop, gate.evaluate(chunk(50)))
        assertFalse(gate.isOpen)

        // Real speech starts: frame 1 buffers, frame 2 confirms and flushes pre-roll + frame 2
        val silenceBefore = chunk(45)
        val firstWord = chunk(600)
        val secondWord = chunk(650)
        assertEquals(LiveSpeechGate.Action.Drop, gate.evaluate(silenceBefore))
        assertEquals(LiveSpeechGate.Action.Drop, gate.evaluate(firstWord))
        val opened = gate.evaluate(secondWord)
        assertTrue(opened is LiveSpeechGate.Action.SendPreRoll)
        opened as LiveSpeechGate.Action.SendPreRoll
        // Expect prior 3 pre-roll chunks (tap-silence, silenceBefore, firstWord) + secondWord = 4 chunks
        assertEquals(4, opened.chunks.size)
        assertTrue(opened.chunks.last().contentEquals(secondWord))
        assertTrue(gate.isOpen)
    }

    @Test
    fun hangoverClosesCleanlyWithEndStreamThenDropsSilence() {
        val gate = LiveSpeechGate(preRollChunks = 2, hangoverChunks = 3)
        repeat(5) { gate.evaluate(chunk(40)) }

        assertEquals(LiveSpeechGate.Action.Drop, gate.evaluate(chunk(700)))
        assertTrue(gate.evaluate(chunk(700)) is LiveSpeechGate.Action.SendPreRoll)
        assertTrue(gate.evaluate(chunk(650)) is LiveSpeechGate.Action.Send)

        // 3 hangover chunks are sent so Gemini server VAD completes the turn cleanly
        repeat(3) {
            assertTrue(gate.evaluate(chunk(40)) is LiveSpeechGate.Action.Send)
            assertTrue(gate.isOpen)
        }

        // Next silent chunk triggers EndStream once, then closes
        assertEquals(LiveSpeechGate.Action.EndStream, gate.evaluate(chunk(40)))
        assertFalse(gate.isOpen)
        repeat(10) {
            assertEquals(LiveSpeechGate.Action.Drop, gate.evaluate(chunk(40)))
        }
    }

    @Test
    fun resetClearsOpenStateAndPreRollForEchoGuard() {
        val gate = LiveSpeechGate(preRollChunks = 2, hangoverChunks = 5)
        assertEquals(LiveSpeechGate.Action.Drop, gate.evaluate(chunk(600)))
        assertTrue(gate.evaluate(chunk(650)) is LiveSpeechGate.Action.SendPreRoll)
        assertTrue(gate.isOpen)

        gate.reset()
        assertFalse(gate.isOpen)
        assertEquals(LiveSpeechGate.Action.Drop, gate.evaluate(chunk(40)))
    }

    @Test
    fun bluetoothModeCapturesQuieterEarbudSpeechWhileBlockingSilence() {
        val gate = LiveSpeechGate(preRollChunks = 2, hangoverChunks = 3)
        gate.setBluetoothMode(true)

        // Quiet ambient frames stay dropped
        repeat(5) {
            assertEquals(LiveSpeechGate.Action.Drop, gate.evaluate(chunk(40)))
        }
        assertFalse(gate.isOpen)

        // Quieter Bluetooth HFP earbud speech (~185 RMS) would have been dropped in phone mode (320),
        // but opens cleanly in Bluetooth mode.
        assertEquals(LiveSpeechGate.Action.Drop, gate.evaluate(chunk(185)))
        val opened = gate.evaluate(chunk(185))
        assertTrue(opened is LiveSpeechGate.Action.SendPreRoll)
        assertTrue(gate.isOpen)
    }
}
