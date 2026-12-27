package app.shilex.android.control

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import app.shilex.android.Diag
import app.shilex.android.data.Network
import app.shilex.android.data.NetworkQuality
import app.shilex.android.local.HindiWords
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/** Pure voice-trigger matching and sizing rules for live voice-started screen sharing. */
object ScreenShareIntent {
    private val STOP_PHRASES = Regex(
        """\b(screen\s*shar(e|ing)\s*(band|off|stop|rok|roko|close|khatam)|""" +
            """stop\s*(screen\s*shar(e|ing)|sharing(\s+my)?\s+screen|watching(\s+my)?\s+screen|looking\s+at(\s+my)?\s+screen|screen\s+share)|""" +
            """screen\s*(dekhna\s*band|band\s*karo|band\s*kar\s*do|dekhna\s*roko))\b""",
        RegexOption.IGNORE_CASE,
    )
    private val START_PHRASES = Regex(
        """\b((mere\s+phone\s+ki\s+|phone\s+ki\s+|meri\s+|mera\s+|live\s+|my\s+|phone\s+)?screen\s*(dekho|dekh|dekhna|dekh\s+rahe|dekh\s+sakte|share(\s+karo|\s+kar\s+do|\s+chalu|\s+on|\s+start)?|sharing(\s+on|\s+start|\s+chalu)?)|""" +
            """(share|look\s+at|see|watch|view)\s+(my\s+)?(phone\s+)?screen|""" +
            """start\s+screen\s*shar(e|ing)|screen\s*share\s*(karo|kar\s+do|chalu|on|start))\b""",
        RegexOption.IGNORE_CASE,
    )

    fun matchesStop(text: String): Boolean {
        val clean = normalize(text)
        return clean.isNotEmpty() && STOP_PHRASES.containsMatchIn(clean)
    }

    fun matchesStart(text: String): Boolean {
        val clean = normalize(text)
        if (clean.isEmpty() || matchesStop(clean)) return false
        return START_PHRASES.containsMatchIn(clean)
    }

    private fun normalize(text: String): String =
        HindiWords.latin(text)
            .lowercase()
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
}

/** Pure frame scaling & privacy checks for live screen sharing (unit-tested). */
object ScreenShareRules {
    const val DEFAULT_MAX_SIDE = 768
    const val DEFAULT_JPEG_QUALITY = 62
    const val DEFAULT_INTERVAL_MS = 1_200L
    const val POOR_NETWORK_MAX_SIDE = 512
    const val POOR_NETWORK_JPEG_QUALITY = 42
    const val POOR_NETWORK_INTERVAL_MS = 2_400L

    fun scaleSize(width: Int, height: Int, maxSide: Int = DEFAULT_MAX_SIDE): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return 0 to 0
        val longest = maxOf(width, height)
        if (longest <= maxSide) return width to height
        val ratio = maxSide.toFloat() / longest.toFloat()
        return (width * ratio).toInt().coerceAtLeast(1) to (height * ratio).toInt().coerceAtLeast(1)
    }

    /** Never stream frames from banking, UPI, password manager, or Play Store screens, or while locked. */
    fun mayCapture(packageName: String, locked: Boolean): Boolean =
        !locked && !ControlRules.blocked(packageName)
}

/** Result returned when starting or stopping live screen sharing. */
data class ScreenShareOutcome(val ok: Boolean, val code: String, val message: String)

/**
 * Streams live phone screen frames (JPEG) to Gemini Live over the active session using
 * [ControlService.screenshot] (silent on Android 11+, zero extra UI toggle or dialog).
 * Automatically skips locked, banking, UPI, password, and Play Store screens.
 */
class ScreenShare(
    private val context: Context,
    private val scope: CoroutineScope,
    private val isSessionReady: () -> Boolean,
    private val onFrame: (ByteArray) -> Unit,
) {
    private var job: Job? = null

    @Volatile var active: Boolean = false
        private set

    fun start(): ScreenShareOutcome {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return ScreenShareOutcome(
                ok = false,
                code = "unsupported",
                message = "Live screen sharing ke liye Android 11 ya usse naya version chahiye.",
            )
        }
        val service = ControlService.instance
            ?: return ScreenShareOutcome(
                ok = false,
                code = "control_off",
                message = "Screen dekhne ke liye Settings me Phone control (Accessibility) on karein.",
            )
        if (active && job?.isActive == true) {
            return ScreenShareOutcome(
                ok = true,
                code = "already_sharing",
                message = "Main pehle se aapki live screen dekh raha hoon.",
            )
        }
        service.overlay.stopped = false
        active = true
        Diag.i("screen-share: started")
        job = scope.launch {
            var skippedBlocked = false
            try {
                while (isActive && active) {
                    val currentService = ControlService.instance
                    if (currentService == null || currentService.overlay.stopped) {
                        Diag.i("screen-share: stopped (control off or user pressed Stop)")
                        break
                    }
                    if (!isSessionReady()) {
                        delay(WAIT_READY_MS)
                        continue
                    }
                    val pkg = currentService.foregroundPackage()
                    val locked = LockedUse.locked(context)
                    if (!ScreenShareRules.mayCapture(pkg, locked)) {
                        if (!skippedBlocked) {
                            Diag.i("screen-share: paused on protected/locked screen")
                            skippedBlocked = true
                        }
                        delay(ScreenShareRules.DEFAULT_INTERVAL_MS)
                        continue
                    }
                    skippedBlocked = false
                    val netQuality = Network.assess(context).quality
                    if (netQuality == NetworkQuality.Offline) {
                        delay(WAIT_READY_MS)
                        continue
                    }
                    val poorNet = netQuality == NetworkQuality.Poor
                    val maxSide = if (poorNet) ScreenShareRules.POOR_NETWORK_MAX_SIDE else ScreenShareRules.DEFAULT_MAX_SIDE
                    val quality = if (poorNet) ScreenShareRules.POOR_NETWORK_JPEG_QUALITY else ScreenShareRules.DEFAULT_JPEG_QUALITY
                    val intervalMs = if (poorNet) ScreenShareRules.POOR_NETWORK_INTERVAL_MS else ScreenShareRules.DEFAULT_INTERVAL_MS
                    val shot = currentService.screenshot()
                    if (shot != null) {
                        val jpeg = encodeFrame(shot, maxSide = maxSide, jpegQuality = quality)
                        if (jpeg != null && active && isSessionReady()) {
                            onFrame(jpeg)
                        }
                    }
                    delay(intervalMs)
                }
            } finally {
                active = false
                job = null
                Diag.i("screen-share: stopped")
            }
        }
        return ScreenShareOutcome(
            ok = true,
            code = "started",
            message = "Screen sharing chalu ho gayi hai, main aapki live screen dekh raha hoon.",
        )
    }

    fun stop(): ScreenShareOutcome {
        val wasActive = active || job != null
        active = false
        job?.cancel()
        job = null
        return if (wasActive) {
            ScreenShareOutcome(ok = true, code = "stopped", message = "Screen sharing band kar di hai.")
        } else {
            ScreenShareOutcome(ok = true, code = "not_sharing", message = "Abhi screen sharing chalu nahi hai.")
        }
    }

    private suspend fun encodeFrame(
        raw: Bitmap,
        maxSide: Int = ScreenShareRules.DEFAULT_MAX_SIDE,
        jpegQuality: Int = ScreenShareRules.DEFAULT_JPEG_QUALITY,
    ): ByteArray? = withContext(Dispatchers.Default) {
        var scaled: Bitmap? = null
        try {
            val (w, h) = ScreenShareRules.scaleSize(raw.width, raw.height, maxSide)
            if (w <= 0 || h <= 0) return@withContext null
            val target = if (w != raw.width || h != raw.height) {
                Bitmap.createScaledBitmap(raw, w, h, true).also { scaled = it }
            } else {
                raw
            }
            ByteArrayOutputStream().also { out ->
                target.compress(Bitmap.CompressFormat.JPEG, jpegQuality, out)
            }.toByteArray()
        } catch (e: Exception) {
            Diag.w("screen-share: encode failed (${e.javaClass.simpleName})")
            null
        } finally {
            if (scaled != null && scaled !== raw && !scaled!!.isRecycled) scaled!!.recycle()
            if (!raw.isRecycled) raw.recycle()
        }
    }

    private companion object {
        const val WAIT_READY_MS = 400L
    }
}
