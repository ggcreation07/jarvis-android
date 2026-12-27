package app.shilex.android.local

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.shilex.android.Diag
import app.shilex.android.audio.BluetoothMicRouter
import app.shilex.android.audio.MicRecorder
import app.shilex.android.data.Settings
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.util.concurrent.Executors

/**
 * Hears one request with Vosk's small Indian-English model, entirely on the phone (no
 * network). The model ships in the APK's assets and is copied to app storage once, because
 * Vosk reads it from files.
 */
class OfflineSpeech private constructor(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "offline-speech") }
    @Volatile private var model: Model? = null

    fun available(): Boolean = runCatching { context.assets.list(ASSETS)?.isNotEmpty() == true }.getOrDefault(false)

    /** Listens for up to [MAX_MS]; [done] gets up to three guesses (none if nothing was said). */
    fun listen(done: (List<String>) -> Unit) {
        worker.execute {
            val heard = runCatching { hear() }.getOrElse {
                Diag.w("local: offline speech failed (${it.javaClass.simpleName})")
                emptyList()
            }
            main.post { done(heard) }
        }
    }

    /** Frees the model's memory (about the model's size); the next request loads it again. */
    fun release() {
        worker.execute {
            model?.close()
            model = null
        }
    }

    @SuppressLint("MissingPermission")
    private fun hear(): List<String> {
        val rate = 16_000
        val minBuffer = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val noiseCancel = Settings(context).noiseCancellation
        val btRoute = BluetoothMicRouter.acquire(context)
        val btActive = btRoute.bluetoothActive
        val sources = when {
            btActive -> MicRecorder.BLUETOOTH_SOURCES
            noiseCancel -> MicRecorder.NOISE_CANCEL_SOURCES
            else -> MicRecorder.PLAIN_SOURCES
        }
        var record: AudioRecord? = null
        try {
            for (source in sources) {
                val candidate = runCatching {
                    AudioRecord(
                        source, rate, AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuffer, rate * 2 * BUFFER_S),
                    )
                }.getOrNull()
                if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                    record = candidate
                    break
                }
                runCatching { candidate?.release() }
            }
            val activeRecord = record ?: run {
                Diag.w("local: mic busy")
                return emptyList()
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                btRoute.preferredInput?.let { runCatching { activeRecord.setPreferredDevice(it) } }
            }
            val effects = if (noiseCancel && !btActive) {
                listOfNotNull(
                    runCatching { if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(activeRecord.audioSessionId) else null }.getOrNull(),
                    runCatching { if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(activeRecord.audioSessionId) else null }.getOrNull(),
                ).onEach { runCatching { it.enabled = true } }
            } else {
                emptyList()
            }
            // Record first: the mic buffer keeps what the user says while the model loads.
            activeRecord.startRecording()
            val loaded = runCatching { model() }.getOrElse {
                runCatching { activeRecord.stop() }
                effects.forEach { e -> runCatching { e.release() } }
                activeRecord.release()
                throw it
            }
            val speakerCoordinator = app.shilex.android.speaker.SpeakerRecognitionCoordinator.get(context)
            val speakerEnabled = speakerCoordinator.isEnabled()
            return Recognizer(loaded, rate.toFloat()).use { recognizer ->
                recognizer.setMaxAlternatives(3)
                val chunk = ShortArray(CHUNK)
                val start = SystemClock.elapsedRealtime()
                var speaking = false
                var lastSpeechAt = start
                val segments = mutableListOf<List<String>>()
                try {
                    while (true) {
                        val read = activeRecord.read(chunk, 0, chunk.size)
                        if (read <= 0) break
                        if (speakerEnabled) speakerCoordinator.processPcmShorts(chunk, read)
                        val now = SystemClock.elapsedRealtime()
                        val ended = recognizer.acceptWaveForm(chunk, read)
                        if (ended) {
                            val segment = alternatives(recognizer.result)
                            if (segment.isNotEmpty()) {
                                segments += segment
                                speaking = true
                                lastSpeechAt = now
                            }
                        } else if (partial(recognizer.partialResult).isNotEmpty()) {
                            speaking = true
                            lastSpeechAt = now
                        }
                        val elapsed = now - start
                        if ((!speaking && elapsed > NO_SPEECH_MS) ||
                            (speaking && now - lastSpeechAt > END_SILENCE_MS) ||
                            elapsed > MAX_MS
                        ) {
                            break
                        }
                    }
                } finally {
                    runCatching { activeRecord.stop() }
                    effects.forEach { e -> runCatching { e.release() } }
                    activeRecord.release()
                    if (speakerEnabled) speakerCoordinator.finishOfflineUtterance()
                }
                val tail = alternatives(recognizer.finalResult)
                if (tail.isNotEmpty()) segments += tail
                mergeSegments(segments)
            }
        } finally {
            BluetoothMicRouter.release(context)
        }
    }

    /** The loaded model (loads it if needed; blocks). */
    @Synchronized
    fun model(): Model = model ?: load().also { model = it }

    private fun load(): Model {
        val dir = File(context.filesDir, MODEL_DIR)
        val ready = File(dir, ".ready")
        if (!ready.exists()) {
            val began = SystemClock.elapsedRealtime()
            dir.deleteRecursively()
            copy(ASSETS, dir)
            ready.writeText("ok")
            Diag.i("local: offline speech model unpacked in ${SystemClock.elapsedRealtime() - began} ms")
        }
        val began = SystemClock.elapsedRealtime()
        return Model(dir.absolutePath).also { Diag.i("local: offline speech model loaded in ${SystemClock.elapsedRealtime() - began} ms") }
    }

    private fun copy(asset: String, target: File) {
        val children = context.assets.list(asset).orEmpty()
        if (children.isEmpty()) {
            target.parentFile?.mkdirs()
            context.assets.open(asset).use { input -> target.outputStream().use { input.copyTo(it) } }
            return
        }
        children.forEach { copy("$asset/$it", File(target, it)) }
    }

    private fun partial(json: String) = runCatching { JSONObject(json).optString("partial") }.getOrDefault("")

    companion object {
        @Volatile private var instance: OfflineSpeech? = null

        fun get(context: Context): OfflineSpeech = instance ?: synchronized(this) {
            instance ?: OfflineSpeech(context.applicationContext).also { instance = it }
        }

        private const val ASSETS = "vosk"
        private const val MODEL_DIR = "vosk-small-en-in-0.4"
        private const val CHUNK = 1600 // 100 ms
        private const val NO_SPEECH_MS = 6_000L
        private const val END_SILENCE_MS = 1_800L
        private const val MAX_MS = 25_000L
        private const val BUFFER_S = 4 // covers loading the model (about 0.8 s on the test phone)

        /** Joins consecutive Vosk segments into full utterance candidates, best first. */
        fun mergeSegments(segments: List<List<String>>): List<String> {
            if (segments.isEmpty()) return emptyList()
            if (segments.size == 1) return segments.first()
            val primary = segments.joinToString(" ") { it.first() }.trim()
            return if (primary.isEmpty()) emptyList() else listOf(primary)
        }

        /** Vosk's alternatives JSON → texts, best first, blanks dropped. */
        fun alternatives(json: String): List<String> = runCatching {
            val root = JSONObject(json)
            val list = root.optJSONArray("alternatives")
            if (list == null) {
                listOf(root.optString("text"))
            } else {
                (0 until list.length()).map { list.getJSONObject(it).optString("text") }
            }
        }.getOrDefault(emptyList()).map { it.trim() }.filter { it.isNotEmpty() }
    }
}
