package app.shilex.android.audio

import android.media.AudioDeviceInfo
import android.media.MediaRecorder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothMicRouterTest {
    @Test
    fun bluetoothSourcesPrioritizeVoiceCommunication() {
        assertEquals(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MicRecorder.BLUETOOTH_SOURCES.first(),
        )
        assertTrue(
            MicRecorder.BLUETOOTH_SOURCES.contains(MediaRecorder.AudioSource.VOICE_RECOGNITION),
        )
    }

    @Test
    fun prefersBleHeadsetOverClassicScoForCommDevice() {
        assertEquals(
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            BluetoothMicRouter.pickPreferredBluetoothType(
                listOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET),
            ),
        )
        assertEquals(
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            BluetoothMicRouter.pickPreferredBluetoothType(
                listOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE),
            ),
        )
        assertNull(
            BluetoothMicRouter.pickPreferredBluetoothType(
                listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE),
            ),
        )
    }

    @Test
    fun preferredInputOrderSelectsBleThenScoThenUsbThenWired() {
        assertEquals(
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            BluetoothMicRouter.pickPreferredInputType(
                listOf(
                    AudioDeviceInfo.TYPE_BUILTIN_MIC,
                    AudioDeviceInfo.TYPE_WIRED_HEADSET,
                    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                    AudioDeviceInfo.TYPE_BLE_HEADSET,
                ),
            ),
        )
        assertEquals(
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            BluetoothMicRouter.pickPreferredInputType(
                listOf(
                    AudioDeviceInfo.TYPE_BUILTIN_MIC,
                    AudioDeviceInfo.TYPE_WIRED_HEADSET,
                    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                ),
            ),
        )
        assertEquals(
            AudioDeviceInfo.TYPE_USB_HEADSET,
            BluetoothMicRouter.pickPreferredInputType(
                listOf(AudioDeviceInfo.TYPE_BUILTIN_MIC, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET),
            ),
        )
        assertEquals(
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            BluetoothMicRouter.pickPreferredInputType(
                listOf(AudioDeviceInfo.TYPE_BUILTIN_MIC, AudioDeviceInfo.TYPE_WIRED_HEADSET),
            ),
        )
        assertNull(
            BluetoothMicRouter.pickPreferredInputType(
                listOf(AudioDeviceInfo.TYPE_BUILTIN_MIC),
            ),
        )
    }

    @Test
    fun detectsBluetoothCapableDevicesWithAndWithoutA2dpInference() {
        // Explicit SCO/BLE input or output always counts
        assertTrue(
            BluetoothMicRouter.hasBluetoothCapableDevice(
                inputTypes = emptyList(),
                outputTypes = listOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO),
                allowA2dpInference = false,
            ),
        )
        assertTrue(
            BluetoothMicRouter.hasBluetoothCapableDevice(
                inputTypes = listOf(AudioDeviceInfo.TYPE_BLE_HEADSET),
                outputTypes = emptyList(),
                allowA2dpInference = false,
            ),
        )
        // Output-only A2DP speaker does not trigger SCO on API 31+ when allowA2dpInference=false
        assertFalse(
            BluetoothMicRouter.hasBluetoothCapableDevice(
                inputTypes = listOf(AudioDeviceInfo.TYPE_BUILTIN_MIC),
                outputTypes = listOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP),
                allowA2dpInference = false,
            ),
        )
        // Pre-API 31 SCO off-call fallback still activates when A2DP earbuds are paired
        assertTrue(
            BluetoothMicRouter.hasBluetoothCapableDevice(
                inputTypes = listOf(AudioDeviceInfo.TYPE_BUILTIN_MIC),
                outputTypes = listOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP),
                allowA2dpInference = true,
            ),
        )
    }
}
