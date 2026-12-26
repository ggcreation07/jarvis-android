package app.shilex.android.notify

import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.telecom.TelecomManager
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import app.shilex.android.Diag
import app.shilex.android.data.AssistantCategory
import java.util.concurrent.Executor
import kotlin.math.roundToInt

/**
 * Routes active phone-call audio to the phone's loudspeaker and ensures clear playback/voice levels
 * while the AI assistant speaks to the caller on the user's behalf, then restores the previous state.
 */
object CallAudioBridge {
    enum class ExternalAudioKind { None, Bluetooth, WiredOrUsb }

    enum class CallAudioRouteState {
        IDLE,
        LOCAL_SPEAKER_ONLY,
        SPEAKER_UNCONFIRMED,
        EXTERNAL_HEADSET_BLOCKED,
        UPLINK_SILENCED,
        VOIP_BRIDGE_REQUIRED,
    }

    /**
     * Honest runtime capability snapshot verifying whether this app can actually inject AI audio
     * into the cellular call uplink (TELEPHONY_TX) or capture remote caller downlink (RX).
     */
    data class UplinkCapabilityReport(
        val audioModeLabel: String,
        val isDefaultDialer: Boolean,
        val hasModifyPhoneState: Boolean,
        val hasCaptureAudioOutput: Boolean,
        val hasCallAudioInterception: Boolean,
        val speakerRouted: Boolean,
        val externalOutputActive: Boolean,
        val commDeviceLabel: String,
        val cellularUplinkInjectable: Boolean,
        val remoteDownlinkCapturable: Boolean,
        val routeState: CallAudioRouteState,
        val recommendedArchitecture: String,
    ) {
        fun toLogLine(): String =
            "mode=$audioModeLabel, defaultDialer=$isDefaultDialer, " +
                "MODIFY_PHONE_STATE=$hasModifyPhoneState, CAPTURE_AUDIO_OUTPUT=$hasCaptureAudioOutput, " +
                "CALL_AUDIO_INTERCEPTION=$hasCallAudioInterception, " +
                "cellularUplinkInjectable=$cellularUplinkInjectable, remoteDownlinkCapturable=$remoteDownlinkCapturable, " +
                "speakerRouted=$speakerRouted, commDev=$commDeviceLabel, extOut=$externalOutputActive, " +
                "routeState=$routeState, recommended=$recommendedArchitecture"

        fun toUserSummary(): String = when {
            cellularUplinkInjectable ->
                "Privileged cellular uplink permissions present ($commDeviceLabel)."
            externalOutputActive ->
                "Cellular uplink BLOCKED by Android (non-system app). Headset/Bluetooth active — disconnect it to test speakerphone. For true two-way AI calls, use a VoIP/SIP-PSTN bridge."
            !speakerRouted ->
                "Cellular uplink BLOCKED by Android (mode=$audioModeLabel, defaultDialer=$isDefaultDialer). Speaker route unconfirmed ($commDeviceLabel). True two-way AI voice requires a VoIP/PSTN bridge."
            else ->
                "Cellular uplink BLOCKED by Android (MODIFY_PHONE_STATE=false, CAPTURE_AUDIO_OUTPUT=false). Local speakerphone only — modem AEC suppresses speaker echo on remote caller side. True two-way AI voice requires a VoIP/SIP-PSTN bridge."
        }
    }

    private const val PERM_MODIFY_PHONE_STATE = "android.permission.MODIFY_PHONE_STATE"
    private const val PERM_CAPTURE_AUDIO_OUTPUT = "android.permission.CAPTURE_AUDIO_OUTPUT"
    private const val PERM_CALL_AUDIO_INTERCEPTION = "android.permission.CALL_AUDIO_INTERCEPTION"
    private const val REASSERT_COOLDOWN_MS = 450L
    // Keep bounded so a non-dialer app never endlessly fights Telecom or manual earpiece/BT switching.
    private const val MAX_REASSERTS_PER_ENGAGEMENT = 4
    const val STANDARD_STREAM_FRACTION = 1.0f
    const val AEC_SAFE_STREAM_FRACTION = 0.72f

    private var saved = false
    private var engaged = false
    private var activeAecSafe = false
    private var prevSpeaker = false
    private var prevMicMute = false
    private var prevCallVol = -1
    private var prevMediaVol = -1
    private var reassertCount = 0
    private var lastReassertAtMs = 0L
    private var lastFocusState = "NONE"
    private var commListener: Any? = null
    private var modeListener: Any? = null
    private var focusRequest: Any? = null
    private var legacyFocusListener: AudioManager.OnAudioFocusChangeListener? = null
    @Volatile var onRoutingReasserted: ((speakerRouted: Boolean) -> Unit)? = null

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        val label = audioFocusLabel(change)
        lastFocusState = label
        if (change == AudioManager.AUDIOFOCUS_LOSS ||
            change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
        ) {
            Diag.w("call-audio: focus changed to $label (another call/VoIP/media app may be overriding audio)")
        } else {
            Diag.i("call-audio: focus changed to $label")
        }
    }

    @Synchronized
    fun engageSpeakerphone(context: Context, aecSafeMode: Boolean = false): Boolean {
        val appCtx = context.applicationContext
        val audio = appCtx.getSystemService(AudioManager::class.java) ?: return false
        if (!saved) {
            saved = true
            @Suppress("DEPRECATION")
            prevSpeaker = runCatching { audio.isSpeakerphoneOn }.getOrDefault(false)
            prevMicMute = runCatching { audio.isMicrophoneMute }.getOrDefault(false)
            prevCallVol = runCatching { audio.getStreamVolume(AudioManager.STREAM_VOICE_CALL) }.getOrDefault(-1)
            prevMediaVol = runCatching { audio.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(-1)
            reassertCount = 0
        }
        engaged = true
        activeAecSafe = aecSafeMode
        requestCallFocus(audio)
        runCatching { audio.isMicrophoneMute = false }
        clearLegacyBluetoothSco(audio)
        val routedSpeaker = applySpeakerCommunicationDevice(audio)
        @Suppress("DEPRECATION")
        runCatching { audio.isSpeakerphoneOn = true }
        registerCommunicationListener(appCtx, audio)
        registerModeListener(appCtx, audio)
        val mediaFraction = targetStreamFraction(aecSafeMode)
        boostStream(audio, AudioManager.STREAM_VOICE_CALL, STANDARD_STREAM_FRACTION, clampDown = false)
        boostStream(audio, AudioManager.STREAM_MUSIC, mediaFraction, clampDown = aecSafeMode)

        val externalDevices = externalOutputLabels(audio)
        val headset = externalDevices.isNotEmpty()
        val diagSummary = buildDiagSummary(audio, routedSpeaker, externalDevices)
        if (headset) {
            Diag.w("call-audio: external output active ($diagSummary) — TTS/telephony routing may prefer headset")
        } else {
            Diag.i("call-audio: speakerphone engaged ($diagSummary)")
        }
        return !headset && isSpeakerRouted(audio)
    }

    @Synchronized
    fun restore(context: Context) {
        engaged = false
        activeAecSafe = false
        onRoutingReasserted = null
        val audio = context.applicationContext.getSystemService(AudioManager::class.java)
        if (audio != null) {
            unregisterCommunicationListener(audio)
            unregisterModeListener(audio)
            abandonCallFocus(audio)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching { audio.clearCommunicationDevice() }
            }
            @Suppress("DEPRECATION")
            runCatching { audio.isSpeakerphoneOn = prevSpeaker }
            runCatching { audio.isMicrophoneMute = prevMicMute }
            if (prevCallVol >= 0) {
                runCatching { audio.setStreamVolume(AudioManager.STREAM_VOICE_CALL, prevCallVol, 0) }
            }
            if (prevMediaVol >= 0) {
                runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, prevMediaVol, 0) }
            }
        }
        lastFocusState = "NONE"
        if (!saved) return
        saved = false
        prevMicMute = false
        prevCallVol = -1
        prevMediaVol = -1
        reassertCount = 0
        Diag.i("call-audio: audio routing restored")
    }

    fun isSpeakerRouted(context: Context): Boolean {
        val audio = context.getSystemService(AudioManager::class.java) ?: return false
        return isSpeakerRouted(audio)
    }

    fun currentFocusLabel(): String = lastFocusState

    fun activeCommDeviceLabel(context: Context): String {
        val audio = context.applicationContext.getSystemService(AudioManager::class.java) ?: return "none"
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val commType = runCatching { audio.communicationDevice?.type }.getOrNull()
            if (commType != null) deviceTypeLabel(commType) else {
                @Suppress("DEPRECATION")
                if (runCatching { audio.isSpeakerphoneOn }.getOrDefault(false)) "BUILTIN_SPEAKER(legacy)" else "none"
            }
        } else {
            @Suppress("DEPRECATION")
            if (runCatching { audio.isSpeakerphoneOn }.getOrDefault(false)) "BUILTIN_SPEAKER(legacy)" else "none"
        }
    }

    /** Probes actual OS permissions, Telecom dialer role, and audio route on this Android device. */
    fun probeUplinkCapabilities(context: Context, uplinkSilenced: Boolean = false): UplinkCapabilityReport {
        val appCtx = context.applicationContext
        val audio = appCtx.getSystemService(AudioManager::class.java)
        val telecom = appCtx.getSystemService(TelecomManager::class.java)
        val mode = runCatching { audio?.mode ?: AudioManager.MODE_NORMAL }.getOrDefault(AudioManager.MODE_NORMAL)
        val defaultDialer = runCatching {
            telecom?.defaultDialerPackage == appCtx.packageName
        }.getOrDefault(false)
        val hasModifyPhone = ContextCompat.checkSelfPermission(appCtx, PERM_MODIFY_PHONE_STATE) ==
            PackageManager.PERMISSION_GRANTED
        val hasCaptureOut = ContextCompat.checkSelfPermission(appCtx, PERM_CAPTURE_AUDIO_OUTPUT) ==
            PackageManager.PERMISSION_GRANTED
        val hasIntercept = ContextCompat.checkSelfPermission(appCtx, PERM_CALL_AUDIO_INTERCEPTION) ==
            PackageManager.PERMISSION_GRANTED
        val extOut = audio != null && isExternalOutputActive(audio)
        val speakerRouted = audio != null && isSpeakerRouted(audio)
        val commLabel = activeCommDeviceLabel(appCtx)
        return evaluateUplinkCapabilities(
            audioMode = mode,
            isDefaultDialer = defaultDialer,
            hasModifyPhoneState = hasModifyPhone,
            hasCaptureAudioOutput = hasCaptureOut,
            hasCallAudioInterception = hasIntercept,
            speakerRouted = speakerRouted,
            externalOutputActive = extOut,
            commDeviceLabel = commLabel,
            uplinkSilenced = uplinkSilenced,
        )
    }

    internal fun evaluateUplinkCapabilities(
        audioMode: Int,
        isDefaultDialer: Boolean,
        hasModifyPhoneState: Boolean,
        hasCaptureAudioOutput: Boolean,
        hasCallAudioInterception: Boolean,
        speakerRouted: Boolean,
        externalOutputActive: Boolean,
        commDeviceLabel: String,
        uplinkSilenced: Boolean = false,
    ): UplinkCapabilityReport {
        // Android only permits cellular TELEPHONY_TX injection and RX capture for privileged system apps.
        val cellularUplinkInjectable = hasModifyPhoneState && hasCaptureAudioOutput
        val remoteDownlinkCapturable = hasCaptureAudioOutput
        val routeState = when {
            uplinkSilenced -> CallAudioRouteState.UPLINK_SILENCED
            externalOutputActive -> CallAudioRouteState.EXTERNAL_HEADSET_BLOCKED
            !speakerRouted && audioMode != AudioManager.MODE_NORMAL -> CallAudioRouteState.SPEAKER_UNCONFIRMED
            audioMode == AudioManager.MODE_IN_CALL && !cellularUplinkInjectable -> CallAudioRouteState.VOIP_BRIDGE_REQUIRED
            speakerRouted -> CallAudioRouteState.LOCAL_SPEAKER_ONLY
            else -> CallAudioRouteState.IDLE
        }
        val recommended = if (cellularUplinkInjectable) {
            "privileged_telephony_tx"
        } else {
            "voip_sip_pstn_bridge"
        }
        return UplinkCapabilityReport(
            audioModeLabel = audioModeLabel(audioMode),
            isDefaultDialer = isDefaultDialer,
            hasModifyPhoneState = hasModifyPhoneState,
            hasCaptureAudioOutput = hasCaptureAudioOutput,
            hasCallAudioInterception = hasCallAudioInterception,
            speakerRouted = speakerRouted,
            externalOutputActive = externalOutputActive,
            commDeviceLabel = commDeviceLabel,
            cellularUplinkInjectable = cellularUplinkInjectable,
            remoteDownlinkCapturable = remoteDownlinkCapturable,
            routeState = routeState,
            recommendedArchitecture = recommended,
        )
    }

    fun logCapabilityAudit(context: Context, reason: String, uplinkSilenced: Boolean = false): UplinkCapabilityReport {
        val report = probeUplinkCapabilities(context, uplinkSilenced = uplinkSilenced)
        if (!report.cellularUplinkInjectable) {
            Diag.w("call-audio-audit[$reason]: ${report.toLogLine()}")
        } else {
            Diag.i("call-audio-audit[$reason]: ${report.toLogLine()}")
        }
        return report
    }

    fun logSnapshot(context: Context, reason: String) {
        val audio = context.applicationContext.getSystemService(AudioManager::class.java) ?: return
        val externalDevices = externalOutputLabels(audio)
        val routed = isSpeakerRouted(audio)
        Diag.i("call-audio[$reason]: ${buildDiagSummary(audio, routed, externalDevices)}")
    }

    private fun isSpeakerRouted(audio: AudioManager): Boolean {
        if (isExternalOutputActive(audio)) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val commType = runCatching { audio.communicationDevice?.type }.getOrNull()
            if (commType != null) return commType == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        }
        @Suppress("DEPRECATION")
        return runCatching { audio.isSpeakerphoneOn }.getOrDefault(false)
    }

    fun isExternalOutputActive(context: Context): Boolean {
        val audio = context.getSystemService(AudioManager::class.java) ?: return false
        return isExternalOutputActive(audio)
    }

    fun findBuiltInSpeaker(context: Context): AudioDeviceInfo? {
        val audio = context.getSystemService(AudioManager::class.java) ?: return null
        return runCatching {
            audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        }.getOrNull()
    }

    fun findBuiltInMic(context: Context): AudioDeviceInfo? {
        val audio = context.getSystemService(AudioManager::class.java) ?: return null
        return runCatching {
            audio.getDevices(AudioManager.GET_DEVICES_INPUTS)
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        }.getOrNull()
    }

    private fun isExternalOutputActive(audio: AudioManager): Boolean = runCatching {
        audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { classifyExternalDeviceType(it.type) != ExternalAudioKind.None }
    }.getOrDefault(false)

    private fun externalOutputLabels(audio: AudioManager): List<String> = runCatching {
        audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .filter { classifyExternalDeviceType(it.type) != ExternalAudioKind.None }
            .map { deviceTypeLabel(it.type) }
            .distinct()
    }.getOrDefault(emptyList())

    private fun applySpeakerCommunicationDevice(audio: AudioManager): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        return runCatching {
            val speaker = audio.availableCommunicationDevices
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            if (speaker != null) audio.setCommunicationDevice(speaker) else false
        }.onFailure {
            Diag.w("call-audio: setCommunicationDevice failed (${it.javaClass.simpleName})")
        }.getOrDefault(false)
    }

    private fun clearLegacyBluetoothSco(audio: AudioManager) {
        @Suppress("DEPRECATION")
        runCatching {
            if (audio.isBluetoothScoOn) {
                audio.isBluetoothScoOn = false
            }
            audio.stopBluetoothSco()
        }
    }

    private fun registerCommunicationListener(appCtx: Context, audio: AudioManager) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || commListener != null) return
        registerCommunicationListenerApi31(appCtx, audio)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun registerCommunicationListenerApi31(appCtx: Context, audio: AudioManager) {
        val executor = Executor { runnable -> appCtx.mainExecutor.execute(runnable) }
        val listener = AudioManager.OnCommunicationDeviceChangedListener { device ->
            onCommunicationDeviceChanged(audio, device)
        }
        runCatching {
            audio.addOnCommunicationDeviceChangedListener(executor, listener)
            commListener = listener
        }.onFailure {
            Diag.w("call-audio: listener registration failed (${it.javaClass.simpleName})")
        }
    }

    private fun unregisterCommunicationListener(audio: AudioManager) {
        val existing = commListener ?: return
        commListener = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                audio.removeOnCommunicationDeviceChangedListener(existing as AudioManager.OnCommunicationDeviceChangedListener)
            }
        }
    }

    private fun requestCallFocus(audio: AudioManager) {
        // Politely duck rather than hijacking cellular call focus with AUDIOFOCUS_GAIN.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (focusRequest != null) return
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAcceptsDelayedFocusGain(false)
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener(focusChangeListener)
                .build()
            val result = runCatching { audio.requestAudioFocus(req) }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
            lastFocusState = audioFocusRequestLabel(result)
            if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                focusRequest = req
            }
            Diag.i("call-audio: AudioFocus request -> $lastFocusState")
        } else {
            if (legacyFocusListener != null) return
            @Suppress("DEPRECATION")
            val result = runCatching {
                audio.requestAudioFocus(
                    focusChangeListener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK,
                )
            }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
            lastFocusState = audioFocusRequestLabel(result)
            if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                legacyFocusListener = focusChangeListener
            }
            Diag.i("call-audio: AudioFocus request (legacy) -> $lastFocusState")
        }
    }

    private fun abandonCallFocus(audio: AudioManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val existing = focusRequest as? AudioFocusRequest ?: return
            focusRequest = null
            runCatching { audio.abandonAudioFocusRequest(existing) }
        } else {
            val existing = legacyFocusListener ?: return
            legacyFocusListener = null
            @Suppress("DEPRECATION")
            runCatching { audio.abandonAudioFocus(existing) }
        }
    }

    private fun registerModeListener(appCtx: Context, audio: AudioManager) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || modeListener != null) return
        registerModeListenerApi31(appCtx, audio)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun registerModeListenerApi31(appCtx: Context, audio: AudioManager) {
        val executor = Executor { runnable -> appCtx.mainExecutor.execute(runnable) }
        val listener = AudioManager.OnModeChangedListener { mode ->
            onAudioModeChanged(audio, mode)
        }
        runCatching {
            audio.addOnModeChangedListener(executor, listener)
            modeListener = listener
        }.onFailure {
            Diag.w("call-audio: mode listener registration failed (${it.javaClass.simpleName})")
        }
    }

    private fun unregisterModeListener(audio: AudioManager) {
        val existing = modeListener ?: return
        modeListener = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                audio.removeOnModeChangedListener(existing as AudioManager.OnModeChangedListener)
            }
        }
    }

    @Synchronized
    private fun onAudioModeChanged(audio: AudioManager, mode: Int) {
        if (!engaged) return
        val routedBefore = isSpeakerRouted(audio)
        Diag.i("call-audio: audioMode changed to ${audioModeLabel(mode)} (focus=$lastFocusState, speakerRouted=$routedBefore)")
        if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION) {
            if (!routedBefore) {
                reassertSpeakerLocked(audio, "mode->${audioModeLabel(mode)}")
            }
        }
    }

    @Synchronized
    private fun onCommunicationDeviceChanged(audio: AudioManager, device: AudioDeviceInfo?) {
        if (!engaged) return
        val devType = device?.type
        if (!shouldReassertSpeaker(devType)) {
            onRoutingReasserted?.invoke(devType == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
            return
        }
        reassertSpeakerLocked(audio, "comm->${deviceTypeLabel(devType)}")
    }

    private fun reassertSpeakerLocked(audio: AudioManager, cause: String) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastReassertAtMs < REASSERT_COOLDOWN_MS || reassertCount >= MAX_REASSERTS_PER_ENGAGEMENT) {
            Diag.w("call-audio: override detected ($cause), reassert limit reached")
            onRoutingReasserted?.invoke(isSpeakerRouted(audio))
            return
        }
        lastReassertAtMs = now
        reassertCount++
        Diag.w("call-audio: override detected ($cause), reasserting speaker (#$reassertCount)")
        clearLegacyBluetoothSco(audio)
        applySpeakerCommunicationDevice(audio)
        @Suppress("DEPRECATION")
        runCatching { audio.isSpeakerphoneOn = true }
        onRoutingReasserted?.invoke(isSpeakerRouted(audio))
    }

    private fun buildDiagSummary(
        audio: AudioManager,
        routedSpeaker: Boolean,
        externalDevices: List<String>,
    ): String {
        val commType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { audio.communicationDevice?.type }.getOrNull()
        } else {
            null
        }
        @Suppress("DEPRECATION")
        val speakerOn = runCatching { audio.isSpeakerphoneOn }.getOrDefault(false)
        @Suppress("DEPRECATION")
        val btSco = runCatching { audio.isBluetoothScoOn }.getOrDefault(false)
        @Suppress("DEPRECATION")
        val btA2dp = runCatching { audio.isBluetoothA2dpOn }.getOrDefault(false)
        @Suppress("DEPRECATION")
        val wired = runCatching { audio.isWiredHeadsetOn }.getOrDefault(false)
        val callVol = runCatching { audio.getStreamVolume(AudioManager.STREAM_VOICE_CALL) }.getOrDefault(-1)
        val callMax = runCatching { audio.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL) }.getOrDefault(-1)
        val mediaVol = runCatching { audio.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(-1)
        val mediaMax = runCatching { audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(-1)
        val ext = if (externalDevices.isEmpty()) "none" else externalDevices.joinToString("+")
        return "routed=$routedSpeaker, mode=${audioModeLabel(audio.mode)}, comm=${deviceTypeLabel(commType)}, " +
            "spkOn=$speakerOn, focus=$lastFocusState, micMute=${audio.isMicrophoneMute}, " +
            "btSco=$btSco, btA2dp=$btA2dp, wired=$wired, aecSafe=$activeAecSafe, " +
            "callVol=$callVol/$callMax, mediaVol=$mediaVol/$mediaMax, ext=$ext"
    }

    fun buildStatusText(
        caller: String,
        useLiveAi: Boolean,
        externalHeadset: Boolean,
        uplinkSilenced: Boolean = false,
        speakerRouted: Boolean = true,
        aecSafeMode: Boolean = false,
    ): String = when {
        uplinkSilenced && externalHeadset ->
            "Speaker active, uplink silenced (Headset/Bluetooth connected) — disconnect headset; OS blocked mic capture."
        uplinkSilenced ->
            "Speaker active, uplink silenced — OS blocked app mic capture during the call."
        externalHeadset ->
            "Headset/Bluetooth connected — disconnect it so $caller can hear speakerphone audio."
        !speakerRouted ->
            "Speaker route unconfirmed (earpiece/VoIP override?) — $caller may not hear audio."
        useLiveAi && aecSafeMode ->
            "Speaking to $caller on AEC-safe speakerphone (72%). Note: Android blocks direct voice injection into cellular calls."
        useLiveAi ->
            "Speaking to $caller on max speakerphone. Note: Android blocks direct voice injection into cellular calls."
        aecSafeMode ->
            "Speaking busy message to $caller on AEC-safe speakerphone (72%)."
        else ->
            "Speaking busy message to $caller on max speakerphone."
    }

    private fun boostStream(audio: AudioManager, stream: Int, targetFraction: Float, clampDown: Boolean) {
        runCatching {
            val max = audio.getStreamMaxVolume(stream)
            val current = audio.getStreamVolume(stream)
            val target = (max * targetFraction).roundToInt().coerceIn(1, max)
            if (current < target || (clampDown && current > target)) {
                audio.setStreamVolume(stream, target, 0)
            }
        }
    }

    internal fun targetStreamFraction(aecSafeMode: Boolean): Float =
        if (aecSafeMode) AEC_SAFE_STREAM_FRACTION else STANDARD_STREAM_FRACTION

    internal fun audioFocusRequestLabel(result: Int): String = when (result) {
        AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> "GRANTED"
        AudioManager.AUDIOFOCUS_REQUEST_FAILED -> "FAILED"
        AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> "DELAYED"
        else -> "REQ($result)"
    }

    internal fun audioFocusLabel(change: Int): String = when (change) {
        AudioManager.AUDIOFOCUS_GAIN -> "GAIN"
        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT -> "GAIN_TRANSIENT"
        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK -> "GAIN_MAY_DUCK"
        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE -> "GAIN_EXCLUSIVE"
        AudioManager.AUDIOFOCUS_LOSS -> "LOSS"
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> "LOSS_TRANSIENT"
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> "LOSS_CAN_DUCK"
        else -> "FOCUS($change)"
    }

    internal fun classifyExternalDeviceType(type: Int): ExternalAudioKind = when (type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_BLE_BROADCAST,
        AudioDeviceInfo.TYPE_HEARING_AID,
        -> ExternalAudioKind.Bluetooth
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_DEVICE,
        -> ExternalAudioKind.WiredOrUsb
        else -> ExternalAudioKind.None
    }

    internal fun shouldReassertSpeaker(deviceType: Int?): Boolean =
        deviceType != null && deviceType != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER

    internal fun audioModeLabel(mode: Int): String = when (mode) {
        AudioManager.MODE_NORMAL -> "NORMAL"
        AudioManager.MODE_RINGTONE -> "RINGTONE"
        AudioManager.MODE_IN_CALL -> "IN_CALL"
        AudioManager.MODE_IN_COMMUNICATION -> "IN_COMMUNICATION"
        else -> "MODE($mode)"
    }

    internal fun deviceTypeLabel(type: Int?): String = when (type) {
        null -> "none"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "EARPIECE"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "BUILTIN_SPEAKER"
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "BUILTIN_MIC"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "WIRED_HEADSET"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "WIRED_HEADPHONES"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "BT_SCO"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "BT_A2DP"
        AudioDeviceInfo.TYPE_BLE_HEADSET -> "BLE_HEADSET"
        AudioDeviceInfo.TYPE_BLE_SPEAKER -> "BLE_SPEAKER"
        AudioDeviceInfo.TYPE_BLE_BROADCAST -> "BLE_BROADCAST"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "USB_HEADSET"
        AudioDeviceInfo.TYPE_USB_DEVICE -> "USB_DEVICE"
        AudioDeviceInfo.TYPE_HEARING_AID -> "HEARING_AID"
        AudioDeviceInfo.TYPE_TELEPHONY -> "TELEPHONY"
        else -> "DEV($type)"
    }

    /** Offline/no-key spoken busy greeting over speakerphone (default: natural Deshi/Gavthi Marathi). */
    fun busyGreetingText(
        assistantName: String,
        category: AssistantCategory,
        userName: String,
        reason: String,
    ): String {
        val rawOwner = userName.trim()
        val rawReason = reason.trim()
        val cleanReason = when {
            rawReason.isEmpty() || rawReason.equals("abhi busy hain", ignoreCase = true) ->
                "सध्या जरा कामात आहेत"
            else -> rawReason
        }
        val speakVerb = if (category == AssistantCategory.Female) "बोलतेय" else "बोलतोय"
        val endVerb = if (category == AssistantCategory.Female) "सांगून टाकते" else "सांगून टाकतो"
        val possessive = if (category == AssistantCategory.Female) "यांची" else "यांचा"
        val intro = if (rawOwner.isEmpty()) {
            "राम राम, मी $assistantName $speakVerb. ते $cleanReason आणि सध्या फोन घेऊ शकत नाहीत."
        } else {
            "राम राम, मी $assistantName $speakVerb, $rawOwner $possessive असिस्टंट. $rawOwner $cleanReason आणि सध्या फोन घेऊ शकत नाहीत."
        }
        return "$intro काय काम होतं किंवा काही निरोप द्यायचा का? व्हॉट्सॲप किंवा मेसेज करून ठेवा, मी त्यांना लगेच $endVerb. धन्यवाद."
    }
}
