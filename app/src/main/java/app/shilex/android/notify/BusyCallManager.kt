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
    val uplinkSilenced: Boolean = false,
    val speakerRouted: Boolean = false,
    val routedDeviceLabel: String = "",
    val aecSafeMode: Boolean = false,
    val routeState: CallAudioBridge.CallAudioRouteState = CallAudioBridge.CallAudioRouteState.IDLE,
    val uplinkReport: CallAudioBridge.UplinkCapabilityReport? = null,
    val remoteCallerVerified: Boolean = false,
)

/**
 * Coordinates answering a phone call on the user's behalf when they are busy, bridging call audio
 * over speakerphone so the assistant can converse with the caller and summarize what they said.
 */
object BusyCallManager {
    /**
     * Temporarily disabled because Android blocks non-system apps from injecting AI audio into
     * cellular call uplink (TELEPHONY_TX). Call answering & auto-answer for saved numbers remain
     * active — JARVIS answers the call and stays completely silent.
     */
    const val CALL_AI_TALK_ENABLED = false

    private const val AUTO_ANSWER_DELAY_MS = 2_500L
    private val SPEAKER_REENGAGE_DELAYS_MS = longArrayOf(600L, 1_600L, 2_800L, 4_500L)
    private const val OFFLINE_SPEAK_DELAY_MS = 1_100L
    private const val ACOUSTIC_TEST_RESTORE_MS = 5_000L

    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var pendingAutoHandle: Runnable? = null
    private var pendingSpeakGreeting: Runnable? = null
    private var pendingTestRestore: Runnable? = null
    private val pendingSpeakerReengages = mutableListOf<Runnable>()
    private var currentCallerLines = mutableListOf<String>()
    private var currentAssistantLines = mutableListOf<String>()
    private var handledOnlineAi = false
    private var currentAecSafe = false
    private var currentExternalHeadset = false
    private var currentSpeakerRouted = false
    private var currentUplinkSilenced = false
    private var currentRoutedDeviceLabel = ""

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

    private fun scheduleSpeakerReengage(appCtx: Context, aecSafeMode: Boolean) {
        cancelSpeakerReengages()
        synchronized(lock) {
            SPEAKER_REENGAGE_DELAYS_MS.forEach { delayMs ->
                val task = Runnable {
                    if (isHandlingCall) {
                        val routed = CallAudioBridge.engageSpeakerphone(appCtx, aecSafeMode = aecSafeMode)
                        syncRoutingStatus(appCtx, routedHint = routed)
                    }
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
            if (!s.busyAutoAnswer) return@Runnable
            if (IncomingMonitor.callPhase != IncomingMonitor.CallPhase.RINGING || isHandlingCall) return@Runnable
            val call = IncomingMonitor.currentCall
            if (call == null || !call.savedContact) {
                Diag.i("busy-call: auto-answer skipped (not a saved contact: $callerName)")
                return@Runnable
            }
            Diag.i("busy-call: auto-answering saved contact call from $callerName")
            Thread({
                handleCall(appCtx, answerFirst = true, requireSavedContact = true)
            }, "jarvis-busy-auto-answer").apply { isDaemon = true }.start()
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

        if (!CALL_AI_TALK_ENABLED) {
            // Answer-only mode: keep JARVIS completely silent on the active call.
            CallAudioBridge.restore(appCtx)
            main.post {
                LocalTurn.get(appCtx).stop()
                VoiceSession.get(appCtx).setInActiveCall(true)
            }
            Diag.i("busy-call: call answered silently ($caller) — AI call talking is paused")
            return IncomingMonitor.CallOutcome.Done("$caller ka call utha liya hai.")
        }

        val settings = Settings(appCtx)
        val aecSafe = settings.busyAecSafeMode
        val hasKey = KeyVault(appCtx).read(KeyVault.GEMINI_KEY) != null
        val hasMic = ContextCompat.checkSelfPermission(appCtx, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val online = Network.online(appCtx)
        val useLiveAi = hasKey && hasMic && online

        cancelPendingTestRestore()
        val routedOk = CallAudioBridge.engageSpeakerphone(appCtx, aecSafeMode = aecSafe)
        val externalHeadset = CallAudioBridge.isExternalOutputActive(appCtx)
        val speakerRouted = routedOk || CallAudioBridge.isSpeakerRouted(appCtx)
        val actualDeviceLabel = CallAudioBridge.activeCommDeviceLabel(appCtx)
        val uplinkReport = CallAudioBridge.logCapabilityAudit(appCtx, "handle-call")
        val statusText = CallAudioBridge.buildStatusText(
            caller = caller,
            useLiveAi = useLiveAi,
            externalHeadset = externalHeadset,
            uplinkSilenced = false,
            speakerRouted = speakerRouted,
            aecSafeMode = aecSafe,
        )

        synchronized(lock) {
            currentCallerLines.clear()
            currentAssistantLines.clear()
            handledOnlineAi = useLiveAi
            currentAecSafe = aecSafe
            currentExternalHeadset = externalHeadset
            currentSpeakerRouted = speakerRouted
            currentUplinkSilenced = false
            currentRoutedDeviceLabel = actualDeviceLabel
        }

        CallAudioBridge.onRoutingReasserted = { routed ->
            if (isHandlingCall) syncRoutingStatus(appCtx, routedHint = routed)
        }
        CallAudioBridge.logSnapshot(appCtx, "handle-call")

        _state.update {
            it.copy(
                active = true,
                callerName = caller,
                statusText = statusText,
                callerMessages = emptyList(),
                uplinkSilenced = false,
                speakerRouted = speakerRouted,
                routedDeviceLabel = actualDeviceLabel,
                aecSafeMode = aecSafe,
                routeState = uplinkReport.routeState,
                uplinkReport = uplinkReport,
                remoteCallerVerified = uplinkReport.cellularUplinkInjectable,
            )
        }

        scheduleSpeakerReengage(appCtx, aecSafe)

        val uplinkLimitNote = if (!uplinkReport.cellularUplinkInjectable) {
            " Dhyan dein: Android cellular call uplink mein direct AI voice inject karna block karta hai, isliye audio sirf local speakerphone par chalega."
        } else {
            ""
        }

        return if (useLiveAi) {
            main.post {
                LocalTurn.get(appCtx).stop()
                VoiceSession.get(appCtx).startBusyCall(
                    callerName = caller,
                    userName = settings.userName,
                    busyReason = settings.busyCallReason,
                    assistantName = settings.assistantName,
                    assistantCategory = settings.assistantCategory,
                    aecSafeMode = aecSafe,
                )
            }
            val note = when {
                externalHeadset -> " Headset disconnect kar dein taaki speakerphone active ho sake."
                !speakerRouted -> " Warning: speaker route confirm nahi hua; phone speaker check karein."
                else -> ""
            }
            IncomingMonitor.CallOutcome.Done("Call utha liya hai ($caller).$uplinkLimitNote$note")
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
                        LocalTurn.get(appCtx).stop()
                        val routed = CallAudioBridge.engageSpeakerphone(appCtx, aecSafeMode = aecSafe)
                        syncRoutingStatus(appCtx, routedHint = routed)
                        LocalTurn.get(appCtx).speakLoud(
                            greeting,
                            CallAudioBridge.targetStreamFraction(aecSafe),
                            preferMarathi = true,
                        )
                    }
                }
                pendingSpeakGreeting = task
                main.postDelayed(task, OFFLINE_SPEAK_DELAY_MS)
            }
            val note = when {
                externalHeadset -> " Headset disconnect kar dein taaki speakerphone active ho sake."
                !speakerRouted -> " Warning: speaker route confirm nahi hua."
                else -> ""
            }
            IncomingMonitor.CallOutcome.Done("Call utha liya hai ($caller). Speakerphone greeting chalegi.$uplinkLimitNote$note")
        }
    }

    fun onCallOffhook(context: Context) {
        cancelAutoHandle()
        if (!isHandlingCall) return
        val appCtx = context.applicationContext
        val aecSafe = synchronized(lock) { currentAecSafe }
        val routed = CallAudioBridge.engageSpeakerphone(appCtx, aecSafeMode = aecSafe)
        syncRoutingStatus(appCtx, routedHint = routed)
        CallAudioBridge.logSnapshot(appCtx, "offhook")
        scheduleSpeakerReengage(appCtx, aecSafe)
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

    /**
     * Immediately drops Busy Call mode back to normal owner assistant mode (e.g. when the owner
     * interrupts or reports that the call was never actually answered). Does NOT claim a call was
     * handled or save a fake busy-call summary.
     */
    fun abortBusyModeToOwner(context: Context, reason: String) {
        cancelAutoHandle()
        val appCtx = context.applicationContext
        if (!isHandlingCall) return
        Diag.w("busy-call: aborted back to owner mode ($reason)")
        synchronized(lock) {
            pendingSpeakGreeting?.let(main::removeCallbacks)
            pendingSpeakGreeting = null
            pendingSpeakerReengages.forEach(main::removeCallbacks)
            pendingSpeakerReengages.clear()
            currentCallerLines.clear()
            currentAssistantLines.clear()
            currentAecSafe = false
            currentExternalHeadset = false
            currentSpeakerRouted = true
            currentUplinkSilenced = false
            currentRoutedDeviceLabel = ""
        }
        CallAudioBridge.restore(appCtx)
        _state.update {
            it.copy(
                active = false,
                callerName = "",
                statusText = reason,
                callerMessages = emptyList(),
                uplinkSilenced = false,
                speakerRouted = true,
                routedDeviceLabel = "",
                aecSafeMode = false,
            )
        }
    }

    /**
     * Pure detector for Hindi/Hinglish/Marathi/English utterances where the phone owner says
     * they are the owner, that the call wasn't actually answered, or asks JARVIS to stop caller mode.
     */
    fun isOwnerTakeoverOrUnansweredPhrase(text: String): Boolean {
        val t = text.trim().lowercase().replace(Regex("\\s+"), " ")
        if (t.isEmpty()) return false
        return OWNER_ESCAPE_PATTERNS.any { it.containsMatchIn(t) }
    }

    private val OWNER_ESCAPE_PATTERNS = listOf(
        // Owner identifying themselves (Hinglish / Hindi / Marathi / English)
        Regex("""\b(main|me|mein|mai)\s+(tera|tumhara|aapka|apka)?\s*(owner|malik|boss|user|creator)\b"""),
        Regex("""\bi\s*(am|'m)\s+(the\s+|your\s+)?(owner|boss|user|creator)\b"""),
        Regex("""\b(मी|मि)\s+(तुझा|मालक|ओनर|बॉस)\b"""),
        Regex("""\b(मैं|मै|मे)\s+(तेरा|तुम्हारा|आपका)?\s*(ओनर|मालिक|बॉस)\b"""),
        // Reporting that the call was NOT actually answered / picked up / connected
        Regex("""\bcall\s+(ab\s+tak\s+|abhi\s+tak\s+|abhi\s+)?(uthai|utha|uthaya|pick|answer|connect|receive|uchalla|ghetla|lagla)\s*(hi\s+)?(nahi|nhi|na|nai)\b"""),
        Regex("""\bcall\s+(nahi|nhi|na|nai|not)\s+(uthai|utha|uthaya|picked|answered|connected|received|uchalla|ghetla)\b"""),
        Regex("""\b(uthai|utha|uthaya|pick|answer|connect)\s+(hi\s+)?(nahi|nhi|na)\s+(hai|he|hua|hui|kiya|kela|paya)\b"""),
        Regex("""\b(didn't|did\s+not|haven't|have\s+not|wasn't|was\s+not|never)\s+(answer|answered|pick\s+up|picked\s+up|connect|connected)\b"""),
        Regex("""\bnot\s+answered\b|\bno\s+call\s+connected\b|\bcaller\s+nahi\b|\bnot\s+the\s+caller\b|\bcall\s+nahi\s+laga\b"""),
        Regex("""कॉल\s*(अभी\s*तक\s*)?(नहीं|नाही|उठाई\s*नहीं|उठला\s*नाही|उचलला\s*नाही)"""),
        // Direct takeover / exit caller mode commands
        Regex("""\b(take\s+over|stop\s+talking\s+to\s+caller|exit\s+busy\s+(call|mode)|busy\s+mode\s+(band|off))\b"""),
        Regex("""\b(main|me|mein|mai)\s+(baat|bat)\s+(karta|karti|karunga|karungi|kar\s+raha|kar\s+rahi)\b"""),
        Regex("""\b(call\s+mode|caller\s+mode)\s+(band|off|stop)\b"""),
    )

    fun onCallEnded(context: Context) {
        cancelAutoHandle()
        val appCtx = context.applicationContext
        if (!isHandlingCall) return
        finishInternal(appCtx, reasonLabel = null, announceSummary = true)
    }

    fun onAudioCaptureSilenced(context: Context, silenced: Boolean) {
        val appCtx = context.applicationContext
        if (!isHandlingCall) return
        val caller: String
        val usedAi: Boolean
        val ext: Boolean
        val speakerRouted: Boolean
        val aecSafe: Boolean
        synchronized(lock) {
            currentUplinkSilenced = silenced
            usedAi = handledOnlineAi
            ext = currentExternalHeadset
            speakerRouted = currentSpeakerRouted
            aecSafe = currentAecSafe
        }
        caller = _state.value.callerName.ifBlank { "Caller" }
        CallAudioBridge.logSnapshot(appCtx, if (silenced) "capture-silenced" else "capture-unsilenced")
        val updatedStatus = CallAudioBridge.buildStatusText(
            caller = caller,
            useLiveAi = usedAi,
            externalHeadset = ext,
            uplinkSilenced = silenced,
            speakerRouted = speakerRouted,
            aecSafeMode = aecSafe,
        )
        if (silenced) {
            Diag.w("busy-call: Speaker active, uplink silenced — OS blocked app mic capture")
        } else {
            Diag.i("busy-call: mic capture unsilenced")
        }
        _state.update {
            if (!it.active) it
            else it.copy(uplinkSilenced = silenced, statusText = updatedStatus)
        }
    }

    fun onSpeakerTrackRouted(context: Context, deviceType: Int?) {
        if (!isHandlingCall) return
        val appCtx = context.applicationContext
        val label = CallAudioBridge.deviceTypeLabel(deviceType)
        val routed = if (deviceType != null) {
            deviceType == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        } else {
            CallAudioBridge.isSpeakerRouted(appCtx)
        }
        synchronized(lock) {
            currentRoutedDeviceLabel = label
        }
        syncRoutingStatus(appCtx, routedHint = routed, trackLabel = label)
    }

    /** Plays a short guarded AEC-safe speaker test and runs a real Android call-uplink feasibility audit without opening the mic. */
    fun runAcousticTest(context: Context): String {
        val appCtx = context.applicationContext
        if (isHandlingCall) {
            val report = CallAudioBridge.logCapabilityAudit(appCtx, "acoustic-test-during-call", uplinkSilenced = currentUplinkSilenced)
            CallAudioBridge.logSnapshot(appCtx, "acoustic-test-during-call")
            return "${report.toUserSummary()} Logs: tag Shilex."
        }
        val aecSafe = true
        val routed = CallAudioBridge.engageSpeakerphone(appCtx, aecSafeMode = aecSafe)
        val ext = CallAudioBridge.isExternalOutputActive(appCtx)
        val report = CallAudioBridge.logCapabilityAudit(appCtx, "acoustic-test")
        CallAudioBridge.logSnapshot(appCtx, "acoustic-test")
        LocalTurn.get(appCtx).stop()
        LocalTurn.get(appCtx).speakLoud(
            "Local speaker test at 72 percent. Note that Android blocks direct AI voice injection into cellular call uplink.",
            volumeFraction = CallAudioBridge.targetStreamFraction(aecSafe),
        )
        cancelPendingTestRestore()
        val restoreTask = Runnable {
            synchronized(lock) { pendingTestRestore = null }
            if (!isHandlingCall) CallAudioBridge.restore(appCtx)
        }
        synchronized(lock) { pendingTestRestore = restoreTask }
        main.postDelayed(restoreTask, ACOUSTIC_TEST_RESTORE_MS)
        return when {
            ext -> "Headset/Bluetooth active — disconnect it. ${report.toUserSummary()} Logs: tag Shilex."
            !routed -> "Local test played (72%), speaker route unconfirmed (${report.commDeviceLabel}). ${report.toUserSummary()} Logs: tag Shilex."
            else -> "Local test playing at 72% (${report.commDeviceLabel}). ${report.toUserSummary()} Logs: tag Shilex."
        }
    }

    private fun syncRoutingStatus(appCtx: Context, routedHint: Boolean, trackLabel: String? = null) {
        if (!isHandlingCall) return
        val ext = CallAudioBridge.isExternalOutputActive(appCtx)
        val speakerRouted = !ext && (routedHint || CallAudioBridge.isSpeakerRouted(appCtx))
        val caller = _state.value.callerName.ifBlank { "Caller" }
        val usedAi: Boolean
        val silenced: Boolean
        val aecSafe: Boolean
        val devLabel: String
        synchronized(lock) {
            currentExternalHeadset = ext
            currentSpeakerRouted = speakerRouted
            usedAi = handledOnlineAi
            silenced = currentUplinkSilenced
            aecSafe = currentAecSafe
            devLabel = trackLabel ?: currentRoutedDeviceLabel.ifEmpty {
                if (speakerRouted) "BUILTIN_SPEAKER" else ""
            }
            currentRoutedDeviceLabel = devLabel
        }
        val status = CallAudioBridge.buildStatusText(
            caller = caller,
            useLiveAi = usedAi,
            externalHeadset = ext,
            uplinkSilenced = silenced,
            speakerRouted = speakerRouted,
            aecSafeMode = aecSafe,
        )
        val report = CallAudioBridge.probeUplinkCapabilities(appCtx, uplinkSilenced = silenced)
        _state.update {
            if (!it.active) it
            else it.copy(
                speakerRouted = speakerRouted,
                routedDeviceLabel = devLabel,
                statusText = status,
                routeState = report.routeState,
                uplinkReport = report,
                remoteCallerVerified = report.cellularUplinkInjectable,
            )
        }
    }

    private fun cancelPendingTestRestore() {
        synchronized(lock) {
            pendingTestRestore?.let(main::removeCallbacks)
            pendingTestRestore = null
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
        cancelPendingTestRestore()
        synchronized(lock) {
            pendingSpeakGreeting?.let(main::removeCallbacks)
            pendingSpeakGreeting = null
            callerLines = currentCallerLines.toList()
            assistantLines = currentAssistantLines.toList()
            usedAi = handledOnlineAi
            currentCallerLines.clear()
            currentAssistantLines.clear()
            handledOnlineAi = false
            currentAecSafe = false
            currentExternalHeadset = false
            currentSpeakerRouted = false
            currentUplinkSilenced = false
            currentRoutedDeviceLabel = ""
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
                uplinkSilenced = false,
                speakerRouted = false,
                routedDeviceLabel = "",
                aecSafeMode = false,
                routeState = CallAudioBridge.CallAudioRouteState.IDLE,
                uplinkReport = null,
                remoteCallerVerified = false,
            )
        }
        ActivityLog.add(ActivityLog.Entry("Busy call: $caller", summary, local = !usedAi))
        Diag.i("busy-call: finished ($caller, callerLines=${callerLines.size}, saved=true)")

        if (announceSummary && callerLines.isNotEmpty()) {
            val spoken = "$caller ne call par kaha: ${callerLines.joinToString(". ")}"
            main.postDelayed({
                if (!isHandlingCall && IncomingMonitor.callPhase == IncomingMonitor.CallPhase.IDLE) {
                    LocalTurn.get(context).speak(spoken)
                }
            }, 600L)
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
