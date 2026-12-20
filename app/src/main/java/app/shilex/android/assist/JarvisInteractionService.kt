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
        super.onReady()
        Diag.i("assist: VoiceInteractionService ready")
    }

    override fun onLaunchVoiceAssistFromKeyguard() {
        Diag.i("assist: launched from keyguard")
        showSession(Bundle(), VoiceInteractionSession.SHOW_WITH_ASSIST)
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
    override fun onCreateContentView(): View = View(context).apply {
        setBackgroundColor(Color.TRANSPARENT)
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        window?.window?.apply {
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setBackgroundDrawableResource(android.R.color.transparent)
            attributes = attributes.apply { dimAmount = 0f }
        }
        val micAllowed = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val locked = context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        if (micAllowed && !locked && FloatingOrb.allowed(context) && startListening()) {
            FloatingOrb.showFromHomeButton(context)
            finish()
            return
        }
        launchAssistDock()
        finish()
    }

    private fun startListening(): Boolean {
        val session = VoiceSession.get(context)
        val local = LocalTurn.get(context)
        return when {
            session.active || local.active -> true
            session.state.value.hasKey -> {
                session.start()
                true
            }
            local.start(fromWake = false) -> true
            else -> false
        }
    }

    private fun launchAssistDock() {
        val intent = Intent(context, AssistActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        runCatching { startAssistantActivity(intent) }
            .onFailure {
                runCatching { context.startActivity(intent) }
                    .onFailure { err -> Diag.w("assist: failed to open AssistActivity (${err.javaClass.simpleName})") }
            }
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
