package app.shilex.android

import android.Manifest
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.Lifecycle
import android.view.WindowManager
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import app.shilex.android.assistant.AssistantViewModel
import app.shilex.android.assistant.VoiceService
import app.shilex.android.assistant.VoiceSession
import app.shilex.android.orb.FloatingOrb
import app.shilex.android.permissions.PermissionManager
import app.shilex.android.ui.ShilexApp

class MainActivity : ComponentActivity() {
    private val assistant: AssistantViewModel by viewModels()

    private var permissionPromptInFlight = false
    private var leftActivityDuringPermissionPrompt = false
    private var promptedThisForegroundVisit = false

    private val runtimePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        val abandoned = leftActivityDuringPermissionPrompt || results.isEmpty()
        permissionPromptInFlight = false
        leftActivityDuringPermissionPrompt = false
        Diag.i("permissions: launcher result count=${results.size} abandoned=$abandoned")
        PermissionManager.recordPromptResult(this, results, abandoned = abandoned)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { ShilexApp(assistant) }
        if (savedInstanceState == null) {
            listenIfAsked(intent)
        }
        if (app.shilex.android.store.Store.ADS) {
            runCatching { app.shilex.android.store.Store.updateConsent(this) }
            watchForBreaks()
        }
        // During a voice-control session this screen keeps the display on while it's visible
        // (in other apps the "JARVIS active" chip does it); standby uses the normal timeout.
        lifecycleScope.launch {
            app.shilex.android.control.ControlSession.active.collect { on ->
                if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    /**
     * A conversation or command that ends while this screen is in front is a natural break for
     * a full-screen ad ([app.shilex.android.store.Ads.naturalBreak] decides; never hands-free).
     */
    private fun watchForBreaks() {
        val local = app.shilex.android.local.LocalTurn.get(this).phase
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                var busy = false
                combine(assistant.state, local) { s, l ->
                    s.phase == app.shilex.android.assistant.Phase.Off && l == app.shilex.android.local.LocalPhase.Idle
                }.distinctUntilChanged().collect { quiet ->
                    if (quiet && busy) {
                        delay(BREAK_DELAY_MS) // let the last words finish before anything covers the screen
                        runCatching {
                            app.shilex.android.store.Ads.naturalBreak(
                                this@MainActivity,
                                // Never during hands-free use or a voice-control session (an ad needs a tap to close).
                                handsFree = app.shilex.android.data.Settings(this@MainActivity).handsFree ||
                                    app.shilex.android.control.ControlSession.active.value,
                                adFree = app.shilex.android.store.Store.state.value.adFree,
                            )
                        }
                    }
                    busy = !quiet
                }
            }
        }
    }

    private companion object {
        const val BREAK_DELAY_MS = 1_200L
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        listenIfAsked(intent)
    }

    override fun onStart() {
        super.onStart()
        VoiceSession.get(this).screenVisible = true
        FloatingOrb.appVisible = true
        FloatingOrb.dismiss(this)
        // Re-attach NotificationListenerService and wake-word service when JARVIS returns to the foreground.
        app.shilex.android.notify.NotificationWatch.ensureConnected(this)
        if (VoiceService.wakeWordWanted(this)) VoiceService.start(this)
        if (!permissionPromptInFlight && !promptedThisForegroundVisit) {
            requestRuntimePermissionsOnLaunch()
        }
    }

    override fun onResume() {
        super.onResume()
        // If Android cancelled/dropped the OS permission controller when user pressed Home, recover cleanly.
        if (permissionPromptInFlight && leftActivityDuringPermissionPrompt) {
            permissionPromptInFlight = false
            leftActivityDuringPermissionPrompt = false
            if (!promptedThisForegroundVisit) {
                requestRuntimePermissionsOnLaunch()
            }
        }
        PermissionManager.refreshPermanentlyDenied(this)
    }

    /** Immediately prompts the OS Allow/Deny pop-ups for normal runtime permissions (no explainer screen). */
    private fun requestRuntimePermissionsOnLaunch() {
        val toRequest = PermissionManager.requestableRuntimePermissions(this)
        if (toRequest.isNotEmpty()) {
            permissionPromptInFlight = true
            promptedThisForegroundVisit = true
            leftActivityDuringPermissionPrompt = false
            runCatching { runtimePermissionLauncher.launch(toRequest.toTypedArray()) }
                .onFailure { e ->
                    permissionPromptInFlight = false
                    Diag.w("permissions: failed launching prompt: ${e.message}")
                }
        } else {
            PermissionManager.refreshPermanentlyDenied(this)
        }
    }

    // Leaving the screen no longer stops listening: VoiceService keeps the session going.
    override fun onStop() {
        super.onStop()
        if (permissionPromptInFlight) {
            leftActivityDuringPermissionPrompt = true
        }
        promptedThisForegroundVisit = false
        VoiceSession.get(this).screenVisible = false
        FloatingOrb.appVisible = false
        FloatingOrb.sync(this)
    }

    /**
     * Opened as the phone's digital assistant (long-press / corner swipe): start listening
     * straight away, as long as the mic is already allowed and a key is saved.
     */
    private fun listenIfAsked(intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_ASSIST &&
            action != Intent.ACTION_VOICE_COMMAND &&
            action != "android.speech.action.VOICE_SEARCH_HANDS_FREE"
        ) return
        val micAllowed = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        Diag.i("session: opened as assistant via $action (mic allowed=$micAllowed)")
        if (!micAllowed || !assistant.state.value.hasKey) return
        // Never listen on a locked phone: whoever holds it could use the assistant.
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (!keyguard.isKeyguardLocked) {
            assistant.start()
            return
        }
        Diag.i("session: phone locked, asking to unlock first")
        keyguard.requestDismissKeyguard(
            this,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() = assistant.start()
            },
        )
    }
}
