package app.shilex.android.tools

import android.content.Context
import android.content.Intent
import app.shilex.android.Branding
import app.shilex.android.BuildConfig
import app.shilex.android.control.ControlRules
import app.shilex.android.control.ControlService
import app.shilex.android.control.ScreenText
import kotlinx.coroutines.delay
import org.json.JSONObject

data class InstalledApp(val label: String, val packageName: String)

/** App-name matching, pure so it is unit-tested: exact, starts with, then contains. */
object AppMatch {
    fun find(query: String, apps: List<InstalledApp>): List<InstalledApp> {
        val q = query.lowercase().trim().removeSuffix(" app")
        if (q.isEmpty()) return emptyList()
        val tiers = listOf<(String) -> Boolean>({ it == q }, { it.startsWith(q) }, { q in it })
        for (matches in tiers) {
            val found = apps.filter { matches(it.label.lowercase().trim()) }.distinctBy { it.packageName }
            if (found.isNotEmpty()) return found
        }
        return emptyList()
    }
}

/** Opening any installed app by name. */
object AppTools {
    private const val APP_CACHE_TTL_MS = 30_000L
    @Volatile private var cachedApps: List<InstalledApp> = emptyList()
    @Volatile private var cachedAtMs = 0L

    fun all(): List<PhoneTool> = listOf(OpenApp)

    /** Cached launcher app lookup (refreshes every 30s or immediately on cache miss). */
    fun findMatchingApps(context: Context, query: String): List<InstalledApp> {
        val fresh = AppMatch.find(query, launcherApps(context, forceRefresh = false))
        if (fresh.isNotEmpty()) return fresh
        // On cache miss, re-query once in case the app was just installed.
        return AppMatch.find(query, launcherApps(context, forceRefresh = true))
    }

    private fun launcherApps(context: Context, forceRefresh: Boolean): List<InstalledApp> {
        val now = System.currentTimeMillis()
        val snapshot = cachedApps
        if (!forceRefresh && snapshot.isNotEmpty() && now - cachedAtMs < APP_CACHE_TTL_MS) {
            return snapshot
        }
        val pm = context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(launcher, 0).map {
            InstalledApp(it.loadLabel(pm).toString(), it.activityInfo.packageName)
        }.also {
            cachedApps = it
            cachedAtMs = System.currentTimeMillis()
        }
    }

    private object OpenApp : PhoneTool {
        override val name = "open_app"

        override fun declaration() = Schema.function(
            name,
            if (BuildConfig.AI_SCREEN_CONTROL) {
                "Opens an installed app by name. With Accessibility permission on it opens at once and returns " +
                    "the app's screen, so you can carry on with ui_click / ui_type."
            } else {
                "Opens an installed app by name."
            },
            Schema.string("name", "App name as the user said it, e.g. WhatsApp, Instagram, Camera.", required = true),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val pm = host.context.packageManager
            val matches = findMatchingApps(host.context, args.text("name"))
            val app = when {
                matches.isEmpty() -> return Results.failed("not_found", "No app called ${args.text("name")} is installed.")
                matches.size > 1 -> return Results.ask("Several apps match. Ask which.", matches.take(6).map { it.label })
                else -> matches.single()
            }
            val intent = pm.getLaunchIntentForPackage(app.packageName)
                ?: return Results.failed("no_launch", "${app.label} can't be opened from outside.")
            return openAndRead(host, intent, app, "Opened ${app.label}.")
                ?: host.openApp(intent, app.label, "${app.label} will open after you speak.")
        }
    }

    /**
     * Opens [app] at once and returns its screen so the model can carry on with ui_* tools;
     * null when Accessibility permission is off (the caller opens it after the reply instead).
     */
    suspend fun openAndRead(host: ToolHost, intent: Intent, app: InstalledApp, done: String): JSONObject? {
        // Play build: the model never reads the screen, so the app just opens after the reply.
        if (!BuildConfig.AI_SCREEN_CONTROL) return null
        val control = ControlService.instance?.takeIf { !it.overlay.stopped } ?: return null
        val started = host.startNow(intent, app.label, done)
        if (started.optString("status") != "done") return started
        if (!control.waitFor(app.packageName, OPEN_WAIT_MS)) {
            return Results.done("$done ${app.label} is still loading. Call ui_read in a moment.")
        }
        control.overlay.showActive()
        if (ControlRules.blocked(app.packageName)) {
            return Results.done("Opened ${app.label}. ${Branding.ASSISTANT_NAME} doesn't read or touch this app; the user takes it from here.")
        }
        delay(140L)
        var snap = control.snapshot()
        var waited = 140L
        while ((snap == null || snap.elements.isEmpty()) && waited < OPEN_SETTLE_MAX_MS) {
            delay(70L)
            waited += 70L
            snap = control.snapshot()
        }
        snap ?: return Results.done(done)
        return Results.done("$done Screen now:\n" + ScreenText.describe(snap.appLabel, snap.elements, snap.more))
    }

    private const val OPEN_WAIT_MS = 6_000L
    private const val OPEN_SETTLE_MAX_MS = 560L
}
