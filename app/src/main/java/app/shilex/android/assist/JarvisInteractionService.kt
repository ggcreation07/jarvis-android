package app.shilex.android.assist

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import android.view.View
import android.view.WindowManager
import app.shilex.android.AssistActivity
import app.shilex.android.Diag
import app.shilex.android.assistant.VoiceSession
import app.shilex.android.local.LocalTurn
import app.shilex.android.orb.FloatingOrb

/**
 * Registers JARVIS as a system Digital Assistant ([VoiceInteractionService]) so it appears in
 * Android's "Default digital assistant app" settings and responds to Home long-press / corner swipe.
 */
class JarvisInteractionService : VoiceInteractionService() {
    override fun onReady() {
        runCatching { super.onReady() }
        runCatching { Diag.i("assist: VoiceInteractionService ready") }
    }

    override fun onLaunchVoiceAssistFromKeyguard() {
        runCatching {
            Diag.i("assist: launched from keyguard")
            showSession(Bundle(), VoiceInteractionSession.SHOW_WITH_ASSIST)
        }.onFailure { err ->
            runCatching { Diag.w("assist: keyguard showSession failed (${err.javaClass.simpleName}: ${err.message})") }
        }
    }

    override fun onShutdown() {
        runCatching { super.onShutdown() }
    }
}

class JarvisSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = JarvisSession(this)
}

/**
 * Handles system assist gestures: if overlay permission and mic are ready while unlocked, starts
 * listening immediately with the bottom [FloatingOrb] over the current app; otherwise opens the
 * compact bottom [AssistActivity] dock.
 */
class JarvisSession(context: Context) : VoiceInteractionSession(context) {
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val finishRunnable = Runnable { runCatching { finish() } }

    override fun onCreateContentView(): View = View(context).apply {
        setBackgroundColor(Color.TRANSPARENT)
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        try {
            super.onShow(args, showFlags)
            main.removeCallbacks(finishRunnable)
            runCatching {
                window?.window?.apply {
                    clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                    setBackgroundDrawableResource(android.R.color.transparent)
                    attributes = attributes.apply { dimAmount = 0f }
                }
            }
            val micAllowed = runCatching {
                context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            }.getOrDefault(false)
            val locked = runCatching {
                context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
            }.getOrDefault(false)
            val overlayAllowed = runCatching { FloatingOrb.allowed(context) }.getOrDefault(false)
            if (micAllowed && !locked && overlayAllowed && startListening()) {
                val shown = FloatingOrb.showFromHomeButtonOrFallback(
                    context = context,
                    onFailed = {
                        Diag.w("assist: floating overlay blocked by OS/OEM, opening AssistActivity dock")
                        launchAssistDock()
                    },
                )
                if (shown) {
                    scheduleFinish(delayMs = FINISH_AFTER_ORB_MS)
                    return
                }
            }
            launchAssistDock()
            scheduleFinish(delayMs = FINISH_AFTER_ACTIVITY_MS)
        } catch (t: Throwable) {
            runCatching { Diag.w("assist: onShow failed (${t.javaClass.simpleName}: ${t.message})") }
            launchAssistDock()
            scheduleFinish(delayMs = FINISH_AFTER_ACTIVITY_MS)
        }
    }

    override fun onHide() {
        main.removeCallbacks(finishRunnable)
        runCatching { super.onHide() }
    }

    override fun onDestroy() {
        main.removeCallbacks(finishRunnable)
        runCatching { super.onDestroy() }
    }

    private fun scheduleFinish(delayMs: Long) {
        main.removeCallbacks(finishRunnable)
        main.postDelayed(finishRunnable, delayMs)
    }

    private fun startListening(): Boolean = runCatching {
        val session = VoiceSession.get(context)
        val local = LocalTurn.get(context)
        when {
            session.active || local.active -> true
            session.state.value.hasKey -> {
                session.start()
                true
            }
            local.start(fromWake = false) -> true
            else -> false
        }
    }.onFailure { err ->
        runCatching { Diag.w("assist: startListening failed (${err.javaClass.simpleName}: ${err.message})") }
    }.getOrDefault(false)

    private fun launchAssistDock() {
        val intent = Intent(context, AssistActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        runCatching { startAssistantActivity(intent) }
            .onFailure {
                runCatching { context.startActivity(intent) }
                    .onFailure { err -> runCatching { Diag.w("assist: failed to open AssistActivity (${err.javaClass.simpleName})") } }
            }
    }

    private companion object {
        const val FINISH_AFTER_ORB_MS = 120L
        const val FINISH_AFTER_ACTIVITY_MS = 220L
    }
}

/** Required by Android's VoiceInteractionServiceInfo alongside [JarvisInteractionService]. */
class JarvisRecognitionService : RecognitionService() {
    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {
        listener?.error(SpeechRecognizer.ERROR_CLIENT)
    }

    override fun onCancel(listener: Callback?) = Unit

    override fun onStopListening(listener: Callback?) {
        listener?.endOfSpeech()
    }
}
