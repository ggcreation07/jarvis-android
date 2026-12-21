package app.shilex.android.local

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Handler
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import app.shilex.android.Diag
import app.shilex.android.audio.VoiceVolume
import app.shilex.android.data.AssistantCategory
import app.shilex.android.data.Settings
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

    fun warmUp() {
        if (tts != null) return
        tts = TextToSpeech(context) { status ->
            ready = status == TextToSpeech.SUCCESS
            tts?.language = Locale("en", "IN")
            tts?.setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            )
            tts?.let(::applyCategoryVoice)
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = SelfVoice.started()
                override fun onDone(utteranceId: String?) {
                    SelfVoice.ended()
                    if (utteranceId == LOUD_NOTICE) restoreAssistantAttributes()
                    if (utteranceId?.startsWith(PART) == true) utteranceId.removePrefix(PART).toIntOrNull()?.let { i -> main.post { partDone?.invoke(i) } }
                    if (utteranceId == REPLY) main.post { partDone?.invoke(lastPart); partDone = null; onReplyDone() }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    SelfVoice.ended()
                    if (utteranceId == LOUD_NOTICE) {
                        Diag.w("local: loud notice TTS error")
                        restoreAssistantAttributes()
                    }
                    if (utteranceId == REPLY) main.post { partDone = null; onReplyDone() }
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    SelfVoice.ended()
                    if (utteranceId == LOUD_NOTICE) {
                        Diag.w("local: loud notice TTS error (code=$errorCode)")
                        restoreAssistantAttributes()
                    }
                    if (utteranceId == REPLY) main.post { partDone = null; onReplyDone() }
                }
            })
        }
    }

    private fun restoreAssistantAttributes() {
        tts?.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
    }

    /** Speaks a turn's reply; false if the voice isn't ready (nothing is spoken then). */
    fun reply(text: String): Boolean {
        val voice = tts?.takeIf { ready } ?: return false
        applyCategoryVoice(voice)
        voice.speak(text, TextToSpeech.QUEUE_FLUSH, VoiceVolume.ttsParams(), REPLY)
        return true
    }

    /**
     * Speaks [parts] one after another as one reply; [done] gets each part's index once that part
     * was spoken to the end (a stopped or failed part is never reported). False if not ready.
     */
    fun parts(parts: List<String>, done: (Int) -> Unit): Boolean {
        val voice = tts?.takeIf { ready } ?: return false
        if (parts.isEmpty()) return reply("")
        applyCategoryVoice(voice)
        partDone = done
        lastPart = parts.lastIndex
        parts.forEachIndexed { i, text ->
            val mode = if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            voice.speak(text, mode, VoiceVolume.ttsParams(), if (i == parts.lastIndex) REPLY else "$PART$i")
        }
        return true
    }

    /** Stops speaking now (headphones unplugged during a private briefing); the reply counts as done. */
    fun stop() {
        partDone = null
        tts?.stop()
        main.post(onReplyDone)
    }

    /** Says [text] outside a turn, once the voice has started if it wasn't yet. */
    fun notice(text: String) {
        warmUp()
        main.postDelayed({
            val voice = tts?.takeIf { ready }
            if (voice != null) {
                applyCategoryVoice(voice)
                voice.speak(text, TextToSpeech.QUEUE_ADD, VoiceVolume.ttsParams(), "notice")
            } else {
                Diag.w("local: no voice for a notice")
            }
        }, if (ready) 0 else WARMUP_MS)
    }

    /** Says [text] at maximum loudspeaker volume via USAGE_MEDIA (for busy-call speakerphone greeting). */
    fun noticeLoud(text: String) {
        warmUp()
        main.postDelayed({
            val voice = tts?.takeIf { ready }
            if (voice != null) {
                val audio = context.getSystemService(AudioManager::class.java)
                val ext = CallAudioBridge.isExternalOutputActive(context)
                Diag.i("local: loud notice TTS (mode=${audio?.mode}, extOut=$ext, ready=$ready)")
                applyCategoryVoice(voice)
                voice.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                val maxParams = android.os.Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f) }
                voice.speak(text, TextToSpeech.QUEUE_FLUSH, maxParams, LOUD_NOTICE)
            } else {
                Diag.w("local: no voice for loud notice")
            }
        }, if (ready) 0 else WARMUP_MS)
    }

    private fun applyCategoryVoice(engine: TextToSpeech) {
        val category = Settings(context).assistantCategory
        val matched = runCatching { pickVoice(engine.voices, category) }.getOrNull()
        if (matched != null) {
            runCatching { engine.voice = matched }
            engine.setPitch(if (category == AssistantCategory.Female) 1.04f else 0.96f)
        } else {
            engine.setPitch(if (category == AssistantCategory.Female) 1.15f else 0.88f)
        }
    }

    private fun pickVoice(voices: Set<Voice>?, category: AssistantCategory): Voice? =
        pickVoiceForCategory(voices, category)

    fun shutDown() {
        tts?.shutdown()
        tts = null
        ready = false
    }

    companion object {
        const val WARMUP_MS = 1_200L
        private const val REPLY = "reply"
        private const val LOUD_NOTICE = "loud_notice"
        private const val PART = "part:"

        internal fun pickVoiceForCategory(voices: Set<Voice>?, category: AssistantCategory): Voice? {
            if (voices.isNullOrEmpty()) return null
            val candidates = voices.filter { v ->
                !v.isNetworkConnectionRequired && (v.locale.language == "en" || v.locale.language == "hi")
            }.ifEmpty { voices.filter { it.locale.language == "en" || it.locale.language == "hi" } }
            val inIndia = candidates.filter { it.locale.country.equals("IN", ignoreCase = true) }.ifEmpty { candidates }
            val keywords = when (category) {
                AssistantCategory.Male -> listOf("male", "-end-", "-ind-", "-enc-", "-ene-", "man", "guy", "rishi", "prabhat")
                AssistantCategory.Female -> listOf("female", "-ena-", "-enb-", "-inc-", "-hia-", "woman", "girl", "veena", "neerja", "lekha")
            }
            val opposite = when (category) {
                AssistantCategory.Male -> listOf("female", "woman", "girl", "veena", "neerja", "lekha")
                AssistantCategory.Female -> listOf("male", "man", "guy", "rishi", "prabhat")
            }
            return inIndia.firstOrNull { v ->
                val n = v.name.lowercase()
                keywords.any { it in n } && opposite.none { it in n }
            }
        }
    }
}
