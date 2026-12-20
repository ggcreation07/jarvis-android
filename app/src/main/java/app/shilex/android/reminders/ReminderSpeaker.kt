package app.shilex.android.reminders

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import app.shilex.android.Diag
import app.shilex.android.assistant.VoiceSession
import app.shilex.android.audio.VoiceVolume
import app.shilex.android.data.AssistantCategory
import app.shilex.android.data.Settings
import app.shilex.android.local.ReplyVoice
import app.shilex.android.local.SelfVoice
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Speaks a due reminder aloud in the assistant's configured voice so the user hears
 * why they set the reminder and what they need to do — even when the app is closed.
 * Safely releases its wake lock and finishes [onDone] on completion, error, or timeout.
 */
object ReminderSpeaker {
    private const val UTTERANCE_ID = "jarvis_reminder"
    private const val WAKE_TIMEOUT_MS = 20_000L
    private const val SPEAK_TIMEOUT_MS = 18_000L

    fun speak(
        context: Context,
        reminderText: String,
        forceSpeak: Boolean = false,
        onDone: () -> Unit,
    ) {
        val appCtx = context.applicationContext
        val audio = appCtx.getSystemService(AudioManager::class.java)
        val inCall = audio?.mode.let {
            it == AudioManager.MODE_IN_CALL || it == AudioManager.MODE_RINGTONE
        }
        val ringerNormal = forceSpeak || (audio?.ringerMode == AudioManager.RINGER_MODE_NORMAL)
        if (!ReminderRules.shouldSpeak(ringerNormal = ringerNormal, inCall = inCall)) {
            Diag.i("reminder: skipped voice (inCall=$inCall, ringerNormal=$ringerNormal)")
            onDone()
            return
        }

        // If a live voice session is already running, let JARVIS speak it in its live Gemini voice.
        if (!forceSpeak && VoiceSession.get(appCtx).active) {
            val relayed = VoiceSession.get(appCtx).notifyIncoming(
                "A reminder is due right now: \"$reminderText\". Immediately speak this aloud to the user in 1 to 2 clear sentences, explaining why they set it and what they need to do.",
            )
            if (relayed) {
                Diag.i("reminder: relayed to active live voice session")
                onDone()
                return
            }
        }

        val settings = Settings(appCtx)
        val spokenText = ReminderRules.spokenAlert(
            text = reminderText,
            userName = settings.userName,
            replyLanguage = settings.replyLanguage,
        )
        val category = settings.assistantCategory
        val main = Handler(Looper.getMainLooper())
        val finished = AtomicBoolean(false)
        val wakeLock = runCatching {
            appCtx.getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jarvis:reminder_voice")
                ?.apply {
                    setReferenceCounted(false)
                    acquire(WAKE_TIMEOUT_MS)
                }
        }.getOrNull()

        var tts: TextToSpeech? = null
        val finish = {
            if (finished.compareAndSet(false, true)) {
                SelfVoice.ended()
                runCatching { tts?.stop() }
                runCatching { tts?.shutdown() }
                tts = null
                runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
                onDone()
            }
        }

        main.postDelayed({ finish() }, SPEAK_TIMEOUT_MS)
        main.post {
            try {
                tts = TextToSpeech(appCtx) { status ->
                    if (status != TextToSpeech.SUCCESS || finished.get()) {
                        Diag.w("reminder: TTS unavailable ($status)")
                        finish()
                        return@TextToSpeech
                    }
                    val engine = tts ?: return@TextToSpeech finish()
                    @Suppress("DEPRECATION")
                    engine.language = Locale("en", "IN")
                    engine.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build(),
                    )
                    val matched = runCatching { ReplyVoice.pickVoiceForCategory(engine.voices, category) }.getOrNull()
                    if (matched != null) {
                        runCatching { engine.voice = matched }
                        engine.setPitch(if (category == AssistantCategory.Female) 1.04f else 0.96f)
                    } else {
                        engine.setPitch(if (category == AssistantCategory.Female) 1.15f else 0.88f)
                    }
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) = SelfVoice.started()
                        override fun onDone(utteranceId: String?) {
                            if (utteranceId == UTTERANCE_ID) finish()
                        }
                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            if (utteranceId == UTTERANCE_ID) finish()
                        }
                    })
                    val queued = engine.speak(spokenText, TextToSpeech.QUEUE_FLUSH, VoiceVolume.ttsParams(), UTTERANCE_ID)
                    if (queued != TextToSpeech.SUCCESS) {
                        Diag.w("reminder: TTS speak returned $queued")
                        finish()
                    }
                }
            } catch (e: Exception) {
                Diag.w("reminder: TTS failed (${e.javaClass.simpleName})")
                finish()
            }
        }
    }
}
