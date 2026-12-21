package app.shilex.android.notify

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import androidx.annotation.RequiresApi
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

    private const val REASSERT_COOLDOWN_MS = 350L
    private const val MAX_REASSERTS_PER_ENGAGEMENT = 12

    private var saved = false
    private var engaged = false
    private var prevSpeaker = false
    private var prevMicMute = false
    private var prevCallVol = -1
    private var prevMediaVol = -1
    private var reassertCount = 0
    private var lastReassertAtMs = 0L
    private var commListener: Any? = null

    @Synchronized
    fun engageSpeakerphone(context: Context): Boolean {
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
        runCatching { audio.isMicrophoneMute = false }
        clearLegacyBluetoothSco(audio)
        val routedSpeaker = applySpeakerCommunicationDevice(audio)
        @Suppress("DEPRECATION")
        runCatching { audio.isSpeakerphoneOn = true }
        registerCommunicationListener(appCtx, audio)
        boostStream(audio, AudioManager.STREAM_VOICE_CALL, 1.0f)
        boostStream(audio, AudioManager.STREAM_MUSIC, 1.0f)

        val externalDevices = externalOutputLabels(audio)
        val headset = externalDevices.isNotEmpty()
        val diagSummary = buildDiagSummary(audio, routedSpeaker, externalDevices)
        if (headset) {
            Diag.w("call-audio: external output active ($diagSummary) — TTS/telephony routing may prefer headset")
        } else {
            Diag.i("call-audio: speakerphone engaged ($diagSummary)")
        }
        return !headset
    }

    @Synchronized
    fun restore(context: Context) {
        engaged = false
        val audio = context.applicationContext.getSystemService(AudioManager::class.java)
        if (audio != null) {
            unregisterCommunicationListener(audio)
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
        if (!saved) return
        saved = false
        prevMicMute = false
        prevCallVol = -1
        prevMediaVol = -1
        reassertCount = 0
        Diag.i("call-audio: audio routing restored")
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

    @Synchronized
    private fun onCommunicationDeviceChanged(audio: AudioManager, device: AudioDeviceInfo?) {
        if (!engaged) return
        val devType = device?.type
        if (!shouldReassertSpeaker(devType)) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastReassertAtMs < REASSERT_COOLDOWN_MS || reassertCount >= MAX_REASSERTS_PER_ENGAGEMENT) {
            Diag.w("call-audio: communication device switched to ${deviceTypeLabel(devType)} (reassert limit reached)")
            return
        }
        lastReassertAtMs = now
        reassertCount++
        Diag.w("call-audio: communication device drifted to ${deviceTypeLabel(devType)}, reasserting speaker (#$reassertCount)")
        clearLegacyBluetoothSco(audio)
        applySpeakerCommunicationDevice(audio)
        @Suppress("DEPRECATION")
        runCatching { audio.isSpeakerphoneOn = true }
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
        val callVol = runCatching { audio.getStreamVolume(AudioManager.STREAM_VOICE_CALL) }.getOrDefault(-1)
        val callMax = runCatching { audio.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL) }.getOrDefault(-1)
        val mediaVol = runCatching { audio.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(-1)
        val mediaMax = runCatching { audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(-1)
        val ext = if (externalDevices.isEmpty()) "none" else externalDevices.joinToString("+")
        return "routed=$routedSpeaker, mode=${audioModeLabel(audio.mode)}, comm=${deviceTypeLabel(commType)}, " +
            "spkOn=$speakerOn, micMute=${audio.isMicrophoneMute}, callVol=$callVol/$callMax, mediaVol=$mediaVol/$mediaMax, ext=$ext"
    }

    fun buildStatusText(caller: String, useLiveAi: Boolean, externalHeadset: Boolean): String = when {
        externalHeadset ->
            "Headset/Bluetooth connected — disconnect it so $caller can hear speakerphone audio."
        useLiveAi ->
            "Speaking to $caller on max speakerphone. Note: Android blocks direct voice injection into cellular calls."
        else ->
            "Speaking busy message to $caller on max speakerphone."
    }

    private fun boostStream(audio: AudioManager, stream: Int, targetFraction: Float) {
        runCatching {
            val max = audio.getStreamMaxVolume(stream)
            val current = audio.getStreamVolume(stream)
            val target = (max * targetFraction).roundToInt().coerceIn(1, max)
            if (current < target) {
                audio.setStreamVolume(stream, target, 0)
            }
        }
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

    /** Offline/no-key spoken busy greeting over speakerphone. */
    fun busyGreetingText(
        assistantName: String,
        category: AssistantCategory,
        userName: String,
        reason: String,
    ): String {
        val owner = userName.trim().ifEmpty { "mere user" }
        val cleanReason = reason.trim().ifEmpty { "abhi busy hain" }
        val verb = if (category == AssistantCategory.Female) "bol rahi hoon" else "bol raha hoon"
        val endVerb = if (category == AssistantCategory.Female) "pahuncha dungi" else "pahuncha dunga"
        return "Namaste, main $assistantName $verb, $owner ki assistant. " +
            "$owner $cleanReason aur abhi call nahi le sakte. " +
            "Kripya apna message WhatsApp ya SMS kar dein, main unhe turant $endVerb. Dhanyavaad."
    }
}
