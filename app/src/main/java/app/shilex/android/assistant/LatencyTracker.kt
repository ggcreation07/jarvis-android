package app.shilex.android.assistant

import app.shilex.android.Diag
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * Low-latency instrumentation tracker recording timestamps across the 8 key voice processing stages:
 * 1. Speech start detection
 * 2. Speech end detection
 * 3. Audio capture
 * 4. Audio transmission
 * 5. First Gemini response
 * 6. First audio chunk received
 * 7. First audible playback
 * 8. Complete playback
 *
 * Computes P50, P90, and P95 latency metrics, compares Phone Mic vs Bluetooth, and persists benchmark data.
 */
object LatencyTracker {
    enum class Stage(val label: String) {
        SPEECH_START("speech_start"),
        SPEECH_END("speech_end"),
        AUDIO_CAPTURE("audio_capture"),
        AUDIO_TRANSMISSION("audio_transmission"),
        FIRST_RESPONSE("first_response"),
        FIRST_AUDIO_CHUNK("first_audio_chunk"),
        FIRST_AUDIBLE_PLAYBACK("first_audible_playback"),
        COMPLETE_PLAYBACK("complete_playback"),
    }

    class TurnRecord(
        val turnId: Long,
        var isBluetooth: Boolean = false,
        var networkQuality: String = "Good",
    ) {
        val timestamps = ConcurrentHashMap<Stage, Long>()
        var transmissionFailures = 0
        var playbackInterruptions = 0

        fun record(stage: Stage, timeMs: Long = currentTime()) {
            timestamps[stage] = timeMs
        }

        fun get(stage: Stage): Long = timestamps[stage] ?: 0L

        fun has(stage: Stage): Boolean = timestamps.containsKey(stage)

        fun isComplete(): Boolean = timestamps.containsKey(Stage.COMPLETE_PLAYBACK)

        fun totalDurationMs(): Long {
            val start = timestamps[Stage.SPEECH_START] ?: return 0L
            val end = timestamps[Stage.COMPLETE_PLAYBACK] ?: return 0L
            return (end - start).coerceAtLeast(0L)
        }

        fun toCsvLine(): String {
            val s = timestamps[Stage.SPEECH_START] ?: 0L
            val e = timestamps[Stage.SPEECH_END] ?: 0L
            val c = timestamps[Stage.AUDIO_CAPTURE] ?: 0L
            val tx = timestamps[Stage.AUDIO_TRANSMISSION] ?: 0L
            val r = timestamps[Stage.FIRST_RESPONSE] ?: 0L
            val a = timestamps[Stage.FIRST_AUDIO_CHUNK] ?: 0L
            val p = timestamps[Stage.FIRST_AUDIBLE_PLAYBACK] ?: 0L
            val cp = timestamps[Stage.COMPLETE_PLAYBACK] ?: 0L
            return "$turnId,$isBluetooth,$networkQuality,$s,$e,$c,$tx,$r,$a,$p,$cp,$transmissionFailures,$playbackInterruptions\n"
        }

        companion object {
            fun fromCsvLine(line: String): TurnRecord? = runCatching {
                val parts = line.trim().split(",")
                if (parts.size < 13) return null
                val id = parts[0].toLong()
                val isBt = parts[1].toBoolean()
                val net = parts[2]
                val turn = TurnRecord(id, isBt, net)
                if (parts[3].toLong() > 0) turn.timestamps[Stage.SPEECH_START] = parts[3].toLong()
                if (parts[4].toLong() > 0) turn.timestamps[Stage.SPEECH_END] = parts[4].toLong()
                if (parts[5].toLong() > 0) turn.timestamps[Stage.AUDIO_CAPTURE] = parts[5].toLong()
                if (parts[6].toLong() > 0) turn.timestamps[Stage.AUDIO_TRANSMISSION] = parts[6].toLong()
                if (parts[7].toLong() > 0) turn.timestamps[Stage.FIRST_RESPONSE] = parts[7].toLong()
                if (parts[8].toLong() > 0) turn.timestamps[Stage.FIRST_AUDIO_CHUNK] = parts[8].toLong()
                if (parts[9].toLong() > 0) turn.timestamps[Stage.FIRST_AUDIBLE_PLAYBACK] = parts[9].toLong()
                if (parts[10].toLong() > 0) turn.timestamps[Stage.COMPLETE_PLAYBACK] = parts[10].toLong()
                turn.transmissionFailures = parts[11].toInt()
                turn.playbackInterruptions = parts[12].toInt()
                turn
            }.getOrNull()
        }
    }

    private val currentTurnId = AtomicLong(0L)
    @Volatile private var activeTurn: TurnRecord? = null
    private val completedTurns = ConcurrentLinkedQueue<TurnRecord>()
    private const val MAX_STORED_TURNS = 200

    private val transmissionFailureCounter = AtomicLong(0L)
    private val playbackInterruptionCounter = AtomicLong(0L)
    private val incompleteTurnCounter = AtomicLong(0L)

    private val ioExecutor = Executors.newSingleThreadExecutor { Thread(it, "latency-io").apply { isDaemon = true } }
    @Volatile private var storageFile: File? = null

    private fun currentTime(): Long = System.currentTimeMillis()

    /** Initializes safe persistent disk storage across app restarts. */
    fun init(filesDir: File) {
        val file = File(filesDir, "voice_latency_benchmarks.csv")
        storageFile = file
        ioExecutor.execute {
            runCatching {
                if (file.exists()) {
                    var maxId = 0L
                    file.forEachLine { line ->
                        TurnRecord.fromCsvLine(line)?.let { turn ->
                            completedTurns.add(turn)
                            if (turn.turnId > maxId) maxId = turn.turnId
                        }
                    }
                    while (completedTurns.size > MAX_STORED_TURNS) {
                        completedTurns.poll()
                    }
                    if (maxId > 0L) {
                        currentTurnId.set(maxId)
                    }
                    Diag.i("latency: loaded ${completedTurns.size} benchmark turns from disk (lastId=$maxId)")
                }
            }
        }
    }

    fun startNewTurn(isBluetooth: Boolean = false, networkQuality: String = "Good"): Long {
        val existing = activeTurn
        if (existing != null && !existing.isComplete()) {
            incompleteTurnCounter.incrementAndGet()
            Diag.w("latency: turn #${existing.turnId} was incomplete, starting turn #${existing.turnId + 1}")
        }
        val id = currentTurnId.incrementAndGet()
        val turn = TurnRecord(id, isBluetooth, networkQuality)
        activeTurn = turn
        turn.record(Stage.SPEECH_START, currentTime())
        Diag.i("latency: turn #$id started (bt=$isBluetooth, net=$networkQuality)")
        return id
    }

    fun startTurn(): Long = startNewTurn()

    fun currentTurn(): TurnRecord? = activeTurn

    fun record(stage: Stage, timeMs: Long = currentTime()) {
        val turn = activeTurn ?: startNewTurn().let { activeTurn }
        if (turn != null && !turn.has(stage)) {
            turn.record(stage, timeMs)
            Diag.i("latency: [${stage.label}] recorded for turn #${turn.turnId} at +${timeMs}ms")
            if (stage == Stage.COMPLETE_PLAYBACK) {
                completedTurns.add(turn)
                if (completedTurns.size > MAX_STORED_TURNS) {
                    completedTurns.poll()
                }
                logTurnReport(turn)
                persistTurn(turn)
                activeTurn = null
            }
        }
    }

    fun recordTransmissionFailure() {
        transmissionFailureCounter.incrementAndGet()
        activeTurn?.let { it.transmissionFailures++ }
    }

    fun recordPlaybackInterruption() {
        playbackInterruptionCounter.incrementAndGet()
        activeTurn?.let { it.playbackInterruptions++ }
    }

    private fun persistTurn(turn: TurnRecord) {
        val file = storageFile ?: return
        ioExecutor.execute {
            runCatching {
                file.appendText(turn.toCsvLine())
            }
        }
    }

    /** Clears all test state for isolated unit testing so synthetic tests never mix with real metrics. */
    fun resetForTest() {
        completedTurns.clear()
        activeTurn = null
        currentTurnId.set(0L)
        transmissionFailureCounter.set(0L)
        playbackInterruptionCounter.set(0L)
        incompleteTurnCounter.set(0L)
    }

    data class LatencyStats(
        val sampleCount: Int,
        val p50Ms: Long,
        val p90Ms: Long,
        val p95Ms: Long,
        val avgSpeechStartToEndMs: Long,
        val avgSpeechEndToFirstResponseMs: Long,
        val avgSpeechEndToFirstAudioMs: Long,
        val avgSpeechEndToFirstPlaybackMs: Long,
        val totalTransmissionFailures: Long,
        val totalPlaybackInterruptions: Long,
        val incompleteTurns: Long,
        val phoneMicSampleCount: Int,
        val phoneMicP50Ms: Long,
        val phoneMicP90Ms: Long,
        val phoneMicP95Ms: Long,
        val btMicSampleCount: Int,
        val btMicP50Ms: Long,
        val btMicP90Ms: Long,
        val btMicP95Ms: Long,
        val fastNetSampleCount: Int,
        val fastNetP50Ms: Long,
        val fastNetP90Ms: Long,
        val fastNetP95Ms: Long,
        val weakNetSampleCount: Int,
        val weakNetP50Ms: Long,
        val weakNetP90Ms: Long,
        val weakNetP95Ms: Long,
        val missingEventCount: Int,
        val primaryBottleneck: String,
    )

    fun computeStats(): LatencyStats {
        val turns = completedTurns.toList()
        if (turns.isEmpty()) {
            return LatencyStats(
                sampleCount = 0,
                p50Ms = 0L,
                p90Ms = 0L,
                p95Ms = 0L,
                avgSpeechStartToEndMs = 0L,
                avgSpeechEndToFirstResponseMs = 0L,
                avgSpeechEndToFirstAudioMs = 0L,
                avgSpeechEndToFirstPlaybackMs = 0L,
                totalTransmissionFailures = transmissionFailureCounter.get(),
                totalPlaybackInterruptions = playbackInterruptionCounter.get(),
                incompleteTurns = incompleteTurnCounter.get(),
                phoneMicSampleCount = 0,
                phoneMicP50Ms = 0L,
                phoneMicP90Ms = 0L,
                phoneMicP95Ms = 0L,
                btMicSampleCount = 0,
                btMicP50Ms = 0L,
                btMicP90Ms = 0L,
                btMicP95Ms = 0L,
                fastNetSampleCount = 0,
                fastNetP50Ms = 0L,
                fastNetP90Ms = 0L,
                fastNetP95Ms = 0L,
                weakNetSampleCount = 0,
                weakNetP50Ms = 0L,
                weakNetP90Ms = 0L,
                weakNetP95Ms = 0L,
                missingEventCount = 0,
                primaryBottleneck = "Waiting for real-device data",
            )
        }

        val durations = turns.map { it.totalDurationMs() }.sorted()
        val count = durations.size
        val p50 = percentile(durations, 50.0)
        val p90 = percentile(durations, 90.0)
        val p95 = percentile(durations, 95.0)

        val speechStartToEnd = turns.map {
            val s = it.get(Stage.SPEECH_START)
            val e = it.get(Stage.SPEECH_END)
            if (s > 0 && e > s) (e - s).coerceAtLeast(0L) else 0L
        }.filter { it > 0 }.let { if (it.isNotEmpty()) it.average().toLong() else 0L }

        val endToResp = turns.map {
            val s = it.get(Stage.SPEECH_END)
            val r = it.get(Stage.FIRST_RESPONSE)
            if (s > 0 && r > s) (r - s).coerceAtLeast(0L) else 0L
        }.filter { it > 0 }.let { if (it.isNotEmpty()) it.average().toLong() else 0L }

        val endToAudio = turns.map {
            val s = it.get(Stage.SPEECH_END)
            val a = it.get(Stage.FIRST_AUDIO_CHUNK)
            if (s > 0 && a > s) (a - s).coerceAtLeast(0L) else 0L
        }.filter { it > 0 }.let { if (it.isNotEmpty()) it.average().toLong() else 0L }

        val endToPlayback = turns.map {
            val s = it.get(Stage.SPEECH_END)
            val p = it.get(Stage.FIRST_AUDIBLE_PLAYBACK)
            if (s > 0 && p > s) (p - s).coerceAtLeast(0L) else 0L
        }.filter { it > 0 }.let { if (it.isNotEmpty()) it.average().toLong() else 0L }

        // Phone vs Bluetooth Mic breakdown
        val phoneTurns = turns.filter { !it.isBluetooth }
        val phoneDurations = phoneTurns.map { it.totalDurationMs() }.sorted()
        val phoneP50 = percentile(phoneDurations, 50.0)
        val phoneP90 = percentile(phoneDurations, 90.0)
        val phoneP95 = percentile(phoneDurations, 95.0)

        val btTurns = turns.filter { it.isBluetooth }
        val btDurations = btTurns.map { it.totalDurationMs() }.sorted()
        val btP50 = percentile(btDurations, 50.0)
        val btP90 = percentile(btDurations, 90.0)
        val btP95 = percentile(btDurations, 95.0)

        // Fast vs Weak Network breakdown
        val fastTurns = turns.filter { it.networkQuality.equals("Good", ignoreCase = true) }
        val fastDurations = fastTurns.map { it.totalDurationMs() }.sorted()
        val fastP50 = percentile(fastDurations, 50.0)
        val fastP90 = percentile(fastDurations, 90.0)
        val fastP95 = percentile(fastDurations, 95.0)

        val weakTurns = turns.filter { !it.networkQuality.equals("Good", ignoreCase = true) }
        val weakDurations = weakTurns.map { it.totalDurationMs() }.sorted()
        val weakP50 = percentile(weakDurations, 50.0)
        val weakP90 = percentile(weakDurations, 90.0)
        val weakP95 = percentile(weakDurations, 95.0)

        // Missing milestone events
        var missingEvents = 0
        for (t in turns) {
            for (st in Stage.values()) {
                if (!t.has(st)) missingEvents++
            }
        }

        // Primary bottleneck stage identification
        val bottleneck = when {
            endToResp >= endToPlayback && endToResp >= speechStartToEnd -> "Gemini API Response Generation (${endToResp}ms)"
            endToPlayback >= speechStartToEnd && endToPlayback >= endToResp -> "Audio Pre-buffer & Hardware AudioTrack Output (${endToPlayback}ms)"
            speechStartToEnd > 0L -> "User Speech Utterance Duration (${speechStartToEnd}ms)"
            else -> "Network & Cloud Processing"
        }

        return LatencyStats(
            sampleCount = count,
            p50Ms = p50,
            p90Ms = p90,
            p95Ms = p95,
            avgSpeechStartToEndMs = speechStartToEnd,
            avgSpeechEndToFirstResponseMs = endToResp,
            avgSpeechEndToFirstAudioMs = endToAudio,
            avgSpeechEndToFirstPlaybackMs = endToPlayback,
            totalTransmissionFailures = transmissionFailureCounter.get(),
            totalPlaybackInterruptions = playbackInterruptionCounter.get(),
            incompleteTurns = incompleteTurnCounter.get(),
            phoneMicSampleCount = phoneTurns.size,
            phoneMicP50Ms = phoneP50,
            phoneMicP90Ms = phoneP90,
            phoneMicP95Ms = phoneP95,
            btMicSampleCount = btTurns.size,
            btMicP50Ms = btP50,
            btMicP90Ms = btP90,
            btMicP95Ms = btP95,
            fastNetSampleCount = fastTurns.size,
            fastNetP50Ms = fastP50,
            fastNetP90Ms = fastP90,
            fastNetP95Ms = fastP95,
            weakNetSampleCount = weakTurns.size,
            weakNetP50Ms = weakP50,
            weakNetP90Ms = weakP90,
            weakNetP95Ms = weakP95,
            missingEventCount = missingEvents,
            primaryBottleneck = bottleneck,
        )
    }

    private fun logTurnReport(turn: TurnRecord) {
        val start = turn.get(Stage.SPEECH_START)
        val end = turn.get(Stage.SPEECH_END)
        val resp = turn.get(Stage.FIRST_RESPONSE)
        val audio = turn.get(Stage.FIRST_AUDIO_CHUNK)
        val playback = turn.get(Stage.FIRST_AUDIBLE_PLAYBACK)
        val complete = turn.get(Stage.COMPLETE_PLAYBACK)

        Diag.i(
            "latency-report: Turn #${turn.turnId} (bt=${turn.isBluetooth}, net=${turn.networkQuality}) -> " +
                "SpeechDuration=${if (end > start) end - start else -1}ms, " +
                "SpeechEnd->Resp=${if (resp > end) resp - end else -1}ms, " +
                "SpeechEnd->Audio=${if (audio > end) audio - end else -1}ms, " +
                "SpeechEnd->Playback=${if (playback > end) playback - end else -1}ms, " +
                "Total=${turn.totalDurationMs()}ms, " +
                "Failures=${turn.transmissionFailures}, Interruptions=${turn.playbackInterruptions}"
        )
    }

    fun generateAggregateReport(): String {
        val stats = computeStats()
        if (stats.sampleCount == 0) {
            return "Waiting for real-device data\n\n(No voice conversation turns recorded yet. Speak to Jarvis to measure real-device latency metrics.)"
        }
        return buildString {
            append("=== LATENCY PERFORMANCE REPORT ===\n")
            append("Total Sample Turns: ${stats.sampleCount}\n")
            append("Overall Latency -> P50: ${stats.p50Ms}ms | P90: ${stats.p90Ms}ms | P95: ${stats.p95Ms}ms\n\n")
            append("Stage Breakdown (Avg):\n")
            append("• Speech Start -> End: ${stats.avgSpeechStartToEndMs} ms\n")
            append("• Speech End -> First Response: ${stats.avgSpeechEndToFirstResponseMs} ms\n")
            append("• Speech End -> First Audio Chunk: ${stats.avgSpeechEndToFirstAudioMs} ms\n")
            append("• Speech End -> First Playback: ${stats.avgSpeechEndToFirstPlaybackMs} ms\n\n")
            append("Hardware Input Comparison:\n")
            append("• Phone Mic (${stats.phoneMicSampleCount} turns): P50=${stats.phoneMicP50Ms}ms | P90=${stats.phoneMicP90Ms}ms | P95=${stats.phoneMicP95Ms}ms\n")
            append("• Bluetooth Earbuds (${stats.btMicSampleCount} turns): P50=${stats.btMicP50Ms}ms | P90=${stats.btMicP90Ms}ms | P95=${stats.btMicP95Ms}ms\n\n")
            append("Network Condition Comparison:\n")
            append("• Fast/Good Network (${stats.fastNetSampleCount} turns): P50=${stats.fastNetP50Ms}ms | P90=${stats.fastNetP90Ms}ms | P95=${stats.fastNetP95Ms}ms\n")
            append("• Weak/Poor Network (${stats.weakNetSampleCount} turns): P50=${stats.weakNetP50Ms}ms | P90=${stats.weakNetP90Ms}ms | P95=${stats.weakNetP95Ms}ms\n\n")
            append("Reliability & Diagnostics:\n")
            append("• Incomplete Turns: ${stats.incompleteTurns}\n")
            append("• Missing Milestone Events: ${stats.missingEventCount}\n")
            append("• Audio Transmission Failures: ${stats.totalTransmissionFailures}\n")
            append("• Playback Underruns / Interruptions: ${stats.totalPlaybackInterruptions}\n\n")
            append("Primary Latency Bottleneck: ${stats.primaryBottleneck}\n")
        }
    }

    private fun percentile(sortedList: List<Long>, percentile: Double): Long {
        if (sortedList.isEmpty()) return 0L
        val index = ((percentile / 100.0) * (sortedList.size - 1)).toInt().coerceIn(0, sortedList.size - 1)
        return sortedList[index]
    }
}
