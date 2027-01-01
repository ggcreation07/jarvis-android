package app.shilex.android.local

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Handler
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import app.shilex.android.Diag
import app.shilex.android.audio.SpeechExpressionBus
import app.shilex.android.audio.VoiceVolume
import app.shilex.android.data.AssistantCategory
import app.shilex.android.data.Settings
import app.shilex.android.live.NoteDeduplicator
import app.shilex.android.notify.CallAudioBridge
import java.util.Locale

/**
 * The phone's own voice for [LocalTurn]'s short replies and notices, at the assistant's voice volume.
 * [onReplyDone] runs on the main thread when a reply has been spoken (or failed).
 */
class ReplyVoice(private val context: Context, private val main: Handler, private val onReplyDone: () -> Unit) {
    private var tts: TextToSpeech? = null

    @Volatile var ready = false
        private set
    private var partDone: ((Int) -> Unit)? = null
    private var lastPart = 0
    private var pendingReply: Pair<String, Float>? = null
    private val noticeDeduplicator = NoteDeduplicator(NOTICE_DEDUP_MS)
    private val pendingTimeout = Runnable {
        if (pendingReply != null && !ready) {
            pendingReply = null
            Diag.w("local: TTS warmup timed out for reply")
            onReplyDone()
        }
    }

    fun warmUp() {
        if (tts != null) return
        tts = TextToSpeech(context) { status ->
            ready = status == TextToSpeech.SUCCESS
            if (!ready) {
                main.post {
                    main.removeCallbacks(pendingTimeout)
                    if (pendingReply != null) {
                        pendingReply = null
                        onReplyDone()
                    }
                }
                return@TextToSpeech
            }
            tts?.language = Locale("en", "IN")
            tts?.setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            )
            tts?.let(::applyCategoryVoice)
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    SelfVoice.started()
                    SpeechExpressionBus.onTtsStarted(utteranceId)
                }

                override fun onBeginSynthesis(
                    utteranceId: String?,
                    sampleRateInHz: Int,
                    audioFormat: Int,
                    channelCount: Int,
                ) {
                    SpeechExpressionBus.onTtsSynthesisBegin(utteranceId, sampleRateInHz, audioFormat)
                }

                override fun onAudioAvailable(utteranceId: String?, audio: ByteArray?) {
                    SpeechExpressionBus.onTtsAudioChunk(utteranceId, audio)
                }

                override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                    SpeechExpressionBus.onTtsRangeStart(utteranceId, start, end)
                }

                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    SelfVoice.ended()
                    SpeechExpressionBus.onTtsEnded(utteranceId, interrupted = interrupted)
                    if (utteranceId == LOUD_NOTICE) restoreAssistantAttributes()
                }

                override fun onDone(utteranceId: String?) {
                    SelfVoice.ended()
                    SpeechExpressionBus.onTtsEnded(utteranceId, interrupted = false)
                    if (utteranceId == LOUD_NOTICE) restoreAssistantAttributes()
                    if (utteranceId?.startsWith(PART) == true) utteranceId.removePrefix(PART).toIntOrNull()?.let { i -> main.post { partDone?.invoke(i) } }
                    if (utteranceId == REPLY) main.post { partDone?.invoke(lastPart); partDone = null; onReplyDone() }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    SelfVoice.ended()
                    SpeechExpressionBus.onTtsEnded(utteranceId, interrupted = false)
                    if (utteranceId == LOUD_NOTICE) {
                        Diag.w("local: loud notice TTS error")
                        restoreAssistantAttributes()
                    }
                    if (utteranceId == REPLY) main.post { partDone = null; onReplyDone() }
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    SelfVoice.ended()
                    SpeechExpressionBus.onTtsEnded(utteranceId, interrupted = false)
                    if (utteranceId == LOUD_NOTICE) {
                        Diag.w("local: loud notice TTS error (code=$errorCode)")
                        restoreAssistantAttributes()
                    }
                    if (utteranceId == REPLY) main.post { partDone = null; onReplyDone() }
                }
            })
            main.post {
                main.removeCallbacks(pendingTimeout)
                val queued = pendingReply ?: return@post
                pendingReply = null
                if (!reply(queued.first, queued.second)) {
                    onReplyDone()
                }
            }
        }
    }

    private fun restoreAssistantAttributes() {
        tts?.language = Locale("en", "IN")
        tts?.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
    }

    /** Speaks a turn's reply, queueing once if TTS is still warming up. */
    fun reply(text: String, speechRate: Float = 1.0f): Boolean {
        if (tts == null) warmUp()
        val engine = tts ?: return false
        if (!ready) {
            pendingReply = text to speechRate
            main.removeCallbacks(pendingTimeout)
            main.postDelayed(pendingTimeout, WARMUP_TIMEOUT_MS)
            return true
        }
        val clampedRate = speechRate.coerceIn(0.85f, 1.15f)
        applyCategoryVoice(engine)
        runCatching { engine.setSpeechRate(clampedRate) }
        SpeechExpressionBus.registerTtsUtterance(REPLY, text, clampedRate)
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, VoiceVolume.ttsParams(), REPLY)
        return true
    }

    /**
     * Speaks [parts] one after another as one reply; [done] gets each part's index once that part
     * was spoken to the end (a stopped or failed part is never reported). False if not ready.
     */
    fun parts(parts: List<String>, speechRate: Float = 1.0f, done: (Int) -> Unit): Boolean {
        pendingReply = null
        main.removeCallbacks(pendingTimeout)
        val voice = tts?.takeIf { ready } ?: return false
        if (parts.isEmpty()) return reply("", speechRate)
        val clampedRate = speechRate.coerceIn(0.85f, 1.15f)
        applyCategoryVoice(voice)
        runCatching { voice.setSpeechRate(clampedRate) }
        partDone = done
        lastPart = parts.lastIndex
        parts.forEachIndexed { i, text ->
            val mode = if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            val uid = if (i == parts.lastIndex) REPLY else "$PART$i"
            SpeechExpressionBus.registerTtsUtterance(uid, text, clampedRate)
            voice.speak(text, mode, VoiceVolume.ttsParams(), uid)
        }
        return true
    }

    /** Stops speaking now (headphones unplugged during a private briefing); the reply counts as done. */
    fun stop() {
        pendingReply = null
        main.removeCallbacks(pendingTimeout)
        partDone = null
        tts?.stop()
        restoreAssistantAttributes()
        SpeechExpressionBus.onTtsEnded(null, interrupted = true)
        main.post(onReplyDone)
    }

    /** Says [text] outside a turn, once the voice has started if it wasn't yet. */
    fun notice(text: String) {
        if (!noticeDeduplicator.shouldSend(text, android.os.SystemClock.elapsedRealtime())) {
            Diag.i("local: skipped duplicate notice")
            return
        }
        warmUp()
        main.postDelayed({
            val voice = tts?.takeIf { ready }
            if (voice != null) {
                applyCategoryVoice(voice)
                SpeechExpressionBus.registerTtsUtterance("notice", text, 1.0f)
                voice.speak(text, TextToSpeech.QUEUE_ADD, VoiceVolume.ttsParams(), "notice")
            } else {
                Diag.w("local: no voice for a notice")
            }
        }, if (ready) 0 else WARMUP_MS)
    }

    /** Says [text] at [volumeFraction] via USAGE_MEDIA (for busy-call speakerphone greeting and safe test mode). */
    fun noticeLoud(text: String, volumeFraction: Float = 1.0f, preferMarathi: Boolean = false) {
        val clampedVol = volumeFraction.coerceIn(0.1f, 1.0f)
        warmUp()
        main.postDelayed({
            val voice = tts?.takeIf { ready }
            if (voice != null) {
                val audio = context.getSystemService(AudioManager::class.java)
                val ext = CallAudioBridge.isExternalOutputActive(context)
                val modeLabel = audio?.let { CallAudioBridge.audioModeLabel(it.mode) } ?: "unknown"
                Diag.i(
                    "local: loud notice TTS (mode=$modeLabel, focus=${CallAudioBridge.currentFocusLabel()}, " +
                        "extOut=$ext, vol=$clampedVol, marathi=$preferMarathi, ready=$ready)",
                )
                applyCategoryVoice(voice, preferMarathi = preferMarathi)
                voice.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                val params = android.os.Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, clampedVol) }
                SpeechExpressionBus.registerTtsUtterance(LOUD_NOTICE, text, 1.0f)
                voice.speak(text, TextToSpeech.QUEUE_FLUSH, params, LOUD_NOTICE)
            } else {
                Diag.w("local: no voice for loud notice")
            }
        }, if (ready) 0 else WARMUP_MS)
    }

    private fun applyCategoryVoice(engine: TextToSpeech, preferMarathi: Boolean = false) {
        val category = Settings(context).assistantCategory
        if (preferMarathi) {
            val mr = Locale("mr", "IN")
            val hi = Locale("hi", "IN")
            val mrAvail = runCatching { engine.isLanguageAvailable(mr) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
            val hiAvail = runCatching { engine.isLanguageAvailable(hi) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
            when {
                mrAvail >= TextToSpeech.LANG_AVAILABLE -> runCatching { engine.language = mr }
                hiAvail >= TextToSpeech.LANG_AVAILABLE -> runCatching { engine.language = hi }
            }
        }
        val matched = runCatching { pickVoice(engine.voices, category, preferMarathi) }.getOrNull()
        if (matched != null) {
            runCatching { engine.voice = matched }
            engine.setPitch(if (category == AssistantCategory.Female) 1.04f else 0.96f)
        } else {
            engine.setPitch(if (category == AssistantCategory.Female) 1.15f else 0.88f)
        }
    }

    private fun pickVoice(voices: Set<Voice>?, category: AssistantCategory, preferMarathi: Boolean = false): Voice? =
        pickVoiceForCategory(voices, category, preferMarathi)

    fun shutDown() {
        pendingReply = null
        main.removeCallbacks(pendingTimeout)
        SpeechExpressionBus.onTtsEnded(null, interrupted = false)
        tts?.shutdown()
        tts = null
        ready = false
    }

    companion object {
        const val WARMUP_MS = 1_200L
        private const val WARMUP_TIMEOUT_MS = 1_800L
        private const val NOTICE_DEDUP_MS = 3_000L
        private const val REPLY = "reply"
        private const val LOUD_NOTICE = "loud_notice"
        private const val PART = "part:"

        internal fun pickVoiceForCategory(
            voices: Set<Voice>?,
            category: AssistantCategory,
            preferMarathi: Boolean = false,
        ): Voice? {
            if (voices.isNullOrEmpty()) return null
            val allowedLangs = if (preferMarathi) listOf("mr", "hi", "en") else listOf("en", "hi")
            val baseCandidates = voices.filter { v ->
                !v.isNetworkConnectionRequired && v.locale.language in allowedLangs
            }.ifEmpty { voices.filter { it.locale.language in allowedLangs } }
            val candidates = if (preferMarathi) {
                baseCandidates.filter { it.locale.language == "mr" }
                    .ifEmpty { baseCandidates.filter { it.locale.language == "hi" } }
                    .ifEmpty { baseCandidates }
            } else {
                baseCandidates
            }
            val inIndia = candidates.filter { it.locale.country.equals("IN", ignoreCase = true) }.ifEmpty { candidates }
            val keywords = when (category) {
                AssistantCategory.Male -> listOf("male", "-end-", "-ind-", "-enc-", "-ene-", "-mrd-", "man", "guy", "rishi", "prabhat")
                AssistantCategory.Female -> listOf("female", "-ena-", "-enb-", "-inc-", "-hia-", "-mra-", "-mrb-", "woman", "girl", "veena", "neerja", "lekha")
            }
            val opposite = when (category) {
                AssistantCategory.Male -> listOf("female", "woman", "girl", "veena", "neerja", "lekha")
                AssistantCategory.Female -> listOf("male", "man", "guy", "rishi", "prabhat")
            }
            return inIndia.firstOrNull { v ->
                val n = v.name.lowercase()
                keywords.any { it in n } && opposite.none { it in n }
            } ?: if (preferMarathi) inIndia.firstOrNull() else null
        }
    }
}
