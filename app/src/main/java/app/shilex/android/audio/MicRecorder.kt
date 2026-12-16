package app.shilex.android.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import app.shilex.android.Diag
import app.shilex.android.live.LiveProtocol

/** 16 kHz mono PCM from the mic, in 100 ms chunks, on its own thread. */
class MicRecorder(private val onChunk: (ByteArray) -> Unit) {
    @Volatile private var running = false
    private var thread: Thread? = null

    /** Callers check the RECORD_AUDIO permission first. Returns false if the mic is busy. */
    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (running) return true
        val rate = LiveProtocol.INPUT_SAMPLE_RATE
        val chunkBytes = rate / 10 * 2
        val minBuffer = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val bufferSize = maxOf(minBuffer, chunkBytes * 4)
        var record: AudioRecord? = null
        var chosenSource = -1
        for (source in SOURCES) {
            val candidate = runCatching {
                AudioRecord(
                    source,
                    rate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize,
                )
            }.getOrNull()
            if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                record = candidate
                chosenSource = source
                break
            }
            runCatching { candidate?.release() }
        }
        if (record == null) {
            Diag.w("mic: could not open (busy or blocked)")
            return false
        }
        val echo = runCatching {
            if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(record.audioSessionId) else null
        }.getOrNull()
        val noise = runCatching {
            if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(record.audioSessionId) else null
        }.getOrNull()
        val effects = listOfNotNull(echo, noise).onEach { runCatching { it.enabled = true } }
        Diag.i("mic: started (source=$chosenSource, echo=${echo != null}, noise=${noise != null})")

        running = true
        val started = runCatching { record.startRecording() }.isSuccess
        if (!started || record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            running = false
            effects.forEach { runCatching { it.release() } }
            runCatching { record.release() }
            Diag.w("mic: startRecording failed")
            return false
        }
        thread = Thread({
            val buffer = ByteArray(chunkBytes)
            var reportedError = false
            try {
                while (running) {
                    val read = record.read(buffer, 0, buffer.size)
                    if (read > 0) {
                        onChunk(buffer.copyOf(read))
                    } else if (read < 0 && !reportedError) {
                        reportedError = true
                        Diag.w("mic: read error $read")
                    }
                }
            } finally {
                runCatching { record.stop() }
                effects.forEach { runCatching { it.release() } }
                runCatching { record.release() }
            }
        }, "mic").apply { start() }
        return true
    }

    fun stop() {
        running = false
        val t = thread
        thread = null
        if (t != null && t !== Thread.currentThread()) {
            runCatching { t.join(250) }
        }
    }

    private companion object {
        val SOURCES = intArrayOf(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
        )
    }
}
