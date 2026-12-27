package app.shilex.android.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.shilex.android.Diag
import app.shilex.android.data.NetworkCueScheduler
import app.shilex.android.data.NetworkQuality
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Plays a subtle, gentle acoustic cue when internet is unavailable or weak so the user
 * knows right away without needing to look at the screen.
 */
object NetworkCue {
    private val scheduler = NetworkCueScheduler()
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "network-cue").apply { isDaemon = true }
    }

    fun reset() = scheduler.reset()

    fun notifyIfDue(
        context: Context,
        quality: NetworkQuality,
        fromUserAction: Boolean = false,
        communicationOutput: Boolean = false,
    ): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (!scheduler.shouldPlay(quality, now, fromUserAction)) return false
        val appContext = context.applicationContext
        if (isBlockedByPhoneCall(appContext)) return false
        executor.execute {
            playChime(quality, communicationOutput)
        }
        return true
    }

    private fun isBlockedByPhoneCall(context: Context): Boolean = runCatching {
        val mode = context.getSystemService(AudioManager::class.java)?.mode ?: AudioManager.MODE_NORMAL
        mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_RINGTONE
    }.getOrDefault(false)

    private fun playChime(quality: NetworkQuality, communicationOutput: Boolean) {
        val pcm = buildPcm(quality)
        if (pcm.isEmpty()) return
        val played = runCatching {
            val bytes = ShortArrayToByteArray(pcm)
            val usage = if (communicationOutput) {
                AudioAttributes.USAGE_VOICE_COMMUNICATION
            } else {
                AudioAttributes.USAGE_ASSISTANCE_SONIFICATION
            }
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(usage)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(bytes.size)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            track.write(bytes, 0, bytes.size)
            track.setVolume(if (quality == NetworkQuality.Offline) 0.55f else 0.45f)
            track.play()
            val durationMs = (pcm.size * 1000L / SAMPLE_RATE) + 120L
            Handler(Looper.getMainLooper()).postDelayed({
                runCatching {
                    track.stop()
                    track.release()
                }
            }, durationMs)
            true
        }.onFailure {
            Diag.w("network-cue: AudioTrack failed (${it.javaClass.simpleName})")
        }.getOrDefault(false)

        if (!played) {
            runCatching {
                val tone = ToneGenerator(AudioManager.STREAM_MUSIC, FALLBACK_TONE_LEVEL)
                tone.startTone(
                    if (quality == NetworkQuality.Offline) ToneGenerator.TONE_PROP_NACK else ToneGenerator.TONE_PROP_BEEP,
                    110,
                )
                Handler(Looper.getMainLooper()).postDelayed({ runCatching { tone.release() } }, 300L)
            }
        }
    }

    /** Generates a soft, click-free descending dual chime PCM buffer (pure, unit-tested). */
    internal fun buildPcm(quality: NetworkQuality): ShortArray {
        if (quality == NetworkQuality.Good) return ShortArray(0)
        val isOffline = quality == NetworkQuality.Offline
        val firstFreq = if (isOffline) 440.0 else 420.0
        val secondFreq = if (isOffline) 300.0 else 365.0
        val firstMs = if (isOffline) 70 else 55
        val gapMs = 35
        val secondMs = if (isOffline) 110 else 75
        val amplitude = if (isOffline) 0.18 else 0.13

        val firstSamples = toneSamples(firstFreq, firstMs, amplitude)
        val gapSamples = ShortArray((SAMPLE_RATE * gapMs) / 1000)
        val secondSamples = toneSamples(secondFreq, secondMs, amplitude * 0.92)
        return firstSamples + gapSamples + secondSamples
    }

    private fun toneSamples(freqHz: Double, durationMs: Int, amplitude: Double): ShortArray {
        val count = (SAMPLE_RATE * durationMs / 1000).coerceAtLeast(1)
        val fadeSamples = minOf(count / 3, (SAMPLE_RATE * 14) / 1000).coerceAtLeast(1)
        val out = ShortArray(count)
        for (i in 0 until count) {
            val envIn = if (i < fadeSamples) 0.5 * (1.0 - cos(PI * i / fadeSamples)) else 1.0
            val fromEnd = count - 1 - i
            val envOut = if (fromEnd < fadeSamples) 0.5 * (1.0 - cos(PI * fromEnd / fadeSamples)) else 1.0
            val sample = sin(2.0 * PI * freqHz * i / SAMPLE_RATE) * amplitude * envIn * envOut
            out[i] = (sample * Short.MAX_VALUE).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }

    private fun ShortArrayToByteArray(samples: ShortArray): ByteArray {
        val out = ByteArray(samples.size * 2)
        for (i in samples.indices) {
            val s = samples[i].toInt()
            out[2 * i] = (s and 0xFF).toByte()
            out[2 * i + 1] = ((s ushr 8) and 0xFF).toByte()
        }
        return out
    }

    internal const val SAMPLE_RATE = 24_000
    private const val FALLBACK_TONE_LEVEL = 22
}
