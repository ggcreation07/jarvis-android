package app.shilex.android.assistant

import android.app.Application
import android.content.Intent
import android.os.PowerManager
import androidx.lifecycle.AndroidViewModel
import app.shilex.android.audio.VoicePreviewPlayer
import app.shilex.android.audio.VoicePreviewState
import app.shilex.android.data.AssistantCatalog
import app.shilex.android.data.AssistantCategory
import app.shilex.android.data.DeveloperAuth
import app.shilex.android.data.Settings
import app.shilex.android.learn.Habits
import app.shilex.android.local.ActivityLog
import app.shilex.android.local.LocalCommand
import app.shilex.android.local.LocalPhase
import app.shilex.android.local.LocalTurn
import app.shilex.android.notify.BusyCallManager
import app.shilex.android.notify.BusyCallState
import app.shilex.android.notify.IncomingMonitor
import app.shilex.android.task.Task
import app.shilex.android.task.TaskTracker
import app.shilex.android.wake.VoiceProfile
import app.shilex.android.wake.VoiceSetup
import app.shilex.android.wake.WakeWordModel
import app.shilex.android.wake.WakeEngine
import app.shilex.android.data.UsageStats
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.asStateFlow

/** The screen's handle on the voice session, which outlives the screen. */
class AssistantViewModel(app: Application) : AndroidViewModel(app) {
    private val session = VoiceSession.get(app)

    val state: StateFlow<UiState> = session.state
    val level: StateFlow<Float> = session.level
    val task: StateFlow<Task?> = TaskTracker.current
    private val settings = Settings(app)
    private val local = LocalTurn.get(app)
    private val voicePreview = VoicePreviewPlayer(app)

    val localPhase: StateFlow<LocalPhase> = local.phase
    val voicePreviewState: StateFlow<VoicePreviewState> = voicePreview.state

    private val _wakeWord = MutableStateFlow(settings.wakeWord)

    /** The wake-word setting, live (Settings screen or the notification's Turn off). */
    val wakeWord: StateFlow<Boolean> = _wakeWord.asStateFlow()

    private val _userName = MutableStateFlow(settings.userName)

    /** The user's saved display name for the assistant, live across screens. */
    val userName: StateFlow<String> = _userName.asStateFlow()

    private val _isDeveloperVerified = MutableStateFlow(settings.isDeveloperVerified)

    /** True when the current user has verified the real developer password in Settings. */
    val isDeveloperVerified: StateFlow<Boolean> = _isDeveloperVerified.asStateFlow()

    private val _assistantCategory = MutableStateFlow(settings.assistantCategory)

    /** Male / Female persona & voice category for the assistant, live across screens. */
    val assistantCategory: StateFlow<AssistantCategory> = _assistantCategory.asStateFlow()

    private val _assistantName = MutableStateFlow(settings.assistantName)

    /** Configured assistant name (e.g. JARVIS, FRIDAY, or custom), live across screens. */
    val assistantName: StateFlow<String> = _assistantName.asStateFlow()

    private val _assistantVoice = MutableStateFlow(settings.voice)

    /** Configured Gemini voice ID for the selected category, live across screens. */
    val assistantVoice: StateFlow<String> = _assistantVoice.asStateFlow()

    private val _avatarStyle = MutableStateFlow(settings.avatarStyle)

    /** Visual avatar style (4:4 Orb vs gender-matched talking Anime avatar), live across screens. */
    val avatarStyle: StateFlow<app.shilex.android.data.AvatarStyle> = _avatarStyle.asStateFlow()

    private val _avatarCharacterId = MutableStateFlow(settings.activeAvatarCharacterId())

    /** Active glowing anime character ID for the selected Male / Female category. */
    val avatarCharacterId: StateFlow<String> = _avatarCharacterId.asStateFlow()

    private val _assistantAvatarSize = MutableStateFlow(settings.assistantAvatarSize)

    /** Display size preset for the anime assistant on overlays and Home stage. */
    val assistantAvatarSize: StateFlow<app.shilex.android.data.AssistantAvatarSize> = _assistantAvatarSize.asStateFlow()

    private val _companionRoamEnabled = MutableStateFlow(settings.companionRoamEnabled)

    /** Keeps the anime companion playfully roaming over other apps even when voice chat is idle. */
    val companionRoamEnabled: StateFlow<Boolean> = _companionRoamEnabled.asStateFlow()

    private val _personalityMode = MutableStateFlow(settings.personalityMode)

    /** Conversational attitude mode (Human default, Bold banter, or Polite calm), live across screens. */
    val personalityMode: StateFlow<app.shilex.android.data.PersonalityMode> = _personalityMode.asStateFlow()

    private val _busyCallMode = MutableStateFlow(settings.busyCallMode)
    val busyCallMode: StateFlow<Boolean> = _busyCallMode.asStateFlow()

    private val _busyAutoAnswer = MutableStateFlow(settings.busyAutoAnswer)
    val busyAutoAnswer: StateFlow<Boolean> = _busyAutoAnswer.asStateFlow()

    private val _busyCallReason = MutableStateFlow(settings.busyCallReason)
    val busyCallReason: StateFlow<String> = _busyCallReason.asStateFlow()

    private val _busyAecSafeMode = MutableStateFlow(settings.busyAecSafeMode)
    val busyAecSafeMode: StateFlow<Boolean> = _busyAecSafeMode.asStateFlow()

    val busyCallState: StateFlow<BusyCallState> = BusyCallManager.state

    // Android holds preference listeners weakly, so keep this one referenced.
    private val watcher = settings.watch {
        _wakeWord.value = settings.wakeWord
        _userName.value = settings.userName
        _isDeveloperVerified.value = settings.isDeveloperVerified
        _assistantCategory.value = settings.assistantCategory
        _assistantName.value = settings.assistantName
        _assistantVoice.value = settings.voice
        _avatarStyle.value = settings.avatarStyle
        _avatarCharacterId.value = settings.activeAvatarCharacterId()
        _assistantAvatarSize.value = settings.assistantAvatarSize
        _companionRoamEnabled.value = settings.companionRoamEnabled
        _personalityMode.value = settings.personalityMode
        _busyCallMode.value = settings.busyCallMode
        _busyAutoAnswer.value = settings.busyAutoAnswer
        _busyCallReason.value = settings.busyCallReason
        _busyAecSafeMode.value = settings.busyAecSafeMode
    }

    override fun onCleared() {
        voicePreview.release()
        settings.unwatch(watcher)
    }

    fun previewVoice(
        voiceId: String,
        category: AssistantCategory,
        assistantName: String,
        toggleIfActive: Boolean = true,
    ) {
        if (session.active) session.stop("voice preview")
        if (local.active) local.stop()
        voicePreview.preview(
            voiceId = voiceId,
            category = category,
            assistantName = assistantName,
            toggleIfActive = toggleIfActive,
        )
    }

    fun stopVoicePreview() {
        voicePreview.stop()
    }
    val activity: StateFlow<List<ActivityLog.Entry>> = ActivityLog.entries

    /** Home's quick actions: run on the phone at once; returns the reply to show. */
    fun quick(command: LocalCommand): String = local.runNow(command)

    fun clearActivity() = ActivityLog.clear()

    private val habits get() = Habits.get(getApplication())

    var learning: Boolean
        get() = settings.learning
        set(value) { settings.learning = value }

    /** Home's quick actions: the user's most used phone commands, once there are some. */
    fun favourites(): List<LocalCommand> = if (settings.learning) habits.top(4) else emptyList()

    /** What has been learned, in plain words for Settings. */
    fun learnedSummary(): String {
        val summary = habits.summary(java.time.LocalTime.now().hour)
        val phrases = habits.learnedPhrases()
        return listOfNotNull(
            summary.ifEmpty { null },
            if (phrases > 0) "$phrases of your own phrases now run on the phone." else null,
        ).joinToString(" ").ifEmpty { "Nothing yet." }
    }

    fun forgetLearned() = habits.forget()

    /** Settings → "Add key": shows the key step again (the app works without a key, phone commands only). */
    var addingKey by androidx.compose.runtime.mutableStateOf(false)

    var onboarded: Boolean
        get() = settings.onboarded
        set(value) { settings.onboarded = value }

    var replyLanguage: String
        get() = settings.replyLanguage
        set(value) { settings.replyLanguage = value }

    fun saveUserName(name: String) {
        settings.userName = name
        val saved = settings.userName
        _userName.value = saved
        session.notifyUserNameChanged(saved)
    }

    private var failedDevAttempts = 0
    private var devLockoutUntilMs = 0L

    fun verifyDeveloperPassword(password: String): Boolean {
        val now = System.currentTimeMillis()
        if (now < devLockoutUntilMs) return false
        val ok = DeveloperAuth.verifyPassword(password)
        if (ok) {
            failedDevAttempts = 0
            devLockoutUntilMs = 0L
            settings.isDeveloperVerified = true
            _isDeveloperVerified.value = true
            session.notifyDeveloperStatusChanged(true)
        } else {
            failedDevAttempts++
            if (failedDevAttempts >= 5) {
                devLockoutUntilMs = now + 30_000L
                failedDevAttempts = 0
            }
        }
        return ok
    }

    fun clearDeveloperVerification() {
        failedDevAttempts = 0
        devLockoutUntilMs = 0L
        settings.isDeveloperVerified = false
        _isDeveloperVerified.value = false
        session.notifyDeveloperStatusChanged(false)
    }

    fun saveAssistantProfile(category: AssistantCategory, name: String, voice: String) {
        val oldVoice = settings.voice
        val normalizedName = AssistantCatalog.normalizeName(name, category)
        val validVoice = AssistantCatalog.validVoiceFor(category, voice)
        settings.assistantCategory = category
        settings.assistantName = normalizedName
        settings.voice = validVoice
        _assistantCategory.value = category
        _assistantName.value = settings.assistantName
        _assistantVoice.value = settings.voice
        _avatarCharacterId.value = settings.activeAvatarCharacterId(category)
        session.notifyPersonaChanged(
            category = category,
            name = settings.assistantName,
            voice = settings.voice,
            voiceChanged = !oldVoice.equals(settings.voice, ignoreCase = true),
        )
    }

    fun avatarCharacterIdFor(category: AssistantCategory): String =
        settings.activeAvatarCharacterId(category)

    fun saveJarvisModifications(
        category: AssistantCategory,
        name: String,
        voice: String,
        avatarStyle: app.shilex.android.data.AvatarStyle,
        characterId: String,
        avatarSize: app.shilex.android.data.AssistantAvatarSize = settings.assistantAvatarSize,
    ) {
        val oldVoice = settings.voice
        val normalizedName = AssistantCatalog.normalizeName(name, category)
        val validVoice = AssistantCatalog.validVoiceFor(category, voice)
        settings.assistantCategory = category
        settings.assistantName = normalizedName
        settings.voice = validVoice
        settings.avatarStyle = avatarStyle
        settings.setActiveAvatarCharacterId(characterId, category)
        settings.assistantAvatarSize = avatarSize
        _assistantCategory.value = category
        _assistantName.value = settings.assistantName
        _assistantVoice.value = settings.voice
        _avatarStyle.value = avatarStyle
        _avatarCharacterId.value = settings.activeAvatarCharacterId(category)
        _assistantAvatarSize.value = avatarSize
        session.notifyPersonaChanged(
            category = category,
            name = settings.assistantName,
            voice = settings.voice,
            voiceChanged = !oldVoice.equals(settings.voice, ignoreCase = true),
        )
    }

    fun setAvatarStyle(style: app.shilex.android.data.AvatarStyle) {
        settings.avatarStyle = style
        _avatarStyle.value = style
    }

    fun setAvatarCharacter(characterId: String) {
        val category = settings.assistantCategory
        settings.setActiveAvatarCharacterId(characterId, category)
        _avatarCharacterId.value = settings.activeAvatarCharacterId(category)
    }

    fun setAssistantAvatarSize(size: app.shilex.android.data.AssistantAvatarSize) {
        settings.assistantAvatarSize = size
        _assistantAvatarSize.value = size
    }

    fun setCompanionRoamEnabled(enabled: Boolean) {
        settings.companionRoamEnabled = enabled
        _companionRoamEnabled.value = enabled
        app.shilex.android.orb.FloatingOrb.sync(getApplication())
    }

    fun setPersonalityMode(mode: app.shilex.android.data.PersonalityMode) {
        settings.personalityMode = mode
        _personalityMode.value = mode
        session.notifyPersonalityChanged(mode)
    }

    fun setBusyCallMode(on: Boolean) {
        settings.busyCallMode = on
        _busyCallMode.value = on
    }

    fun setBusyAutoAnswer(on: Boolean) {
        settings.busyAutoAnswer = on
        _busyAutoAnswer.value = on
    }

    fun saveBusyCallReason(reason: String) {
        settings.busyCallReason = reason
        _busyCallReason.value = settings.busyCallReason
    }

    fun setBusyAecSafeMode(on: Boolean) {
        settings.busyAecSafeMode = on
        _busyAecSafeMode.value = on
    }

    fun runBusyAcousticTest(): String = BusyCallManager.runAcousticTest(getApplication())

    fun takeOverBusyCall() = BusyCallManager.takeOverByUser(getApplication())

    fun endBusyCall() {
        IncomingMonitor.rejectCall(getApplication())
        BusyCallManager.onCallEnded(getApplication())
    }

    fun dismissBusyCallSummary() = BusyCallManager.dismissSummary()

    var localCommands: Boolean
        get() = settings.localCommands
        set(value) { settings.localCommands = value }

    var talkOver: Boolean
        get() = settings.talkOver
        set(value) { settings.talkOver = value }

    var waveToStop: Boolean
        get() = settings.waveToStop
        set(value) { settings.waveToStop = value }

    var noiseCancellation: Boolean
        get() = settings.noiseCancellation
        set(value) { settings.noiseCancellation = value }

    var networkSpeech: Boolean
        get() = settings.networkSpeech
        set(value) { settings.networkSpeech = value }

    /** "on-device", "offline", "network" or null (Gemini hears everything). */
    val speechEngine: String? get() = local.recogniser()

    /** Samsung and others stop background apps unless they're exempt from battery saving. */
    val batteryExempt: Boolean
        get() = runCatching {
            val app = getApplication<Application>()
            app.getSystemService(PowerManager::class.java)
                ?.isIgnoringBatteryOptimizations(app.packageName) == true
        }.getOrDefault(false)

    suspend fun saveKey(key: String): String? = session.saveKey(key)

    fun forgetKey() = session.forgetKey()

    /** The mic button: Gemini with a key; without one, a phone-only command turn. */
    fun start() {
        voicePreview.stop()
        if (!state.value.hasKey && local.start()) return
        if (local.active) local.stop()
        session.start()
    }

    fun stop() {
        session.stop("Stop button")
        local.stop()
    }

    fun interrupt() {
        if (local.active) local.stop()
        session.interrupt()
    }

    fun clearChat() = session.clearChat()

    fun permissionAnswered(granted: Boolean) = session.permissionAnswered(granted)

    fun micUnavailable() = session.micUnavailable()

    /** Every build has a wake engine (offline Vosk); debug builds may also have openWakeWord. */
    val wakeWordAvailable: Boolean = WakeEngine.available(app)

    /** Voice samples tune openWakeWord only. */
    val voiceSamplesAvailable: Boolean = WakeWordModel.available(app)

    var handsFree: Boolean
        get() = settings.handsFree
        set(value) {
            settings.handsFree = value
            UsageStats.handsFree(getApplication(), value)
            val app = getApplication<Application>()
            if (!value && !settings.wakeWord) {
                app.stopService(Intent(app, VoiceService::class.java))
            } else {
                VoiceService.start(app)
            }
        }

    var analyticsConsent: Boolean?
        get() = settings.analyticsConsent
        set(value) {
            settings.analyticsConsent = value
            UsageStats.applyConsent(getApplication())
        }

    val wakeWordOn: Boolean get() = Settings(getApplication()).wakeWord

    val voiceSaved: Boolean get() = VoiceProfile.exists(getApplication())

    /** Voice setup: one sample. Pauses the wake listener and any conversation meanwhile. */
    suspend fun recordVoiceSample(speakNow: () -> Unit): VoiceSetup.Sample {
        voicePreview.stop()
        session.stop("voice setup")
        VoiceService.voiceSetup(true)
        delay(MIC_HANDOVER_MS) // let the other mic users close first
        return try {
            VoiceSetup.record(getApplication(), speakNow)
        } finally {
            VoiceService.voiceSetup(false)
        }
    }

    fun saveVoice(windows: List<FloatArray>) {
        VoiceProfile.save(getApplication(), VoiceProfile.create(windows))
        VoiceService.voiceSetup(false) // restarts the listener with the new profile
    }

    fun forgetVoice() {
        VoiceProfile.forget(getApplication())
        VoiceService.voiceSetup(false)
    }

    /** Call while the screen is visible: turning it on starts the listening service. */
    fun setWakeWord(on: Boolean) {
        val app = getApplication<Application>()
        val s = Settings(app)
        s.wakeWord = on
        if (!on) s.handsFree = false
        if (!on && !s.handsFree) {
            app.stopService(Intent(app, VoiceService::class.java))
        } else {
            VoiceService.start(app)
        }
    }

    private companion object {
        const val MIC_HANDOVER_MS = 400L
    }
}
