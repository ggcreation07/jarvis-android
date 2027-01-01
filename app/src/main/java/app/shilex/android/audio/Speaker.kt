package app.shilex.android.audio

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import app.shilex.android.Diag
import app.shilex.android.assistant.LatencyTracker
import app.shilex.android.notify.CallAudioBridge
import java.io.ByteArrayOutputStream
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Pure PCM jitter queue that pre-buffers incoming streaming chunks before draining them in
 * coalesced blocks so long voice replies play smoothly even over jittery cellular connections.
 */
internal class PcmJitterQueue(
    prebufferMs: Long = DEFAULT_PREBUFFER_MS,
    rebufferMs: Long = DEFAULT_REBUFFER_MS,
    private val maxWriteBytes: Int = DEFAULT_MAX_WRITE_BYTES,
) {
    data class Chunk(val pcm: ByteArray, val sampleRate: Int)
    data class Batch(val pcm: ByteArray, val sampleRate: Int, val firstOfReply: Boolean)

    private var prebufferMs: Long = prebufferMs
    private var rebufferMs: Long = rebufferMs
    private val queue = ArrayDeque<Chunk>()
    private var bufferedBytes = 0L
    private var replyOpen = false
    private var startedReply = false
    private var rebuffering = false
    private var activeRate = 0

    val isEmpty: Boolean get() = queue.isEmpty()

    fun setLowNetworkMode(enabled: Boolean) {
        prebufferMs = if (enabled) LOW_NET_PREBUFFER_MS else FAST_PREBUFFER_MS
        rebufferMs = if (enabled) LOW_NET_REBUFFER_MS else FAST_REBUFFER_MS
    }

    fun enqueue(pcm: ByteArray, sampleRate: Int): Boolean {
        if (pcm.isEmpty() || sampleRate <= 0) return false
        val first = !replyOpen
        if (first) {
            replyOpen = true
            startedReply = false
            rebuffering = false
        }
        queue.addLast(Chunk(pcm, sampleRate))
        bufferedBytes += pcm.size
        activeRate = sampleRate
        return first
    }

    fun markEndOfReply() {
        replyOpen = false
    }

    fun triggerRebuffer() {
        if (replyOpen) {
            rebuffering = true
        }
    }

    fun clear() {
        queue.clear()
        bufferedBytes = 0L
        replyOpen = false
        startedReply = false
        rebuffering = false
        activeRate = 0
    }

    fun bufferedMs(): Long {
        if (activeRate <= 0 || bufferedBytes <= 0L) return 0L
        return bufferedBytes / 2L * 1000L / activeRate
    }

    /** Returns the next coalesced PCM batch to write to AudioTrack, or null if still buffering. */
    fun pollReadyBatch(): Batch? {
        val head = queue.firstOrNull() ?: return null
        val rate = head.sampleRate
        val waitTargetMs = when {
            !replyOpen -> 0L // Reply already finished on the server: flush remaining tail immediately.
            !startedReply -> prebufferMs
            rebuffering -> rebufferMs
            else -> 0L
        }
        if (waitTargetMs > 0L) {
            val rateBytes = sameRateBytes(rate)
            val readyMs = rateBytes / 2L * 1000L / rate
            if (readyMs < waitTargetMs) return null
        }

        val firstOfReply = !startedReply
        startedReply = true
        rebuffering = false

        // Single chunk already large enough? Return it directly without copying.
        if (head.pcm.size >= maxWriteBytes || queue.size == 1) {
            val single = queue.removeFirst()
            bufferedBytes = (bufferedBytes - single.pcm.size).coerceAtLeast(0L)
            return Batch(single.pcm, rate, firstOfReply)
        }

        // Coalesce contiguous small chunks into one smooth AudioTrack write.
        val out = ByteArrayOutputStream(minOf(maxWriteBytes, sameRateBytes(rate).toInt()))
        while (queue.isNotEmpty() && queue.first().sampleRate == rate) {
            val next = queue.first()
            if (out.size() > 0 && out.size() + next.pcm.size > maxWriteBytes) break
            queue.removeFirst()
            bufferedBytes = (bufferedBytes - next.pcm.size).coerceAtLeast(0L)
            out.write(next.pcm)
        }
        return Batch(out.toByteArray(), rate, firstOfReply)
    }

    private fun sameRateBytes(rate: Int): Long {
        var total = 0L
        for (c in queue) {
            if (c.sampleRate != rate) break
            total += c.pcm.size
        }
        return total
    }

    companion object {
        const val DEFAULT_PREBUFFER_MS = 250L
        const val DEFAULT_REBUFFER_MS = 180L
        const val FAST_PREBUFFER_MS = 80L
        const val FAST_REBUFFER_MS = 80L
        const val LOW_NET_PREBUFFER_MS = 400L
        const val LOW_NET_REBUFFER_MS = 320L
        const val DEFAULT_MAX_WRITE_BYTES = 8_192 // ~170 ms at 24 kHz mono 16-bit
    }
}

/**
 * Streams the assistant's PCM voice on a dedicated audio-priority thread with jitter pre-buffering,
 * chunk coalescing, and a generous AudioTrack buffer so long replies never stutter.
 */
class Speaker {
    private val lock = ReentrantLock()
    private val wake = lock.newCondition()
    private val jitter = PcmJitterQueue()

    private var track: AudioTrack? = null
    private var trackRate = 0
    private var trackCallBoost = false
    private var trackCommunication = false
    private var trackPreferredDeviceId: Int? = null
    private var trackVolume = -1f
    private var routingListener: AudioRouting.OnRoutingChangedListener? = null
    private var underrunsSeen = 0
    private val mainHandler = Handler(Looper.getMainLooper())

    /** Set true while speaking into a speakerphone call so audio routes via USAGE_MEDIA at max clean volume. */
    @Volatile var callOutputBoost = false

    /** Set true while Bluetooth earbud mic (SCO / BLE Headset) is active so output shares the bidirectional link. */
    @Volatile var communicationOutput = false

    /** Set true to clamp call-boost AudioTrack volume to 0.72f to prevent speaker clipping/modem AEC gating. */
    @Volatile var aecSafeVolume = false

    /** Adapts jitter pre-buffering for weak/poor mobile connections vs fast connections. */
    @Volatile var lowNetworkMode: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            lock.withLock { jitter.setLowNetworkMode(value) }
        }

    /** Optional built-in speaker target on API 28+ so Bluetooth A2DP/wired headsets don't steal call audio. */
    @Volatile var preferredCallDevice: AudioDeviceInfo? = null

    /** Called when AudioTrack resolves or switches its actual routed output device (device type or null). */
    @Volatile var onRoutedDeviceChanged: ((Int?) -> Unit)? = null

    /** Called when a coalesced 16-bit PCM batch begins writing to [AudioTrack] for live audio-synced telemetry. */
    @Volatile var onAudioBatchPlayed: ((ByteArray, Int) -> Unit)? = null

    /** Called immediately when buffered audio is flushed/interrupted so lip-sync stops cleanly. */
    @Volatile var onAudioFlushed: (() -> Unit)? = null

    // A 16 kHz copy of everything written to the track, for the echo canceller (TalkOver).
    private val ring = ShortArray(RING)
    private var ringWritten = 0L // samples since the track was created or flushed
    private var resamplePos = 0.0

    // Bumped by flush() / release() so in-flight work drops immediately.
    @Volatile private var generation = 0
    @Volatile private var flushPending = false
    @Volatile private var releasePending = false
    @Volatile private var audibleUntil = 0L
    @Volatile private var gaps = 0
    @Volatile private var running = true

    private val writerThread = Thread(::runLoop, "speaker").apply {
        isDaemon = true
        start()
    }

    fun play(pcm: ByteArray, sampleRate: Int) {
        if (pcm.isEmpty() || sampleRate <= 0) return
        val now = SystemClock.elapsedRealtime()
        val durationMs = pcm.size / 2L * 1000L / sampleRate
        lock.withLock {
            val first = jitter.enqueue(pcm, sampleRate)
            val bufferTarget = if (lowNetworkMode) PcmJitterQueue.LOW_NET_PREBUFFER_MS else PcmJitterQueue.FAST_PREBUFFER_MS
            val prebufferMargin = if (first) LEAD_IN_MS + bufferTarget else 0L
            audibleUntil = maxOf(audibleUntil, now) + durationMs + prebufferMargin
            wake.signalAll()
        }
    }

    /** The server finished this reply; flush any remaining pre-buffered tail immediately. */
    fun endReply() {
        LatencyTracker.record(LatencyTracker.Stage.COMPLETE_PLAYBACK)
        val now = SystemClock.elapsedRealtime()
        lock.withLock {
            jitter.markEndOfReply()
            val t = track
            val rate = trackRate
            val hwUnplayedMs = if (t != null && rate > 0 && t.playState == AudioTrack.PLAYSTATE_PLAYING) {
                val playing = (t.playbackHeadPosition.toLong() and 0xFFFFFFFFL) * REF_RATE / rate
                val written = synchronized(ring) { ringWritten }
                ((written - playing).coerceAtLeast(0L) * 1000L / REF_RATE).coerceAtMost(MAX_HW_DRAIN_MS)
            } else {
                0L
            }
            val remainingMs = jitter.bufferedMs() + hwUnplayedMs + 80L
            audibleUntil = minOf(audibleUntil, now + remainingMs)
            wake.signalAll()
        }
    }

    /** Times the speaker ran dry in the middle of a reply since the last call. */
    fun takeGaps(): Int = gaps.also { gaps = 0 }

    /** True while speech is (or is about to be) coming out of the speaker. */
    fun isAudible(tailMs: Long = 300): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now < audibleUntil + tailMs) return true
        if (audibleUntil <= 0L) return false
        val hasQueued = lock.withLock { !jitter.isEmpty }
        if (hasQueued) return true
        val t = track ?: return false
        val rate = trackRate
        if (rate <= 0 || t.playState != AudioTrack.PLAYSTATE_PLAYING) return false
        val playing = (t.playbackHeadPosition.toLong() and 0xFFFFFFFFL) * REF_RATE / rate
        val written = synchronized(ring) { ringWritten }
        val unplayed = written - playing
        return unplayed > MIN_UNPLAYED_REF_SAMPLES && now < audibleUntil + tailMs + MAX_HW_DRAIN_MS
    }

    fun flush() {
        if (isAudible(0)) {
            LatencyTracker.recordPlaybackInterruption()
        }
        lock.withLock {
            generation++
            audibleUntil = 0L
            jitter.clear()
            flushPending = true
            wake.signalAll()
        }
        onAudioFlushed?.invoke()
    }

    fun release() {
        lock.withLock {
            generation++
            audibleUntil = 0L
            jitter.clear()
            releasePending = true
            wake.signalAll()
        }
        onAudioFlushed?.invoke()
    }

    private fun runLoop() {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
        while (running) {
            var doFlush = false
            var doRelease = false
            var batch: PcmJitterQueue.Batch? = null
            var gen = 0

            lock.withLock {
                while (running) {
                    if (releasePending) {
                        doRelease = true
                        releasePending = false
                        flushPending = false
                        break
                    }
                    if (flushPending) {
                        doFlush = true
                        flushPending = false
                        break
                    }
                    batch = jitter.pollReadyBatch()
                    if (batch != null) {
                        gen = generation
                        break
                    }
                    wake.await()
                }
            }

            if (doRelease) {
                releaseTrack()
                continue
            }
            if (doFlush) {
                flushTrack()
                continue
            }
            val current = batch ?: continue
            if (gen != generation) continue

            writeBatch(current, gen)
        }
    }

    private fun writeBatch(batch: PcmJitterQueue.Batch, gen: Int) {
        val out = trackFor(batch.sampleRate)
        if (batch.firstOfReply) {
            // Brief silence lead-in gives AudioFlinger and the radio link headroom before speech starts.
            val lead = ByteArray((batch.sampleRate * LEAD_IN_MS / 1000L).toInt() * 2)
            keep(lead, batch.sampleRate)
            out.write(lead, 0, lead.size, AudioTrack.WRITE_BLOCKING)
            underrunsSeen = out.underrunCount
        } else if (out.underrunCount > underrunsSeen) {
            gaps++
            underrunsSeen = out.underrunCount
            // Pause draining briefly to refill the jitter queue instead of stuttering packet by packet.
            lock.withLock {
                if (gen == generation) {
                    jitter.triggerRebuffer()
                    audibleUntil = maxOf(audibleUntil, SystemClock.elapsedRealtime() + PcmJitterQueue.DEFAULT_REBUFFER_MS)
                }
            }
        }
        if (gen != generation) return

        keep(batch.pcm, batch.sampleRate)
        // Stream ~28ms slices to AudioTrack and lip-sync together so mouth shapes match each syllable
        // instead of analyzing an entire 150-300ms batch ahead of actual audible playback.
        val rawSliceBytes = ((batch.sampleRate * 28L) / 1000L).toInt() * 2
        val sliceBytes = rawSliceBytes.coerceAtLeast(512) and 1.inv()
        var offset = 0
        while (offset < batch.pcm.size && gen == generation) {
            val end = minOf(offset + sliceBytes, batch.pcm.size)
            val chunkLen = (end - offset) and 1.inv()
            if (chunkLen <= 0) break
            val callback = onAudioBatchPlayed
            if (callback != null) {
                val slice = batch.pcm.copyOfRange(offset, offset + chunkLen)
                callback(slice, batch.sampleRate)
            }
            var sliceOffset = offset
            while (sliceOffset < offset + chunkLen && gen == generation) {
                val written = out.write(batch.pcm, sliceOffset, (offset + chunkLen) - sliceOffset, AudioTrack.WRITE_BLOCKING)
                if (written <= 0) {
                    offset = batch.pcm.size
                    break
                }
                sliceOffset += written
            }
            offset += chunkLen
        }
        if (out.playState == AudioTrack.PLAYSTATE_PLAYING) {
            LatencyTracker.record(LatencyTracker.Stage.FIRST_AUDIBLE_PLAYBACK)
        }
        if (out.underrunCount > underrunsSeen) {
            gaps++
            underrunsSeen = out.underrunCount
            LatencyTracker.recordPlaybackInterruption()
            // Pause draining briefly to refill the jitter queue instead of stuttering packet by packet.
            lock.withLock {
                if (gen == generation) {
                    jitter.triggerRebuffer()
                    audibleUntil = maxOf(audibleUntil, SystemClock.elapsedRealtime() + PcmJitterQueue.DEFAULT_REBUFFER_MS)
                }
            }
        }
        underrunsSeen = out.underrunCount
    }

    private fun flushTrack() {
        track?.run {
            runCatching {
                pause()
                flush()
                play()
            }
        }
        underrunsSeen = track?.underrunCount ?: 0
        clearRing()
    }

    private fun detachRoutingListener(target: AudioTrack?) {
        val listener = routingListener ?: return
        routingListener = null
        runCatching { target?.removeOnRoutingChangedListener(listener) }
    }

    private fun releaseTrack() {
        detachRoutingListener(track)
        runCatching { track?.release() }
        track = null
        trackRate = 0
        trackCallBoost = false
        trackCommunication = false
        trackPreferredDeviceId = null
        trackVolume = -1f
        underrunsSeen = 0
        clearRing()
    }

    private fun trackFor(rate: Int): AudioTrack {
        val boost = callOutputBoost
        val comm = !boost && communicationOutput
        val targetDevice = if (boost) preferredCallDevice else null
        val targetVol = when {
            boost && aecSafeVolume -> AEC_SAFE_CALL_VOLUME
            boost -> CALL_BOOST_VOLUME
            else -> VoiceVolume.LEVEL
        }
        track?.let {
            if (trackRate == rate && trackCallBoost == boost && trackCommunication == comm) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && trackPreferredDeviceId != targetDevice?.id) {
                    runCatching { it.setPreferredDevice(targetDevice) }
                    trackPreferredDeviceId = targetDevice?.id
                }
                if (trackVolume != targetVol) {
                    runCatching { it.setVolume(targetVol) }
                    trackVolume = targetVol
                }
                return it
            } else {
                detachRoutingListener(it)
                runCatching { it.release() }
            }
        }
        val minBuffer = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        // Use at least ~2 seconds of hardware PCM buffer so long responses glide smoothly past jitter spikes.
        val twoSecondsBytes = rate * 2 * BUFFER_SECONDS
        val bufferSize = maxOf(minBuffer * 8, twoSecondsBytes)
        val usage = when {
            boost -> AudioAttributes.USAGE_MEDIA
            comm -> AudioAttributes.USAGE_VOICE_COMMUNICATION
            else -> AudioAttributes.USAGE_ASSISTANT
        }
        val usageLabel = when {
            boost -> "MEDIA"
            comm -> "VOICE_COMMUNICATION"
            else -> "ASSISTANT"
        }
        val created = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(usage)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(bufferSize)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && targetDevice != null) {
            runCatching { created.setPreferredDevice(targetDevice) }
        }
        created.setVolume(targetVol)
        val listener = AudioRouting.OnRoutingChangedListener { router ->
            val devType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching { (router as? AudioTrack)?.routedDevice?.type ?: router.routedDevice?.type }.getOrNull()
            } else {
                null
            }
            val label = CallAudioBridge.deviceTypeLabel(devType)
            if (boost && devType != null && devType != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                Diag.w("speaker: AudioTrack routed to $label (not BUILTIN_SPEAKER, session=${created.audioSessionId}, vol=$targetVol)")
            } else {
                Diag.i("speaker: AudioTrack routed to $label (session=${created.audioSessionId}, usage=$usageLabel, vol=$targetVol)")
            }
            onRoutedDeviceChanged?.invoke(devType)
        }
        runCatching {
            created.addOnRoutingChangedListener(listener, mainHandler)
            routingListener = listener
        }
        created.play()
        val routedType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { created.routedDevice?.type }.getOrNull()
        } else {
            null
        }
        Diag.i(
            "speaker: track opened (rate=$rate, session=${created.audioSessionId}, boost=$boost, aecSafe=$aecSafeVolume, " +
                "usage=$usageLabel, prefDev=${CallAudioBridge.deviceTypeLabel(targetDevice?.type)}, " +
                "routedDev=${routedType?.let(CallAudioBridge::deviceTypeLabel) ?: "pending"}, vol=$targetVol, buf=$bufferSize)",
        )
        if (routedType != null) {
            onRoutedDeviceChanged?.invoke(routedType)
        }
        clearRing()
        track = created
        trackRate = rate
        trackCallBoost = boost
        trackCommunication = comm
        trackPreferredDeviceId = targetDevice?.id
        trackVolume = targetVol
        underrunsSeen = 0
        return created
    }

    /**
     * What the speaker played, at 16 kHz, ending [backSamples] before the sample playing now
     * (silence where nothing played). For the echo canceller; any thread.
     */
    fun reference(out: ShortArray, backSamples: Int) {
        val t = track
        val rate = trackRate
        if (t == null || rate == 0) {
            out.fill(0)
            return
        }
        val playing = (t.playbackHeadPosition.toLong() and 0xFFFFFFFFL) * REF_RATE / rate
        synchronized(ring) {
            val start = playing - backSamples - out.size
            for (i in out.indices) {
                val at = start + i
                out[i] = if (at >= 0 && at < ringWritten && at >= ringWritten - RING) ring[(at % RING).toInt()] else 0
            }
        }
    }

    /** Writer thread: appends [pcm] (16-bit, [rate] Hz) to the ring at 16 kHz. */
    private fun keep(pcm: ByteArray, rate: Int) {
        val n = pcm.size / 2
        if (n == 0) return
        val step = rate.toDouble() / REF_RATE
        synchronized(ring) {
            var pos = resamplePos
            while (pos < n - 1) {
                val i = pos.toInt()
                val a = sample(pcm, i)
                val b = sample(pcm, i + 1)
                ring[(ringWritten % RING).toInt()] = (a + (b - a) * (pos - i)).toInt().toShort()
                ringWritten++
                pos += step
            }
            resamplePos = (pos - n).coerceAtLeast(0.0)
        }
    }

    private fun clearRing() = synchronized(ring) {
        ringWritten = 0
        resamplePos = 0.0
    }

    private fun sample(pcm: ByteArray, i: Int): Int = (pcm[2 * i].toInt() and 0xFF) or (pcm[2 * i + 1].toInt() shl 8)

    private companion object {
        const val REF_RATE = 16_000
        const val RING = REF_RATE * 4 // 4 s
        const val LEAD_IN_MS = 40L
        const val BUFFER_SECONDS = 2
        const val MIN_UNPLAYED_REF_SAMPLES = 320L // ~20 ms at 16 kHz
        const val MAX_HW_DRAIN_MS = 600L
        // Slightly below 1.0f (-0.4 dB) prevents DAC/speaker clipping near the mic capsule that triggers modem NLP gating.
        const val CALL_BOOST_VOLUME = 0.95f
        // Guarded AEC-safe volume reduces near-field acoustic overload so cellular uplink AEC/NS is less likely to gate TTS.
        const val AEC_SAFE_CALL_VOLUME = 0.72f
    }
}
