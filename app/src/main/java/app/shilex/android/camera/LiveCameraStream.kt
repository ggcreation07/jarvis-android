package app.shilex.android.camera

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.content.ContextCompat
import app.shilex.android.Diag
import app.shilex.android.control.LockedUse
import app.shilex.android.data.Network
import app.shilex.android.data.NetworkQuality
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/** Outcome returned when starting, switching, or stopping live camera video streaming. */
data class LiveCameraOutcome(val ok: Boolean, val code: String, val message: String)

/** Pure rules for live camera frame sizing and network pacing. */
object LiveCameraRules {
    const val DEFAULT_MAX_SIDE = 640
    const val DEFAULT_JPEG_QUALITY = 58
    const val DEFAULT_INTERVAL_MS = 1_500L
    const val POOR_NETWORK_MAX_SIDE = 448
    const val POOR_NETWORK_JPEG_QUALITY = 40
    const val POOR_NETWORK_INTERVAL_MS = 2_800L

    fun scaleSize(width: Int, height: Int, maxSide: Int = DEFAULT_MAX_SIDE): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return 0 to 0
        val longest = maxOf(width, height)
        if (longest <= maxSide) return width to height
        val ratio = maxSide.toDouble() / longest.toDouble()
        return kotlin.math.round(width * ratio).toInt().coerceAtLeast(1) to
            kotlin.math.round(height * ratio).toInt().coerceAtLeast(1)
    }
}

/**
 * Continuously streams silent camera frames into Gemini Live (`realtimeInput.video`)
 * without showing any camera preview UI. Reuses [SilentCameraCapture] so lens access is
 * serialized safely with one-shot `camera_see` calls and never collides on Camera2 hardware.
 */
class LiveCameraStream(
    private val context: Context,
    private val scope: CoroutineScope,
    private val isSessionReady: () -> Boolean,
    private val onFrame: (ByteArray) -> Unit,
) {
    private var job: Job? = null

    @Volatile var active: Boolean = false
        private set

    @Volatile var currentLens: CameraLens = CameraLens.Back
        private set

    fun start(lens: CameraLens): LiveCameraOutcome {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            return LiveCameraOutcome(
                ok = false,
                code = "needs_permission",
                message = "Live camera stream ke liye Camera permission allow karein.",
            )
        }
        val previousLens = currentLens
        currentLens = lens
        if (active && job?.isActive == true) {
            return if (previousLens != lens) {
                LiveCameraOutcome(
                    ok = true,
                    code = "switched",
                    message = "Live camera ko ${lens.label.lowercase()} lens par switch kar diya hai.",
                )
            } else {
                LiveCameraOutcome(
                    ok = true,
                    code = "already_streaming",
                    message = "Main pehle se ${lens.label.lowercase()} live camera dekh raha hoon.",
                )
            }
        }
        active = true
        Diag.i("live-camera: started (${lens.id})")
        job = scope.launch {
            var failures = 0
            try {
                while (isActive && active) {
                    if (!isSessionReady()) {
                        delay(WAIT_READY_MS)
                        continue
                    }
                    if (LockedUse.locked(context)) {
                        delay(LiveCameraRules.DEFAULT_INTERVAL_MS)
                        continue
                    }
                    val netQuality = Network.assess(context).quality
                    if (netQuality == NetworkQuality.Offline) {
                        delay(WAIT_READY_MS)
                        continue
                    }
                    val poorNet = netQuality == NetworkQuality.Poor
                    val maxSide = if (poorNet) LiveCameraRules.POOR_NETWORK_MAX_SIDE else LiveCameraRules.DEFAULT_MAX_SIDE
                    val quality = if (poorNet) LiveCameraRules.POOR_NETWORK_JPEG_QUALITY else LiveCameraRules.DEFAULT_JPEG_QUALITY
                    val intervalMs = if (poorNet) LiveCameraRules.POOR_NETWORK_INTERVAL_MS else LiveCameraRules.DEFAULT_INTERVAL_MS

                    when (val shot = SilentCameraCapture.captureSingleFrame(context, currentLens)) {
                        is SilentCameraCapture.Outcome.Captured -> {
                            failures = 0
                            val resized = downscaleJpeg(shot.jpeg, maxSide = maxSide, quality = quality)
                            if (resized != null && active && isSessionReady()) {
                                onFrame(resized)
                            }
                        }
                        is SilentCameraCapture.Outcome.Failed -> {
                            failures++
                            Diag.w("live-camera: frame skipped (${shot.code}, n=$failures)")
                            if (shot.code == "needs_permission" || shot.code == "no_camera" || failures >= MAX_CONSECUTIVE_FAILURES) {
                                break
                            }
                        }
                    }
                    delay(intervalMs)
                }
            } finally {
                active = false
                job = null
                Diag.i("live-camera: stopped")
            }
        }
        return LiveCameraOutcome(
            ok = true,
            code = "started",
            message = "Live ${lens.label.lowercase()} camera chalu ho gaya hai. Jo dikhana ho dikhao, main real-time dekh raha hoon.",
        )
    }

    fun stop(): LiveCameraOutcome {
        val wasActive = active || job != null
        active = false
        job?.cancel()
        job = null
        return if (wasActive) {
            LiveCameraOutcome(ok = true, code = "stopped", message = "Live camera stream band kar diya hai.")
        } else {
            LiveCameraOutcome(ok = true, code = "not_streaming", message = "Abhi live camera stream chalu nahi hai.")
        }
    }

    private suspend fun downscaleJpeg(rawBytes: ByteArray, maxSide: Int, quality: Int): ByteArray? =
        withContext(Dispatchers.Default) {
            val raw = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: return@withContext null
            var scaled: Bitmap? = null
            try {
                val (w, h) = LiveCameraRules.scaleSize(raw.width, raw.height, maxSide)
                if (w <= 0 || h <= 0) return@withContext null
                val target = if (w != raw.width || h != raw.height) {
                    Bitmap.createScaledBitmap(raw, w, h, true).also { scaled = it }
                } else {
                    raw
                }
                ByteArrayOutputStream().also { out ->
                    target.compress(Bitmap.CompressFormat.JPEG, quality, out)
                }.toByteArray()
            } catch (_: Exception) {
                null
            } finally {
                if (scaled != null && scaled !== raw && !scaled!!.isRecycled) scaled!!.recycle()
                if (!raw.isRecycled) raw.recycle()
            }
        }

    private companion object {
        const val WAIT_READY_MS = 450L
        const val MAX_CONSECUTIVE_FAILURES = 4
    }
}
