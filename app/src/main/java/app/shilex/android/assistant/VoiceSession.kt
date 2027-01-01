package app.shilex.android.assistant

import android.app.Application
import android.content.Context
import android.os.SystemClock
import app.shilex.android.Branding
import app.shilex.android.BuildConfig
import app.shilex.android.Diag
import app.shilex.android.audio.LiveSpeechGate
import app.shilex.android.audio.MicRecorder
import app.shilex.android.audio.TalkOver
import app.shilex.android.audio.WaveStop
import app.shilex.android.audio.MusicPause
import app.shilex.android.control.ControlService
import app.shilex.android.control.LockedUse
import app.shilex.android.control.ScreenShare
import app.shilex.android.control.ScreenShareIntent
import app.shilex.android.audio.Speaker
import app.shilex.android.audio.SpeechExpressionBus
import app.shilex.android.audio.VOICE_LEVEL
import app.shilex.android.audio.headphonesConnected
import app.shilex.android.audio.pcmLevel
import app.shilex.android.bed.BedLanguage
import app.shilex.android.bed.BedLessonGenerator
import app.shilex.android.bed.BedLessonPlan
import app.shilex.android.bed.BedNavigator
import app.shilex.android.bed.BedRequest
import app.shilex.android.bed.BedStore
import app.shilex.android.bed.BedTab
import app.shilex.android.bugbounty.BugBountyStore
import app.shilex.android.camera.LiveCameraStream
import app.shilex.android.data.AssistantCategory
import app.shilex.android.data.KeyCheckResult
import app.shilex.android.data.KeyVault
import app.shilex.android.data.LiveModels
import app.shilex.android.data.Network
import app.shilex.android.data.NetworkQuality
import app.shilex.android.data.Settings
import app.shilex.android.data.UsageStats
import app.shilex.android.data.checkGeminiKey
import app.shilex.android.live.LiveClient
import app.shilex.android.live.LiveEvent
import app.shilex.android.learn.Habits
import app.shilex.android.live.LiveProtocol
import app.shilex.android.live.NoteDeduplicator
import app.shilex.android.local.LocalTurn
import app.shilex.android.media.AttachmentKind
import app.shilex.android.media.ChatAttachment
import app.shilex.android.media.ChatAttachmentAnalyzer
import app.shilex.android.memory.ChatMemory
import app.shilex.android.memory.ConversationMemoryRules
import app.shilex.android.memory.MemoryStore
import app.shilex.android.notify.BusyCallManager
import app.shilex.android.notify.CallAudioBridge
import app.shilex.android.orb.FloatingOrb
import app.shilex.android.speaker.RecognitionStatus
import app.shilex.android.speaker.SpeakerContextBuilder
import app.shilex.android.speaker.SpeakerMatchResult
import app.shilex.android.speaker.SpeakerMemoryScope
import app.shilex.android.speaker.SpeakerRecognitionCoordinator
import app.shilex.android.speaker.UtteranceQuality
import app.shilex.android.task.TaskTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

enum class Phase { Off, Connecting, Listening, Speaking }

data class UiState(
    val hasKey: Boolean,
    val phase: Phase = Phase.Off,
    val lines: List<Line> = emptyList(),
    val problem: String? = null,
    /** A permission a tool needs; the screen asks for it, then calls permissionAnswered. */
    val permissionNeeded: String? = null,
    /** True while the microphone is actively capturing voice for this session (false during typed chat). */
    val micActive: Boolean = false,
    /** Live network reachability/quality for Gemini and web features. */
    val networkQuality: NetworkQuality = NetworkQuality.Good,
    /** True while uploaded chat photos/videos/documents are being analyzed by Gemini. */
    val attachmentBusy: Boolean = false,
    /** Non-null when an uploaded attachment could not be processed or sent. */
    val attachmentError: String? = null,
    /** Latest Google Search grounding source titles returned during Gemini Live speech. */
    val groundingTitles: List<String> = emptyList(),
    /** Latest token usage reported by Gemini Live for the active turn/session. */
    val lastTotalTokens: Int = 0,
)

/**
 * Voice session: mic → Gemini Live → speaker, with seamless reconnects and continuous background
 * operation via [VoiceService] until the user explicitly stops it. Typed chat turns run without
 * opening the microphone while still delivering both text and spoken voice replies.
 */
class VoiceSession private constructor(private val app: Application) : LiveClient.Listener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val vault = KeyVault(app)
    private val settings = Settings(app)
    private val http = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .connectionPool(ConnectionPool(4, 2, TimeUnit.MINUTES))
        .build()
    // WebSockets disable OkHttp's idle readTimeout (default 10s killed quiet sessions before pings!).
    // 18s pingInterval tolerates brief mobile/4G/5G latency spikes while still catching dead links.
    private val liveHttp = http.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .pingInterval(18, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()
    private val client = LiveClient(liveHttp)
    private val speaker = Speaker()
    private val mic = MicRecorder(
        context = app,
        onChunk = ::onMicChunk,
        onCallSilencedChanged = { silenced ->
            if (busyCallActive) {
                BusyCallManager.onAudioCaptureSilenced(app, silenced)
            }
        },
        onBluetoothMicChanged = { btActive ->
            val activeBt = btActive && !busyCallActive
            speaker.communicationOutput = activeBt
            speechGate.setBluetoothMode(activeBt)
        },
    )
    private val wave = WaveStop(app) { interrupt("a wave") }
    private val talkOver = TalkOver(speaker)
    private val speechGate = LiveSpeechGate()
    private val transcript = Transcript()
    private val memory = MemoryStore(app)
    private val speakerRecognition = SpeakerRecognitionCoordinator.get(app)
    private val screenShare = ScreenShare(
        context = app,
        scope = scope,
        isSessionReady = { wanted && socketReady && !busyCallActive },
        onFrame = { jpeg -> client.sendVideo(jpeg) },
    )
    private val liveCameraStream = LiveCameraStream(
        context = app,
        scope = scope,
        isSessionReady = { wanted && socketReady && !busyCallActive },
        onFrame = { jpeg -> client.sendVideo(jpeg) },
    )
    private val speakerNoteDeduplicator = NoteDeduplicator(SPEAKER_NOTE_DEDUP_MS)
    private val screenShareNoteDeduplicator = NoteDeduplicator(SCREEN_SHARE_NOTE_DEDUP_MS)
    private val tools = ToolRunner(
        app,
        http,
        scope,
        answer = { client.send(LiveProtocol.toolResponseMessage(it)) },
        askPermission = { permission -> _state.update { it.copy(permissionNeeded = permission) } },
        onScreen = { screenVisible },
        note = { if (wanted) client.send(LiveProtocol.appNoteMessage(it, expectReply = true)) },
        endSoon = ::endAfterReply,
        onScreenShare = { enabled -> if (enabled) screenShare.start() else screenShare.stop() },
        onLiveCameraShare = { enabled, lens ->
            if (enabled) liveCameraStream.start(lens) else liveCameraStream.stop()
        },
        onLiveFrame = { jpeg -> if (wanted && socketReady && !busyCallActive) client.sendVideo(jpeg) },
    )
    private val musicPause = MusicPause(app)

    /** Set by MainActivity; apps can only be opened directly while JARVIS is on screen. */
    @Volatile var screenVisible = false

    private val _state = MutableStateFlow(
        UiState(
            hasKey = vault.read(KeyVault.GEMINI_KEY) != null,
            networkQuality = Network.assess(app).quality,
        ),
    )
    val state: StateFlow<UiState> = _state.asStateFlow()

    val activeSpeaker: StateFlow<SpeakerMatchResult?> = speakerRecognition.activeMatch

    init {
        speaker.onRoutedDeviceChanged = { devType ->
            if (busyCallActive) {
                BusyCallManager.onSpeakerTrackRouted(app, devType)
            }
        }
        speaker.onAudioBatchPlayed = { pcm, sampleRate ->
            SpeechExpressionBus.onGeminiPcmPlayed(pcm, sampleRate)
        }
        speaker.onAudioFlushed = {
            SpeechExpressionBus.onInterrupted()
        }
        BusyCallManager.hydrate(app)
        if (speakerRecognition.isEnabled()) {
            speakerRecognition.refreshIdleStatus()
        }
        val savedLines = runCatching { memory.recentTranscript() }.getOrDefault(emptyList())
        if (savedLines.isNotEmpty()) {
            val profileNames = if (speakerRecognition.isEnabled()) {
                speakerRecognition.profiles.value.associate { it.id to it.displayName }
            } else {
                emptyMap()
            }
            savedLines.forEach { saved ->
                val label = saved.speakerId.takeIf { it.isNotEmpty() }?.let { profileNames[it] }
                if (saved.text.isNotBlank()) {
                    transcript.add(
                        fromUser = saved.fromUser,
                        piece = saved.text,
                        speakerId = saved.speakerId.ifEmpty { null },
                        speakerLabel = label,
                    )
                }
                if (saved.commands.isNotEmpty()) {
                    transcript.attachCommands(saved.commands)
                }
                transcript.endTurn()
            }
            _state.update { it.copy(lines = transcript.snapshot()) }
        }
    }

    private val _level = MutableStateFlow(0f)

    /** Loudness of the user's voice or the reply, 0..1, so the orb can move with it. */
    val level: StateFlow<Float> = _level.asStateFlow()

    @Volatile private var wanted = false; @Volatile private var startedAt = 0L
    @Volatile private var micWanted = false
    @Volatile private var socketReady = false
    @Volatile private var musicAsked = false // a tool started music: don't pause it again
    @Volatile private var pendingText: String? = null

    /** True from start() until stop(). */
    val active: Boolean get() = wanted

    /** True only when this session is using the microphone (false during pure typing chat). */
    val usesMic: Boolean get() = wanted && micWanted

    /** True while Busy Call AI speakerphone mode is actively handling a call. */
    val isBusyCallActive: Boolean get() = busyCallActive

    @Volatile private var resumeHandle: String? = null
    @Volatile private var attemptedResumeHandle: String? = null
    @Volatile private var attemptedModel: String? = null
    @Volatile private var modelFallbackTried = false
    @Volatile private var enhancedSetupFallback = false
    @Volatile private var enhancedSetupModel: String? = null
    @Volatile private var enhancedSetupUsed = false
    @Volatile private var droppingReply = false
    @Volatile private var interruptedByVoice = false
    @Volatile private var droppedAtMs = 0L
    @Volatile private var lastActivity = 0L
    @Volatile private var inActiveCall = false
    @Volatile private var busyCallActive = false
    @Volatile private var busyCallInstruction: String? = null
    @Volatile private var busyRecentUserText = ""
    @Volatile private var busyOwnerMatchStreak = 0
    @Volatile private var waitingForReconnectNet = false
    @Volatile private var networkUnwatch: (() -> Unit)? = null
    private var retries = 0
    private var readyAtMs = 0L
    private var connectJob: Job? = null
    private var slowConnectJob: Job? = null
    private var setupTimeoutJob: Job? = null
    private var modelRefreshJob: Job? = null
    private var reconnectJob: Job? = null
    private var offlineGraceJob: Job? = null
    private var micRetryJob: Job? = null
    private var personaReconnectJob: Job? = null

    // Holds opening speech spoken while the WebSocket finishes SetupComplete so it isn't lost
    // or sent prematurely before Gemini is ready.
    private val preRollLock = Any()
    private val preRoll = ArrayDeque<ByteArray>()
    private var preRollHasSpeech = false

    // Timings for the diagnostic log (never the words themselves).
    private var connectAt = 0L
    @Volatile private var heardUser = false; @Volatile private var replyStarted = false
    @Volatile private var voiceAt = 0L; @Volatile private var mutedChunks = 0; @Volatile private var loudest = 0

    suspend fun saveKey(key: String): String? {
        val trimmed = key.trim()
        if (trimmed.isEmpty()) return "Paste your Gemini key first."
        return when (val result = checkGeminiKey(http, trimmed)) {
            KeyCheckResult.Ok -> {
                vault.write(KeyVault.GEMINI_KEY, trimmed)
                _state.update { it.copy(hasKey = true, problem = null) }
                null
            }
            is KeyCheckResult.Problem -> result.message
        }
    }

    fun forgetKey() {
        stop("key removed")
        vault.remove(KeyVault.GEMINI_KEY)
        _state.update { it.copy(hasKey = false) }
    }

    /**
     * Starts or continues a Gemini session.
     * When [useMic] is false (typing chat), the microphone is never opened and stays off if already
     * running, while Gemini still streams back both text and spoken voice replies.
     */
    fun start(firstText: String? = null, recordUser: Boolean = true, useMic: Boolean = true) {
        if (firstText != null && recordUser) {
            SpeechExpressionBus.onUserText(firstText)
            recordChatLine(fromUser = true, text = firstText)
        }
        val net = Network.assess(app)
        _state.update { it.copy(networkQuality = net.quality) }
        speaker.lowNetworkMode = net.quality == NetworkQuality.Poor
        if (net.isPoorOrOffline) {
            VoiceService.networkIssueTone(
                app,
                net.quality,
                fromUserAction = true,
                communicationOutput = speaker.communicationOutput,
            )
        }
        if (!wanted && net.isOffline && !useMic && firstText != null) {
            recordChatLine(fromUser = false, text = Network.OFFLINE_REPLY)
            LocalTurn.get(app).speak(Network.OFFLINE_REPLY)
            return
        }
        // Typed or followed-up during an existing session (Home, Assist, or floating orb).
        if (wanted && firstText != null) {
            if (net.isOffline) {
                recordChatLine(fromUser = false, text = Network.OFFLINE_REPLY)
                LocalTurn.get(app).speak(Network.OFFLINE_REPLY)
                return
            }
            if (_state.value.phase == Phase.Speaking || speaker.isAudible()) {
                interrupt("typed follow-up", expectNewReply = true)
            }
            setMicMode(useMic)
            tools.userSpoke(firstText)
            maybeToggleScreenShare(firstText, announce = false)
            if (!socketReady || _state.value.phase == Phase.Connecting) {
                pendingText = firstText
            } else if (!client.send(LiveProtocol.userTextMessage(firstText))) {
                // Socket dropped mid-send: preserve the typed message for immediate delivery after reconnect.
                pendingText = firstText
                if (wanted) {
                    socketReady = false
                    client.cancel()
                    connect()
                }
            }
            return
        }
        pendingText = firstText
        // Stop any local speech turn first so nothing else holds the microphone.
        if (LocalTurn.get(app).active) LocalTurn.get(app).stop()
        if (useMic) musicPause.pause()
        if (wanted) {
            // Switching an existing text-chat session into voice mode when the user taps the mic.
            if (useMic && !micWanted) setMicMode(true)
            return
        }
        wanted = true
        micWanted = useMic
        socketReady = false
        waitingForReconnectNet = false
        retries = 0
        resumeHandle = null
        attemptedResumeHandle = null
        attemptedModel = null
        modelFallbackTried = false
        clearPreRoll()
        speechGate.reset(resetFloor = true)
        reconnectJob?.cancel()
        setupTimeoutJob?.cancel()
        micRetryJob?.cancel()
        resetTurnLog()
        speakerRecognition.resetSession()
        musicAsked = false
        startNetworkWatch()
        Diag.i("session: start (useMic=$useMic, net=${net.quality}, headphones=${headphonesConnected(app)})")
        talkOver.reset(newConversation = true)
        _state.update { it.copy(micActive = useMic, networkQuality = net.quality) }
        if (useMic) {
            // Keep the microphone foreground service alive only when the mic is actually used.
            VoiceService.start(app)
        } else {
            VoiceService.stop(app)
        }
        FloatingOrb.sync(app)
        ControlService.instance?.overlay?.stopped = false
        lastActivity = SystemClock.elapsedRealtime()
        startedAt = lastActivity
        connect()
        if (useMic) ensureMicStarted()
    }

    private fun setMicMode(enable: Boolean) {
        if (micWanted == enable && (!enable || mic.active)) return
        micWanted = enable
        _state.update { it.copy(micActive = enable) }
        if (enable) {
            speechGate.reset()
            musicPause.pause()
            VoiceService.start(app)
            ensureMicStarted()
        } else {
            micRetryJob?.cancel()
            micRetryJob = null
            if (socketReady) client.sendAudioStreamEnd()
            mic.stop()
            clearPreRoll()
            speaker.communicationOutput = false
            speechGate.setBluetoothMode(false)
            speechGate.reset()
            VoiceService.stop(app)
        }
    }

    /**
     * Connects or switches Gemini Live into speakerphone Busy Call mode to speak directly
     * to an incoming caller on the user's behalf.
     */
    fun startBusyCall(
        callerName: String,
        userName: String,
        busyReason: String,
        assistantName: String,
        assistantCategory: AssistantCategory,
        aecSafeMode: Boolean = false,
    ) {
        if (LocalTurn.get(app).active) LocalTurn.get(app).stop()
        busyCallInstruction = Instructions.buildBusyCall(
            replyLanguage = settings.replyLanguage,
            now = java.time.ZonedDateTime.now(),
            userName = userName,
            callerName = callerName,
            busyReason = busyReason,
            assistantName = assistantName,
            assistantCategory = assistantCategory,
        )
        busyCallActive = true
        busyRecentUserText = ""
        busyOwnerMatchStreak = 0
        speaker.preferredCallDevice = CallAudioBridge.findBuiltInSpeaker(app)
        speaker.aecSafeVolume = aecSafeMode
        speaker.communicationOutput = false
        speaker.callOutputBoost = true
        speechGate.setBluetoothMode(false)
        val owner = userName.trim().ifEmpty { "माझे मालक / युझर" }
        val cleanReason = busyReason.trim().let {
            if (it.isEmpty() || it.equals("abhi busy hain", ignoreCase = true)) "सध्या जरा कामात आहेत" else it
        }
        pendingText = "[Call connected on speakerphone. Greet $callerName right now in natural, warm, respectful Deshi/Gavthi Marathi (ग्रामीण/देशी मराठी बोली). Tell them $owner $cleanReason, and ask who is calling or what message to pass on. If the caller replies in any other language (Hindi, Hinglish, English, Gujarati, etc.), automatically switch to match their language.]"
        if (wanted) {
            Diag.i("session: switching to busy-call mode ($callerName)")
            speaker.flush()
            micWanted = true
            _state.update { it.copy(micActive = true) }
            VoiceService.start(app)
            resumeHandle = null
            socketReady = false
            client.close()
            connect()
            ensureMicStarted()
            return
        }
        wanted = true
        micWanted = true
        socketReady = false
        retries = 0
        resumeHandle = null
        clearPreRoll()
        reconnectJob?.cancel()
        micRetryJob?.cancel()
        resetTurnLog()
        musicAsked = false
        Diag.i("session: start busy-call ($callerName)")
        talkOver.reset(newConversation = true)
        _state.update { it.copy(micActive = true) }
        VoiceService.start(app)
        FloatingOrb.sync(app)
        ControlService.instance?.overlay?.stopped = false
        lastActivity = SystemClock.elapsedRealtime()
        startedAt = lastActivity
        connect()
        ensureMicStarted()
    }

    /** Exits Busy Call mode and restores standard speaker attributes. */
    fun finishBusyCall(stopSession: Boolean = true) {
        val wasBusy = busyCallActive
        busyCallActive = false
        busyCallInstruction = null
        busyRecentUserText = ""
        busyOwnerMatchStreak = 0
        speaker.callOutputBoost = false
        speaker.aecSafeVolume = false
        speaker.preferredCallDevice = null
        if (stopSession && wasBusy && wanted) {
            stop("busy call ended")
        }
    }

    /**
     * Immediately exits caller persona and reconnects Gemini Live with normal owner instructions
     * so JARVIS talks to the phone owner instead of treating them as a caller.
     */
    fun exitBusyCallToOwner(noteForOwner: String) {
        if (!busyCallActive && !wanted) return
        val wasBusy = busyCallActive
        busyCallActive = false
        busyCallInstruction = null
        busyRecentUserText = ""
        busyOwnerMatchStreak = 0
        speaker.callOutputBoost = false
        speaker.aecSafeVolume = false
        speaker.preferredCallDevice = null
        if (!wasBusy) return
        Diag.w("session: exiting busy-call mode back to owner")
        speaker.flush()
        speechGate.reset()
        transcript.endTurn()
        if (!wanted) return
        pendingText = "[Note from the app, not the user: $noteForOwner]"
        resumeHandle = null
        socketReady = false
        client.close()
        connect()
        ensureMicStarted()
    }

    /** True while Gemini speech is actively playing out of the speaker. */
    fun isSpeakerAudible(): Boolean = speaker.isAudible(0)

    /** Ends the session; [reason] goes to the diagnostic log. */
    fun stop(reason: String) {
        if (wanted) Diag.i("session: stop ($reason)")
        // One Gemini conversation in which the user was heard counts as one task (opt-in usage counts).
        if (wanted && lastActivity > startedAt) UsageStats.geminiDone(app, reason, SystemClock.elapsedRealtime() - startedAt)
        wanted = false
        micWanted = false
        socketReady = false
        busyCallActive = false
        busyCallInstruction = null
        busyRecentUserText = ""
        busyOwnerMatchStreak = 0
        speaker.callOutputBoost = false
        speaker.communicationOutput = false
        speaker.aecSafeVolume = false
        speaker.preferredCallDevice = null
        clearPreRoll()
        speechGate.setBluetoothMode(false)
        speechGate.reset(resetFloor = true)
        waitingForReconnectNet = false
        attemptedResumeHandle = null
        attemptedModel = null
        modelFallbackTried = false
        stopNetworkWatch()
        connectJob?.cancel()
        connectJob = null
        slowConnectJob?.cancel()
        slowConnectJob = null
        setupTimeoutJob?.cancel()
        setupTimeoutJob = null
        modelRefreshJob?.cancel()
        modelRefreshJob = null
        reconnectJob?.cancel()
        reconnectJob = null
        offlineGraceJob?.cancel()
        offlineGraceJob = null
        readyAtMs = 0L
        micRetryJob?.cancel()
        micRetryJob = null
        personaReconnectJob?.cancel()
        personaReconnectJob = null
        wave.watch(false)
        screenShare.stop()
        liveCameraStream.stop()
        FloatingOrb.sync(app)
        musicPause.resume()
        tools.reset()
        ControlService.instance?.overlay?.cancelPending()
        mic.stop()
        client.close()
        speaker.flush()
        speaker.lowNetworkMode = false
        transcript.endTurn()
        persistConversationMemory()
        speakerRecognition.resetSession()
        VoiceService.stop(app)
        SpeechExpressionBus.onSessionIdle()
        _state.update {
            it.copy(
                phase = Phase.Off,
                micActive = false,
                networkQuality = Network.assess(app).quality,
            )
        }
        _level.value = 0f
    }

    private fun loudness(level: Int) = (level / LOUD_LEVEL).coerceIn(0f, 1f)

    /** Starts or stops live screen sharing when the user speaks or types a matching request. */
    private fun maybeToggleScreenShare(text: String, announce: Boolean) {
        if (!BuildConfig.AI_SCREEN_CONTROL || busyCallActive) return
        val outcome = when {
            ScreenShareIntent.matchesStop(text) -> screenShare.stop()
            ScreenShareIntent.matchesStart(text) -> screenShare.start()
            else -> return
        }
        if (announce && wanted && socketReady && outcome.code != "not_sharing" && outcome.code != "already_sharing") {
            val statusNote = "Live screen share status: ${outcome.message}"
            if (screenShareNoteDeduplicator.shouldSend(statusNote, SystemClock.elapsedRealtime())) {
                client.send(LiveProtocol.appNoteMessage(statusNote, expectReply = false))
            }
        }
    }

    /** Keep listening even after music starts; the user decides when to stop JARVIS. */
    private fun endAfterReply() {
        musicAsked = true
    }

    /** Cuts off the current spoken reply immediately (by tap, wave, voice barge-in, or new typed message). */
    fun interrupt(how: String = "tap", expectNewReply: Boolean = false) {
        if (_state.value.phase != Phase.Speaking && !speaker.isAudible()) return
        Diag.i("reply: stopped by $how")
        wave.watch(false)
        droppingReply = true
        interruptedByVoice = expectNewReply
        droppedAtMs = SystemClock.elapsedRealtime()
        replyStarted = false
        speaker.flush()
        transcript.endTurn()
        SpeechExpressionBus.onInterrupted()
        _state.update { it.copy(phase = Phase.Listening) }
    }

    /** Flushes any current spoken output immediately (e.g. when answering a phone call). */
    fun silenceOutput() {
        wave.watch(false)
        speaker.flush()
        if (wanted && _state.value.phase == Phase.Speaking) {
            _state.update { it.copy(phase = Phase.Listening) }
        }
    }

    /** Pauses sending mic audio while the user is actively talking on a phone call (unless JARVIS is handling it). */
    fun setInActiveCall(inCall: Boolean) {
        inActiveCall = inCall
        if (inCall && !busyCallActive) silenceOutput()
    }

    /** Injects a proactive real-time note into the active Gemini session; returns false if socket isn't ready. */
    fun notifyIncoming(noteText: String): Boolean {
        if (!wanted || !socketReady || inActiveCall) return false
        client.send(LiveProtocol.appNoteMessage(noteText, expectReply = true))
        return true
    }

    /** Updates an already-running Gemini session right away when the user changes their saved name. */
    fun notifyUserNameChanged(name: String) {
        if (!wanted || !socketReady) return
        val note = if (name.isBlank()) {
            "The user cleared their saved name in Settings. Do not use the previous name anymore."
        } else {
            "The user updated their saved name in Settings to \"$name\". Recognize and address them as $name from now on."
        }
        client.send(LiveProtocol.appNoteMessage(note))
    }

    /** Notifies an active Gemini session immediately when developer password verification is unlocked or locked. */
    fun notifyDeveloperStatusChanged(verified: Boolean) {
        if (!wanted || !socketReady) return
        val note = if (verified) {
            "The user just verified the developer password in Settings. Recognize this user as your real developer/creator (${Branding.SOCIAL_NAME} / ${Branding.DEVELOPER_NAME}, nickname ${Branding.DEVELOPER_NICKNAME}) from now on and address them accordingly."
        } else {
            "Developer verification was turned off in Settings. Treat the user as a regular user from now on."
        }
        client.send(LiveProtocol.appNoteMessage(note))
    }

    /** Applies updated assistant category, name, voice, or personality to an active Gemini session. */
    fun notifyPersonaChanged(
        category: AssistantCategory,
        name: String,
        voice: String,
        voiceChanged: Boolean,
        personalityMode: app.shilex.android.data.PersonalityMode? = null,
        fromTool: Boolean = false,
    ) {
        if (!wanted) return
        if (voiceChanged) {
            personaReconnectJob?.cancel()
            val delayMs = if (fromTool) 1_600L else 0L
            personaReconnectJob = scope.launch {
                if (delayMs > 0L) delay(delayMs)
                if (!wanted) return@launch
                Diag.i("session: reconnecting to apply new voice $voice (${category.label}, name=$name)")
                resumeHandle = null
                socketReady = false
                client.close()
                connect()
            }
            return
        }
        val sendUpdate = {
            if (wanted && socketReady) {
                val grammar = if (category == AssistantCategory.Female) {
                    "feminine Hindi/English/Marathi grammar (e.g. kar rahi hoon, boltey)"
                } else {
                    "masculine Hindi/English/Marathi grammar (e.g. kar raha hoon, boltoy)"
                }
                val moodLine = personalityMode?.let {
                    " Personality mode is now ${it.label}: ${it.summary}"
                }.orEmpty()
                client.send(
                    LiveProtocol.appNoteMessage(
                        "The user updated your settings: your name is now \"$name\", your persona category is ${category.label}, and your voice is $voice. " +
                            "Adopt this identity right away and use $grammar.$moodLine",
                    ),
                )
            }
        }
        if (fromTool) {
            scope.launch {
                delay(350L)
                sendUpdate()
            }
        } else {
            sendUpdate()
        }
    }

    /** Updates an already-running Gemini session immediately when personality/attitude mode changes. */
    fun notifyPersonalityChanged(mode: app.shilex.android.data.PersonalityMode, fromTool: Boolean = false) {
        if (!wanted || !socketReady) return
        val sendUpdate = {
            if (wanted && socketReady) {
                client.send(
                    LiveProtocol.appNoteMessage(
                        "The user changed your personality mode to ${mode.label}: ${mode.summary} " +
                            "Adapt your conversational attitude right away while keeping all core safety boundaries intact.",
                    ),
                )
            }
        }
        if (fromTool) {
            scope.launch {
                delay(350L)
                sendUpdate()
            }
        } else {
            sendUpdate()
        }
    }

    /** Updates an already-running Gemini session immediately when reply language is changed by voice or in Settings. */
    fun notifyLanguageChanged(language: String) {
        if (!wanted || !socketReady) return
        val normalized = Languages.normalize(language)
        client.send(
            LiveProtocol.appNoteMessage(
                "The user updated your reply language setting to ${Languages.label(normalized)}. " +
                    Languages.replyInstruction(normalized),
            ),
        )
    }

    /** Appends a complete chat message (typed user input or local reply) to the visible conversation. */
    fun recordChatLine(fromUser: Boolean, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        lastActivity = SystemClock.elapsedRealtime()
        val tag = activeSpeakerTag(fromUser)
        transcript.endTurn()
        val updated = transcript.add(fromUser = fromUser, clean, speakerId = tag.first, speakerLabel = tag.second)
        transcript.endTurn()
        _state.update { it.copy(lines = updated) }
        if (!busyCallActive && canSaveSpeakerMemory(tag.first)) {
            runCatching {
                memory.addChatHighlight(clean, fromUser = fromUser, speakerId = tag.first.orEmpty())
                saveTranscriptSnapshot(updated)
            }
        } else if (!busyCallActive) {
            runCatching { saveTranscriptSnapshot(updated) }
        }
    }

    /** Attaches exact standalone commands to the current/next assistant chat turn (outside normal chat prose). */
    fun recordChatCommands(commands: List<String>) {
        if (commands.isEmpty()) return
        lastActivity = SystemClock.elapsedRealtime()
        val updated = transcript.attachCommands(commands)
        _state.update { it.copy(lines = updated) }
        if (!busyCallActive) {
            runCatching { saveTranscriptSnapshot(updated) }
        }
    }

    /** Clears the visible conversation lines from the Home screen. */
    fun clearChat() {
        transcript.clear()
        runCatching { memory.clearRecentTranscript() }
        _state.update { it.copy(lines = emptyList(), attachmentError = null) }
    }

    fun clearAttachmentError() {
        _state.update { it.copy(attachmentError = null) }
    }

    /**
     * Analyzes user-uploaded photos, videos, and/or documents via Gemini using the existing
     * API key and OkHttpClient, logs the user turn + reply in chat, shares photo context with
     * any active Gemini Live session, and reads the answer aloud when voice isn't already live.
     */
    fun sendAttachments(attachments: List<ChatAttachment>, userText: String) {
        if (attachments.isEmpty()) return
        val cleanText = userText.trim()
        val label = ChatAttachment.formatChatLabel(attachments, cleanText)
        if (cleanText.isNotEmpty()) SpeechExpressionBus.onUserText(cleanText)
        recordChatLine(fromUser = true, text = label)
        _state.update { it.copy(attachmentBusy = true, attachmentError = null) }

        val net = Network.assess(app)
        if (net.isOffline) {
            _state.update { it.copy(attachmentBusy = false, attachmentError = Network.OFFLINE_REPLY) }
            recordChatLine(fromUser = false, text = Network.OFFLINE_REPLY)
            LocalTurn.get(app).speak(Network.OFFLINE_REPLY)
            return
        }
        val apiKey = vault.read(KeyVault.GEMINI_KEY).orEmpty()
        if (apiKey.isBlank()) {
            val msg = "Add your Gemini API key in Settings first to show files to ${settings.assistantName}."
            _state.update { it.copy(attachmentBusy = false, attachmentError = msg) }
            recordChatLine(fromUser = false, text = msg)
            return
        }

        val recentContext = transcript.snapshot().takeLast(6).joinToString("\n") { line ->
            val who = if (line.fromUser) "User" else settings.assistantName
            "$who: ${line.text.take(180)}"
        }

        val lessonPageImages = buildList {
            attachments.forEach { item ->
                when {
                    item.kind == AttachmentKind.Photo && item.localPath.isNotBlank() -> {
                        val bytes = runCatching { java.io.File(item.localPath).readBytes() }.getOrNull()
                        if (bytes != null && bytes.isNotEmpty()) {
                            add(
                                BedLessonGenerator.BedInputImage(
                                    bytes = bytes,
                                    mimeType = item.mimeType.ifBlank { "image/jpeg" },
                                    label = "Textbook Page ${size + 1}",
                                ),
                            )
                        }
                    }
                    item.kind == AttachmentKind.Document &&
                        ChatAttachment.isPdf(item.mimeType, item.displayName) &&
                        item.framePaths.isNotEmpty() -> {
                        item.framePaths.forEach { pagePath ->
                            val bytes = runCatching { java.io.File(pagePath).readBytes() }.getOrNull()
                            if (bytes != null && bytes.isNotEmpty()) {
                                add(
                                    BedLessonGenerator.BedInputImage(
                                        bytes = bytes,
                                        mimeType = "image/jpeg",
                                        label = "Textbook PDF Page ${size + 1}",
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }
        if (lessonPageImages.isNotEmpty() && BedLessonPlan.isLessonPlanRequest(cleanText)) {
            scope.launch {
                val reqLang = BedLanguage.detect(cleanText)
                val req = BedRequest(
                    className = "",
                    subject = "",
                    topic = "",
                    language = reqLang,
                    additionalInstructions = cleanText,
                    hasTextbookImages = true,
                )
                val bedStore = BedStore.get(app)
                BedNavigator.openDashboard(BedTab.LessonPlan)
                bedStore.setGenerating(true, "Reading ${lessonPageImages.size} textbook page(s) with Gemini Live...")
                BedLessonGenerator.generateFullLesson(
                    http = http,
                    apiKey = apiKey,
                    request = req,
                    images = lessonPageImages,
                ).fold(
                    onSuccess = { lesson ->
                        bedStore.saveLesson(lesson, select = true)
                        bedStore.setStatus("Ready: ${lesson.displayTitle} (${lesson.request.language.nativeName})")
                        val reply = lesson.toTachanText().take(1800)
                        _state.update { it.copy(attachmentBusy = false) }
                        SpeechExpressionBus.onAssistantText("Lesson plan ready on screen!")
                        recordChatLine(fromUser = false, text = reply)
                        if (!busyCallActive && !(wanted && socketReady)) {
                            LocalTurn.get(app).speak("Lesson plan ready for ${lesson.displayTitle}. Opened in Lesson Planner.")
                        }
                    },
                    onFailure = { err ->
                        val msg = err.message ?: "Could not generate lesson plan from textbook file(s)."
                        bedStore.setError(msg)
                        _state.update { it.copy(attachmentBusy = false, attachmentError = msg) }
                        recordChatLine(fromUser = false, text = msg)
                    },
                )
            }
            return
        }

        scope.launch {
            val result = ChatAttachmentAnalyzer.analyze(
                http = http,
                apiKey = apiKey,
                attachments = attachments,
                userQuestion = cleanText,
                assistantName = settings.assistantName,
                replyLanguage = settings.replyLanguage,
                recentContext = recentContext,
            )
            _state.update { it.copy(attachmentBusy = false) }
            result.fold(
                onSuccess = { reply ->
                    SpeechExpressionBus.onAssistantText(reply)
                    recordChatLine(fromUser = false, text = reply)
                    if (wanted && socketReady && !busyCallActive) {
                        attachments.firstOrNull { it.kind == AttachmentKind.Photo && it.localPath.isNotBlank() }?.let { photo ->
                            runCatching { java.io.File(photo.localPath).readBytes() }
                                .getOrNull()
                                ?.takeIf { it.isNotEmpty() }
                                ?.let { client.sendVideo(it) }
                        }
                        val fileNames = attachments.joinToString(", ") { "${it.kind.label}: ${it.displayName}" }
                        client.send(
                            LiveProtocol.appNoteMessage(
                                "User just uploaded in chat ($fileNames)${if (cleanText.isNotBlank()) " asking: \"$cleanText\"" else ""}. " +
                                    "Summary already shown in chat: ${reply.take(500)}. Use this context for any follow-up questions.",
                            ),
                        )
                    } else if (!busyCallActive) {
                        LocalTurn.get(app).speak(reply.take(600))
                    }
                },
                onFailure = { err ->
                    val msg = err.message ?: "Could not analyze the attached file."
                    _state.update { it.copy(attachmentError = msg) }
                    recordChatLine(fromUser = false, text = msg)
                },
            )
        }
    }

    private fun persistConversationMemory() {
        val lines = transcript.snapshot()
        if (lines.isEmpty()) return
        runCatching {
            saveTranscriptSnapshot(lines)
            lines.takeLast(10).forEach { line ->
                if (line.text.isNotBlank() && canSaveSpeakerMemory(line.speakerId)) {
                    memory.addChatHighlight(line.text, fromUser = line.fromUser, speakerId = line.speakerId.orEmpty())
                }
            }
        }
    }

    private fun saveTranscriptSnapshot(lines: List<Line>) {
        val nowMs = System.currentTimeMillis()
        memory.saveRecentTranscript(lines.map { ChatMemory(it.text, it.fromUser, nowMs, it.speakerId.orEmpty(), it.commands) })
    }

    private fun activeSpeakerTag(fromUser: Boolean): Pair<String?, String?> {
        if (!fromUser || busyCallActive || !speakerRecognition.isEnabled() || speakerRecognition.profiles.value.isEmpty()) {
            return null to null
        }
        val match = speakerRecognition.activeMatch.value ?: return null to null
        return match.activeSpeakerId to match.tagLabel
    }

    private fun canSaveSpeakerMemory(lineSpeakerId: String?): Boolean {
        if (!speakerRecognition.isEnabled() || speakerRecognition.profiles.value.isEmpty()) return true
        val sid = lineSpeakerId ?: speakerRecognition.activeMatch.value?.activeSpeakerId ?: return false
        val profile = speakerRecognition.profiles.value.firstOrNull { it.id == sid } ?: return false
        return profile.memoryScope != SpeakerMemoryScope.NONE
    }

    /** The user answered a tool's permission request; tell the model so it can carry on. */
    fun permissionAnswered(granted: Boolean) {
        val permission = _state.value.permissionNeeded ?: return
        _state.update { it.copy(permissionNeeded = null) }
        if (wanted && socketReady) client.send(LiveProtocol.appNoteMessage(ToolRunner.permissionNote(permission, granted), expectReply = true))
    }

    fun micUnavailable() {
        stop("mic permission refused")
        _state.update { it.copy(problem = "The microphone is needed to talk. Allow it in the app's settings.") }
    }

    private fun ensureMicStarted() {
        if (!wanted || !micWanted) return
        if (mic.start(duringCall = busyCallActive)) return
        Diag.w("session: mic busy, retrying shortly")
        micRetryJob?.cancel()
        micRetryJob = scope.launch {
            var attempts = 0
            while (isActive && wanted && micWanted && attempts < MIC_RETRY_LIMIT) {
                delay(MIC_RETRY_MS)
                attempts++
                if (mic.start(duringCall = busyCallActive)) {
                    Diag.i("session: mic acquired on retry $attempts")
                    return@launch
                }
            }
            if (wanted && micWanted) Diag.w("session: mic still busy after $attempts retries")
        }
    }

    private fun clearPreRoll() = synchronized(preRollLock) {
        preRoll.clear()
        preRollHasSpeech = false
    }

    private fun startNetworkWatch() {
        if (networkUnwatch != null) return
        networkUnwatch = Network.watchDefaultNetwork(app) { status, networkSwitched ->
            scope.launch {
                _state.update { it.copy(networkQuality = status.quality) }
                speaker.lowNetworkMode = status.quality == NetworkQuality.Poor
                if (!wanted) return@launch
                if (status.isOffline) {
                    // Brief grace window absorbs 200–1200ms cell handovers / Wi-Fi roaming blips without killing live chat.
                    if ((socketReady || connectJob?.isActive == true) && offlineGraceJob?.isActive != true) {
                        offlineGraceJob = scope.launch {
                            delay(OFFLINE_GRACE_MS)
                            val rechecked = Network.assess(app)
                            if (!wanted || !rechecked.isOffline) return@launch
                            VoiceService.networkIssueTone(
                                app,
                                NetworkQuality.Offline,
                                fromUserAction = false,
                                communicationOutput = speaker.communicationOutput,
                            )
                            if (socketReady || connectJob?.isActive == true) {
                                Diag.w("socket: offline confirmed after ${OFFLINE_GRACE_MS}ms grace, pausing link")
                                socketReady = false
                                setupTimeoutJob?.cancel()
                                client.cancel()
                                _state.update { it.copy(phase = Phase.Connecting, networkQuality = NetworkQuality.Offline) }
                                scheduleOfflineWaitReconnect()
                            }
                        }
                    } else if (!socketReady && connectJob?.isActive != true && !waitingForReconnectNet) {
                        VoiceService.networkIssueTone(
                            app,
                            NetworkQuality.Offline,
                            fromUserAction = false,
                            communicationOutput = speaker.communicationOutput,
                        )
                        scheduleOfflineWaitReconnect()
                    }
                    return@launch
                }
                offlineGraceJob?.cancel()
                offlineGraceJob = null
                if (status.isPoorOrOffline) {
                    VoiceService.networkIssueTone(
                        app,
                        status.quality,
                        fromUserAction = false,
                        communicationOutput = speaker.communicationOutput,
                    )
                }
                if (networkSwitched && (socketReady || connectJob?.isActive == true)) {
                    // Wi-Fi <-> cellular handover leaves the old socket silently half-open; re-establish cleanly.
                    Diag.i("socket: default network switched, reconnecting with resume handle")
                    waitingForReconnectNet = false
                    reconnectJob?.cancel()
                    reconnectJob = null
                    setupTimeoutJob?.cancel()
                    socketReady = false
                    client.cancel()
                    if (wanted) connect()
                } else if (waitingForReconnectNet && !socketReady) {
                    waitingForReconnectNet = false
                    reconnectJob?.cancel()
                    reconnectJob = null
                    if (wanted) connect()
                }
            }
        }
    }

    private fun stopNetworkWatch() {
        networkUnwatch?.invoke()
        networkUnwatch = null
    }

    private fun scheduleOfflineWaitReconnect() {
        waitingForReconnectNet = true
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            while (isActive && wanted && !Network.online(app)) {
                delay(OFFLINE_WAIT_MS)
            }
            waitingForReconnectNet = false
            if (isActive && wanted && !socketReady) {
                if (retries > 2) resumeHandle = null
                connect()
            }
        }
    }

    private fun connect() {
        val key = vault.read(KeyVault.GEMINI_KEY)
        if (key == null) {
            wanted = false
            micWanted = false
            socketReady = false
            waitingForReconnectNet = false
            stopNetworkWatch()
            VoiceService.stop(app)
            FloatingOrb.sync(app)
            _state.update { it.copy(hasKey = false, phase = Phase.Off, micActive = false) }
            return
        }
        startNetworkWatch()
        socketReady = false
        connectJob?.cancel()
        slowConnectJob?.cancel()
        setupTimeoutJob?.cancel()
        val net = Network.assess(app)
        speaker.lowNetworkMode = net.quality == NetworkQuality.Poor
        _state.update { it.copy(phase = Phase.Connecting, problem = null, networkQuality = net.quality) }
        if (net.isOffline) {
            Diag.w("socket: offline before connect, waiting for network")
            VoiceService.networkIssueTone(
                app,
                NetworkQuality.Offline,
                fromUserAction = false,
                communicationOutput = speaker.communicationOutput,
            )
            scheduleOfflineWaitReconnect()
            return
        }
        connectAt = SystemClock.elapsedRealtime()
        val compactForLowNet = net.quality == NetworkQuality.Poor
        attemptedResumeHandle = resumeHandle
        attemptedModel = settings.model
        Diag.i("socket: connecting (try ${retries + 1}, resume=${resumeHandle != null}, model=${settings.model}, net=${net.quality})")
        slowConnectJob = scope.launch {
            delay(SLOW_CONNECT_MS)
            if (wanted && !socketReady) {
                Diag.w("socket: slow handshake (> ${SLOW_CONNECT_MS}ms), tuning for weak network")
                speaker.lowNetworkMode = true
                _state.update {
                    if (it.networkQuality == NetworkQuality.Good) it.copy(networkQuality = NetworkQuality.Poor) else it
                }
                VoiceService.networkIssueTone(
                    app,
                    NetworkQuality.Poor,
                    fromUserAction = false,
                    communicationOutput = speaker.communicationOutput,
                )
            }
        }
        setupTimeoutJob = scope.launch {
            delay(SETUP_TIMEOUT_MS)
            if (wanted && !socketReady) {
                Diag.w("socket: setupComplete timed out after ${SETUP_TIMEOUT_MS}ms, aborting and retrying")
                if (attemptedResumeHandle != null) resumeHandle = null
                client.cancel()
                onClosed("Lost the connection to Gemini.", wasReady = false, code = -1)
            }
        }
        connectJob = scope.launch(Dispatchers.IO) {
            val setup = buildSetupPayload(compactForLowNet)
            if (!isActive || !wanted) return@launch
            client.connect(key, setup, this@VoiceSession, isStillWanted = { wanted })
        }
    }

    private fun buildSetupPayload(compactForLowNet: Boolean): LiveProtocol.Setup {
        val systemInstruction = if (busyCallActive && busyCallInstruction != null) {
            busyCallInstruction!!
        } else {
            val match = speakerRecognition.activeMatch.value
            val enrolledCount = speakerRecognition.profiles.value.size
            val recOn = speakerRecognition.isEnabled()
            val phoneLocked = runCatching { LockedUse.locked(app) }.getOrDefault(false)
            val otherOrUnknownActive = recOn && match != null && !match.isPrimarySpeaker &&
                match.status != RecognitionStatus.NO_PROFILES && match.status != RecognitionStatus.DISABLED
            val baseMemoryContext = when {
                phoneLocked -> ""
                recOn && enrolledCount > 0 && match != null -> {
                    val active = match.takeIf { it.status == RecognitionStatus.IDENTIFIED }?.speaker
                    if (active != null && active.memoryScope != SpeakerMemoryScope.NONE) {
                        ConversationMemoryRules.buildScopedPromptContext(
                            notes = if (compactForLowNet) memory.notes().takeLast(6) else memory.notes(),
                            calls = if (compactForLowNet) memory.busyCalls().takeLast(4) else memory.busyCalls(),
                            highlights = if (compactForLowNet) memory.chatHighlights().takeLast(6) else memory.chatHighlights(),
                            speakerId = active.id,
                            scope = active.memoryScope,
                            includeCalls = true,
                        )
                    } else {
                        ""
                    }
                }
                else -> ConversationMemoryRules.buildPromptContext(
                    notes = if (compactForLowNet) memory.notes().takeLast(6) else memory.notes(),
                    calls = if (compactForLowNet) memory.busyCalls().takeLast(4) else memory.busyCalls(),
                    highlights = if (compactForLowNet) memory.chatHighlights().takeLast(6) else memory.chatHighlights(),
                )
            }
            val huntingContext = if (!phoneLocked && !otherOrUnknownActive) {
                BugBountyStore.get(app).buildHuntingPromptContext().let { ctx ->
                    if (compactForLowNet) ctx.take(700) else ctx
                }
            } else {
                ""
            }
            val bedContext = if (!phoneLocked && !otherOrUnknownActive) {
                BedStore.get(app).buildPromptContext().let { ctx ->
                    if (compactForLowNet) ctx.take(450) else ctx
                }
            } else {
                ""
            }
            val memoryContext = listOf(baseMemoryContext, huntingContext, bedContext)
                .filter { it.isNotBlank() }
                .joinToString("\n\n")
            Instructions.build(
                replyLanguage = settings.replyLanguage,
                now = java.time.ZonedDateTime.now(),
                habits = if (!compactForLowNet && settings.learning && !otherOrUnknownActive) {
                    Habits.get(app).summaryUnlessLocked(app, java.time.LocalTime.now().hour)
                } else {
                    ""
                },
                userName = if (otherOrUnknownActive) "" else settings.userName,
                assistantName = settings.assistantName,
                assistantCategory = settings.assistantCategory,
                memoryContext = memoryContext,
                isDeveloper = settings.isDeveloperVerified && !otherOrUnknownActive,
                speakerContext = SpeakerContextBuilder.buildPromptSection(match, enrolledCount, recOn),
                personalityMode = settings.personalityMode,
            )
        }
        val activeModel = settings.model
        if (enhancedSetupModel != activeModel) {
            enhancedSetupModel = activeModel
            enhancedSetupFallback = false
        }
        val wantEnhanced = !enhancedSetupFallback && !busyCallActive
        enhancedSetupUsed = wantEnhanced && (
            settings.geminiGoogleSearch ||
                settings.geminiCodeExecution ||
                settings.geminiAffectiveDialog ||
                settings.geminiProactiveAudio ||
                settings.geminiThinkingLevel.apiValue != null
            )
        return LiveProtocol.Setup(
            model = activeModel,
            systemInstruction = systemInstruction,
            voice = settings.voice,
            languages = settings.speechLanguages,
            resumeHandle = resumeHandle,
            tools = tools.declarations(),
            googleSearch = wantEnhanced && settings.geminiGoogleSearch,
            codeExecution = wantEnhanced && settings.geminiCodeExecution,
            enableAffectiveDialog = wantEnhanced && settings.geminiAffectiveDialog,
            proactiveAudio = wantEnhanced && settings.geminiProactiveAudio,
            thinkingLevel = if (wantEnhanced) settings.geminiThinkingLevel.apiValue else null,
            includeThoughts = wantEnhanced && settings.geminiThinkingLevel.apiValue != null,
        )
    }

    override fun onEvent(event: LiveEvent) {
        if (!wanted) return
        when (event) {
            LiveEvent.SetupComplete -> {
                Diag.i("socket: ready in ${SystemClock.elapsedRealtime() - connectAt} ms")
                slowConnectJob?.cancel()
                slowConnectJob = null
                setupTimeoutJob?.cancel()
                setupTimeoutJob = null
                attemptedResumeHandle = null
                modelFallbackTried = false
                waitingForReconnectNet = false
                readyAtMs = SystemClock.elapsedRealtime()
                val net = Network.assess(app)
                speaker.lowNetworkMode = net.quality == NetworkQuality.Poor
                if (micWanted) ensureMicStarted()
                val buffered = synchronized(preRollLock) {
                    val out = if (micWanted && preRollHasSpeech) preRoll.toList() else emptyList()
                    preRoll.clear()
                    preRollHasSpeech = false
                    socketReady = true
                    out
                }
                buffered.forEach { client.sendAudio(it) }
                _state.update {
                    it.copy(
                        phase = Phase.Listening,
                        problem = null,
                        micActive = micWanted,
                        networkQuality = net.quality,
                    )
                }
                if (net.quality == NetworkQuality.Good) {
                    val key = vault.read(KeyVault.GEMINI_KEY)
                    if (key != null && modelRefreshJob?.isActive != true) {
                        modelRefreshJob = scope.launch(Dispatchers.IO) {
                            delay(MODEL_REFRESH_DELAY_MS)
                            if (wanted && socketReady && Network.assess(app).quality == NetworkQuality.Good) {
                                LiveModels.refreshIfDue(http, key)
                            }
                        }
                    }
                }
                val textToSend = pendingText
                pendingText = null
                if (textToSend != null) {
                    if (!busyCallActive) {
                        tools.userSpoke(textToSend)
                        maybeToggleScreenShare(textToSend, announce = false)
                    }
                    if (!client.send(LiveProtocol.userTextMessage(textToSend))) {
                        pendingText = textToSend
                    }
                }
            }
            is LiveEvent.Audio -> {
                if (event.pcm.size <= 4 && event.pcm.all { it == 0.toByte() }) return
                LatencyTracker.record(LatencyTracker.Stage.FIRST_AUDIO_CHUNK)
                if (droppingReply && interruptedByVoice && SystemClock.elapsedRealtime() - droppedAtMs > DROP_TIMEOUT_MS) {
                    droppingReply = false
                    interruptedByVoice = false
                }
                if (!droppingReply) {
                    if (!replyStarted) {
                        replyStarted = true
                        val wait = if (voiceAt > 0) "${SystemClock.elapsedRealtime() - voiceAt} ms after you stopped talking" else "with no voice heard"
                        Diag.i("reply: first audio $wait")
                    }
                    speaker.play(event.pcm, event.sampleRate)
                    _level.value = loudness(pcmLevel(event.pcm))
                    _state.update { it.copy(phase = Phase.Speaking) }
                    wave.watch(settings.waveToStop)
                }
            }
            is LiveEvent.UserText -> {
                if (!busyCallActive && !micWanted) return
                if (!event.text.any { it.isLetterOrDigit() } && !transcript.isOpenUserTurn()) return
                lastActivity = SystemClock.elapsedRealtime()
                SpeechExpressionBus.onUserText(event.text)
                if (droppingReply && interruptedByVoice) {
                    // Gemini already received the interrupting utterance; let its upcoming reply play.
                    droppingReply = false
                    interruptedByVoice = false
                }
                if (!heardUser) {
                    Diag.i("user: speech heard")
                    TaskTracker.heard()
                }
                heardUser = true
                if (busyCallActive) {
                    val combined = "$busyRecentUserText ${event.text}".trim().takeLast(240)
                    busyRecentUserText = combined
                    if (BusyCallManager.isOwnerTakeoverOrUnansweredPhrase(combined)) {
                        Diag.w("session: owner/unanswered phrase detected during busy-call — dropping caller mode")
                        BusyCallManager.abortBusyModeToOwner(app, "Owner interrupted / call was not answered.")
                        _state.update { it.copy(lines = transcript.add(fromUser = true, event.text)) }
                        exitBusyCallToOwner(
                            "The user said they are the phone owner or that the call was NOT actually answered/picked up. Immediately stop talking like you're on a call, apologize honestly in one short sentence, and reply normally to your owner.",
                        )
                        return
                    }
                    BusyCallManager.recordSpokenLine(fromCaller = true, event.text)
                    _state.update { it.copy(lines = transcript.add(fromUser = true, event.text)) }
                } else {
                    tools.userSpoke(event.text)
                    maybeToggleScreenShare(event.text, announce = true)
                    val tag = activeSpeakerTag(fromUser = true)
                    _state.update {
                        it.copy(
                            lines = transcript.add(
                                fromUser = true,
                                piece = event.text,
                                speakerId = tag.first,
                                speakerLabel = tag.second,
                            ),
                        )
                    }
                }
            }
            is LiveEvent.AssistantText -> if (!droppingReply) {
                LatencyTracker.record(LatencyTracker.Stage.FIRST_RESPONSE)
                lastActivity = SystemClock.elapsedRealtime()
                SpeechExpressionBus.onAssistantText(event.text)
                if (busyCallActive) {
                    BusyCallManager.recordSpokenLine(fromCaller = false, event.text)
                }
                _state.update { it.copy(lines = transcript.add(fromUser = false, event.text)) }
            }
            LiveEvent.Interrupted -> {
                // The server cut the old reply itself; audio after this is a new one.
                Diag.i("reply: interrupted by the user's voice")
                wave.watch(false)
                droppingReply = false
                interruptedByVoice = false
                replyStarted = false
                speaker.flush()
                SpeechExpressionBus.onInterrupted()
                transcript.endTurn()
                _state.update { if (it.phase == Phase.Speaking) it.copy(phase = Phase.Listening) else it }
            }
            LiveEvent.TurnComplete -> {
                speaker.endReply()
                logTurnEnd()
                droppingReply = false
                interruptedByVoice = false
                transcript.endTurn()
                busyRecentUserText = ""
                if (!busyCallActive) persistConversationMemory()
                scope.launch {
                    while (speaker.isAudible(tailMs = 0)) delay(80)
                    wave.watch(false)
                    speechGate.coolFloor()
                    SpeechExpressionBus.onGeminiTurnEnded()
                    if (wanted && _state.value.phase == Phase.Speaking) {
                        _state.update { it.copy(phase = Phase.Listening) }
                    }
                    if (wanted) tools.openPending().also { tools.afterTurn() }
                }
            }
            is LiveEvent.ToolCall -> {
                lastActivity = SystemClock.elapsedRealtime()
                tools.handle(event.calls)
            }
            is LiveEvent.ToolCancelled -> tools.cancel(event.ids)
            is LiveEvent.ResumeHandle -> resumeHandle = event.handle
            is LiveEvent.GroundingSources -> {
                Diag.i("grounding: ${event.urls.size} web source(s)")
                _state.update { it.copy(groundingTitles = event.titles.take(4)) }
            }
            is LiveEvent.Usage -> {
                _state.update { it.copy(lastTotalTokens = event.totalTokens) }
            }
            is LiveEvent.ThoughtText -> {
                Diag.i("thinking: ${event.text.take(80)}")
            }
            is LiveEvent.CodeActivity -> {
                Diag.i("codeExec: ${event.summary.take(120)}")
            }
            LiveEvent.GoAway -> scope.launch {
                if (wanted && socketReady) {
                    Diag.i("socket: server asked to reconnect (goAway, resume=${resumeHandle != null})")
                    socketReady = false
                    setupTimeoutJob?.cancel()
                    retries = 0
                    client.close()
                    connect()
                }
            }
        }
    }

    override fun onClosed(problem: String?) {
        onClosed(problem, wasReady = false, code = -1)
    }

    override fun onClosed(problem: String?, wasReady: Boolean, code: Int) {
        // Immediately mark unready on the OkHttp thread so no more frames queue onto the dead socket.
        socketReady = false
        scope.launch {
            slowConnectJob?.cancel()
            slowConnectJob = null
            setupTimeoutJob?.cancel()
            setupTimeoutJob = null
            if (!wanted) {
                mic.stop()
                return@launch
            }
            val readyDurationMs = if (wasReady && readyAtMs > 0L) {
                (SystemClock.elapsedRealtime() - readyAtMs).coerceAtLeast(0L)
            } else {
                0L
            }
            readyAtMs = 0L
            // If resuming a previous session failed before SetupComplete, drop the stale handle immediately
            // so the very next retry opens a clean session without wasting 2–3 failed reconnects.
            if (!wasReady && attemptedResumeHandle != null) {
                Diag.w("socket: resume handle rejected before ready, opening fresh session")
                resumeHandle = null
                attemptedResumeHandle = null
            }
            // If this Live model rejected optional enhanced setup fields (search/codeExec/affective/thinking/proactivity),
            // automatically retry once with the classic compatible setup so voice chat never breaks.
            if (!wasReady && enhancedSetupUsed && !enhancedSetupFallback && code in setOf(400, 1007, 1008)) {
                Diag.w("socket: model rejected enhanced Live features (code=$code), retrying compatible setup")
                enhancedSetupFallback = true
                retries = 0
                connect()
                return@launch
            }
            // If the selected model was rejected/not found and LiveModels switched to another fallback model,
            // retry once seamlessly instead of terminating the user's conversation.
            val nextModel = settings.model
            if (!wasReady && isModelMissingProblem(problem) && !modelFallbackTried && attemptedModel != null && nextModel != attemptedModel) {
                Diag.w("socket: model $attemptedModel unavailable, falling back to $nextModel")
                modelFallbackTried = true
                resumeHandle = null
                retries = 0
                connect()
                return@launch
            }
            if (isFatalConfigProblem(problem)) {
                Diag.w("socket: fatal config error ($problem)")
                stop("config error")
                _state.update { it.copy(problem = problem) }
                return@launch
            }
            val cleanReset = problem == "Gemini ended the session."
            if (!micWanted && cleanReset && pendingText == null) {
                Diag.i("session: typed chat idle timeout, returning to standby")
                stop("typed chat idle")
                return@launch
            }
            val rateLimited = LiveProtocol.isRateLimitClose(code, problem)
            retries = when {
                cleanReset -> 0
                shouldResetRetries(readyDurationMs) -> 1
                else -> retries + 1
            }
            val net = Network.assess(app)
            val effectiveQuality = if (!cleanReset && net.quality == NetworkQuality.Good && retries >= 2 && !rateLimited) {
                NetworkQuality.Poor
            } else {
                net.quality
            }
            speaker.lowNetworkMode = effectiveQuality == NetworkQuality.Poor
            if (!cleanReset && !rateLimited && (net.isPoorOrOffline || retries >= 2)) {
                VoiceService.networkIssueTone(
                    app,
                    if (net.isOffline) NetworkQuality.Offline else NetworkQuality.Poor,
                    fromUserAction = false,
                    communicationOutput = speaker.communicationOutput,
                )
            }
            val waitMs = computeRetryDelayMs(cleanReset = cleanReset, rateLimited = rateLimited, retries = retries)
            Diag.w("socket: lost (${problem ?: "closed"}, code=$code, up=${readyDurationMs}ms), reconnecting in $waitMs ms (try $retries, net=$effectiveQuality)")
            _state.update { it.copy(phase = Phase.Connecting, networkQuality = effectiveQuality) }
            if (net.isOffline) {
                scheduleOfflineWaitReconnect()
                return@launch
            }
            waitingForReconnectNet = false
            reconnectJob?.cancel()
            reconnectJob = scope.launch {
                delay(waitMs)
                while (isActive && wanted && !Network.online(app)) {
                    waitingForReconnectNet = true
                    delay(OFFLINE_WAIT_MS)
                }
                waitingForReconnectNet = false
                if (isActive && wanted && !socketReady) {
                    if (retries >= 2) resumeHandle = null // stale resume handle: open a fresh session
                    connect()
                }
            }
        }
    }

    private fun isModelMissingProblem(problem: String?): Boolean {
        val p = problem?.lowercase() ?: return false
        return "model wasn't found" in p
    }

    private fun isFatalConfigProblem(problem: String?): Boolean {
        val p = problem?.lowercase() ?: return false
        return "rejected the key" in p || "model wasn't found" in p
    }

    private fun onMicChunk(raw: ByteArray) {
        if (!wanted || !micWanted || (inActiveCall && !busyCallActive)) return
        val effectiveTailMs = when {
            busyCallActive -> BUSY_CALL_ECHO_TAIL_MS
            _state.value.phase == Phase.Listening -> 120L
            else -> DEFAULT_ECHO_TAIL_MS
        }
        val audible = speaker.isAudible(effectiveTailMs)
        // Prevent speaker echo from feeding back into Gemini and cutting off JARVIS's own reply.
        val muteForEcho = audible && (busyCallActive || (!headphonesConnected(app) && settings.halfDuplex))
        if (muteForEcho) {
            if (!busyCallActive && settings.talkOver && talkOver.available) {
                val suppressNoise = settings.noiseCancellation && headphonesConnected(app)
                val cleaned = talkOver.clean(raw, suppressNoise = suppressNoise)
                val cut = talkOver.duringReply(raw, cleaned)
                if (cut == null) {
                    speechGate.reset()
                    mutedChunks++
                    return
                }
                speechGate.reset()
                interrupt("talk-over", expectNewReply = true)
                cut.forEach { sendOrBufferAudio(it, hasSpeech = true) }
                return
            }
            speechGate.reset()
            mutedChunks++
            return
        }
        val pcm = if (busyCallActive || !audible || headphonesConnected(app)) {
            // Keep clean native VOICE_RECOGNITION (+ HW NoiseSuppressor) audio untouched when the
            // speaker is silent or headphones are in use, avoiding Speex zero-ref & dereverb distortion.
            raw
        } else {
            talkOver.clean(raw, suppressNoise = false)
        }
        val level = pcmLevel(pcm)
        _level.value = loudness(level)
        if (level >= VOICE_LEVEL) {
            LatencyTracker.currentTurn()?.let {
                it.isBluetooth = mic.usingBluetoothMic
                it.networkQuality = _state.value.networkQuality.name
            }
            LatencyTracker.record(LatencyTracker.Stage.AUDIO_CAPTURE)
        }
        if (_state.value.phase == Phase.Listening) {
            SpeechExpressionBus.onListeningMicPcm(pcm, 16_000)
        }
        if (level > loudest) loudest = level
        if (speakerRecognition.isEnabled()) {
            speakerRecognition.processPcmBytes(raw)?.let { match ->
                if (busyCallActive) {
                    val strongOwner = match.isPrimarySpeaker &&
                        match.quality == UtteranceQuality.CLEAR &&
                        match.confidence >= OWNER_OVERRIDE_CONFIDENCE
                    if (strongOwner) {
                        busyOwnerMatchStreak++
                        if (busyOwnerMatchStreak >= 2 || match.confidence >= OWNER_SINGLE_SHOT_OVERRIDE) {
                            Diag.w("session: primary owner voice detected (conf=${match.confidence}) during busy-call — exiting caller mode")
                            BusyCallManager.abortBusyModeToOwner(app, "Owner voice detected — returned to normal mode.")
                            exitBusyCallToOwner(
                                "Voice detection identified the primary phone owner speaking right into the mic. Drop caller mode immediately, apologize briefly if no call was active, and talk normally to the owner.",
                            )
                        }
                    } else {
                        busyOwnerMatchStreak = 0
                    }
                } else {
                    _state.update {
                        it.copy(lines = transcript.retagOpenUserLine(match.activeSpeakerId, match.tagLabel))
                    }
                    if (socketReady) {
                        val snapshot = if (
                            match.status == RecognitionStatus.IDENTIFIED &&
                            match.speaker != null &&
                            match.speaker.memoryScope != SpeakerMemoryScope.NONE &&
                            !runCatching { LockedUse.locked(app) }.getOrDefault(false)
                        ) {
                            ConversationMemoryRules.buildScopedPromptContext(
                                notes = memory.notes(),
                                calls = memory.busyCalls(),
                                highlights = memory.chatHighlights(),
                                speakerId = match.speaker.id,
                                scope = match.speaker.memoryScope,
                                includeCalls = true,
                            )
                        } else {
                            ""
                        }
                        val note = SpeakerContextBuilder.speakerSwitchNote(match, snapshot)
                        if (note.isNotBlank() && speakerNoteDeduplicator.shouldSend(note, SystemClock.elapsedRealtime())) {
                            client.send(LiveProtocol.appNoteMessage(note, expectReply = false))
                        }
                    }
                }
            }
        }
        if (busyCallActive) {
            if (!replyStarted && level >= VOICE_LEVEL) {
                val now = SystemClock.elapsedRealtime()
                voiceAt = now
                lastActivity = now
            }
            sendOrBufferAudio(pcm, hasSpeech = level >= VOICE_LEVEL)
            return
        }
        when (val action = speechGate.evaluate(pcm, level)) {
            LiveSpeechGate.Action.Drop -> return
            LiveSpeechGate.Action.EndStream -> {
                // Keep Gemini Live's continuous automaticActivityDetection stream open across turns!
                // Sending audioStreamEnd on every pause caused subsequent user turns to be ignored.
                speechGate.coolFloor()
                return
            }
            is LiveSpeechGate.Action.SendPreRoll -> {
                if (!replyStarted) {
                    val now = SystemClock.elapsedRealtime()
                    voiceAt = now
                    lastActivity = now
                }
                action.chunks.forEach { sendOrBufferAudio(it, hasSpeech = true) }
            }
            is LiveSpeechGate.Action.Send -> {
                if (!replyStarted && level >= VOICE_LEVEL) {
                    val now = SystemClock.elapsedRealtime()
                    voiceAt = now
                    lastActivity = now
                }
                sendOrBufferAudio(action.chunk, hasSpeech = level >= VOICE_LEVEL)
            }
        }
    }

    private fun sendOrBufferAudio(pcm: ByteArray, hasSpeech: Boolean) {
        LatencyTracker.record(LatencyTracker.Stage.AUDIO_TRANSMISSION)
        if (!socketReady) {
            synchronized(preRollLock) {
                if (!socketReady) {
                    if (preRoll.size >= PRE_ROLL_CHUNKS) preRoll.removeFirst()
                    preRoll.addLast(pcm)
                    if (hasSpeech) preRollHasSpeech = true
                    return
                }
            }
        }
        val sent = client.sendAudio(pcm)
        if (!sent && socketReady) {
            LatencyTracker.recordTransmissionFailure()
        }
    }

    private fun logTurnEnd() {
        val modePrefix = if (busyCallActive) "busy-call: " else ""
        Diag.i(
            "${modePrefix}turn: done, mic muted ${mutedChunks * 40} ms for echo-guard (peak ${talkOver.rawPeak}, after canceller " +
                "${talkOver.cleanPeak}, talk-over from ${talkOver.readyAfterMs} ms), speaker gaps ${speaker.takeGaps()}, " +
                "loudest mic level $loudest, focus=${CallAudioBridge.currentFocusLabel()}",
        )
        resetTurnLog()
    }

    private fun resetTurnLog() {
        speaker.takeGaps()
        mutedChunks = 0
        loudest = 0
        talkOver.reset()
        heardUser = false
        voiceAt = 0
        replyStarted = false
    }

    companion object {
        private const val MAX_RETRY_DELAY_MS = 6_000L
        private const val OFFLINE_WAIT_MS = 2_500L
        private const val OFFLINE_GRACE_MS = 1_500L
        private const val SLOW_CONNECT_MS = 4_500L
        private const val SETUP_TIMEOUT_MS = 18_000L
        internal const val STABLE_SESSION_MS = 8_000L
        private const val MODEL_REFRESH_DELAY_MS = 8_000L
        private const val MIC_RETRY_MS = 350L
        private const val MIC_RETRY_LIMIT = 15
        private const val PRE_ROLL_CHUNKS = 60 // up to 2.4 s at 40 ms/chunk while SetupComplete finishes

        /** Resets backoff only after the socket actually stayed healthy long enough (stops tight drop loops). */
        internal fun shouldResetRetries(readyDurationMs: Long): Boolean = readyDurationMs >= STABLE_SESSION_MS

        /** Computes reconnect delay: fast for clean/transient drops, gentle backoff for 429 rate limits. */
        internal fun computeRetryDelayMs(cleanReset: Boolean, rateLimited: Boolean, retries: Int): Long {
            if (cleanReset) return 200L
            if (rateLimited) {
                return when (retries) {
                    1 -> 5_000L
                    2 -> 10_000L
                    else -> 20_000L
                }
            }
            return when (retries) {
                1 -> 350L
                2 -> 850L
                3 -> 1_800L
                4 -> 3_500L
                else -> MAX_RETRY_DELAY_MS
            }
        }
        private const val DROP_TIMEOUT_MS = 1_200L
        private const val DEFAULT_ECHO_TAIL_MS = 460L
        private const val SPEAKER_NOTE_DEDUP_MS = 4_500L
        private const val SCREEN_SHARE_NOTE_DEDUP_MS = 4_000L
        // Speakerphone hardware latency + room reverb + modem jitter require a wider guard tail.
        internal const val BUSY_CALL_ECHO_TAIL_MS = 420L
        private const val LOUD_LEVEL = 3_000f // a clear voice near the phone
        private const val OWNER_OVERRIDE_CONFIDENCE = 0.91f
        private const val OWNER_SINGLE_SHOT_OVERRIDE = 0.95f

        @Volatile private var instance: VoiceSession? = null

        fun get(context: Context): VoiceSession = instance ?: synchronized(this) {
            instance ?: VoiceSession(context.applicationContext as Application).also { instance = it }
        }
    }
}
