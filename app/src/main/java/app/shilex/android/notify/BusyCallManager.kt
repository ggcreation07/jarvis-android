package app.shilex.android.notify

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import app.shilex.android.Diag
import app.shilex.android.assistant.VoiceSession
import app.shilex.android.data.AssistantCategory
import app.shilex.android.data.KeyVault
import app.shilex.android.data.Network
import app.shilex.android.data.Settings
import app.shilex.android.local.ActivityLog
import app.shilex.android.local.LocalTurn
import app.shilex.android.memory.CallMemory
import app.shilex.android.memory.MemoryStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class BusyCallRecord(
    val callerName: String,
    val summary: String,
    val atMillis: Long,
) {
    val timeLabel: String
        get() = SimpleDateFormat("h:mm a", Locale.ENGLISH).format(Date(atMillis))
}

data class BusyCallState(
    val active: Boolean = false,
    val callerName: String = "",
    val statusText: String = "",
    val callerMessages: List<String> = emptyList(),
    val lastRecord: BusyCallRecord? = null,
)

/**
 * Coordinates answering a phone call on the user's behalf when they are busy, bridging call audio
 * over speakerphone so the assistant can converse with the caller and summarize what they said.
 */
object BusyCallManager {
    private const val AUTO_ANSWER_DELAY_MS = 2_500L
    private val SPEAKER_REENGAGE_DELAYS_MS = longArrayOf(600L, 1_600L, 2_800L)
    private const val OFFLINE_SPEAK_DELAY_MS = 1_100L

    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var pendingAutoHandle: Runnable? = null
    private var pendingSpeakGreeting: Runnable? = null
    private val pendingSpeakerReengages = mutableListOf<Runnable>()
    private var currentCallerLines = mutableListOf<String>()
    private var currentAssistantLines = mutableListOf<String>()
    private var handledOnlineAi = false

    private val _state = MutableStateFlow(BusyCallState())
    val state: StateFlow<BusyCallState> = _state.asStateFlow()

    /** Restores the most recent persisted busy call summary after app restart. */
    fun hydrate(context: Context) {
        if (_state.value.lastRecord != null) return
        val latest = runCatching { MemoryStore(context.applicationContext).busyCalls().lastOrNull() }.getOrNull() ?: return
        _state.update {
            if (it.lastRecord != null) it
            else it.copy(lastRecord = BusyCallRecord(latest.callerName, latest.summary, latest.atMillis))
        }
    }

    private fun scheduleSpeakerReengage(appCtx: Context) {
        cancelSpeakerReengages()
        synchronized(lock) {
            SPEAKER_REENGAGE_DELAYS_MS.forEach { delayMs ->
                val task = Runnable {
                    if (isHandlingCall) CallAudioBridge.engageSpeakerphone(appCtx)
                }
                pendingSpeakerReengages.add(task)
                main.postDelayed(task, delayMs)
            }
        }
    }

    private fun cancelSpeakerReengages() {
        synchronized(lock) {
            pendingSpeakerReengages.forEach(main::removeCallbacks)
            pendingSpeakerReengages.clear()
        }
    }

    val isHandlingCall: Boolean
        get() = _state.value.active

    fun scheduleAutoHandle(context: Context, callerName: String) {
        val appCtx = context.applicationContext
        cancelAutoHandle()
        val task = Runnable {
            synchronized(lock) { pendingAutoHandle = null }
            val s = Settings(appCtx)
            if (!s.busyCallMode || !s.busyAutoAnswer) return@Runnable
            if (IncomingMonitor.callPhase != IncomingMonitor.CallPhase.RINGING || isHandlingCall) return@Runnable
            val call = IncomingMonitor.currentCall
            if (call == null || !call.savedContact) {
                Diag.i("busy-call: auto-answer skipped (not a saved contact: $callerName)")
                return@Runnable
            }
            Diag.i("busy-call: auto-answering saved contact call from $callerName")
            handleCall(appCtx, answerFirst = true, requireSavedContact = true)
        }
        synchronized(lock) { pendingAutoHandle = task }
        main.postDelayed(task, AUTO_ANSWER_DELAY_MS)
    }

    fun cancelAutoHandle() {
        synchronized(lock) {
            pendingAutoHandle?.let(main::removeCallbacks)
            pendingAutoHandle = null
        }
    }

    fun handleCall(
        context: Context,
        answerFirst: Boolean = true,
        requireSavedContact: Boolean = false,
    ): IncomingMonitor.CallOutcome {
        val appCtx = context.applicationContext
        cancelAutoHandle()
        val callSnapshot = IncomingMonitor.currentCall
        val caller = callSnapshot?.displayCaller?.takeIf { it.isNotBlank() } ?: "Unknown caller"

        if (requireSavedContact && callSnapshot?.savedContact != true) {
            return IncomingMonitor.CallOutcome.Failed("Auto-answer sirf saved numbers ke liye enabled hai.")
        }

        if (answerFirst && IncomingMonitor.callPhase == IncomingMonitor.CallPhase.RINGING) {
            val answerOutcome = IncomingMonitor.answerCall(appCtx)
            if (answerOutcome !is IncomingMonitor.CallOutcome.Done) {
                return answerOutcome
            }
        } else if (IncomingMonitor.callPhase == IncomingMonitor.CallPhase.IDLE) {
            return IncomingMonitor.CallOutcome.Failed("Abhi koi incoming ya active call nahi hai.")
        }

        val settings = Settings(appCtx)
        val hasKey = KeyVault(appCtx).read(KeyVault.GEMINI_KEY) != null
        val hasMic = ContextCompat.checkSelfPermission(appCtx, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val online = Network.online(appCtx)
        val useLiveAi = hasKey && hasMic && online

        synchronized(lock) {
            currentCallerLines.clear()
            currentAssistantLines.clear()
            handledOnlineAi = useLiveAi
        }

        val externalHeadset = CallAudioBridge.isExternalOutputActive(appCtx)
        val statusText = CallAudioBridge.buildStatusText(caller, useLiveAi, externalHeadset)

        _state.update {
            it.copy(
                active = true,
                callerName = caller,
                statusText = statusText,
                callerMessages = emptyList(),
            )
        }

        CallAudioBridge.engageSpeakerphone(appCtx)
        scheduleSpeakerReengage(appCtx)

        return if (useLiveAi) {
            main.post {
                VoiceSession.get(appCtx).startBusyCall(
                    callerName = caller,
                    userName = settings.userName,
                    busyReason = settings.busyCallReason,
                    assistantName = settings.assistantName,
                    assistantCategory = settings.assistantCategory,
                )
            }
            val verb = if (settings.assistantCategory == AssistantCategory.Female) "rahi" else "raha"
            val note = if (externalHeadset) " Headset disconnect kar dein taaki caller ko speaker ki awaaz jaye." else ""
            IncomingMonitor.CallOutcome.Done("Call utha liya hai, main $caller se speakerphone par baat kar $verb hoon.$note")
        } else {
            val greeting = CallAudioBridge.busyGreetingText(
                assistantName = settings.assistantName,
                category = settings.assistantCategory,
                userName = settings.userName,
                reason = settings.busyCallReason,
            )
            synchronized(lock) {
                currentAssistantLines.add(greeting)
                pendingSpeakGreeting?.let(main::removeCallbacks)
                val task = Runnable {
                    if (isHandlingCall) {
                        CallAudioBridge.engageSpeakerphone(appCtx)
                        LocalTurn.get(appCtx).speakLoud(greeting)
                    }
                }
                pendingSpeakGreeting = task
                main.postDelayed(task, OFFLINE_SPEAK_DELAY_MS)
            }
            val verb = if (settings.assistantCategory == AssistantCategory.Female) "rahi" else "raha"
            IncomingMonitor.CallOutcome.Done("Call utha liya hai aur speakerphone par busy message bol $verb hoon.")
        }
    }

    fun onCallOffhook(context: Context) {
        cancelAutoHandle()
        if (!isHandlingCall) return
        val appCtx = context.applicationContext
        CallAudioBridge.engageSpeakerphone(appCtx)
        scheduleSpeakerReengage(appCtx)
    }

    fun recordSpokenLine(fromCaller: Boolean, text: String) {
        val clean = text.trim()
        if (clean.isEmpty() || !isHandlingCall) return
        val callerSnapshot: List<String>
        synchronized(lock) {
            val target = if (fromCaller) currentCallerLines else currentAssistantLines
            if (target.lastOrNull() != clean) {
                target.add(clean)
            }
            callerSnapshot = currentCallerLines.toList()
        }
        if (fromCaller) {
            _state.update { it.copy(callerMessages = callerSnapshot) }
        }
    }

    fun takeOverByUser(context: Context) {
        val appCtx = context.applicationContext
        if (!isHandlingCall) return
        Diag.i("busy-call: user took over call")
        finishInternal(appCtx, reasonLabel = "You took over the call.", announceSummary = false)
        VoiceSession.get(appCtx).setInActiveCall(IncomingMonitor.callPhase == IncomingMonitor.CallPhase.ACTIVE)
    }

    fun onCallEnded(context: Context) {
        cancelAutoHandle()
        val appCtx = context.applicationContext
        if (!isHandlingCall) return
        finishInternal(appCtx, reasonLabel = null, announceSummary = true)
    }

    fun onAudioCaptureSilenced() {
        _state.update {
            if (!it.active) it
            else it.copy(
                statusText = "Android muted app mic capture during the active call — caller can still hear speakerphone, but live transcription may be blocked by OS.",
            )
        }
    }

    fun dismissSummary() {
        _state.update { it.copy(lastRecord = null) }
    }

    private fun finishInternal(context: Context, reasonLabel: String?, announceSummary: Boolean) {
        val caller = _state.value.callerName.ifBlank { "Caller" }
        val callerLines: List<String>
        val assistantLines: List<String>
        val usedAi: Boolean
        cancelSpeakerReengages()
        synchronized(lock) {
            pendingSpeakGreeting?.let(main::removeCallbacks)
            pendingSpeakGreeting = null
            callerLines = currentCallerLines.toList()
            assistantLines = currentAssistantLines.toList()
            usedAi = handledOnlineAi
            currentCallerLines.clear()
            currentAssistantLines.clear()
            handledOnlineAi = false
        }

        main.post {
            VoiceSession.get(context).finishBusyCall(stopSession = true)
        }
        CallAudioBridge.restore(context)

        val nowMs = System.currentTimeMillis()
        val summary = buildSummary(caller, callerLines, usedAi, reasonLabel)
        val record = BusyCallRecord(
            callerName = caller,
            summary = summary,
            atMillis = nowMs,
        )
        runCatching {
            MemoryStore(context.applicationContext).addBusyCall(
                CallMemory(
                    callerName = caller,
                    summary = summary,
                    callerLines = callerLines,
                    assistantLines = assistantLines,
                    atMillis = nowMs,
                    usedAi = usedAi,
                    seenByOwner = false,
                ),
            )
        }
        _state.update {
            it.copy(
                active = false,
                callerName = "",
                statusText = "",
                callerMessages = emptyList(),
                lastRecord = record,
            )
        }
        ActivityLog.add(ActivityLog.Entry("Busy call: $caller", summary, local = !usedAi))
        Diag.i("busy-call: finished ($caller, callerLines=${callerLines.size}, saved=true)")

        if (announceSummary && callerLines.isNotEmpty()) {
            val spoken = "$caller ne call par kaha: ${callerLines.joinToString(". ")}"
            main.postDelayed({ LocalTurn.get(context).speak(spoken) }, 600L)
        }
    }

    fun buildSummary(
        caller: String,
        callerLines: List<String>,
        usedAi: Boolean,
        overrideNote: String? = null,
    ): String = when {
        callerLines.isNotEmpty() -> callerLines.joinToString(" • ")
        overrideNote != null -> overrideNote
        usedAi -> "$caller ka call attend kiya gaya (koi alag message record nahi hua)."
        else -> "$caller ko busy message suna diya gaya."
    }
}
