package app.shilex.android.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import app.shilex.android.Diag

/**
 * Routes microphone input (and matching bidirectional audio link) to connected Bluetooth
 * earbuds/headsets (BLE Audio LE Headset or Classic Bluetooth HFP SCO), as well as wired/USB
 * headsets when present, and restores the previous [AudioManager] state cleanly on release.
 */
object BluetoothMicRouter {
    data class Route(
        val bluetoothActive: Boolean = false,
        val preferredInput: AudioDeviceInfo? = null,
        val routedLabel: String = "built-in",
    )

    private var saved = false
    private var activeCount = 0
    private var prevMode = AudioManager.MODE_NORMAL
    private var prevScoOn = false
    private var btEngaged = false

    @Synchronized
    fun acquire(context: Context): Route {
        val audio = context.applicationContext.getSystemService(AudioManager::class.java) ?: return Route()
        val inputs = runCatching { audio.getDevices(AudioManager.GET_DEVICES_INPUTS).toList() }.getOrDefault(emptyList())
        val outputs = runCatching { audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList() }.getOrDefault(emptyList())

        val commDevice = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            findBluetoothCommDevice(audio)
        } else {
            null
        }
        val allowA2dpInference = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            false
        } else {
            @Suppress("DEPRECATION")
            runCatching { audio.isBluetoothScoAvailableOffCall }.getOrDefault(true)
        }
        val btConnected = commDevice != null ||
            hasBluetoothCapableDevice(
                inputTypes = inputs.map { it.type },
                outputTypes = outputs.map { it.type },
                allowA2dpInference = allowA2dpInference,
            )

        activeCount++
        if (btConnected) {
            if (!saved) {
                saved = true
                prevMode = runCatching { audio.mode }.getOrDefault(AudioManager.MODE_NORMAL)
                @Suppress("DEPRECATION")
                prevScoOn = runCatching { audio.isBluetoothScoOn }.getOrDefault(false)
            }
            if (!btEngaged) {
                btEngaged = activateBluetoothRoute(audio, commDevice)
            }
        }

        val updatedInputs = if (btConnected) {
            runCatching { audio.getDevices(AudioManager.GET_DEVICES_INPUTS).toList() }.getOrDefault(inputs)
        } else {
            inputs
        }
        val preferred = selectPreferredInputDevice(updatedInputs)
        val label = when {
            preferred != null -> deviceLabel(preferred)
            commDevice != null -> typeLabel(commDevice.type)
            btEngaged -> "BT_SCO"
            else -> "built-in"
        }
        if (btEngaged || preferred != null) {
            Diag.i("bt-audio: route acquired (bt=$btEngaged, preferred=$label, comm=${typeLabel(commDevice?.type)}, mode=${audio.mode})")
        }
        return Route(
            bluetoothActive = btEngaged,
            preferredInput = preferred,
            routedLabel = label,
        )
    }

    /** Returns true when a Bluetooth headset/earbud capable of voice capture is connected. */
    fun hasBluetoothEndpoint(context: Context): Boolean {
        val audio = context.applicationContext.getSystemService(AudioManager::class.java) ?: return false
        val inputs = runCatching { audio.getDevices(AudioManager.GET_DEVICES_INPUTS).toList() }.getOrDefault(emptyList())
        val outputs = runCatching { audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList() }.getOrDefault(emptyList())
        val comm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) findBluetoothCommDevice(audio) != null else false
        val allowA2dp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            false
        } else {
            @Suppress("DEPRECATION")
            runCatching { audio.isBluetoothScoAvailableOffCall }.getOrDefault(true)
        }
        return comm || hasBluetoothCapableDevice(
            inputTypes = inputs.map { it.type },
            outputTypes = outputs.map { it.type },
            allowA2dpInference = allowA2dp,
        )
    }

    /** Returns the best currently connected headset input device (refreshable after SCO connects). */
    fun findPreferredInput(context: Context): AudioDeviceInfo? {
        val audio = context.applicationContext.getSystemService(AudioManager::class.java) ?: return null
        val inputs = runCatching { audio.getDevices(AudioManager.GET_DEVICES_INPUTS).toList() }.getOrDefault(emptyList())
        return selectPreferredInputDevice(inputs)
    }

    @Synchronized
    fun release(context: Context) {
        if (activeCount > 0) activeCount--
        if (activeCount > 0) return
        val audio = context.applicationContext.getSystemService(AudioManager::class.java)
        if (audio != null && (btEngaged || saved)) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching { audio.clearCommunicationDevice() }
            }
            @Suppress("DEPRECATION")
            runCatching {
                audio.stopBluetoothSco()
                audio.isBluetoothScoOn = prevScoOn
            }
            if (prevMode != AudioManager.MODE_IN_CALL && runCatching { audio.mode }.getOrNull() != AudioManager.MODE_IN_CALL) {
                runCatching { audio.mode = prevMode }
            }
            Diag.i("bt-audio: route released (restored mode=$prevMode)")
        }
        btEngaged = false
        saved = false
        prevMode = AudioManager.MODE_NORMAL
        prevScoOn = false
    }

    private fun activateBluetoothRoute(audio: AudioManager, commDevice: AudioDeviceInfo?): Boolean {
        val currentMode = runCatching { audio.mode }.getOrDefault(AudioManager.MODE_NORMAL)
        if (currentMode == AudioManager.MODE_NORMAL || currentMode == AudioManager.MODE_IN_COMMUNICATION) {
            runCatching { audio.mode = AudioManager.MODE_IN_COMMUNICATION }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && commDevice != null) {
            val applied = runCatching { audio.setCommunicationDevice(commDevice) }
                .onFailure { Diag.w("bt-audio: setCommunicationDevice failed (${it.javaClass.simpleName})") }
                .getOrDefault(false)
            if (applied) return true
        }
        // Fallback for API 26-30 or OEM drivers where setCommunicationDevice returns false for HFP SCO.
        @Suppress("DEPRECATION")
        return runCatching {
            audio.isBluetoothScoOn = true
            audio.startBluetoothSco()
            true
        }.onFailure {
            Diag.w("bt-audio: startBluetoothSco failed (${it.javaClass.simpleName})")
        }.getOrDefault(false)
    }

    private fun findBluetoothCommDevice(audio: AudioManager): AudioDeviceInfo? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        val available = runCatching { audio.availableCommunicationDevices }.getOrDefault(emptyList())
        val wantedType = pickPreferredBluetoothType(available.map { it.type }) ?: return null
        return available.firstOrNull { it.type == wantedType }
    }

    private fun selectPreferredInputDevice(inputs: List<AudioDeviceInfo>): AudioDeviceInfo? {
        val wantedType = pickPreferredInputType(inputs.map { it.type }) ?: return null
        return inputs.firstOrNull { it.type == wantedType }
    }

    internal fun pickPreferredBluetoothType(types: Collection<Int>): Int? = when {
        AudioDeviceInfo.TYPE_BLE_HEADSET in types -> AudioDeviceInfo.TYPE_BLE_HEADSET
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO in types -> AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        else -> null
    }

    internal fun pickPreferredInputType(inputTypes: Collection<Int>): Int? = when {
        AudioDeviceInfo.TYPE_BLE_HEADSET in inputTypes -> AudioDeviceInfo.TYPE_BLE_HEADSET
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO in inputTypes -> AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        AudioDeviceInfo.TYPE_USB_HEADSET in inputTypes -> AudioDeviceInfo.TYPE_USB_HEADSET
        AudioDeviceInfo.TYPE_WIRED_HEADSET in inputTypes -> AudioDeviceInfo.TYPE_WIRED_HEADSET
        else -> null
    }

    internal fun hasBluetoothCapableDevice(
        inputTypes: Collection<Int>,
        outputTypes: Collection<Int>,
        allowA2dpInference: Boolean = true,
    ): Boolean = inputTypes.any(::isBluetoothCommType) ||
        outputTypes.any { it == AudioDeviceInfo.TYPE_BLE_HEADSET || it == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || (allowA2dpInference && it == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) }

    internal fun isBluetoothCommType(type: Int): Boolean =
        type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO

    internal fun isBluetoothAudioDeviceType(type: Int): Boolean =
        type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
            type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP

    private fun isBluetoothOutputCapableForHfp(type: Int): Boolean =
        type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
            type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP

    private fun deviceLabel(device: AudioDeviceInfo): String {
        val product = device.productName?.toString()?.trim().orEmpty()
        val type = typeLabel(device.type)
        return if (product.isNotEmpty()) "$type($product)" else type
    }

    internal fun typeLabel(type: Int?): String = when (type) {
        null -> "none"
        AudioDeviceInfo.TYPE_BLE_HEADSET -> "BLE_HEADSET"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "BT_SCO"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "BT_A2DP"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "USB_HEADSET"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "WIRED_HEADSET"
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "BUILTIN_MIC"
        else -> "DEV($type)"
    }
}
