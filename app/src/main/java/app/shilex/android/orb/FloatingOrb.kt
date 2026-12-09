package app.shilex.android.orb

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings as AndroidSettings
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.shilex.android.Branding
import app.shilex.android.Diag
import app.shilex.android.MainActivity
import app.shilex.android.assistant.Phase
import app.shilex.android.assistant.VoiceSession
import app.shilex.android.data.Settings
import app.shilex.android.local.LocalPhase
import app.shilex.android.local.LocalTurn
import app.shilex.android.ui.Orb
import app.shilex.android.ui.ShilexTheme
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Animated circle Orb floating over other apps: defaults to bottom center so the user can keep
 * using other apps while talking continuously. Tap to talk or cut in, double-tap to type,
 * drag to move. Shown automatically whenever a voice conversation is active over other apps,
 * or always when the "Floating orb" setting is on.
 */
object FloatingOrb {
    private val main = Handler(Looper.getMainLooper())
    private var host: OverlayHost? = null
    private var params: WindowManager.LayoutParams? = null

    /** True while MainActivity is in front (which already displays the full-screen orb). */
    @Volatile var appVisible = false

    fun allowed(context: Context) = AndroidSettings.canDrawOverlays(context)

    /** Shows or hides the orb to match active sessions, setting, permission, and screen visibility. */
    fun sync(context: Context) {
        val app = context.applicationContext
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { sync(app) }
            return
        }
        val sessionActive = VoiceSession.get(app).active || LocalTurn.get(app).active
        val want = (Settings(app).floatingOrb || sessionActive) && allowed(app) && !appVisible
        if (want && host == null) show(app) else if (!want && host != null) hide(app)
    }

    private fun show(context: Context) {
        val windows = context.getSystemService(WindowManager::class.java)
        val density = context.resources.displayMetrics.density
        val size = (ORB_DP * density).roundToInt()
        val settings = Settings(context)
        val screen = context.resources.displayMetrics
        val defaultX = (screen.widthPixels - size) / 2
        val defaultY = (screen.heightPixels - size - (BOTTOM_MARGIN_DP * density).roundToInt()).coerceAtLeast(0)
        val p = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = settings.orbX.takeIf { it >= 0 } ?: defaultX
            y = settings.orbY.takeIf { it >= 0 } ?: defaultY
        }
        val orb = OverlayHost(context)
        orb.open {
            val session = VoiceSession.get(context)
            val local = LocalTurn.get(context)
            val state by session.state.collectAsStateWithLifecycle()
            val localPhase by local.phase.collectAsStateWithLifecycle()
            val level by session.level.collectAsStateWithLifecycle()
            val phase = when {
                state.phase != Phase.Off -> state.phase
                localPhase == LocalPhase.Listening -> Phase.Listening
                localPhase == LocalPhase.Doing -> Phase.Connecting
                localPhase == LocalPhase.Speaking -> Phase.Speaking
                else -> Phase.Off
            }
            ShilexTheme {
                Box(
                    Modifier
                        .fillMaxSize()
                        .semantics { contentDescription = "${Branding.ASSISTANT_NAME}: tap to talk, double-tap to type" }
                        .pointerInput(Unit) {
                            detectTapGestures(onTap = { tap(context) }, onDoubleTap = { TypeBox.show(context) })
                        }
                        .pointerInput(Unit) {
                            detectDragGestures(
                                onDragEnd = { settle(context) },
                                onDrag = { change, delta ->
                                    change.consume()
                                    move(context, delta.x.roundToInt(), delta.y.roundToInt())
                                },
                            )
                        },
                ) {
                    Orb(phase, Modifier.fillMaxSize(), level)
                }
            }
        }
        runCatching { windows.addView(orb.view, p) }
            .onSuccess {
                host = orb
                params = p
                Diag.i("orb: shown")
            }
            .onFailure { Diag.w("orb: couldn't show (${it.javaClass.simpleName})") }
    }

    private fun hide(context: Context) {
        val orb = host ?: return
        runCatching { context.getSystemService(WindowManager::class.java).removeView(orb.view) }
        orb.close()
        host = null
        params = null
        TypeBox.hide(context)
        Diag.i("orb: hidden")
    }

    private fun tap(context: Context) {
        val session = VoiceSession.get(context)
        val local = LocalTurn.get(context)
        val micAllowed = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        when {
            !micAllowed -> openApp(context)
            session.active && session.state.value.phase == Phase.Speaking -> session.interrupt("orb")
            session.active -> session.stop("orb tap")
            local.active -> local.stop()
            session.state.value.hasKey -> session.start()
            local.start(fromWake = false) -> Unit
            else -> openApp(context)
        }
    }

    private fun move(context: Context, dx: Int, dy: Int) {
        val p = params ?: return
        val screen = context.resources.displayMetrics
        p.x = (p.x + dx).coerceIn(0, screen.widthPixels - p.width)
        p.y = (p.y + dy).coerceIn(0, screen.heightPixels - p.height)
        update(context, p)
    }

    /** Keeps bottom-center if placed there, otherwise slides to the nearest side and remembers the spot. */
    private fun settle(context: Context) {
        val p = params ?: return
        val screen = context.resources.displayMetrics
        val centerX = (screen.widthPixels - p.width) / 2
        val inBottomBand = p.y > screen.heightPixels * 0.72f
        val nearCenter = abs(p.x - centerX) < screen.widthPixels * 0.18f
        p.x = when {
            inBottomBand && nearCenter -> centerX
            p.x + p.width / 2 < screen.widthPixels / 2 -> 0
            else -> screen.widthPixels - p.width
        }
        update(context, p)
        Settings(context).apply {
            orbX = p.x
            orbY = p.y
        }
    }

    private fun update(context: Context, p: WindowManager.LayoutParams) {
        val view = host?.view ?: return
        runCatching { context.getSystemService(WindowManager::class.java).updateViewLayout(view, p) }
    }

    /** The app asks for the mic or the key; the orb can't. */
    fun openApp(context: Context) {
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private const val ORB_DP = 80
    private const val BOTTOM_MARGIN_DP = 28f
}
