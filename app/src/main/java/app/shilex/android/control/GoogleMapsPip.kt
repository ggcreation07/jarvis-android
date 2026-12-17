package app.shilex.android.control

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import app.shilex.android.Diag
import app.shilex.android.MainActivity
import app.shilex.android.assistant.VoiceSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Launches real Google Maps turn-by-turn navigation and automatically minimizes Google Maps
 * into Android's native Picture-in-Picture (PiP) small floating window (matching the exact
 * experience of starting Google Maps directions and pressing Home / switching apps).
 */
object GoogleMapsPip {
    const val MAPS_PACKAGE = "com.google.android.apps.maps"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    sealed interface ReturnTarget {
        data object Home : ReturnTarget
        data object JarvisMain : ReturnTarget
        data class App(val packageName: String) : ReturnTarget
    }

    /** Captures where the user currently is BEFORE Google Maps opens. */
    fun captureReturnTarget(context: Context): ReturnTarget {
        if (VoiceSession.get(context).screenVisible) return ReturnTarget.JarvisMain
        val pkg = ControlService.instance?.foregroundPackage().orEmpty()
        if (pkg.isEmpty() || pkg == context.packageName || pkg == MAPS_PACKAGE || pkg == "com.android.systemui" || isLauncher(context, pkg)) {
            return ReturnTarget.Home
        }
        return ReturnTarget.App(pkg)
    }

    private fun isLauncher(context: Context, pkg: String): Boolean {
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolved = runCatching {
            context.packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
        }.getOrNull()
        if (resolved?.activityInfo?.packageName == pkg) return true
        return "launcher" in pkg.lowercase()
    }

    /** Normalizes travel mode strings to one of driving, two_wheeler, walking, transit. */
    fun normalizeMode(mode: String?): String = when (mode?.trim()?.lowercase()) {
        "walk", "walking", "foot", "paidal" -> "walking"
        "bike", "two_wheeler", "two-wheeler", "twowheeler", "scooter", "motorcycle" -> "two_wheeler"
        "transit", "bus", "train", "metro", "public" -> "transit"
        else -> "driving"
    }

    fun modeLabel(mode: String): String = when (normalizeMode(mode)) {
        "walking" -> "Walking"
        "two_wheeler" -> "Two-wheeler"
        "transit" -> "Transit"
        else -> "Driving"
    }

    /** Real Google Maps turn-by-turn navigation intent (with web directions fallback if Maps isn't installed). */
    fun navigationIntent(context: Context, destination: String, mode: String = "driving"): Intent {
        val normalized = normalizeMode(mode)
        if (normalized == "transit") {
            val transitUri = Uri.parse(buildDirectionsUrl(destination, normalized))
            val mapsTransit = Intent(Intent.ACTION_VIEW, transitUri).setPackage(MAPS_PACKAGE)
            if (context.packageManager.resolveActivity(mapsTransit, 0) != null) return mapsTransit
            return Intent(Intent.ACTION_VIEW, transitUri)
        }
        val navMode = when (normalized) {
            "walking" -> "w"
            "two_wheeler" -> "l"
            else -> "d"
        }
        val navUri = Uri.parse("google.navigation:q=${Uri.encode(destination.trim())}&mode=$navMode")
        val mapsIntent = Intent(Intent.ACTION_VIEW, navUri).setPackage(MAPS_PACKAGE)
        if (context.packageManager.resolveActivity(mapsIntent, 0) != null) return mapsIntent
        return Intent(Intent.ACTION_VIEW, Uri.parse(buildDirectionsUrl(destination, normalized)))
    }

    fun buildDirectionsUrl(destination: String, mode: String = "driving"): String {
        val webMode = when (normalizeMode(mode)) {
            "walking" -> "walking"
            "transit" -> "transit"
            else -> "driving"
        }
        return "https://www.google.com/maps/dir/?api=1&destination=${Uri.encode(destination.trim())}&travelmode=$webMode"
    }

    /** Launches PiP shrinking asynchronously (used by LocalActions). */
    fun shrinkToPipAsync(context: Context, returnTo: ReturnTarget, mode: String = "driving") {
        val app = context.applicationContext
        scope.launch { shrinkToPip(app, returnTo, mode) }
    }

    /**
     * Waits until Google Maps enters active turn-by-turn navigation (tapping Start if route
     * preview appears), then triggers HOME so Android places Google Maps into its native small PiP
     * window and restores [returnTo] if the user was inside another app.
     */
    suspend fun shrinkToPip(context: Context, returnTo: ReturnTarget, mode: String = "driving") {
        if (normalizeMode(mode) == "transit") return // Transit directions don't support turn-by-turn PiP.
        val service = ControlService.instance ?: return
        if (!service.waitFor(MAPS_PACKAGE, MAPS_OPEN_WAIT_MS)) {
            Diag.w("maps-pip: Google Maps didn't come to foreground")
            return
        }

        val startedAt = System.currentTimeMillis()
        var startTapped = false
        while (System.currentTimeMillis() - startedAt < NAV_WAIT_MS) {
            if (service.foregroundPackage() != MAPS_PACKAGE) {
                Diag.i("maps-pip: user left Google Maps manually")
                return
            }
            val ui = service.inspectMapsScreen()
            val elapsed = System.currentTimeMillis() - startedAt
            when {
                ui.inActiveNav -> {
                    delay(PIP_SETTLE_MS)
                    if (service.foregroundPackage() == MAPS_PACKAGE) {
                        minimizeNow(context, service, returnTo)
                    }
                    return
                }
                ui.startButton != null && !startTapped -> {
                    startTapped = true
                    Diag.i("maps-pip: tapping Start in Google Maps")
                    service.click(ui.startButton)
                }
                ui.hasChooserOrError && elapsed >= CHOOSER_HOLD_MS -> {
                    Diag.i("maps-pip: chooser/error shown, leaving Maps open for user")
                    return
                }
                elapsed >= FALLBACK_MINIMIZE_MS && !ui.hasChooserOrError && ui.startButton == null -> {
                    Diag.i("maps-pip: fallback minimize into PiP")
                    minimizeNow(context, service, returnTo)
                    return
                }
            }
            delay(POLL_MS)
        }
    }

    private suspend fun minimizeNow(context: Context, service: ControlService, returnTo: ReturnTarget) {
        val decision = service.globalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        if (decision.verdict != ActionGate.Verdict.Allow) {
            Diag.w("maps-pip: Home action refused (${decision.reason})")
            return
        }
        Diag.i("maps-pip: triggered Home for Google Maps PiP")
        when (returnTo) {
            ReturnTarget.Home -> Unit
            ReturnTarget.JarvisMain -> {
                delay(RETURN_APP_DELAY_MS)
                runCatching {
                    context.startActivity(
                        Intent(context, MainActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                    )
                }
            }
            is ReturnTarget.App -> {
                delay(RETURN_APP_DELAY_MS)
                val launch = context.packageManager.getLaunchIntentForPackage(returnTo.packageName)
                if (launch != null) {
                    runCatching {
                        context.startActivity(
                            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                        )
                    }
                }
            }
        }
    }

    private const val MAPS_OPEN_WAIT_MS = 7_000L
    private const val NAV_WAIT_MS = 9_000L
    private const val POLL_MS = 400L
    private const val PIP_SETTLE_MS = 850L
    private const val CHOOSER_HOLD_MS = 2_500L
    private const val FALLBACK_MINIMIZE_MS = 4_500L
    private const val RETURN_APP_DELAY_MS = 650L
}
