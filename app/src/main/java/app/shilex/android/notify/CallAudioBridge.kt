package app.shilex.android.notify

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import app.shilex.android.Diag
import app.shilex.android.data.AssistantCategory
import kotlin.math.roundToInt

/**
 * Routes active phone-call audio to the phone's loudspeaker and ensures clear playback/voice levels
 * while the AI assistant speaks to the caller on the user's behalf, then restores the previous state.
 */
object CallAudioBridge {
    private var saved = false
    private var prevSpeaker = false
    private var prevMicMute = false
    private var prevCallVol = -1
    private var prevMediaVol = -1

    @Synchronized
    fun engageSpeakerphone(context: Context): Boolean {
        val audio = context.getSystemService(AudioManager::class.java) ?: return false
        if (!saved) {
            saved = true
            @Suppress("DEPRECATION")
            prevSpeaker = runCatching { audio.isSpeakerphoneOn }.getOrDefault(false)
            prevMicMute = runCatching { audio.isMicrophoneMute }.getOrDefault(false)
            prevCallVol = runCatching { audio.getStreamVolume(AudioManager.STREAM_VOICE_CALL) }.getOrDefault(-1)
            prevMediaVol = runCatching { audio.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(-1)
        }
        runCatching { audio.isMicrophoneMute = false }
        var routedSpeaker = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                val speaker = audio.availableCommunicationDevices
                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                if (speaker != null) {
                    routedSpeaker = audio.setCommunicationDevice(speaker)
                }
            }.onFailure { Diag.w("call-audio: setCommunicationDevice failed (${it.javaClass.simpleName})") }
        }
        @Suppress("DEPRECATION")
        runCatching { audio.isSpeakerphoneOn = true }
        boostStream(audio, AudioManager.STREAM_VOICE_CALL, 1.0f)
        boostStream(audio, AudioManager.STREAM_MUSIC, 1.0f)
        val headset = isExternalOutputActive(audio)
        if (headset) {
            Diag.w("call-audio: headset/Bluetooth output active — caller may not hear speakerphone audio")
        } else {
            Diag.i("call-audio: speakerphone engaged at 100% (routed=$routedSpeaker, mode=${audio.mode})")
        }
        return !headset
    }

    @Synchronized
    fun restore(context: Context) {
        if (!saved) return
        val audio = context.getSystemService(AudioManager::class.java)
        if (audio != null) {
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
        saved = false
        prevMicMute = false
        prevCallVol = -1
        prevMediaVol = -1
        Diag.i("call-audio: audio routing restored")
    }

    fun isExternalOutputActive(context: Context): Boolean {
        val audio = context.getSystemService(AudioManager::class.java) ?: return false
        return isExternalOutputActive(audio)
    }

    private fun isExternalOutputActive(audio: AudioManager): Boolean = runCatching {
        audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { dev ->
            when (dev.type) {
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER,
                AudioDeviceInfo.TYPE_USB_HEADSET,
                -> true
                else -> false
            }
        }
    }.getOrDefault(false)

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
