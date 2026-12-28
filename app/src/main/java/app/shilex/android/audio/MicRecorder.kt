package app.shilex.android.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import app.shilex.android.Diag
import app.shilex.android.data.Settings
import app.shilex.android.live.LiveProtocol
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicReference

/**
 * 16 kHz mono PCM from the mic, in 100 ms chunks, on its own thread.
 * Uses [MediaRecorder.AudioSource.VOICE_RECOGNITION] first for phone mics (with [NoiseSuppressor]
 * and [AcousticEchoCanceler] attached; AutomaticGainControl omitted) so Android never misclassifies
 * normal voice chat as a VoIP call, and switches to [BluetoothMicRouter] + [BLUETOOTH_SOURCES]
 * ([MediaRecorder.AudioSource.VOICE_COMMUNICATION]) whenever Bluetooth earbuds are active.
 */
class MicRecorder(
    private val context: Context,
    private val onChunk: (ByteArray) -> Unit,
    private val onCallSilencedChanged: ((Boolean) -> Unit)? = null,
    private val onBluetoothMicChanged: ((Boolean) -> Unit)? = null,
) {
    @Volatile private var running = false
    @Volatile private var rebindRequested = false
    @Volatile var usingBluetoothMic: Boolean = false
        private set
    private var thread: Thread? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    val active: Boolean get() = running

    private data class CaptureSession(
        val record: AudioRecord,
        val chosenSource: Int,
        val effects: List<AudioEffect>,
        val btRoute: BluetoothMicRouter.Route,
        val lastSilenced: AtomicReference<Boolean?>,
        val recordingCallback: Any?,
        val deviceCallback: AudioDeviceCallback?,
    )

    /** Callers check the RECORD_AUDIO permission first. Returns false if the mic is busy. */
    @SuppressLint("MissingPermission")
    fun start(duringCall: Boolean = false): Boolean {
        if (running) return true
        rebindRequested = false
        val rate = LiveProtocol.INPUT_SAMPLE_RATE
        val chunkBytes = rate / 25 * 2 // 40 ms chunks (1280 bytes) for low-latency capture
        val minBuffer = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val bufferSize = maxOf(minBuffer, chunkBytes * 4)
        val initial = openCaptureSession(duringCall, rate, bufferSize) ?: return false

        running = true
        thread = Thread({
            val buffer = ByteArray(chunkBytes)
            var current: CaptureSession? = initial
            try {
                while (running) {
                    val session = current ?: openCaptureSession(duringCall, rate, bufferSize)?.also {
                        current = it
                    }
                    if (session == null) {
                        Thread.sleep(REBIND_RETRY_MS)
                        continue
                    }
                    current = null
                    runCapturePass(session, buffer, duringCall)
                    closeCaptureSession(session, duringCall)
                    if (running && rebindRequested) {
                        rebindRequested = false
                        Thread.sleep(REBIND_SETTLE_MS)
                    }
                }
            } catch (_: InterruptedException) {
                // Stopping cleanly.
            } finally {
                current?.let { closeCaptureSession(it, duringCall) }
                if (usingBluetoothMic) {
                    usingBluetoothMic = false
                    onBluetoothMicChanged?.invoke(false)
                }
            }
        }, "mic").apply { start() }
        return true
    }

    @SuppressLint("MissingPermission")
    private fun openCaptureSession(
        duringCall: Boolean,
        rate: Int,
        bufferSize: Int,
    ): CaptureSession? {
        val noiseCancel = Settings(context).noiseCancellation
        val btRoute = if (duringCall) BluetoothMicRouter.Route() else BluetoothMicRouter.acquire(context)
        val btActive = btRoute.bluetoothActive

        // During an active cellular call, avoid VOICE_COMMUNICATION first because it can compete
        // with or mute the telephony call's uplink microphone HAL on many OEM Android phones.
        // When Bluetooth earbuds are connected (outside cellular calls), VOICE_COMMUNICATION is
        // required so Android routes audio from the earbud's HFP SCO / BLE Audio mic.
        val sources = when {
            duringCall -> CALL_SOURCES
            btActive -> BLUETOOTH_SOURCES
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
            if (!duringCall) BluetoothMicRouter.release(context)
            Diag.w("mic: could not open (busy or blocked)")
            return null
        }

        val audio = context.getSystemService(AudioManager::class.java)
        val preferredMic = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            if (duringCall) {
                runCatching {
                    audio?.getDevices(AudioManager.GET_DEVICES_INPUTS)
                        ?.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
                }.getOrNull()?.also { micDev ->
                    runCatching { record.setPreferredDevice(micDev) }
                }
            } else {
                btRoute.preferredInput?.also { dev ->
                    runCatching { record.setPreferredDevice(dev) }
                }
            }
        } else {
            null
        }

        // Bluetooth headsets run their own on-chip AEC/ENC over the HFP/BLE link; stacking
        // phone-side DSP AcousticEchoCanceler / NoiseSuppressor on top attenuates earbud voice.
        val applyPhoneDsp = !duringCall && !btActive
        val echo = runCatching {
            if (applyPhoneDsp && AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(record.audioSessionId) else null
        }.getOrNull()
        val noise = runCatching {
            if (applyPhoneDsp && noiseCancel && NoiseSuppressor.isAvailable()) NoiseSuppressor.create(record.audioSessionId) else null
        }.getOrNull()
        val effects = listOfNotNull(echo, noise).onEach { runCatching { it.enabled = true } }
        val hw = inspectHardware(context)

        val lastSilenced = AtomicReference<Boolean?>(null)
        val recordingCallback = if (duringCall && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            RecordingSilenceApi29.register(record, chosenSource, lastSilenced, onCallSilencedChanged)
        } else {
            null
        }

        val deviceCallback = if (!duringCall && audio != null) {
            object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                    if (!running) return
                    val btInputs = addedDevices.filter { it.isSource && BluetoothMicRouter.isBluetoothCommType(it.type) }
                    if (btActive) {
                        if (btInputs.isNotEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            val wantedType = BluetoothMicRouter.pickPreferredBluetoothType(btInputs.map { it.type })
                            val target = btInputs.firstOrNull { it.type == wantedType } ?: btInputs.first()
                            runCatching { record.setPreferredDevice(target) }
                            Diag.i("mic: attached Bluetooth input ${BluetoothMicRouter.typeLabel(target.type)}")
                        }
                    } else if (addedDevices.any { BluetoothMicRouter.isBluetoothAudioDeviceType(it.type) } &&
                        BluetoothMicRouter.hasBluetoothEndpoint(context)
                    ) {
                        Diag.i("mic: Bluetooth headset connected, rebinding mic route")
                        rebindRequested = true
                    }
                }

                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                    if (!running || !btActive) return
                    if (removedDevices.any { BluetoothMicRouter.isBluetoothAudioDeviceType(it.type) } &&
                        !BluetoothMicRouter.hasBluetoothEndpoint(context)
                    ) {
                        Diag.i("mic: Bluetooth headset disconnected, returning to phone mic")
                        rebindRequested = true
                    }
                }
            }.also { cb ->
                runCatching { audio.registerAudioDeviceCallback(cb, mainHandler) }
            }
        } else {
            null
        }

        val routedType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { record.routedDevice?.type }.getOrNull()
        } else {
            null
        }
        Diag.i(
            "mic: started (duringCall=$duringCall, bt=$btActive, source=${audioSourceLabel(chosenSource)}($chosenSource), session=${record.audioSessionId}, " +
                "prefMic=${preferredMic?.let { BluetoothMicRouter.typeLabel(it.type) } ?: btRoute.routedLabel}, " +
                "routedMic=${routedType?.let(BluetoothMicRouter::typeLabel) ?: "pending"}, " +
                "builtInMics=${hw.builtInMicCount}, dualMic=${hw.hasDualMic}, " +
                "echo=${echo != null}, noise=${noise != null})",
        )

        val started = runCatching { record.startRecording() }.isSuccess
        if (!started || record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            if (audio != null && deviceCallback != null) {
                runCatching { audio.unregisterAudioDeviceCallback(deviceCallback) }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && recordingCallback != null) {
                RecordingSilenceApi29.unregister(record, recordingCallback)
            }
            effects.forEach { runCatching { it.release() } }
            runCatching { record.release() }
            if (!duringCall) BluetoothMicRouter.release(context)
            Diag.w("mic: startRecording failed")
            return null
        }
        if (duringCall && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            RecordingSilenceApi29.logInitialConfig(record, lastSilenced, onCallSilencedChanged)
        }
        usingBluetoothMic = btActive
        onBluetoothMicChanged?.invoke(btActive)

        return CaptureSession(
            record = record,
            chosenSource = chosenSource,
            effects = effects,
            btRoute = btRoute,
            lastSilenced = lastSilenced,
            recordingCallback = recordingCallback,
            deviceCallback = deviceCallback,
        )
    }

    private fun runCapturePass(session: CaptureSession, buffer: ByteArray, duringCall: Boolean) {
        val record = session.record
        var reportedError = false
        var errorStreak = 0
        var zeroStreak = 0
        var callChunks = 0
        var silentChunks = 0
        var windowPeak = 0
        while (running && !rebindRequested) {
            val read = record.read(buffer, 0, buffer.size)
            if (read > 0) {
                errorStreak = 0
                zeroStreak = 0
                reportedError = false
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
                            "mic: call-rx window (src=${audioSourceLabel(session.chosenSource)}, chunks=$callChunks, silent=$silentChunks, peak=$windowPeak, " +
                                "silenced=${session.lastSilenced.get() ?: false}, routedMic=${rType ?: "unknown"}, " +
                                "uplinkNote=cellular_tx_not_injectable)",
                        )
                        callChunks = 0
                        silentChunks = 0
                        windowPeak = 0
                    }
                }
                onChunk(copy)
            } else if (read < 0) {
                errorStreak++
                if (!reportedError) {
                    reportedError = true
                    Diag.w("mic: read error $read")
                }
                if (errorStreak >= MAX_READ_ERROR_STREAK) {
                    Diag.w("mic: $errorStreak consecutive read errors, rebinding AudioRecord")
                    rebindRequested = true
                    break
                }
                Thread.sleep(20)
            } else {
                zeroStreak++
                if (zeroStreak >= MAX_ZERO_READ_STREAK) {
                    Diag.w("mic: stalled with $zeroStreak empty reads, rebinding AudioRecord")
                    rebindRequested = true
                    break
                }
                Thread.sleep(10)
            }
        }
    }

    private fun closeCaptureSession(session: CaptureSession, duringCall: Boolean) {
        val audio = context.getSystemService(AudioManager::class.java)
        if (audio != null && session.deviceCallback != null) {
            runCatching { audio.unregisterAudioDeviceCallback(session.deviceCallback) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && session.recordingCallback != null) {
            RecordingSilenceApi29.unregister(session.record, session.recordingCallback)
        }
        runCatching { session.record.stop() }
        session.effects.forEach { runCatching { it.release() } }
        runCatching { session.record.release() }
        if (!duringCall) {
            BluetoothMicRouter.release(context)
        }
    }

    fun stop() {
        running = false
        rebindRequested = false
        val t = thread
        thread = null
        if (t != null && t !== Thread.currentThread()) {
            runCatching { t.join(250) }
        }
        if (usingBluetoothMic) {
            usingBluetoothMic = false
            onBluetoothMicChanged?.invoke(false)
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
        // Settings never mistakes phone-mic listening for an active VoIP phone call.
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

        // When Bluetooth earbuds (HFP SCO / BLE Audio LE Headset) are active outside calls,
        // Android requires VOICE_COMMUNICATION so AudioRecord captures from the earbud mic.
        internal val BLUETOOTH_SOURCES = intArrayOf(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
        )

        private const val REBIND_SETTLE_MS = 120L
        private const val REBIND_RETRY_MS = 250L
        private const val MAX_READ_ERROR_STREAK = 5
        private const val MAX_ZERO_READ_STREAK = 20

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
