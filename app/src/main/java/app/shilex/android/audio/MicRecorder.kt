package app.shilex.android.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import app.shilex.android.Diag
import app.shilex.android.data.Settings
import app.shilex.android.live.LiveProtocol

/**
 * 16 kHz mono PCM from the mic, in 100 ms chunks, on its own thread.
 * Uses [MediaRecorder.AudioSource.VOICE_COMMUNICATION] first when noise cancellation is enabled
 * so dual-mic phones engage both primary and secondary noise-cancellation microphones in the
 * hardware Audio HAL, plus [NoiseSuppressor], [AcousticEchoCanceler], and [AutomaticGainControl].
 */
class MicRecorder(
    private val context: Context,
    private val onChunk: (ByteArray) -> Unit,
) {
    @Volatile private var running = false
    private var thread: Thread? = null

    val active: Boolean get() = running

    /** Callers check the RECORD_AUDIO permission first. Returns false if the mic is busy. */
    @SuppressLint("MissingPermission")
    fun start(duringCall: Boolean = false): Boolean {
        if (running) return true
        val rate = LiveProtocol.INPUT_SAMPLE_RATE
        val chunkBytes = rate / 10 * 2
        val minBuffer = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val bufferSize = maxOf(minBuffer, chunkBytes * 4)
        val noiseCancel = Settings(context).noiseCancellation
        // During an active cellular call, avoid VOICE_COMMUNICATION first because it can compete
        // with or mute the telephony call's uplink microphone HAL on many OEM Android phones.
        val sources = when {
            duringCall -> CALL_SOURCES
            noiseCancel -> NOISE_CANCEL_SOURCES
            else -> PLAIN_SOURCES
        }
        var record: AudioRecord? = null
        var chosenSource = -1
        for (source in sources) {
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
            if (!duringCall && AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(record.audioSessionId) else null
        }.getOrNull()
        val noise = runCatching {
            if (noiseCancel && !duringCall && NoiseSuppressor.isAvailable()) NoiseSuppressor.create(record.audioSessionId) else null
        }.getOrNull()
        val agc = runCatching {
            if (noiseCancel && !duringCall && AutomaticGainControl.isAvailable()) AutomaticGainControl.create(record.audioSessionId) else null
        }.getOrNull()
        val effects = listOfNotNull(echo, noise, agc).onEach { runCatching { it.enabled = true } }
        val hw = inspectHardware(context)
        Diag.i(
            "mic: started (duringCall=$duringCall, source=$chosenSource, builtInMics=${hw.builtInMicCount}, dualMic=${hw.hasDualMic}, " +
                "echo=${echo != null}, noise=${noise != null}, agc=${agc != null})",
        )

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

    data class MicHardware(
        val builtInMicCount: Int,
        val hasDualMic: Boolean,
        val hardwareNoiseSuppressor: Boolean,
    ) {
        fun describe(): String = if (hasDualMic) {
            "Dual-mic detected ($builtInMicCount mics: primary + noise-cancelling). Active during voice chat using dual-mic HAL & DSP noise suppression."
        } else {
            "Active during voice chat to suppress background fan, traffic, and room noise."
        }
    }

    companion object {
        // VOICE_COMMUNICATION engages the OEM's dual-mic (primary + secondary) uplink NR/beamforming HAL.
        internal val NOISE_CANCEL_SOURCES = intArrayOf(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
        )

        internal val CALL_SOURCES = intArrayOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
        )

        internal val PLAIN_SOURCES = intArrayOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
        )

        fun inspectHardware(context: Context): MicHardware {
            val audio = context.getSystemService(AudioManager::class.java)
            val deviceCount = runCatching {
                audio?.getDevices(AudioManager.GET_DEVICES_INPUTS)
                    ?.count { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
                    ?: 1
            }.getOrDefault(1)
            val physicalCount = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching {
                    audio?.microphones?.count { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC } ?: 0
                }.getOrDefault(0)
            } else {
                0
            }
            val count = maxOf(deviceCount, physicalCount, 1)
            val nsAvailable = runCatching { NoiseSuppressor.isAvailable() }.getOrDefault(false)
            return MicHardware(
                builtInMicCount = count,
                hasDualMic = count >= 2,
                hardwareNoiseSuppressor = nsAvailable,
            )
        }
    }
}
