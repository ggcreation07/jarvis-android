package app.shilex.android.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import androidx.annotation.RequiresApi
import app.shilex.android.Diag
import app.shilex.android.data.Settings
import app.shilex.android.live.LiveProtocol
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicReference

/**
 * 16 kHz mono PCM from the mic, in 100 ms chunks, on its own thread.
 * Uses [MediaRecorder.AudioSource.VOICE_RECOGNITION] first (with [NoiseSuppressor],
 * [AcousticEchoCanceler], and [AutomaticGainControl] attached to the audio session) instead of
 * [MediaRecorder.AudioSource.VOICE_COMMUNICATION] so Android never misclassifies normal voice chat
 * as an active VoIP call or blocks Accessibility settings toggles.
 */
class MicRecorder(
    private val context: Context,
    private val onChunk: (ByteArray) -> Unit,
    private val onCallSilencedChanged: ((Boolean) -> Unit)? = null,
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
        val audio = context.getSystemService(AudioManager::class.java)
        val preferredMic = if (duringCall && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching {
                audio?.getDevices(AudioManager.GET_DEVICES_INPUTS)
                    ?.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
            }.getOrNull()?.also { micDev ->
                runCatching { record.setPreferredDevice(micDev) }
            }
        } else {
            null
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

        val lastSilenced = AtomicReference<Boolean?>(null)
        val recordingCallback = if (duringCall && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            RecordingSilenceApi29.register(record, chosenSource, lastSilenced, onCallSilencedChanged)
        } else {
            null
        }

        val routedType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { record.routedDevice?.type }.getOrNull()
        } else {
            null
        }
        Diag.i(
            "mic: started (duringCall=$duringCall, source=${audioSourceLabel(chosenSource)}($chosenSource), session=${record.audioSessionId}, " +
                "prefMic=${preferredMic?.type ?: "auto"}, routedMic=${routedType ?: "pending"}, " +
                "builtInMics=${hw.builtInMicCount}, dualMic=${hw.hasDualMic}, " +
                "echo=${echo != null}, noise=${noise != null}, agc=${agc != null})",
        )

        running = true
        val started = runCatching { record.startRecording() }.isSuccess
        if (!started || record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            running = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && recordingCallback != null) {
                RecordingSilenceApi29.unregister(record, recordingCallback)
            }
            effects.forEach { runCatching { it.release() } }
            runCatching { record.release() }
            Diag.w("mic: startRecording failed")
            return false
        }
        if (duringCall && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            RecordingSilenceApi29.logInitialConfig(record, lastSilenced, onCallSilencedChanged)
        }
        thread = Thread({
            val buffer = ByteArray(chunkBytes)
            var reportedError = false
            var callChunks = 0
            var silentChunks = 0
            var windowPeak = 0
            try {
                while (running) {
                    val read = record.read(buffer, 0, buffer.size)
                    if (read > 0) {
                        val copy = buffer.copyOf(read)
                        if (duringCall) {
                            val peak = pcmLevel(copy)
                            if (peak > windowPeak) windowPeak = peak
                            if (peak < SILENT_PCM_THRESHOLD) silentChunks++
                            callChunks++
                            if (callChunks >= CALL_TELEMETRY_CHUNKS) {
                                val rType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                                    runCatching { record.routedDevice?.type }.getOrNull()
                                } else {
                                    null
                                }
                                Diag.i(
                                    "mic: call-rx window (src=${audioSourceLabel(chosenSource)}, chunks=$callChunks, silent=$silentChunks, peak=$windowPeak, " +
                                        "silenced=${lastSilenced.get() ?: false}, routedMic=${rType ?: "unknown"}, " +
                                        "uplinkNote=cellular_tx_not_injectable)",
                                )
                                callChunks = 0
                                silentChunks = 0
                                windowPeak = 0
                            }
                        }
                        onChunk(copy)
                    } else if (read < 0 && !reportedError) {
                        reportedError = true
                        Diag.w("mic: read error $read")
                    }
                }
            } finally {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && recordingCallback != null) {
                    RecordingSilenceApi29.unregister(record, recordingCallback)
                }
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
        // Keep normal voice chat on VOICE_RECOGNITION / MIC (never VOICE_COMMUNICATION) so Android
        // Settings never mistakes JARVIS listening for an active VoIP phone call.
        internal val NOISE_CANCEL_SOURCES = intArrayOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
        )

        // During an active cellular call, NEVER open VOICE_COMMUNICATION: on many Android OEMs
        // it triggers VoIP HAL routing that steals/mutes the cellular call's uplink microphone.
        internal val CALL_SOURCES = intArrayOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
        )

        internal val PLAIN_SOURCES = intArrayOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
        )

        internal fun audioSourceLabel(source: Int): String = when (source) {
            MediaRecorder.AudioSource.DEFAULT -> "DEFAULT"
            MediaRecorder.AudioSource.MIC -> "MIC"
            MediaRecorder.AudioSource.VOICE_UPLINK -> "VOICE_UPLINK"
            MediaRecorder.AudioSource.VOICE_DOWNLINK -> "VOICE_DOWNLINK"
            MediaRecorder.AudioSource.VOICE_CALL -> "VOICE_CALL"
            MediaRecorder.AudioSource.CAMCORDER -> "CAMCORDER"
            MediaRecorder.AudioSource.VOICE_RECOGNITION -> "VOICE_RECOGNITION"
            MediaRecorder.AudioSource.VOICE_COMMUNICATION -> "VOICE_COMMUNICATION"
            else -> "SRC($source)"
        }

        private const val SILENT_PCM_THRESHOLD = 12
        private const val CALL_TELEMETRY_CHUNKS = 30 // ~3s at 100 ms chunks

        fun inspectHardware(context: Context): MicHardware {
            val audio = context.getSystemService(AudioManager::class.java)
            val deviceCount = runCatching {
                audio?.getDevices(AudioManager.GET_DEVICES_INPUTS)
                    ?.count { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
                    ?: 1
            }.getOrDefault(1)
            val physicalCount = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                MicInventoryApi28.builtInMicCount(audio)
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

    @RequiresApi(Build.VERSION_CODES.P)
    private object MicInventoryApi28 {
        fun builtInMicCount(audio: AudioManager?): Int = runCatching {
            audio?.microphones?.count { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC } ?: 0
        }.getOrDefault(0)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private object RecordingSilenceApi29 {
        fun register(
            record: AudioRecord,
            chosenSource: Int,
            lastSilenced: AtomicReference<Boolean?>,
            onCallSilencedChanged: ((Boolean) -> Unit)?,
        ): AudioManager.AudioRecordingCallback = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
                val mine = configs.firstOrNull { it.clientAudioSessionId == record.audioSessionId } ?: return
                val silenced = mine.isClientSilenced
                val prev = lastSilenced.getAndSet(silenced)
                if (prev != silenced) {
                    val devType = mine.audioDevice?.type
                    if (silenced) {
                        Diag.w("mic: OS silenced AudioRecord during call (src=$chosenSource, dev=$devType)")
                    } else {
                        Diag.i("mic: AudioRecord unsilenced during call (src=$chosenSource, dev=$devType)")
                    }
                    onCallSilencedChanged?.invoke(silenced)
                }
            }
        }.also { cb ->
            runCatching { record.registerAudioRecordingCallback(Executor { it.run() }, cb) }
        }

        fun unregister(record: AudioRecord, callback: Any) {
            val cb = callback as? AudioManager.AudioRecordingCallback ?: return
            runCatching { record.unregisterAudioRecordingCallback(cb) }
        }

        fun logInitialConfig(
            record: AudioRecord,
            lastSilenced: AtomicReference<Boolean?>,
            onCallSilencedChanged: ((Boolean) -> Unit)?,
        ) {
            runCatching {
                val cfg = record.activeRecordingConfiguration
                if (cfg != null) {
                    lastSilenced.set(cfg.isClientSilenced)
                    Diag.i("mic: call capture config (silenced=${cfg.isClientSilenced}, dev=${cfg.audioDevice?.type}, fx=${cfg.effects.size})")
                    if (cfg.isClientSilenced) onCallSilencedChanged?.invoke(true)
                }
            }
        }
    }
}
