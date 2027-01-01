package app.shilex.android.assistant

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import app.shilex.android.control.ControlSession
import app.shilex.android.control.LockScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.shilex.android.Branding
import app.shilex.android.Diag
import app.shilex.android.MainActivity
import app.shilex.android.R
import app.shilex.android.data.Network
import app.shilex.android.data.Settings
import app.shilex.android.local.LocalTurn
import app.shilex.android.wake.WakeListener
import app.shilex.android.wake.WakePhrase
import app.shilex.android.wake.WakeEngine
import app.shilex.android.wake.WakeState

/**
 * Keeps JARVIS running while the user is in other apps, with the notification Android
 * requires. Two modes: a voice session (Gemini hears everything), or, between sessions,
 * the on-phone wake-word listener (nothing leaves the phone until the wake phrase).
 */
class VoiceService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var wake: WakeListener
    private var foreground = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    // Voice setup records with its own mic; the wake listener waits meanwhile.
    @Volatile private var setupActive = false

    override fun onCreate() {
        super.onCreate()
        wake = WakeListener(this, ::onWake)
        instance = this
        watchState()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                VoiceSession.get(this).stop("notification Stop")
                LocalTurn.get(this).stop()
            }
            ACTION_WAKE_OFF -> {
                Settings(this).apply {
                    wakeWord = false
                    handsFree = false
                }
                Diag.i("wake: turned off from the notification")
                releaseWakeLock()
                stopQuickly()
                return START_NOT_STICKY
            }
        }
        update(fromStartCommand = true)
        val active = VoiceSession.get(this).active || LocalTurn.get(this).active
        return if (active) START_STICKY else START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val active = VoiceSession.get(this).active || LocalTurn.get(this).active
        if (!active) {
            releaseWakeLock()
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        _wakeState.value = WakeState.Off
        wake.stop()
        releaseWakeLock()
        scope.cancel()
        if (instance === this) instance = null
        super.onDestroy()
    }

    /** Session running → stay foreground with wake lock until user stops; else stop cleanly. */
    fun update(fromStartCommand: Boolean = false) {
        if (setupActive) {
            wake.stop()
            if (fromStartCommand && !foreground) stopQuickly()
            return
        }
        val sessionUsesMic = VoiceSession.get(this).usesMic || LocalTurn.get(this).usesMic
        if (sessionUsesMic) {
            wake.stop()
            acquireWakeLock()
            if (!show(sessionNotification())) {
                releaseWakeLock()
                // Avoid leaving VoiceSession/LocalTurn stuck thinking the mic service is alive on OEM/Android 14+ blocks.
                runCatching { VoiceSession.get(this).stop("foreground service blocked") }
                runCatching { LocalTurn.get(this).stop() }
                stopSelf()
            }
            return
        }
        wake.stop()
        releaseWakeLock()
        if (foreground) runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }.also { foreground = false }
        if (fromStartCommand && !foreground) stopQuickly() else stopSelf()
    }

    /** Satisfies Android's startForegroundService() contract before stopping so the process isn't crashed. */
    private fun stopQuickly() {
        if (!foreground) {
            show(sessionNotification())
        }
        if (foreground) {
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        }
        foreground = false
        stopSelf()
    }

    private fun acquireWakeLock() {
        runCatching {
            val lock = wakeLock ?: getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jarvis:voice_session")
                .apply { setReferenceCounted(false) }
                .also { wakeLock = it }
            if (!lock.isHeld) lock.acquire()
        }
        runCatching {
            val wm = applicationContext.getSystemService(WifiManager::class.java) ?: return@runCatching
            @Suppress("DEPRECATION")
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            val lock = wifiLock ?: wm.createWifiLock(mode, "jarvis:voice_wifi")
                .apply { setReferenceCounted(false) }
                .also { wifiLock = it }
            if (!lock.isHeld) lock.acquire()
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            wakeLock?.takeIf { it.isHeld }?.release()
        }
        wakeLock = null
        runCatching {
            wifiLock?.takeIf { it.isHeld }?.release()
        }
        wifiLock = null
    }

    private fun onWake() {
        // The wake phrase is activation only, never identity. On a locked phone it either points to
        // the phone's own unlock (control/LockScreen) or, if the user chose, allows only what is safe
        // for anyone near the phone (control/LockedUse); the screen stays locked either way.
        if (getSystemService(KeyguardManager::class.java).isKeyguardLocked) {
            if (!Settings(this).lockScreenUse) {
                Diag.i("wake: phone locked")
                LockScreen.onWake(this)
                return
            }
            Diag.i("wake: phone locked, safe requests and confirmed calls only")
        } else {
            LockScreen.wakeDisplay(this)
            ControlSession.start(this) // the display stays awake until "Jarvis off" or the power button
        }
        if (Settings(this).localCommands && LocalTurn.get(this).start(fromWake = true)) return
        listeningTone()
        VoiceSession.get(this).start()
    }

    private fun watchState() {
        // A conversation that ends with a problem (connection lost, mic busy) says it aloud: a
        // user who can't see the screen would otherwise just hear silence.
        scope.launch {
            VoiceSession.get(this@VoiceService).state.map { it.problem }.distinctUntilChanged().collect { problem ->
                if (problem == null || problem == IDLE_PROBLEM) return@collect
                val offline = if (!Network.online(this@VoiceService)) " There's no internet." else ""
                LocalTurn.get(this@VoiceService).speak(problem + offline)
            }
        }
        scope.launch {
            var busySince = 0L
            wake.state.collect { state ->
                _wakeState.value = state
                if (foreground && !VoiceSession.get(this@VoiceService).active && !LocalTurn.get(this@VoiceService).active && !setupActive) {
                    if (wakeWordWanted(this@VoiceService)) show(wakeNotification(state))
                }
                // Heard, not just shown: a tone when the mic is taken, a word when it comes back.
                val now = android.os.SystemClock.elapsedRealtime()
                if (state == WakeState.MicBusy && busySince == 0L) {
                    busySince = now
                    if (!inCall()) micBusyTone()
                } else if (state == WakeState.Listening && busySince > 0L) {
                    if (now - busySince > MIC_BACK_NOTE_MS && !inCall()) LocalTurn.get(this@VoiceService).speak("Listening again. Say Hey Jarvis.")
                    busySince = 0L
                }
            }
        }
    }

    private fun inCall(): Boolean = getSystemService(AudioManager::class.java).mode.let {
        it == AudioManager.MODE_IN_CALL || it == AudioManager.MODE_IN_COMMUNICATION || it == AudioManager.MODE_RINGTONE
    }

    private fun show(notification: Notification): Boolean {
        if (!foreground) {
            val baseType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
            val preferredType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && cameraAllowed(this)) {
                baseType or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            } else {
                baseType
            }
            var ok = runCatching {
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, preferredType)
            }.onFailure { err ->
                Diag.w("service: startForeground failed (${err.javaClass.simpleName}: ${err.message})")
            }.isSuccess
            if (!ok && preferredType != baseType) {
                ok = runCatching {
                    ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, baseType)
                }.onFailure { err ->
                    Diag.w("service: fallback startForeground failed (${err.javaClass.simpleName}: ${err.message})")
                }.isSuccess
            }
            foreground = ok
            return ok
        }
        runCatching {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)
        }
        return true
    }

    private fun sessionNotification() = builder(CHANNEL)
        .setContentTitle("${Branding.ASSISTANT_NAME} is listening")
        .setContentText("Conversation continues across apps. Tap Stop to end.")
        .addAction(0, "Stop", action(ACTION_STOP, 1))
        .build()

    // Standby: Android requires a notification while the mic is on; this one stays silent,
    // folded at the bottom of the shade and out of the status bar.
    private fun wakeNotification(state: WakeState) = builder(STANDBY_CHANNEL)
        .setContentTitle(
            if (state == WakeState.MicBusy) "Microphone busy: another app is using it" else "Say \"${WakePhrase.PHRASE}\" to talk",
        )
        .setContentText(
            if (state == WakeState.MicBusy) {
                "${Branding.ASSISTANT_NAME} keeps trying and listens again once it's free."
            } else {
                "Heard on this phone only. Say \"${WakePhrase.PHRASE}, hands-free off\" or tap Turn off."
            },
        )
        .addAction(0, "Turn off", action(ACTION_WAKE_OFF, 2))
        .build()

    private fun builder(channel: String): NotificationCompat.Builder {
        runCatching {
            val manager = getSystemService(NotificationManager::class.java) ?: return@runCatching
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Listening", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Shown while ${Branding.ASSISTANT_NAME} can hear you."
                },
            )
            manager.createNotificationChannel(
                NotificationChannel(STANDBY_CHANNEL, "Waiting for the wake word", NotificationManager.IMPORTANCE_MIN).apply {
                    description = "Required by Android while the wake word is on. Silent and minimized."
                },
            )
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(open)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
    }

    private fun action(name: String, code: Int) = PendingIntent.getService(
        this, code, Intent(this, VoiceService::class.java).setAction(name), PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        /** The quiet-timeout note: the user stopped talking, so it isn't said aloud. */
        const val IDLE_PROBLEM = "Stopped listening after 3 quiet minutes."

        private val _wakeState = MutableStateFlow(WakeState.Off)
        /** What the wake listener is really doing now (not the setting): for truthful screens. */
        val wakeState: StateFlow<WakeState> = _wakeState.asStateFlow()
        private const val MIC_BACK_NOTE_MS = 5_000L
        private const val CHANNEL = "listening"
        private const val STANDBY_CHANNEL = "wake_standby"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_STOP = "app.shilex.android.STOP"
        private const val ACTION_WAKE_OFF = "app.shilex.android.WAKE_OFF"
        private const val MIC_HANDOVER_MS = 400L

        @Volatile private var instance: VoiceService? = null

        /** Wake word is disabled; VoiceService runs only for active user-started sessions. */
        fun wakeWordWanted(context: Context): Boolean = false

        /**
         * Starts the service, or updates it if it's already running. A fresh start must
         * happen while the app is on screen (Android blocks starting a mic service from the
         * background); a running service can switch modes at any time.
         */
        fun start(context: Context) {
            instance?.let {
                it.update()
                return
            }
            // Hands-free is on but the microphone permission was taken away: say so, once per run,
            // rather than leaving a user who can't see the screen in silence.
            if (Settings(context).handsFree && !micAllowed(context) && !micNoticeGiven) {
                micNoticeGiven = true
                Diag.w("service: hands-free on, microphone permission missing")
                LocalTurn.get(context).speak("Hands-free can't listen: the microphone permission is off. A caregiver needs to allow it for ${Branding.ASSISTANT_NAME}.")
            }
            if (micAllowed(context)) micNoticeGiven = false
            // Nothing using the mic; starting would show an unnecessary mic foreground notification.
            if (!VoiceSession.get(context).usesMic && !LocalTurn.get(context).usesMic && !wakeWordWanted(context)) return
            runCatching { ContextCompat.startForegroundService(context, Intent(context, VoiceService::class.java)) }
                .onFailure { Diag.w("service: could not start (${it.javaClass.simpleName})") }
        }

        /** A short beep that says "listening now" (after other audio has been paused). */
        fun listeningTone() = tone(ToneGenerator.TONE_PROP_BEEP2, 180)

        /** A short low blip that says "stopped listening, nothing heard" (no words over a video). */
        fun stoppedTone() = tone(ToneGenerator.TONE_PROP_NACK, 120)

        /** A low double tone: another app took the microphone, so "Hey Jarvis" can't be heard now. */
        fun micBusyTone() = tone(ToneGenerator.TONE_SUP_ERROR, 300)

        /** A short soft tone: the request is understood and is being worked on (Gemini is slower). */
        fun workingTone() = tone(ToneGenerator.TONE_PROP_PROMPT, 60)

        /** A subtle low double-chime when internet is missing or too weak for Gemini. */
        fun networkIssueTone(
            context: Context,
            quality: app.shilex.android.data.NetworkQuality,
            fromUserAction: Boolean = false,
            communicationOutput: Boolean = false,
        ) {
            app.shilex.android.audio.NetworkCue.notifyIfDue(
                context = context,
                quality = quality,
                fromUserAction = fromUserAction,
                communicationOutput = communicationOutput,
            )
        }

        private fun micAllowed(context: Context) =
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

        private fun cameraAllowed(context: Context) =
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

        @Volatile private var micNoticeGiven = false

        /**
         * Beep loudness on ToneGenerator's 0-100 scale (0.5 dB a step): 39 is 30% of the old 60,
         * to match JARVIS's quieter voice ([app.shilex.android.audio.VoiceVolume]).
         */
        private const val TONE_LEVEL = 39

        private fun tone(type: Int, ms: Int) {
            runCatching {
                val tone = ToneGenerator(AudioManager.STREAM_MUSIC, TONE_LEVEL)
                tone.startTone(type, ms)
                Handler(Looper.getMainLooper()).postDelayed({ tone.release() }, ms + 250L)
            }
        }

        /** Pauses (or resumes) the wake listener while voice setup uses the mic. */
        fun voiceSetup(active: Boolean) {
            instance?.let {
                it.setupActive = active
                it.update()
            }
        }

        /** The session ended: go back to waiting for the wake word, or stop. */
        fun stop(context: Context) {
            instance?.update()
        }
    }
}
