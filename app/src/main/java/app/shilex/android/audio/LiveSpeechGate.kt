package app.shilex.android.audio

/**
 * Client-side adaptive Voice Activity Detection (VAD) gate for Gemini Live microphone audio.
 *
 * Prevents continuous background silence, fan hum, or transient mechanical clicks from
 * streaming to Gemini Live (which otherwise causes server VAD false triggers, hallucinated
 * user chat transcripts, and unprompted replies). Keeps a short pre-roll ring buffer so
 * opening syllables of genuine speech are preserved intact.
 */
class LiveSpeechGate(
    private val preRollChunks: Int = DEFAULT_PRE_ROLL_CHUNKS,
    private val hangoverChunks: Int = DEFAULT_HANGOVER_CHUNKS,
) {
    sealed class Action {
        /** Silence, ambient room noise, or unconfirmed transient: do not send to Gemini. */
        data object Drop : Action()

        /** Speech just confirmed: flush [chunks] (pre-roll + current chunk) to Gemini. */
        class SendPreRoll(val chunks: List<ByteArray>) : Action()

        /** Speech or trailing hangover active: send [chunk] to Gemini. */
        class Send(val chunk: ByteArray) : Action()

        /** Trailing hangover elapsed after speech ended: signal audioStreamEnd once and close. */
        data object EndStream : Action()
    }

    private val preRoll = ArrayDeque<ByteArray>()
    private var open = false
    private var floor = INITIAL_FLOOR
    private var speechStreak = 0
    private var strongStart = false
    private var silenceChunks = 0

    @Volatile private var bluetoothMode = false

    val isOpen: Boolean get() = open
    val noiseFloor: Int get() = floor.toInt()

    fun setBluetoothMode(enabled: Boolean) {
        bluetoothMode = enabled
        if (enabled && !open && floor > BT_INITIAL_FLOOR) {
            floor = BT_INITIAL_FLOOR
        }
    }

    fun evaluate(pcm: ByteArray, level: Int = pcmLevel(pcm)): Action {
        if (pcm.isEmpty()) return Action.Drop
        val bt = bluetoothMode
        val minSpeech = if (bt) BT_MIN_SPEECH_RMS else MIN_SPEECH_RMS
        val minHold = if (bt) BT_MIN_HOLD_RMS else MIN_HOLD_RMS
        val strongSpeech = if (bt) BT_STRONG_SPEECH_RMS else STRONG_SPEECH_RMS
        val openThreshold = maxOf(minSpeech, (floor * FLOOR_MULTIPLIER).toInt())
        val holdThreshold = maxOf(minHold, (floor * HOLD_MULTIPLIER).toInt())

        if (!open) {
            if (speechStreak == 0) {
                if (level >= openThreshold) {
                    speechStreak = 1
                    strongStart = level >= strongSpeech
                    pushPreRoll(pcm)
                } else {
                    adaptFloor(level)
                    pushPreRoll(pcm)
                }
                return Action.Drop
            }

            val confirmThreshold = (openThreshold * SECOND_FRAME_RATIO).toInt().coerceAtLeast(minHold)
            val confirmed = level >= confirmThreshold || (strongStart && level >= minHold)
            if (confirmed) {
                open = true
                speechStreak = 0
                strongStart = false
                silenceChunks = 0
                val flushed = ArrayList<ByteArray>(preRoll.size + 1)
                flushed.addAll(preRoll)
                flushed.add(pcm)
                preRoll.clear()
                return Action.SendPreRoll(flushed)
            }

            // Single 100ms transient impulse (click/tap/bump) dropped back to background level.
            speechStreak = 0
            strongStart = false
            adaptFloor(level)
            pushPreRoll(pcm)
            return Action.Drop
        }

        if (level >= holdThreshold) {
            silenceChunks = 0
            return Action.Send(pcm)
        }

        silenceChunks++
        if (level < floor) {
            floor = (0.90 * floor + 0.10 * level).coerceAtLeast(MIN_FLOOR)
        }
        return if (silenceChunks <= hangoverChunks) {
            Action.Send(pcm)
        } else {
            open = false
            speechStreak = 0
            strongStart = false
            silenceChunks = 0
            preRoll.clear()
            Action.EndStream
        }
    }

    fun reset(resetFloor: Boolean = false) {
        open = false
        speechStreak = 0
        strongStart = false
        silenceChunks = 0
        preRoll.clear()
        if (resetFloor) {
            floor = if (bluetoothMode) BT_INITIAL_FLOOR else INITIAL_FLOOR
        }
    }

    private fun pushPreRoll(pcm: ByteArray) {
        if (preRollChunks <= 0) return
        while (preRoll.size >= preRollChunks) {
            preRoll.removeFirst()
        }
        preRoll.addLast(pcm)
    }

    private fun adaptFloor(level: Int) {
        val clamped = level.toDouble().coerceIn(MIN_FLOOR, MAX_FLOOR)
        floor = if (clamped < floor) {
            0.85 * floor + 0.15 * clamped
        } else {
            0.94 * floor + 0.06 * clamped
        }
    }

    companion object {
        const val DEFAULT_PRE_ROLL_CHUNKS = 4 // 400 ms at 100 ms/chunk
        const val DEFAULT_HANGOVER_CHUNKS = 23 // 2.3 s (> Gemini's 2000 ms silenceDurationMs)
        private const val INITIAL_FLOOR = 110.0
        private const val BT_INITIAL_FLOOR = 65.0
        private const val MIN_FLOOR = 30.0
        private const val MAX_FLOOR = 280.0
        private const val MIN_SPEECH_RMS = 320
        private const val MIN_HOLD_RMS = 230
        private const val STRONG_SPEECH_RMS = 700
        private const val BT_MIN_SPEECH_RMS = 150
        private const val BT_MIN_HOLD_RMS = 110
        private const val BT_STRONG_SPEECH_RMS = 420
        private const val FLOOR_MULTIPLIER = 2.25
        private const val HOLD_MULTIPLIER = 1.7
        private const val SECOND_FRAME_RATIO = 0.85
    }
}
